package com.example.bandbridge

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.util.Log
import com.xiaomi.xms.wearable.Wearable
import com.xiaomi.xms.wearable.auth.Permission
import com.xiaomi.xms.wearable.message.OnMessageReceivedListener
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Proxy
import java.util.Random

/** 手电筒/热点等跨类状态 */
object PhoneState {
    @Volatile var torchOn: Boolean = false
    /** 最近一次手电动作时间，避免相机服务日志还没落盘时读到旧状态 */
    @Volatile var torchUpdatedAt: Long = 0L
    @Volatile var hotspotOn: Boolean = false
    @Volatile var hotspotCheckedAt: Long = 0L
}

/**
 * 手环 <-> 手机 Bridge。
 *
 * 通信前提（均已验证）：
 * 1. rpk 与 APK 必须同一证书签名，否则 fingerprint verify failed
 * 2. 必须向手环节点申请 DEVICE_MANAGER 权限，否则 PermissionDeniedException
 * 3. MessageApi.addListener 第一参数是 nodeId（不是 tag）
 *
 * shell 通道（HyperOS 实测）：
 *   cmd connectivity airplane-mode enable|disable   飞行模式
 *   cmd bluetooth_manager enable|disable            蓝牙（svc bluetooth 在此机虽返回 Success 但不生效）
 *   cmd wifi set-wifi-enabled enabled|disabled      WiFi（svc wifi 已被 HyperOS 移除）
 *   cmd phone data ...                              不可用，移动数据走 Shizuku binder 调 ITelephony
 *   settings put system screen_brightness N         亮度（shell 身份可写，绕过 WRITE_SETTINGS）
 */
class BridgeService : Service() {

    companion object {
        private const val TAG = "BandBridge"

        /** 音量每点一次跳的比例；手环端 hintVolume 必须用同一个值，否则乐观值会和真值对不上 */
        const val VOL_STEP_RATIO = 0.10f

        /**
         * 手环端自报的版本（diag 里的 ver=xxx）。
         * 手环读不到自己的 versionCode，只报 versionName，所以这里也只存 name；
         * 关于页直接显示它，省得每发一版手环就在手机端改一次常量。
         */
        @Volatile
        var bandVer: String = ""
            private set
        /** 节点轮询间隔：5 秒足够快，又不至于把 Wearable 服务问烦 */
        private const val NODE_CHECK_MS = 5_000L
        private const val CHANNEL_ID = "bandbridge"
        /**
         * 手环端出厂默认配置。
         * prefs 里没有有效值时必须用这份兜底下发，否则手环会收到空数组 ——
         * 表现为只显示截屏/录屏两个按钮、状态卡片全空。
         */
        private val DEFAULT_STATUS = listOf("battery", "screen", "music", "ring", "brightness", "wifi", "cellular")
        private val DEFAULT_BUTTONS = listOf(
            "media_down", "media_up", "ring_down", "ring_up",
            "bright_down", "bright_up", "airplane", "torch",
            "hotspot", "screen", "screenshot", "record", "gesture", "apps"
        )
        const val ACTION_PUSH_CONFIG = "com.example.bandbridge.PUSH_CONFIG"
        const val ACTION_PUSH_APPS = "com.example.bandbridge.PUSH_APPS"
        const val ACTION_UI_EVENT = "com.example.bandbridge.UI_EVENT"
        const val ACTION_DEBUG_STATUS = "com.example.bandbridge.DEBUG_STATUS"
        const val ACTION_SCREENSHOT = "com.example.bandbridge.SCREENSHOT"
        const val ACTION_RECORD_TOGGLE = "com.example.bandbridge.RECORD_TOGGLE"
        const val ACTION_PUSH_MUSIC = "com.example.bandbridge.PUSH_MUSIC"
        const val ACTION_PUSH_CALLCFG = "com.example.bandbridge.PUSH_CALLCFG"
        /** 探一下手环版本：发条 ack，手环收到会回 diag，手环 1.0.15 起每条消息都带 ver */
        const val ACTION_PING_BAND = "com.example.bandbridge.PING_BAND"

        /**
         * 兜底拉起 BridgeService。供开机/升级/解锁广播与 onTaskRemoved 复用。
         *
         * 常规路径优先；Android 12+ 后台启动 FGS 会被系统拒绝并抛
         * ForegroundServiceStartNotAllowedException，此时改用已授权的 shell
         * 通道执行 am startservice（shell uid 不受 BAL 限制）。
         */
        fun ensureRunning(context: Context) {
            val i = Intent(context, BridgeService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
                AppLog.i(TAG, "ensureRunning: startForegroundService ok")
            } catch (e: Exception) {
                AppLog.w(TAG, "ensureRunning: normal start blocked, fallback to shell", e)
                val r = ShellExecutor.exec("am startservice -n ${context.packageName}/.BridgeService")
                AppLog.i(TAG, "ensureRunning: shell start -> $r")
            }
        }

        /**
         * 把本包加入 Doze 白名单并置为 active standby bucket，降低被冻结/清理概率。
         * 尽力而为：无 Shizuku/su 授权时命令会失败，但不影响主流程。
         * 调用方需在后台线程执行（exec 内含 waitFor）。
         */
        fun applyKeepAliveWhitelist(context: Context) {
            val pkg = context.packageName
            val doze = ShellExecutor.exec("cmd deviceidle whitelist +$pkg")
            val bucket = ShellExecutor.exec("am set-standby-bucket $pkg active")
            AppLog.i(TAG, "keepalive whitelist: doze=$doze bucket=$bucket")
            // 腕舵的 AppLink 由小米运动健康承载，它被冻结就等于整条链路静默断掉。
            // 侧载/调试期间一起保活，避免“看着像手环掉线、其实后台被冻”。
            val healthDoze = ShellExecutor.exec("cmd deviceidle whitelist +com.mi.health")
            val healthBucket = ShellExecutor.exec("am set-standby-bucket com.mi.health active")
            AppLog.i(TAG, "keepalive health: doze=$healthDoze bucket=$healthBucket")
        }
    }

    private var messageApi: com.xiaomi.xms.wearable.message.MessageApi? = null
    private var nodeApi: com.xiaomi.xms.wearable.node.NodeApi? = null
    private var authApi: com.xiaomi.xms.wearable.auth.AuthApi? = null

    private lateinit var statusCollector: StatusCollector
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    /**
     * 音量/亮度命令的串行队列。
     * handleMessage 跑在 sdk 的回调线程上，连点时几条命令可能并发进入 executeVolume，
     * 各自读到同一个旧值再各自 +step，后写的覆盖先写的 —— 手环累加了几档、系统只走了一档。
     * 用一条独立线程按到达顺序执行，读改写天然不交叉；主线程只负责回 ack 和推包。
     */
    private val cmdThread = HandlerThread("band-cmd").apply { start() }
    private val cmdHandler = Handler(cmdThread.looper)

    /** 手环节点是否在线；离线时跳过采样，省掉 Telephony/电池查询 */
    @Volatile private var bandOnline = false

    /** 最后一次拿到节点的时间，用于判断"真掉了"还是"刚启动还没连上" */
    @Volatile private var lastNodeSeenAt = System.currentTimeMillis()

    /** 上次做过蓝牙重连的时间，10 分钟内不重复折腾 */
    @Volatile private var lastLinkRecoverAt = 0L

    private var permissionsGranted = false
    private var listenerNodeId: String? = null

    private var cameraManager: CameraManager? = null

    // 手环循环方案：方向 + 最短/最长随机间隔 + 次数（0=无限）
    @Volatile private var loopRunning = false
    @Volatile private var loopDir = "down"
    @Volatile private var loopMinSec = 3
    @Volatile private var loopMaxSec = 8
    @Volatile private var loopCount = 0
    @Volatile private var loopSent = 0
    @Volatile private var loopNextSec = 0
    @Volatile private var loopElapsedSec = 0
    @Volatile private var loopStartedAtMs = 0L
    @Volatile private var loopDone = false
    @Volatile private var loopError = ""
    private var loopThread: Thread? = null

    private val messageListener = OnMessageReceivedListener { nodeId, bytes ->
        val raw = String(bytes, Charsets.UTF_8)
        // diag 是心跳，1 秒一条；只在 handleMessage 里记一行，避免 raw/action 三倍重复把日志刷爆
        if (!raw.contains("\"action\":\"diag\"")) {
            AppLog.i(TAG, "onMessageReceived from=$nodeId raw=$raw")
        }
        handleMessage(raw)
    }

