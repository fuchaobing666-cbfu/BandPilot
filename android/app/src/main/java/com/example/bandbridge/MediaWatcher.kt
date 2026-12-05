package com.example.bandbridge

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * 音乐卡片的媒体会话观察者。
 *
 * 为什么跟随系统会话而不是绑定固定包名：
 * 手机同一时刻只有一个"正在播放"的活跃会话，通知栏、锁屏、蓝牙耳机按键控制的都是它。
 * 跟随它 = 换播放器不用改配置、也不用维护包名白名单；指定包名的代价是用户换 App 就空白。
 *
 * 拿会话需要「通知使用权」：MediaSessionManager.getActiveSessions 对普通应用是受限接口，
 * 只有系统签名（MEDIA_CONTENT_CONTROL）或已授权的 NotificationListenerService 能读。
 */
class MediaWatcher : NotificationListenerService() {

    data class Now(
        val pkg: String,
        val app: String,
        val title: String,
        val artist: String,
        val playing: Boolean,
        val canPrev: Boolean,
        val canNext: Boolean
    )

    private val handler = Handler(Looper.getMainLooper())

    private val sessionCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = bindSessions()
    }

    private val sessionsChanged =
        MediaSessionManager.OnActiveSessionsChangedListener { bindSessions() }

    override fun onListenerConnected() {
        instance = this
        try {
            getSystemService(MediaSessionManager::class.java)?.addOnActiveSessionsChangedListener(
                sessionsChanged, ComponentName(this, MediaWatcher::class.java), handler
            )
        } catch (e: Throwable) {
            AppLog.w(TAG, "监听媒体会话变化失败", e)
        }
        bindSessions()
    }

    override fun onListenerDisconnected() {
        release()
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }

    private fun release() {
        try {
            getSystemService(MediaSessionManager::class.java)
                ?.removeOnActiveSessionsChangedListener(sessionsChanged)
        } catch (e: Throwable) {
            // 授权被撤销时连移除都会抛，忽略
        }
        controller?.unregisterCallback(sessionCallback)
        controller = null
        if (instance === this) instance = null
        publishNow(null)
    }

    /** 重新取一次活跃会话：优先"正在播放"的那条，其次暂停中的，最后随便一条 */
    private fun bindSessions() {
        val mgr = getSystemService(MediaSessionManager::class.java) ?: return
        val comp = ComponentName(this, MediaWatcher::class.java)
        val list = try {
            mgr.getActiveSessions(comp)
        } catch (e: Throwable) {
            AppLog.w(TAG, "读取媒体会话被拒（大概率没开通知使用权）", e)
            emptyList()
        }
        val pool = preferredPackage?.let { p ->
            list.filter { it.packageName == p }
        } ?: list

        val best = pool.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: pool.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }
            ?: pool.firstOrNull()

        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(sessionCallback)
            controller = best
            best?.registerCallback(sessionCallback, handler)
        }
        publish()
    }

    private fun publish() {
        val c = controller
        if (c == null) {
            publishNow(null)
            return
        }
        val md = c.metadata
        val state = c.playbackState
        val actions = state?.actions ?: 0L
        val label = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(c.packageName, 0)
            ).toString()
        } catch (e: Throwable) {
            c.packageName.substringAfterLast('.')
        }
        publishNow(
            Now(
                pkg = c.packageName,
                app = label,
                title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "",
                artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
                playing = state?.state == PlaybackState.STATE_PLAYING,
                canPrev = actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
                canNext = actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L
            )
        )
    }

    companion object {
        private const val TAG = "BandBridge"

        @Volatile
        var now: Now? = null
            private set

        private var sink: ((Now?) -> Unit)? = null

        /**
         * 后台服务订阅口：BridgeService 挂在这里把手环要的曲目信息推下去。
         * 和界面的 sink 分开，避免服务一启动就把手机界面的刷新顶掉。
         */
        @Volatile
        var stateListener: ((Now?) -> Unit)? = null

        private var controller: MediaController? = null
        private var instance: MediaWatcher? = null

        /** 上次请求系统重挂的时间，用来节流 */
        @Volatile
        private var lastRebindAt = 0L

        /** 上次用 shell 重挂的时间（比 requestRebind 更重，节流久一点） */
        @Volatile
        private var lastShellRebindAt = 0L

        private val retryHandler = Handler(Looper.getMainLooper())

        /**
         * 指定 App 模式：只认这个包名的会话，别的应用在播也不接管。
         * null = 跟随系统（谁在播就控谁）。
         */
        @Volatile
        var preferredPackage: String? = null

        private fun publishNow(n: Now?) {
            now = n
            sink?.invoke(n)
            stateListener?.invoke(n)
        }

        /** 界面订阅；cb 在调用线程直接回调一次当前值 */
        fun observe(cb: ((Now?) -> Unit)?) {
            sink = cb
            cb?.invoke(now)
        }

        fun isGranted(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(
                ctx.contentResolver, "enabled_notification_listeners"
            ) ?: return false
            val me = ComponentName(ctx, MediaWatcher::class.java)
            return flat.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == me }
        }

        fun componentId(ctx: Context): String =
            "${ctx.packageName}/${MediaWatcher::class.java.name}"

        fun playPause() {
            val c = controller ?: return
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
                c.transportControls.pause()
            } else {
                c.transportControls.play()
            }
        }

        fun next() {
            controller?.transportControls?.skipToNext()
        }

        /** 拉起目标 App 后调用：会话起来了但没在播，就补一下 play */
        fun playIfPaused() {
            val c = controller ?: return
            if (c.playbackState?.state != PlaybackState.STATE_PLAYING) {
                c.transportControls.play()
            }
        }

        fun prev() {
            controller?.transportControls?.skipToPrevious()
        }

        /** 从设置页回来后重新抓一次会话 */
        fun refresh() {
            instance?.bindSessions()
        }

        /** 系统是否真的把它绑上来了（授权为 true 不代表这里为 true） */
        fun isLive(): Boolean = instance != null

        /**
         * 自愈：设置里"已允许"但系统并没绑定（换包、更新、被强停之后会这样），
         * 此时 getActiveSessions 拿不到任何会话，界面只会显示"没在播放"。
         *
         * 两步走：先用系统的 requestRebind 请求重挂；3 秒后还是没起来，
         * 再用 Shizuku/su 的 shell 身份把它摘掉再挂回去——实测 HyperOS 上
         * 强停过的监听器只有这一招能救回来（requestRebind 会被忽略）。
         *
         * @return 真的发出了重挂请求
         */
        fun ensureBound(ctx: Context): Boolean {
            if (instance != null) return false
            if (!isGranted(ctx)) return false
            val now = System.currentTimeMillis()
            if (now - lastRebindAt < 30_000L) return false
            lastRebindAt = now
            val app = ctx.applicationContext
            val issued = try {
                requestRebind(ComponentName(app, MediaWatcher::class.java))
                AppLog.i(TAG, "通知使用权已授权但未连接，请求重挂")
                true
            } catch (e: Throwable) {
                AppLog.w(TAG, "请求重挂通知监听器失败", e)
                false
            }
            // 系统不理 requestRebind 时兜底：错开 3 秒复查，仍不在线就用 shell 重挂
            retryHandler.postDelayed({
                if (instance == null && isGranted(app)) rebindViaShell(app)
            }, 3_000L)
            return issued
        }

        /** 用户手动点"重挂"：先 requestRebind，再兜底 shell，不受 30 秒节流限制 */
        fun forceRebind(ctx: Context) {
            lastRebindAt = System.currentTimeMillis()
            val app = ctx.applicationContext
            try {
                requestRebind(ComponentName(app, MediaWatcher::class.java))
                AppLog.i(TAG, "手动重挂通知监听器")
            } catch (e: Throwable) {
                AppLog.w(TAG, "手动重挂失败", e)
            }
            retryHandler.postDelayed({
                if (instance == null) rebindViaShell(app)
            }, 1_200L)
        }

        /**
         * 用 shell 摘掉再挂回监听器。HyperOS 上这是唯一能救回"已允许但未绑定"的办法。
         * 走子线程，ShellExecutor 会 waitFor 阻塞。
         */
        private fun rebindViaShell(ctx: Context) {
            if (instance != null) return
            val now = System.currentTimeMillis()
            if (now - lastShellRebindAt < 60_000L) return
            lastShellRebindAt = now
            if (!ShellExecutor.shizukuAlive()) {
                AppLog.w(TAG, "没连上 Shizuku，无法重挂通知监听器")
                return
            }
            val comp = componentId(ctx)
            Thread {
                val off = ShellExecutor.exec("cmd notification disallow_listener $comp")
                try {
                    Thread.sleep(500)
                } catch (e: InterruptedException) {
                    // 忽略
                }
                val on = ShellExecutor.exec("cmd notification allow_listener $comp")
                AppLog.i(TAG, "shell 重挂通知监听器 off=$off on=$on")
            }.start()
        }
    }
}
