package com.example.bandbridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent

/**
 * 把指定的播放器叫起来并开始放歌。
 *
 * 两条路：
 * 1. 静默：给它导出的 MediaButtonReceiver 发一条"媒体播放"按键广播。
 *    系统把进程拉起来、播放器开始播，界面一动不动。
 * 2. 兜底：广播没人接（App 没导出接收器、或被杀到 stopped 状态）才拉起界面，
 *    起来后立刻按 HOME 退回桌面，播放留在通知栏，代价是闪一下。
 *
 * 为什么兜底一定要动界面：Activity 一起来就是前台，Android 没有"后台启动界面"这回事，
 * 能被静默唤醒的只有服务和广播接收器。汽水音乐的 PlayerService 又被签名级权限锁着，
 * 所以广播这条路先试、不行才闪屏。
 *
 * 手环端和手机界面都走这里，别各写一份。
 */
object MusicLauncher {

    private const val TAG = "BandBridge"

    /** 阻塞调用，必须在后台线程跑；返回 true 表示已经起播 */
    fun wake(ctx: Context, pkg: String): Boolean {
        if (tryMediaButtonWake(ctx, pkg)) {
            repeat(3) {
                Thread.sleep(300)
                MediaWatcher.refresh()
                val now = MediaWatcher.now
                if (now != null && now.pkg == pkg && now.playing) return true
            }
        }
        val intent = try {
            ctx.packageManager.getLaunchIntentForPackage(pkg)
        } catch (e: Throwable) {
            null
        } ?: return false

        val comp = intent.component
        val cmd = if (comp != null) {
            "am start -n ${comp.packageName}/${comp.className}"
        } else {
            "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $pkg"
        }
        val r = ShellExecutor.exec(cmd)
        AppLog.i(TAG, "界面拉起 $pkg: $r")
        // 350ms 内就按 HOME：实测汽水照样在后台起播，屏上几乎来不及看见
        Thread.sleep(350)
        ShellExecutor.exec("input keyevent KEYCODE_HOME")
        if (!waitSessionOrPlaying(pkg, 5000)) {
            // 这一下没接上，再来一次，这回等它真出声才退，保证能播
            AppLog.i(TAG, "没接上，二次拉起")
            ShellExecutor.exec(cmd)
            waitSessionOrPlaying(pkg, 9000)
            ShellExecutor.exec("input keyevent KEYCODE_HOME")
            Thread.sleep(400)
        }
        MediaWatcher.refresh()
        MediaWatcher.playIfPaused()
        val now = MediaWatcher.now
        return now != null && now.pkg == pkg && now.playing
    }

    /** 等目标 App 的会话出现并进入播放；中途发现是暂停态就补一记播放 */
    private fun waitSessionOrPlaying(pkg: String, maxMs: Int): Boolean {
        var waited = 0
        while (waited < maxMs) {
            Thread.sleep(300)
            waited += 300
            MediaWatcher.refresh()
            val now = MediaWatcher.now
            if (now != null && now.pkg == pkg) {
                if (!now.playing) MediaWatcher.playIfPaused()
                if (now.playing) {
                    AppLog.i(TAG, "已开始播放（${waited}ms）")
                    return true
                }
            }
        }
        return false
    }

    /** 给指定包内所有导出的媒体按键接收器发"播放"按键，能静默把进程叫起来 */
    private fun tryMediaButtonWake(ctx: Context, pkg: String): Boolean {
        val receivers = try {
            ctx.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON), 0)
                .filter { it.activityInfo.packageName == pkg }
        } catch (e: Throwable) {
            emptyList()
        }
        if (receivers.isEmpty()) return false
        var sent = false
        receivers.forEach { ri ->
            try {
                val i = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    component = ComponentName(ri.activityInfo.packageName, ri.activityInfo.name)
                    putExtra(
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)
                    )
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                }
                ctx.sendBroadcast(i)
                sent = true
                AppLog.i(TAG, "媒体按键唤醒 → ${ri.activityInfo.name}")
            } catch (e: Throwable) {
                AppLog.w(TAG, "媒体按键唤醒失败 ${ri.activityInfo.name}", e)
            }
        }
        return sent
    }
}