    override fun onCreate() {
        super.onCreate()
        AppLog.init(applicationContext)
        prefs = getSharedPreferences("band_cfg", Context.MODE_PRIVATE)
        // 用户还没同意隐私条款（含 BootReceiver 开机自启这条路径）：不采集、不连手环。
        // 仍要先占一个前台通知，否则 startForegroundService 超时会抛异常。
        if (!prefs.getBoolean("privacy_agreed_v1", false)) {
            AppLog.i(TAG, "privacy not agreed, stop service")
            startForegroundCompat()
            stopSelf()
            return
        }
        AppLog.i(TAG, "BridgeService onCreate")
        startForegroundCompat()
        // 尽力而为：加入 Doze 白名单 + active bucket（exec 含 waitFor，放后台线程）
        Thread { applyKeepAliveWhitelist(applicationContext) }.start()
        statusCollector = StatusCollector(this)
        ensurePhoneStatePermission()

        // 手环上的音乐卡片：会话一变就把曲目信息推下去（节流在 pushMusicState 里）
        MediaWatcher.preferredPackage =
            if (prefs.getBoolean("music_follow", true)) null else prefs.getString("music_target", null)
        MediaWatcher.stateListener = { handler.post { pushMusicState() } }

        registerSmsResult()

        messageApi = Wearable.getMessageApi(this)
        nodeApi = Wearable.getNodeApi(this)
        authApi = try {
            Wearable.getAuthApi(this)
        } catch (e: Exception) {
            AppLog.w(TAG, "authApi init failed", e)
            null
        }

        // 手电筒状态不再靠回调缓存：HyperOS 在多摄/无 CAMERA 权限时回调可能给错值，
        // 统一在采集状态时用 CameraManager.getTorchMode() 读取真实状态。
        try {
            cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        } catch (e: Exception) {
            AppLog.w(TAG, "camera manager init failed", e)
        }

        nodeApi?.connectedNodes?.addOnSuccessListener { nodes ->
            nodes.forEach { AppLog.i(TAG, "connected node: id=${it.id} name=${it.name}") }
            val node = nodes.firstOrNull()
            bandOnline = node != null
            if (node != null) {
                lastNodeSeenAt = System.currentTimeMillis()
                ensurePermissions(node.id)
                ensureListener(node.id)
            }
        }?.addOnFailureListener {
            bandOnline = false
        }

        handler.postDelayed(nodeCheckRunnable, NODE_CHECK_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PUSH_CONFIG ->
                sendConfig(silentFailure = intent.getBooleanExtra("silent", false))
            ACTION_PUSH_APPS -> sendAppsList()
            ACTION_PUSH_MUSIC -> {
                // 手机端改了绑定/开关：同步观察者口径并立刻推一版
                MediaWatcher.preferredPackage =
                    if (prefs.getBoolean("music_follow", true)) null else prefs.getString("music_target", null)
                MediaWatcher.refresh()
                pushMusicState(force = true)
            }
            ACTION_PUSH_CALLCFG -> pushCallCfg(force = true)
            ACTION_PING_BAND -> sendAck("probe")
            ACTION_DEBUG_STATUS ->
                AppLog.i(TAG, "debug status: ${statusCollector.collect()}")
            ACTION_SCREENSHOT ->
                Thread {
                    val r = ScreenTools.screenshot()
                    handler.post {
                        notifyUi(if (r.startsWith("ok:")) "已截屏 · 保存到相册目录" else "截屏失败 · ${r.removePrefix("error:")}")
                        pushStatus()
                    }
                }.start()
            ACTION_RECORD_TOGGLE ->
                Thread {
                    val r = if (ScreenTools.recording) ScreenTools.stopRecording() else ScreenTools.startRecording()
                    handler.post {
                        if (r.startsWith("ok:record=on")) {
                            startRecordTicker()
                            notifyUi("录屏已开始")
                        } else if (r.startsWith("ok:record=off")) {
                            handler.removeCallbacks(recordTickRunnable)
                            notifyUi("录屏已停止")
                        } else {
                            notifyUi("录屏失败 · ${r.removePrefix("error:")}")
                        }
                        pushStatus()
                    }
                }.start()
            "DEBUG_CMD" -> handleDebugCmd(intent.getStringExtra("action") ?: "")
        }
        return START_STICKY
    }

    /**
     * 最近任务卡片被移除（含用户上滑清后台）时回调。Android 12+ 从该回调直接
     * startForegroundService 会被 BAL 拒绝，统一走 ensureRunning 的 shell 兜底。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        AppLog.i(TAG, "onTaskRemoved, ensure bridge alive")
        ensureRunning(applicationContext)
    }

    private val nodeCheckRunnable = object : Runnable {
        override fun run() {
            nodeApi?.connectedNodes?.addOnSuccessListener { nodes ->
                val node = nodes.firstOrNull()
                val wasOnline = bandOnline
                bandOnline = node != null
                if (node != null) {
                    lastNodeSeenAt = System.currentTimeMillis()
                    if (!wasOnline) AppLog.i(TAG, "node back: id=${node.id}")
                    if (!permissionsGranted) ensurePermissions(node.id)
                    if (listenerNodeId != node.id) ensureListener(node.id)
                    // 重新连上后立刻补一次配置，不用等手环那侧 30 秒轮询
                    if (!wasOnline) {
                        AppLog.i(TAG, "node recovered, resend config")
                        sendConfig(silentFailure = true)
                        pushMusicState(force = true)
                        // 状态卡也是按需拉取：链路恢复时主动补一版，避免手环首进页面
                        // 没来得及发 get_status 就一直显示占位值
                        pushStatus()
                    }
                } else {
                    if (wasOnline) AppLog.w(TAG, "node lost")
                    maybeRecoverLink()
                }
            }?.addOnFailureListener {
                bandOnline = false
                maybeRecoverLink()
            }
            // 通知使用权：设置里"已允许"但系统没绑定时（更新、强停后会这样）音乐卡片会一直空，
            // 这里跟着节点巡检顺手自愈，内部有 30 秒节流
            MediaWatcher.ensureBound(this@BridgeService)
            handler.postDelayed(this, NODE_CHECK_MS)
        }
    }

    /**
     * 节点消失时尝试自愈。
     *
     * 背景：AstroBox 侧载会占用手环的调试/通信通道，把它顶掉之后，即使 AstroBox 退出，
     * 小米运动健康也不会自己重连，于是 Wearable SDK 的 connectedNodes 一直为空。
     * 实测：`cmd bluetooth_manager disable/enable` 一轮后节点立刻恢复。
     *
     * 节流与保护：距上次成功见到节点超过 45 秒才动手；10 分钟内最多一次；
     * 息屏或循环任务运行时不折腾，避免半夜和正在跑的任务被蓝牙重启打断。
     */
    private fun maybeRecoverLink() {
        val now = System.currentTimeMillis()
        if (now - lastNodeSeenAt < 45_000L) return
        if (now - lastLinkRecoverAt < 10 * 60_000L) return
        if (loopThread?.isAlive == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (!pm.isInteractive) return
        lastLinkRecoverAt = now
        AppLog.w(TAG, "node missing ${now - lastNodeSeenAt}ms, recycle bluetooth to rebind")
        Thread {
            ShellExecutor.exec("cmd bluetooth_manager disable")
            Thread.sleep(1200L)
            ShellExecutor.exec("cmd bluetooth_manager enable")
            AppLog.i(TAG, "bluetooth recycled, waiting node")
        }.start()
    }

    /** 录屏期间只推轻量 record 包，不每秒全量采样相机/电话状态 */
    private var lastRecordAliveCheck = 0L
    private val recordTickRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!ScreenTools.recording) return
            pushRecordState()
            val now = System.currentTimeMillis()
            if (now - lastRecordAliveCheck > 10_000L) {
                lastRecordAliveCheck = now
                Thread {
                    if (ScreenTools.recording && !ScreenTools.isAlive()) {
                        AppLog.w(TAG, "screenrecord exited by itself")
                        ScreenTools.markStopped()
                        handler.post {
                            handler.removeCallbacks(recordTickRunnable)
                            pushRecordState()
                            notifyUi("录屏已结束 · 达到时长或进程退出")
                        }
                    }
                }.start()
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    /**
     * 多卡信号需要 READ_PHONE_STATE。App 没有弹窗授权入口，直接借 Shizuku(root) 执行 pm grant；
     * 没有 Shizuku 时由用户在系统里手动给权限。
     */
    private fun ensurePhoneStatePermission() {
        val needed = listOf(
            android.Manifest.permission.READ_PHONE_STATE,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        val missing = needed.filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return
        Thread {
            missing.forEach { perm ->
                val r = ShellExecutor.exec("pm grant $packageName $perm")
                AppLog.i(TAG, "grant $perm -> $r")
            }
        }.start()
    }

    private fun ensurePermissions(nodeId: String) {
        val api = authApi ?: return
        api.checkPermissions(nodeId, arrayOf(Permission.DEVICE_MANAGER, Permission.NOTIFY))
            ?.addOnSuccessListener { results ->
                val missing = results.withIndex().filter { it.value != true }
                if (missing.isEmpty()) {
                    if (!permissionsGranted) AppLog.i(TAG, "permissions already granted")
                    permissionsGranted = true
                    return@addOnSuccessListener
                }
                AppLog.i(TAG, "missing permissions: ${missing.map { arrayOf(Permission.DEVICE_MANAGER, Permission.NOTIFY)[it.index].name }}")
                api.requestPermission(nodeId, Permission.DEVICE_MANAGER, Permission.NOTIFY)
                    ?.addOnSuccessListener { granted ->
                        AppLog.i(TAG, "requestPermission granted: ${granted?.joinToString { it.name }}")
                        permissionsGranted = granted?.contains(Permission.DEVICE_MANAGER) == true
                    }
                    ?.addOnFailureListener { e -> AppLog.w(TAG, "requestPermission failed", e) }
            }
            ?.addOnFailureListener { e -> AppLog.w(TAG, "checkPermissions failed", e) }
    }

    private fun ensureListener(nodeId: String) {
        if (listenerNodeId == nodeId) return
        messageApi?.addListener(nodeId, messageListener)
            ?.addOnSuccessListener {
                AppLog.i(TAG, "message listener registered for node=$nodeId")
                listenerNodeId = nodeId
            }
            ?.addOnFailureListener { e -> AppLog.w(TAG, "addListener failed", e) }
    }

    private fun pushStatus() {
        if (!bandOnline) {
            AppLog.d(TAG, "no connected node, skip status")
            return
        }
        try {
            val json = statusCollector.collect()
            AppLog.i(TAG, "push status torch=${json.optBoolean("torch")} airplane=${json.optBoolean("airplane")} recording=${json.optBoolean("recording")}")
            sendToBand("status", json)
        } catch (e: Exception) {
            AppLog.w(TAG, "pushStatus failed", e)
        }
    }

    private var statusSoonRun: Runnable? = null

    /**
     * 音量/亮度连点时合并推送。
     * collect() 要查 wifi/蜂窝/电量，单次要一百多毫秒；每点一下就推一个包，
     * 这些包会并发采集、乱序到达，手环上就表现为数字来回跳。
     * 这里 150ms 内的多次触发只保留最后一个，包少且一定是最新快照。
     */
    private fun pushStatusSoon(delayMs: Long = 150L) {
        statusSoonRun?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            statusSoonRun = null
            pushStatus()
        }
        statusSoonRun = r
        handler.postDelayed(r, delayMs)
    }

    private fun pushRecordState() {
        if (!bandOnline) return
        try {
            val json = ScreenTools.stateJson().apply { put("tag", "record") }
            sendToBand("record", json)
        } catch (e: Exception) {
            AppLog.w(TAG, "pushRecordState failed", e)
        }
    }

    // ---------- 手环音乐卡片 ----------

    /**
     * 手环卡片要的全部信息。
     *
     * active=false 有两种情况：通知使用权没给（读不到会话），或者指定 App 根本没在跑。
     * 手环据此显示"点播放叫它起来"，点下去发 music_wake，由手机决定拉起谁。
     */
    private fun musicJson(): JSONObject {
        val n = MediaWatcher.now
        val enabled = prefs.getBoolean("music_card_enabled", true)
        val follow = prefs.getBoolean("music_follow", true)
        val target = prefs.getString("music_target", null)
        val granted = MediaWatcher.isGranted(this)
        // 已允许但系统没绑上时读不到任何会话，这时不能报"在播"，否则手环会显示空白歌名
        val live = MediaWatcher.isLive()
        val targetLabel = target?.let { pkg ->
            try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Throwable) {
                pkg.substringAfterLast('.')
            }
        }
        // 指定模式下目标包没有会话，就当"没在跑"，别把别的 App 的歌名顶上去
        val active = granted && live && n != null && (follow || target == null || n.pkg == target)
        return JSONObject()
            .put("tag", "music")
            .put("on", enabled)
            .put("granted", granted)
            .put("live", live)
            .put("follow", follow)
            .put("target", targetLabel ?: "")
            .put("active", active)
            .put("playing", active && n!!.playing)
            .put("app", if (active) n!!.app else "")
            .put("title", if (active) n!!.title else "")
            .put("artist", if (active) n!!.artist else "")
            .put("canPrev", active && n!!.canPrev)
            .put("canNext", active && n!!.canNext)
    }

    private var lastMusicJson = ""
    private var lastMusicAt = 0L

    /** 会话变化很密：800ms 内只发一条，内容没变就跳过 */
    private fun pushMusicState(force: Boolean = false) {
        if (!bandOnline && !force) return
        try {
            val json = musicJson()
            val text = json.toString()
            val nowMs = SystemClock.elapsedRealtime()
            if (!force && text == lastMusicJson && nowMs - lastMusicAt < 30_000L) return
            if (!force && nowMs - lastMusicAt < 800L) return
            lastMusicJson = text
            lastMusicAt = nowMs
            AppLog.i(TAG, "push music active=${json.optBoolean("active")} playing=${json.optBoolean("playing")} title=${json.optString("title")}")
            sendToBand("music", json)
        } catch (e: Exception) {
            AppLog.w(TAG, "pushMusicState failed", e)
        }
    }

    // ---------- 手环通讯页（联系人 / 双卡 / 快捷短语） ----------

    private var lastCallCfgText = ""
    private var lastCallCfgAt = 0L
    private var smsSeq = 1
    private var smsReceiverRegistered = false

    private fun prefArray(key: String): JSONArray = try {
        JSONArray(prefs.getString(key, "[]") ?: "[]")
    } catch (e: Exception) {
        JSONArray()
    }

    /** 通讯页要的数据一次发完（卡、联系人、短语、权限），避免多包乱序 */
    private fun callCfgJson(): JSONObject {
        val simsJson = JSONArray()
        try {
            TelecomTools.sims(this).forEach { s ->
                simsJson.put(
                    JSONObject()
                        .put("subId", s.subId)
                        .put("slot", s.slot)
                        .put("name", s.label)
                        .put("carrier", s.carrier)
                        .put("def", s.isDefault)
                )
            }
        } catch (e: Throwable) {
            AppLog.w(TAG, "callcfg sims failed", e)
        }
        return JSONObject()
            .put("tag", "callcfg")
            .put("on", prefs.getBoolean("call_enabled", false))
            .put("simMode", prefs.getString("call_sim_mode", "ask") ?: "ask")
            .put("simSub", prefs.getInt("call_sim_sub", -1))
            .put("sims", simsJson)
            .put("contacts", prefArray("call_phones"))
            .put("phrases", prefArray("call_phrases"))
            .put(
                "granted", JSONObject()
                    .put("call", TelecomTools.canCall(this))
                    .put("sms", TelecomTools.canSms(this))
                    .put("contacts", TelecomTools.canContacts(this))
            )
    }

    private fun pushCallCfg(force: Boolean = false) {
        if (!bandOnline && !force) return
        try {
            val json = callCfgJson()
            val text = json.toString()
            val nowMs = SystemClock.elapsedRealtime()
            if (!force && text == lastCallCfgText && nowMs - lastCallCfgAt < 15_000L) return
            lastCallCfgText = text
            lastCallCfgAt = nowMs
            AppLog.i(
                TAG,
                "push callcfg on=${json.optBoolean("on")} sims=${json.optJSONArray("sims")?.length()} " +
                    "contacts=${json.optJSONArray("contacts")?.length()} mode=${json.optString("simMode")}"
            )
            sendToBand("callcfg", json)
        } catch (e: Exception) {
            AppLog.w(TAG, "pushCallCfg failed", e)
        }
    }

    private fun handleCall(json: JSONObject) {
        val number = json.optString("number", "")
        val subId = json.optInt("subId", -1)
        val r = TelecomTools.placeCall(applicationContext, number, subId)
        AppLog.i(TAG, "cmd call $number sub=$subId -> $r")
        sendAck(r)
        notifyUi(if (r.startsWith("ok:")) "正在拨号 · $number" else "拨号失败 · ${r.removePrefix("error:")}")
    }

    private fun handleSms(json: JSONObject) {
        val number = json.optString("number", "")
        val text = json.optString("text", "")
        val subId = json.optInt("subId", -1)
        val seq = smsSeq++
        val r = TelecomTools.sendSms(applicationContext, number, text, subId, seq)
        AppLog.i(TAG, "cmd sms $number sub=$subId len=${text.length} -> $r")
        sendAck(r)
        notifyUi(if (r.startsWith("ok:")) "短信已提交 · $number" else "短信失败 · ${r.removePrefix("error:")}")
    }

    /** 短信真正的结果：TelecomTools 用 PendingIntent 把广播打回本包，这里转成 ack */
    private val smsResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val code = resultCode
            val number = intent?.getStringExtra("number") ?: ""
            val ok = code == android.app.Activity.RESULT_OK
            AppLog.i(TAG, "sms result code=$code number=$number")
            sendAck(if (ok) "ok:sms=sent" else "error:sms=failed:$code")
            notifyUi(if (ok) "短信已发送 · $number" else "短信发送失败 · code=$code")
        }
    }

    private fun registerSmsResult() {
        if (smsReceiverRegistered) return
        try {
            val filter = IntentFilter(TelecomTools.ACTION_SMS_SENT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // 回执由电话进程（system uid）发出，用 EXPORTED 才能收到；
                // action 是本包私有的，收到只做 toast/ack，没有权限风险
                registerReceiver(smsResultReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(smsResultReceiver, filter)
            }
            smsReceiverRegistered = true
        } catch (e: Throwable) {
            AppLog.w(TAG, "register sms receiver failed", e)
        }
    }

    // ---------- 手环循环方案 ----------
    private fun refreshLoopElapsed() {
        if (loopStartedAtMs > 0L && loopRunning) {
            loopElapsedSec = ((SystemClock.elapsedRealtime() - loopStartedAtMs) / 1000L).toInt()
        }
    }

    private fun freezeLoopElapsed() {
        if (loopStartedAtMs > 0L) {
            loopElapsedSec = ((SystemClock.elapsedRealtime() - loopStartedAtMs) / 1000L).toInt()
            loopStartedAtMs = 0L
        }
    }

    private fun loopStateJson(): JSONObject = JSONObject()
        .put("tag", "loop")
        .put("running", loopRunning)
        .put("dir", loopDir)
        .put("minSec", loopMinSec)
        .put("maxSec", loopMaxSec)
        .put("count", loopCount)
        .put("sent", loopSent)
        .put("nextSec", loopNextSec)
        .put("elapsedSec", loopElapsedSec)
        .put("done", loopDone)
        .put("error", loopError)

    private fun sendLoopState(force: Boolean = false) {
        if (!bandOnline && !force) return
        refreshLoopElapsed()
        AppLog.i(TAG, "loop state running=$loopRunning sent=$loopSent elapsed=$loopElapsedSec next=$loopNextSec")
        try {
            sendToBand("loop", loopStateJson())
        } catch (e: Exception) {
            AppLog.w(TAG, "sendLoopState failed", e)
        }
    }

    /** 循环线程里更新状态后切回主线程发，避免并发碰 nodeApi */
    private fun pushLoopState() {
        handler.post { sendLoopState() }
    }

    @Synchronized
    private fun startAutoLoop(dirRaw: String, minRaw: Int, maxRaw: Int, countRaw: Int): String {
        val dir = dirRaw.trim().lowercase()
        if (dir !in setOf("up", "down", "left", "right")) return "error:bad-direction"
        val a = minRaw.coerceIn(1, 60)
        val b = maxRaw.coerceIn(1, 60)
        val low = minOf(a, b)
        val high = maxOf(a, b)
        val count = countRaw.coerceIn(0, 999)

        stopAutoLoop(false)
        loopDir = dir
        loopMinSec = low
        loopMaxSec = high
        loopCount = count
        loopSent = 0
        loopNextSec = low
        loopElapsedSec = 0
        loopStartedAtMs = SystemClock.elapsedRealtime()
        loopDone = false
        loopError = ""
        loopRunning = true
        sendLoopState()

        val worker = Thread {
            val rnd = Random()
            try {
                while (loopRunning && loopThread === Thread.currentThread()) {
                    val rangeMs = (high - low) * 1000
                    val delayMs = if (rangeMs <= 0) low * 1000 else low * 1000 + rnd.nextInt(rangeMs + 1)
                    loopNextSec = ((delayMs + 999) / 1000)
                    pushLoopState()

                    try {
                        Thread.sleep(delayMs.toLong())
                    } catch (e: InterruptedException) {
                        break
                    }
                    if (!loopRunning || loopThread !== Thread.currentThread()) break

                    unlockBeforeAction()
                    val r = GestureTools.swipe(this@BridgeService, loopDir)
                    if (!r.startsWith("ok:")) {
                        loopError = r
                        freezeLoopElapsed()
                        loopRunning = false
                        break
                    }
                    // 旧线程可能还在 input swipe 里，不能把它的结果记到新任务上
                    if (!loopRunning || loopThread !== Thread.currentThread()) break
                    loopSent += 1
                    loopNextSec = 0
                    if (loopCount > 0 && loopSent >= loopCount) {
                        loopDone = true
                        freezeLoopElapsed()
                        loopRunning = false
                        break
                    }
                }
            } catch (e: Throwable) {
                loopError = "error:${e.message ?: "loop-failed"}"
                freezeLoopElapsed()
                loopRunning = false
                AppLog.w(TAG, "auto loop failed", e)
            } finally {
                if (loopThread === Thread.currentThread()) {
                    freezeLoopElapsed()
                    loopRunning = false
                    loopThread = null
                }
                pushLoopState()
            }
        }
        loopThread = worker
        worker.start()

        AppLog.i(TAG, "auto loop start dir=$dir interval=${low}-${high}s count=$count")
        return "ok:loop=start"
    }

    @Synchronized
    private fun stopAutoLoop(notify: Boolean = true) {
        freezeLoopElapsed()
        loopRunning = false
        loopNextSec = 0
        loopThread?.interrupt()
        loopThread = null
        if (notify) pushLoopState()
    }

    private fun startRecordTicker() {
        handler.removeCallbacks(recordTickRunnable)
        pushRecordState()
        handler.postDelayed(recordTickRunnable, 1_000L)
    }

    /** debug 包专用验证入口（release 没有 DebugCmdReceiver，正常不会进来） */
    private fun handleDebugCmd(action: String) {
        AppLog.i(TAG, "debug cmd=$action")
        Thread {
            when (action) {
                "status" -> AppLog.i(TAG, "debug status: ${statusCollector.collect()}")
                "data" -> AppLog.i(TAG, "debug data: ${executeToggleData()}")
                "hotspot" -> AppLog.i(TAG, "debug hotspot: ${executeHotspot()}")
                "wifi" -> AppLog.i(TAG, "debug wifi: ${executeToggleWifi()}")
                "torch" -> {
                    AppLog.i(TAG, "debug torch: ${executeTorch()}")
                    handler.postDelayed({ pushStatus() }, 300L)
                }
                "screenshot" -> AppLog.i(TAG, "debug screenshot: ${ScreenTools.screenshot()}")
                "record" -> AppLog.i(TAG, "debug record: ${if (ScreenTools.recording) ScreenTools.stopRecording() else ScreenTools.startRecording()}")
                "airplane" -> AppLog.i(TAG, "debug airplane: ${executeAirplane()}")
                "apps" -> sendAppsList()
                else -> AppLog.w(TAG, "unknown debug cmd=$action")
            }
        }.start()
    }

    /** 把手环端显示配置发给手环（配置在 prefs 里以 JSON 数组字符串保存） */
    private fun sendConfig(silentFailure: Boolean = false) {
        try {
            val json = JSONObject()
            json.put("tag", "config")
            // 手环个人设置页展示手机端版本号，避免换机/降级后对不上号
            json.put("appVer", BuildConfig.VERSION_NAME)
            json.put("columns", prefs.getInt("columns", 2).coerceIn(1, 2))
            json.put("opMode", prefs.getString("op_mode", "gesture") ?: "gesture")
            json.put("padW", prefs.getInt("pad_w", 168).coerceIn(60, 900))
            json.put("padTouchH", prefs.getInt("pad_touch_h", 240).coerceIn(60, 900))
            json.put("screenW", GestureTools.screenSize(this).first)
            json.put("screenH", GestureTools.screenSize(this).second)
            json.put("status", resolvedPrefArray("status", DEFAULT_STATUS))
            json.put("buttons", resolvedPrefArray("buttons", DEFAULT_BUTTONS))
            sendToBand("config", json) { ok, msg ->
                when {
                    ok -> notifyUi("配置已推送 ✓")
                    !silentFailure -> notifyUi("配置推送失败：$msg")
                    else -> AppLog.d(TAG, "silent config push failed: $msg")
                }
            }
            AppLog.i(TAG, "config queued: cols=${prefs.getInt("columns", 2).coerceIn(1, 2)} op=${prefs.getString("op_mode", "gesture")} pad=${prefs.getInt("pad_w", 168)}x${prefs.getInt("pad_touch_h", 240)}")
        } catch (e: Exception) {
            AppLog.w(TAG, "sendConfig failed", e)
            notifyUi("配置推送失败：${e.message ?: "unknown"}")
        }
    }

    private fun readPrefArray(key: String): JSONArray {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrBlank()) return JSONArray()
        return try {
            JSONArray(raw)
        } catch (e: Exception) {
            JSONArray()
        }
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { try { getString(it) } catch (e: Exception) { null } }

    /**
     * 读配置数组，没有有效值时回落到出厂默认并写回 prefs。
     *
     * 关键：绝不能把空数组下发给手环。手环收到空 buttons 只会补上它自己的
     * screenshot/record 兜底，于是整页只剩"截屏""录屏"两个按钮。
     */
    private fun resolvedPrefArray(key: String, defaults: List<String>): JSONArray {
        val saved = readPrefArray(key).toStringList()
        val finalList = saved.ifEmpty { defaults }
        if (saved.isEmpty()) {
            prefs.edit().putString(key, JSONArray(finalList).toString()).apply()
            AppLog.w(TAG, "config '$key' empty, fallback to defaults (${finalList.size})")
        }
        return JSONArray(finalList)
    }

    private fun sendToBand(tag: String, payload: JSONObject, cb: ((Boolean, String) -> Unit)? = null) {
        val data = payload.toString().toByteArray(Charsets.UTF_8)
        nodeApi?.connectedNodes?.addOnSuccessListener { nodes ->
            val node = nodes.firstOrNull()
            if (node == null) {
                AppLog.d(TAG, "no connected node, skip $tag")
                cb?.invoke(false, "手环未连接")
                return@addOnSuccessListener
            }
            if (!permissionsGranted) {
                AppLog.d(TAG, "permissions not granted yet, skip $tag")
                ensurePermissions(node.id)
                cb?.invoke(false, "手环权限未授予")
                return@addOnSuccessListener
            }
            messageApi?.sendMessage(node.id, data)
                ?.addOnSuccessListener {
                    AppLog.i(TAG, "sent $tag to ${node.id}")
                    cb?.invoke(true, "ok")
                }
                ?.addOnFailureListener { e ->
                    AppLog.w(TAG, "send $tag failed", e)
                    cb?.invoke(false, e.message ?: "send failed")
                }
        }?.addOnFailureListener { e ->
            AppLog.w(TAG, "connectedNodes failed", e)
            cb?.invoke(false, "节点查询失败")
        }
    }

    /** 把执行结果回传给手机端界面 */
    private fun notifyUi(msg: String) {
        try {
            sendBroadcast(Intent(ACTION_UI_EVENT).setPackage(packageName).putExtra("msg", msg))
        } catch (e: Exception) {
            AppLog.w(TAG, "notifyUi failed", e)
        }
    }

    private fun handleMessage(raw: String) {
        try {
            val json = JSONObject(raw)
            bandOnline = true
            // 手环每条消息都带 ver：记住它，界面上的"手环版本"才有值可显示
            val ver = json.optString("ver", "")
            if (ver.isNotEmpty()) setBandVer(ver)
            val action = json.optString("action", "")
            if (action != "diag") AppLog.i(TAG, "action=$action")

            when (action) {
                "ping" -> sendAck("pong")
                "get_status" -> {
                    // 只有手环进入应用并主动请求时才采样、回包；不再做任何周期推送
                    pushStatus()
                    pushMusicState(force = true)
                    pushCallCfg()
                    sendAck("status-sent")
                }
                "get_config" -> sendConfig()
                "get_callcfg" -> pushCallCfg(force = true)
                "call" -> handleCall(json)
                "sms" -> handleSms(json)
                "probe_telecom" -> sendAck(
                    "probe:" + TelecomTools.probe(applicationContext).replace("\n", " / ")
                )
                "watch_stop" -> sendAck("watch-stopped")
                "volume_music_up", "volume_music_down",
                "volume_ring_up", "volume_ring_down" -> {
                    cmdHandler.post {
                        val r = executeVolume(action)
                        handler.post { sendAck(r); pushStatusSoon() }
                    }
                }
                "brightness_up", "brightness_down" -> {
                    cmdHandler.post {
                        val r = executeBrightness(action)
                        handler.post { sendAck(r); pushStatusSoon() }
                    }
                }
                "toggle_torch" -> {
                    sendAck(executeTorch())
                    // 等相机服务把 torch 状态落定后再采样，避免拿到切换瞬间的旧值
                    handler.postDelayed({ pushStatus() }, 300L)
                }
                "screenshot" -> runSlowCommand("screenshot") { ScreenTools.screenshot() }
                "record_start" -> Thread {
                    val r = ScreenTools.startRecording()
                    handler.post {
                        sendAck(r)
                        if (r.startsWith("ok:record=on")) startRecordTicker()
                        pushStatus()
                    }
                }.start()
                "record_stop" -> Thread {
                    val r = ScreenTools.stopRecording()
                    handler.post {
                        sendAck(r)
                        handler.removeCallbacks(recordTickRunnable)
                        pushRecordState()
                        pushStatus()
                    }
                }.start()
                "record_toggle" -> Thread {
                    val r = if (ScreenTools.recording) ScreenTools.stopRecording() else ScreenTools.startRecording()
                    handler.post {
                        sendAck(r)
                        if (r.startsWith("ok:record=on")) startRecordTicker()
                        if (r.startsWith("ok:record=off")) handler.removeCallbacks(recordTickRunnable)
                        pushRecordState()
                        pushStatus()
                    }
                }.start()
                "toggle_airplane" -> runSlowCommand("airplane") { executeAirplane() }
                "toggle_wifi" -> {
                    sendAck(executeToggleWifi()); pushStatus()
                }
                "toggle_data" -> {
                    val sub = json.optInt("sub", 0)
                    runSlowCommand("data") { executeToggleData(sub) }
                }
                "toggle_hotspot" -> runSlowCommand("hotspot") { executeHotspot() }
                "lock_screen" -> {
                    sendAck(executeLockWake(true)); pushStatus()
                }
                "wake_screen" -> {
                    sendAck(executeLockWake(false)); pushStatus()
                }
                // 锁屏/亮屏合并：亮着就锁，息屏就亮
                "screen" -> {
                    val lock = statusCollector.isScreenOn()
                    sendAck(executeLockWake(lock)); pushStatus()
                }
                // 远程四向滑动：手环触点比例原样复刻到手机，不再二次压缩
                "swipe" -> {
                    val dir = json.optString("dir", "")
                    val hasGeo = json.has("sx") && json.has("sy")
                    val sx = json.optDouble("sx", 0.5).toFloat()
                    val sy = json.optDouble("sy", 0.5).toFloat()
                    val len = json.optDouble("len", 0.0).toFloat()
                    val dur = json.optInt("dur", 0)
                    AppLog.i(TAG, "swipe raw=($sx,$sy,$len,$dur)")
                    Thread {
                        unlockBeforeAction()
                        val r = if (hasGeo) {
                            GestureTools.swipeAt(this, dir, sx, sy, len, dur)
                        } else {
                            GestureTools.swipe(this, dir)
                        }
                        handler.post { sendAck(r) }
                    }.start()
                }
                // 循环方案：手机侧计时，手环只负责下发参数和显示状态
                // 手环屏幕校准：把实测可触摸区尺寸存下来并回推配置
                "calib" -> {
                    val pw = json.optInt("padW", 0)
                    val ph = json.optInt("padTouchH", 0)
                    if (pw in 60..900 && ph in 60..900) {
                        prefs.edit().putInt("pad_w", pw).putInt("pad_touch_h", ph).apply()
                        AppLog.i(TAG, "pad calibrated: ${pw}x$ph")
                        sendAck("ok:calib=${pw}x$ph")
                        sendConfig(silentFailure = true)
                    } else {
                        sendAck("error:calib-range")
                    }
                }
                "loop_start" -> {
                    val dir = json.optString("dir", "down")
                    val minSec = json.optInt("minSec", 3)
                    val maxSec = json.optInt("maxSec", 8)
                    val count = json.optInt("count", 0)
                    sendAck(startAutoLoop(dir, minSec, maxSec, count))
                }
                "loop_stop" -> {
                    stopAutoLoop()
                    sendAck("ok:loop=stop")
                }
                "loop_status" -> {
                    // 手环主动来问，说明链路还在；即使 bandOnline 标记滞后也要回真实状态
                    sendLoopState(true)
                    sendAck("ok:loop=status")
                }
                "list_apps" -> sendAppsList()
                "launch_app" -> sendAck(executeLaunchApp(json.optString("package", "")))
                // 腕舵个人设置页：「查看源代码」跳 GitHub；手环本身没有浏览器
                "open_url" -> sendAck(openUrl(json.optString("url", "")))
                // ---- 手环音乐卡片 ----
                "get_music" -> {
                    pushMusicState(force = true)
                    sendAck("ok:music-state")
                }
                "music_toggle" -> handleMusicToggle()
                "music_next" -> {
                    MediaWatcher.next()
                    sendAck("ok:music=next")
                    handler.postDelayed({ pushMusicState(force = true) }, 600L)
                }
                "music_prev" -> {
                    MediaWatcher.prev()
                    sendAck("ok:music=prev")
                    handler.postDelayed({ pushMusicState(force = true) }, 600L)
                }
                // 手环上点"播放"但目标 App 没在跑：把它叫起来并开始放
                "music_wake" -> handleMusicWake()
                // 手环状态机诊断：只记日志，刻意不回 ack（回包会触发手环 markReady 污染诊断）
                "diag" -> {
                    val msg = json.optString("msg", "")
                    rememberBandVer(msg)
                    AppLog.i(
                        TAG,
                        "BAND-DIAG seq=${json.optInt("seq", -1)} st=${json.optString("st", "")} " +
                            "gap=${json.optInt("gap", -1)} msg=$msg"
                    )
                }
                else -> {
                    AppLog.w(TAG, "unknown action: $action")
                    sendAck("unknown:$action")
                }
            }
        } catch (e: Exception) {
            AppLog.e(TAG, "parse message failed", e)
        }
    }

    /**
     * 手环点播放/暂停：
     * - 有会话就正常切
     * - 指定 App 且它没在跑 → 直接走拉起（手环上只有一颗键，不让用户猜）
     * - 跟随模式且什么都没有 → 拉起绑定过的那个（没绑就什么都不做，回个提示）
     */
    private fun handleMusicToggle() {
        val follow = prefs.getBoolean("music_follow", true)
        val target = prefs.getString("music_target", null)
        val n = MediaWatcher.now
        val hasSession = n != null && (follow || target == null || n.pkg == target)
        if (hasSession) {
            val playing = n!!.playing
            MediaWatcher.playPause()
            sendAck(if (playing) "ok:music=pause" else "ok:music=play")
            handler.postDelayed({ pushMusicState(force = true) }, 600L)
            return
        }
        if (target == null) {
            sendAck("error:music-no-target")
            return
        }
        handleMusicWake()
    }

    private fun handleMusicWake() {
        val target = prefs.getString("music_target", null)
        if (target == null) {
            sendAck("error:music-no-target")
            return
        }
        // 拉起要十几秒（等它真出声），先回 working 让手环别卡在"无响应"
        sendAck("music:waking")
        Thread {
            val ok = try {
                MusicLauncher.wake(this, target)
            } catch (e: Throwable) {
                AppLog.w(TAG, "music wake failed", e)
                false
            }
            handler.post {
                sendAck(if (ok) "ok:music=woke" else "error:music-wake-failed")
                pushMusicState(force = true)
            }
        }.start()
    }

    /**
     * 飞行/数据/热点这类开关本身要等系统异步生效，可能阻塞 3~6 秒。
     * 先回一个 working 让手环有即时反馈，再在后台线程执行，完成后回最终结果并补推状态。
     */
    private fun runSlowCommand(name: String, block: () -> String) {
        sendAck("$name:working")
        Thread {
            val result = try {
                block()
            } catch (e: Throwable) {
                AppLog.w(TAG, "$name failed", e)
                "$name:error"
            }
            handler.post {
                sendAck(result)
                pushStatus()
            }
        }.start()
    }

    // ---------- 手电筒 ----------
    private fun executeTorch(): String {
        return try {
            val cm = cameraManager ?: return "error:no-camera"
            val before = statusCollector.readTorchState()
            val target = !before
            for (id in cm.cameraIdList) {
                val hasFlash = cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    cm.setTorchMode(id, target)
                    PhoneState.torchOn = target
                    PhoneState.torchUpdatedAt = System.currentTimeMillis()
                    AppLog.i(TAG, "torch -> $target (was $before, camera=$id)")
                    return if (target) "ok:torch=on" else "ok:torch=off"
                }
            }
            "error:no-flash"
        } catch (e: Exception) {
            AppLog.w(TAG, "torch failed", e)
            "error:${e.message ?: "unknown"}"
        }
    }

    // ---------- 飞行模式：仿 MIUI，动完立刻把蓝牙拉回来 ----------
    private fun executeAirplane(): String {
        val airplaneOn = try {
            Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (e: Exception) {
            false
        }
        val target = !airplaneOn
        val btWasOn = isBluetoothOn()
        val wifiWasOn = isWifiOn()

        val r = ShellExecutor.exec("cmd connectivity airplane-mode ${if (target) "enable" else "disable"}")
        AppLog.i(TAG, "airplane cmd -> $r")

        if (target) {
            // 飞行模式会强制关闭蓝牙；即使 BluetoothAdapter 仍显示 ON，底层链路也已断。
            // 只“补开”一次不够（会直接命中 isEnabled=true 而跳过），必须做一次完整的关→开，
            // 让 BLE/经典链路重新建立，否则手环会假在线、命令实际到不了手机。
            if (btWasOn) {
                ShellExecutor.exec("cmd bluetooth_manager disable")
                Thread.sleep(1600)
                for (i in 1..3) {
                    val bt = ShellExecutor.exec("cmd bluetooth_manager enable")
                    AppLog.i(TAG, "airplane restore bt -> $bt")
                    Thread.sleep(700)
                    if (isBluetoothOn()) break
                }
                // 给系统蓝牙和已配对设备一点重连时间
                Thread.sleep(2500)
            }
        } else {
            if (wifiWasOn) ShellExecutor.exec("cmd wifi set-wifi-enabled enabled")
            if (btWasOn) ShellExecutor.exec("cmd bluetooth_manager enable")
            Thread.sleep(300)
        }

        val nowAirplane = try {
            Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (e: Exception) {
            target
        }
        val bt = if (isBluetoothOn()) "on" else "off"
        AppLog.i(TAG, "airplane -> $nowAirplane bt=$bt")
        return "ok:airplane=${if (nowAirplane) "on" else "off"} bt=$bt"
    }

    private fun isBluetoothOn(): Boolean {
        return try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true
        } catch (e: Throwable) {
            try {
                Settings.Global.getInt(contentResolver, "bluetooth_on", 0) != 0
            } catch (e2: Exception) {
                false
            }
        }
    }

    private fun isWifiOn(): Boolean {
        return try {
            @Suppress("DEPRECATION")
            (getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
        } catch (e: Exception) {
            false
        }
    }

    // ---------- WiFi ----------
    private fun executeToggleWifi(): String {
        val wm = getSystemService(Context.WIFI_SERVICE) as WifiManager
        val target = !isWifiOn()
        val r = ShellExecutor.exec("cmd wifi set-wifi-enabled ${if (target) "enabled" else "disabled"}")
        Thread.sleep(400)
        val now = isWifiOn()
        AppLog.i(TAG, "wifi -> $now (cmd=$r)")
        return if (now == target) {
            if (now) "ok:wifi=on" else "ok:wifi=off"
        } else {
            "wifi:denied:${r.take(60)}"
        }
    }

    // ---------- 移动数据（Shizuku binder 调 ITelephony，svc data 已被移除） ----------
    /**
     * @param targetSub 手环点的那张卡。<=0 表示没指定，按当前默认数据卡走（单卡路径不变）。
     * 双卡语义：点未承载流量的卡 = 切默认数据卡过去并开数据；点当前卡 = 开关数据。
     */
    private fun executeToggleData(targetSub: Int = -1): String {
        val airplaneOn = try {
            Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (e: Exception) {
            false
        }
        if (airplaneOn) {
            // 飞行模式会关掉蜂窝射频，这里再开数据不会有实际连接；
            // 明确回执，避免手环显示“已关/已开”但用户以为开关失效。
            return "data:airplane-on"
        }
        val defaultSub = try {
            SubscriptionManager.getDefaultDataSubscriptionId()
        } catch (e: Exception) {
            -1
        }

        // 指定了另一张卡：先把它设为默认数据卡，再确保数据开（DSDS 只有默认卡能承载数据）
        if (targetSub > 0 && targetSub != defaultSub) {
            val switched = switchDefaultDataSub(targetSub)
            setDataEnabled(true, targetSub)
            var on = statusCollector.isDataEnabled()
            val deadline = System.currentTimeMillis() + 6000
            var nowDefault = defaultSub
            while (System.currentTimeMillis() < deadline) {
                nowDefault = try { SubscriptionManager.getDefaultDataSubscriptionId() } catch (e: Exception) { -1 }
                on = statusCollector.isDataEnabled()
                if (on && nowDefault == targetSub) break
                Thread.sleep(300)
            }
            AppLog.i(TAG, "data switch -> sub=$nowDefault on=$on (call=$switched target=$targetSub was=$defaultSub)")
            return if (on && nowDefault == targetSub) "ok:data=on" else "data:need-manual"
        }

        val sub = if (targetSub > 0) targetSub else defaultSub
        val target = !statusCollector.isDataEnabled()
        val ok = setDataEnabled(target, sub)
        // 数据连接建立/断开是异步的，400ms 会误判成失败；最多等 3s
        var now = statusCollector.isDataEnabled()
        val deadline = System.currentTimeMillis() + 3000
        while (now != target && System.currentTimeMillis() < deadline) {
            Thread.sleep(300)
            now = statusCollector.isDataEnabled()
        }
        AppLog.i(TAG, "data -> $now (call=$ok target=$target sub=$sub)")
        return if (now == target) {
            if (now) "ok:data=on" else "ok:data=off"
        } else {
            "data:need-manual"
        }
    }

    /**
     * 切默认数据卡。API 30+ 的 SubscriptionManager.setDefaultDataSubscriptionId 在 HyperOS 上
     * 已不可反射（NoSuchMethodException），只能直接调 ISub binder；需要 MODIFY_PHONE_STATE，
     * shell 身份已持有（实测生效且不弹确认框）。
     */
    private fun switchDefaultDataSub(subId: Int): Boolean {
        if (!ShellExecutor.shizukuReady()) {
            AppLog.w(TAG, "switchDefaultDataSub: shizuku not ready")
            return false
        }
        return try {
            // SystemServiceHelper 只是 ServiceManager 的薄封装；isub 若不在它的白名单里，
            // 再退一步直接反射 ServiceManager 取，避免整条链路因为拿不到 binder 就废掉。
            val binder = SystemServiceHelper.getSystemService("isub")
                ?: try {
                    Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String::class.java)
                        .invoke(null, "isub") as? IBinder
                } catch (e: Throwable) {
                    AppLog.w(TAG, "switchDefaultDataSub: ServiceManager fallback failed", e)
                    null
                }
                ?: return false
            val wrapped = ShizukuBinderWrapper(binder)
            val stub = Class.forName("com.android.internal.telephony.ISub\$Stub")
            val isub = stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
            isub.javaClass
                .getMethod("setDefaultDataSubId", Int::class.javaPrimitiveType)
                .invoke(isub, subId)
            AppLog.i(TAG, "switchDefaultDataSub ok -> $subId")
            true
        } catch (e: Throwable) {
            AppLog.w(TAG, "switchDefaultDataSub failed", e)
            false
        }
    }

    private fun setDataEnabled(enable: Boolean, subIdArg: Int = -1): Boolean {
        if (!ShellExecutor.shizukuReady()) {
            AppLog.w(TAG, "setDataEnabled: shizuku not ready")
            return false
        }
        return try {
            val binder = SystemServiceHelper.getSystemService("phone") ?: return false
            val wrapped = ShizukuBinderWrapper(binder)
            val stub = Class.forName("com.android.internal.telephony.ITelephony\$Stub")
            val telephony = stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)

            val methods = telephony.javaClass.methods
            // Android 12+ 实际签名：setDataEnabledForReason(int subId, int reason, boolean enable, String callingPackage)
            // 之前只传 (reason, enable) 所以一直静默失败。
            val reasonMethod = methods.firstOrNull {
                it.name == "setDataEnabledForReason" &&
                    it.parameterTypes.size == 4 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    it.parameterTypes[3] == String::class.java
            }
            val subId = if (subIdArg > 0) subIdArg else SubscriptionManager.getDefaultDataSubscriptionId()
            if (reasonMethod != null) {
                // DATA_ENABLED_REASON_USER = 0
                reasonMethod.invoke(telephony, subId, 0, enable, packageName)
            } else {
                methods.firstOrNull {
                    it.name == "setDataEnabled" && it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Boolean::class.javaPrimitiveType
                }?.invoke(telephony, enable)
                    ?: run {
                        AppLog.w(TAG, "setDataEnabled: no matching method. candidates=" +
                            methods.filter { it.name.contains("DataEnabled") }
                                .joinToString { m -> m.name + m.parameterTypes.joinToString(",") { p -> p.simpleName } })
                        return false
                    }
            }
            AppLog.i(TAG, "setDataEnabled via binder ok sub=$subId target=$enable")
            true
        } catch (e: Throwable) {
            AppLog.w(TAG, "setDataEnabled via binder failed", e)
            false
        }
    }

    // ---------- 热点 ----------
    private fun executeHotspot(): String {
        val target = !statusCollector.isHotspotOnFresh()
        val ok = toggleHotspotConnector(target)
        // 开关热点是异步的（关闭通常比开启慢），轮询到目标状态再回包，避免“其实成功却提示失败”
        var now = PhoneState.hotspotOn
        val deadline = System.currentTimeMillis() + 5000
        while (now != target && System.currentTimeMillis() < deadline) {
            Thread.sleep(500)
            now = statusCollector.isHotspotOnFresh()
        }
        AppLog.i(TAG, "hotspot -> $now (call=$ok target=$target)")
        return if (now == target) {
            if (now) "ok:hotspot=on" else "ok:hotspot=off"
        } else if (ok) {
            "hotspot:timeout"
        } else {
            "hotspot:need-permission"
        }
    }

    /**
     * HyperOS 的 tethering 服务 binder 实际是 ITetheringConnector（不是 ITetheringManager）。
     * startTethering(TetheringRequestParcel, callerPkg, attributionTag, IIntResultListener)
     * stopTethering(int type, callerPkg, attributionTag, IIntResultListener)
     */
    /**
     * 直接通过 Shizuku(root) 读 IWifiManager 的 SoftApConfiguration。
     * WifiManager.getSoftApConfiguration() 对普通应用经常被 nearby/location 权限挡住返回 null。
     */
    private fun readSoftApConfig(): SoftApConfiguration? {
        if (!ShellExecutor.shizukuReady()) return null
        return try {
            val raw = SystemServiceHelper.getSystemService("wifi") ?: return null
            val stub = Class.forName("android.net.wifi.IWifiManager\$Stub")
            val iface = stub.getMethod("asInterface", IBinder::class.java)
                .invoke(null, ShizukuBinderWrapper(raw))
            val method = iface.javaClass.methods.firstOrNull {
                it.name == "getSoftApConfiguration" && it.parameterTypes.isEmpty()
            } ?: return null
            method.invoke(iface) as? SoftApConfiguration
        } catch (e: Throwable) {
            AppLog.w(TAG, "readSoftApConfig failed", e)
            null
        }
    }

    private fun toggleHotspotConnector(target: Boolean): Boolean {
        if (!ShellExecutor.shizukuReady()) return false
        return try {
            val rawBinder = SystemServiceHelper.getSystemService("tethering") ?: return false
            val wrapped = ShizukuBinderWrapper(rawBinder)
            val stubCls = Class.forName("android.net.ITetheringConnector\$Stub")
            val connector = stubCls.getMethod("asInterface", IBinder::class.java)
                .invoke(null, wrapped)

            val listener = makeIntResultListener()
            if (target) {
                val builderCls = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                val builder = builderCls.getConstructor(Int::class.javaPrimitiveType)
                    .newInstance(0) // TETHERING_WIFI = 0（Android 17 常量）
                // 系统设置页启动热点时会带上当前 SoftAp 配置；只传类型时系统可能直接返回失败。
                try {
                    val cfg: SoftApConfiguration? = readSoftApConfig()
                    if (cfg != null) {
                        builderCls.getMethod("setSoftApConfiguration", SoftApConfiguration::class.java)
                            .invoke(builder, cfg)
                        AppLog.i(TAG, "hotspot softap cfg=${cfg.ssid}")
                    }
                } catch (e: Throwable) {
                    AppLog.w(TAG, "hotspot softap cfg failed", e)
                }
                val request = builderCls.getMethod("build").invoke(builder)
                val parcelField = request.javaClass.getDeclaredField("mRequestParcel")
                    .apply { isAccessible = true }
                val requestParcel = parcelField.get(request)
                // Builder 只填了类型；补上请求方身份，并关掉运营商 entitlement 弹窗。
                try {
                    val cls = requestParcel.javaClass
                    cls.getField("uid").set(requestParcel, Process.myUid())
                    cls.getField("packageName").set(requestParcel, packageName)
                    cls.getField("exemptFromEntitlementCheck").setBoolean(requestParcel, true)
                    cls.getField("showProvisioningUi").setBoolean(requestParcel, false)
                } catch (e: Throwable) {
                    AppLog.w(TAG, "hotspot parcel patch failed", e)
                }

                val method = connector.javaClass.methods.firstOrNull {
                    it.name == "startTethering" && it.parameterTypes.size == 4
                } ?: return false
                method.invoke(connector, requestParcel, packageName, null, listener)
            } else {
                val method = connector.javaClass.methods.firstOrNull {
                    it.name == "stopTethering" && it.parameterTypes.size == 4 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType
                } ?: return false
                method.invoke(connector, 0, packageName, null, listener)
            }
            AppLog.i(TAG, "tethering connector call ok target=$target")
            true
        } catch (e: Throwable) {
            AppLog.w(TAG, "tethering connector failed", e)
            false
        }
    }

    /**
     * 回调接口 IIntResultListener 是 hidden AIDL，直接 new Stub 不可行。
     * 用动态代理返回一个本地 Binder 作为 asBinder()，让系统回调能正常 transact；
     * 这里不依赖回调结果，最终以 dumpsys 状态为准。
     */
    private fun makeIntResultListener(): Any? {
        return try {
            val iface = Class.forName("android.net.IIntResultListener")
            val binder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return true
                }
            }
            Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, _ ->
                if (method.name == "asBinder") binder else null
            }
        } catch (e: Throwable) {
            AppLog.w(TAG, "makeIntResultListener failed", e)
            null
        }
    }

    // ---------- 锁屏 / 亮屏 ----------
    private fun executeLockWake(lock: Boolean): String {
        val r = ShellExecutor.exec("input keyevent ${if (lock) 223 else 224}")
        return if (r.startsWith("ok")) {
            if (lock) "ok:locked" else "ok:woken"
        } else "lockwake:denied"
    }

    /**
     * 动作前解锁：仅在「屏幕已亮 + 仍处于锁屏」时才触发 MENU(82) 借手环信任解锁。
     * 刻意不放进 executeLockWake()——亮屏只亮屏，避免亮屏即解锁的安全风险。
     * 熄屏不解锁（不主动亮屏），由调用方决定是否返回 error:screen-off。
     */
    private fun unlockBeforeAction() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            if (!pm.isInteractive) return
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (!km.isKeyguardLocked) return
            ShellExecutor.exec("input keyevent 82")
        } catch (e: Throwable) {
            AppLog.w(TAG, "unlockBeforeAction failed", e)
        }
    }

    // ---------- 应用列表与启动 ----------
    private fun sendAppsList() {
        try {
            val pm = packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val seen = HashSet<String>()
            val rows = mutableListOf<JSONObject>()
            pm.queryIntentActivities(query, 0).forEach { ai ->
                val pkg = ai.activityInfo?.packageName ?: return@forEach
                if (!seen.add(pkg)) return@forEach
                try {
                    val appInfo = try {
                        pm.getApplicationInfo(pkg, 0)
                    } catch (e: Exception) {
                        null
                    }
                    val appLabel = appInfo?.let {
                        runCatching { pm.getApplicationLabel(it)?.toString() }.getOrNull()
                    }
                    val resolveLabel = runCatching { ai.loadLabel(pm)?.toString() }.getOrNull()
                    // 有些 HyperOS 应用会把 label 退化成包名；优先用 ApplicationInfo 的 label，
                    // 再退到 ResolveInfo label，最后才用包名末段，避免列表里出现一串字母和编号。
                    val name = sequenceOf(appLabel, resolveLabel)
                        .mapNotNull { it?.trim() }
                        .firstOrNull { it.isNotEmpty() && it != pkg && !it.startsWith("com.") }
                        ?: pkg.substringAfterLast('.')
                    rows.add(
                        JSONObject()
                            .put("name", name)
                            .put("package", pkg)
                    )
                } catch (e: Exception) {
                    AppLog.w(TAG, "load app label failed: $pkg", e)
                }
            }
            val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
            val favoriteOrder = readPrefArray("favorite_apps")
                .let { arr -> (0 until arr.length()).map { arr.optString(it) } }
                .withIndex()
                .associate { it.value to it.index }
            rows.sortWith { a, b ->
                val pa = a.optString("package")
                val pb = b.optString("package")
                val fa = favoriteOrder[pa]
                val fb = favoriteOrder[pb]
                when {
                    fa != null && fb != null -> fa.compareTo(fb)
                    fa != null -> -1
                    fb != null -> 1
                    else -> collator.compare(a.optString("name"), b.optString("name"))
                }
            }
            val arr = JSONArray()
            rows.take(100).forEach { arr.put(it) }
            val payload = JSONObject().put("tag", "apps").put("apps", arr)
            sendToBand("apps", payload)
            AppLog.i(TAG, "apps list sent: ${arr.length()} favorites=${favoriteOrder.size} sample=${rows.take(8).joinToString("|") { "${it.optString("name")}(${it.optString("package")})" }}")
        } catch (e: Exception) {
            AppLog.w(TAG, "sendAppsList failed", e)
        }
    }

    /** 用 shell am start 启动（绕过 BAL 后台启动限制） */
    private fun executeLaunchApp(pkg: String): String {
        if (pkg.isBlank()) return "error:no-package"
        unlockBeforeAction()
        val r = ShellExecutor.exec(
            "am start -n \$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER $pkg | tail -1)"
        )
        return if (r.startsWith("ok")) {
            AppLog.i(TAG, "launched $pkg")
            "ok:launched"
        } else {
            AppLog.w(TAG, "launch failed: $r")
            "error:$r"
        }
    }

    // ---------- 音量 / 亮度 ----------
    private fun openUrl(url: String): String {
        // 只放行 http(s)：手环发来的内容虽然可信任，也没必要给 Intent 任意 scheme 的能力
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "error:url-invalid"
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            AppLog.i(TAG, "open url: $url")
            "ok:url=opened"
        } catch (e: Throwable) {
            AppLog.w(TAG, "open url failed: $e")
            "error:url-failed"
        }
    }

    private fun executeVolume(action: String): String {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val stream: Int
            val raise: Boolean
            when (action) {
                "volume_music_up" -> { stream = AudioManager.STREAM_MUSIC; raise = true }
                "volume_music_down" -> { stream = AudioManager.STREAM_MUSIC; raise = false }
                "volume_ring_up" -> { stream = AudioManager.STREAM_RING; raise = true }
                "volume_ring_down" -> { stream = AudioManager.STREAM_RING; raise = false }
                else -> return "unknown-volume"
            }

            val current = am.getStreamVolume(stream)
            val max = am.getStreamMaxVolume(stream)
            // 步长按百分比而不是固定 1 档：HyperOS 的 STREAM_MUSIC 有 150 档、STREAM_RING 只有 15 档，
            // 都 ±1 的话媒体一次 0.67%（点 150 下才走完）、铃声一次 6.7%（一跳一格），手感完全不是一回事。
            val step = maxOf(1, Math.round(max * VOL_STEP_RATIO))
            val next = (current + if (raise) step else -step).coerceIn(0, max)

            am.setStreamVolume(stream, next, AudioManager.FLAG_SHOW_UI)
            val label = if (stream == AudioManager.STREAM_MUSIC) "music" else "ring"
            AppLog.i(TAG, "volume $label $current -> $next (max=$max)")
            "ok:$label=$next/$max"
        } catch (e: Exception) {
            AppLog.w(TAG, "volume failed", e)
            "error:${e.message ?: "unknown"}"
        }
    }

    private fun executeBrightness(action: String): String {
        return try {
            val current = try {
                Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
            } catch (e: Exception) {
                128
            }
            val step = 30
            // 下限 0：Android 亮度档位本身就是 0-255，手动模式下 0 是最暗档，不是非法值
            val next = (current + if (action == "brightness_up") step else -step).coerceIn(0, 255)

            if (Settings.System.canWrite(this)) {
                Settings.System.putInt(
                    contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
            } else {
                // WRITE_SETTINGS 被拒（HyperOS 常见）时走 shell：shell 身份可写 system 设置
                ShellExecutor.exec(
                    "settings put system screen_brightness_mode 0; " +
                        "settings put system screen_brightness $next"
                )
            }

            val now = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
            AppLog.i(TAG, "brightness $current -> $now (target=$next)")
            if (now == next) "ok:brightness=$next/255" else "brightness:need-permission"
        } catch (e: Exception) {
            AppLog.w(TAG, "brightness failed", e)
            "brightness:error:${e.message ?: "unknown"}"
        }
    }

    /** 从 diag 的 msg 里抓 ver=xxx（手环在 onShow 和配置回执里各带一次） */
    private fun rememberBandVer(msg: String) {
        val i = msg.indexOf("ver=")
        if (i < 0) return
        val rest = msg.substring(i + 4)
        val end = rest.indexOf('|')
        val v = (if (end >= 0) rest.substring(0, end) else rest).trim()
        setBandVer(v)
    }

    /**
     * 手环版本落地：变了才广播，界面收到后只刷那一行文案，不弹 toast。
     * 空 msg 表示"静默刷新"，MainActivity 的 uiReceiver 认这个约定。
     */
    private fun setBandVer(v: String) {
        if (v.isEmpty() || v == bandVer) return
        bandVer = v
        try {
            sendBroadcast(Intent(ACTION_UI_EVENT).setPackage(packageName))
        } catch (e: Exception) {
            AppLog.w(TAG, "band ver refresh failed", e)
        }
    }

    private fun sendAck(msg: String) {
        val data = JSONObject().put("tag", "ack").put("msg", msg).toString().toByteArray(Charsets.UTF_8)
        nodeApi?.connectedNodes?.addOnSuccessListener { nodes ->
            nodes.firstOrNull()?.let { node ->
                messageApi?.sendMessage(node.id, data)
                    ?.addOnSuccessListener { AppLog.i(TAG, "ack sent: $msg") }
                    ?.addOnFailureListener { e -> AppLog.w(TAG, "ack failed", e) }
            }
        }
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Band Bridge", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        // 点击通知回到控制台（退出时卡片已移除，这是用户重新进入的入口）
        val openUi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("腕舵 Bridge 运行中")
                .setContentText("点击返回控制台")
                .setContentIntent(openUi)
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("腕舵 Bridge 运行中")
                .setContentText("点击返回控制台")
                .setContentIntent(openUi)
                .setOngoing(true)
                .build()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(nodeCheckRunnable)
        handler.removeCallbacks(recordTickRunnable)
        stopAutoLoop(false)
        if (ScreenTools.recording) {
            Thread { ScreenTools.stopRecording() }.start()
        }
        listenerNodeId?.let { messageApi?.removeListener(it) }
        if (smsReceiverRegistered) {
            try {
                unregisterReceiver(smsResultReceiver)
            } catch (e: Throwable) {
                AppLog.w(TAG, "unregister sms receiver failed", e)
            }
            smsReceiverRegistered = false
        }
        cmdThread.quitSafely()
        AppLog.i(TAG, "BridgeService onDestroy")
        super.onDestroy()
    }
}

