package com.example.bandbridge

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 截屏 / 录屏。
 *
 * 截屏走 Shizuku shell：
 *   screencap -p /sdcard/Pictures/Screenshots/xxx.png
 *
 * 录屏改为直接拉起小米系统录屏器（com.miui.screenrecorder）：
 *   am start-foreground-service -n com.miui.screenrecorder/.service.RecorderService
 * 系统录屏器自带 MediaProjection 授权、音频采集、状态栏/顶部悬浮胶囊和相册归档，
 * 比 screenrecord 只录画面更适合日常使用；停止用 am stopservice。
 */
object ScreenTools {
    private const val TAG = "BandBridge"
    private const val SCREENSHOT_DIR = "/sdcard/Pictures/Screenshots"
    private const val SYSTEM_RECORDER_DIR = "/sdcard/DCIM/ScreenRecorder"
    private const val SYSTEM_RECORDER_PKG = "com.miui.screenrecorder"
    private const val SYSTEM_RECORDER_SERVICE = "$SYSTEM_RECORDER_PKG/.service.RecorderService"
    private const val SYSTEM_RECORDER_ACTION = "miui.intent.screenrecorder.RECORDER_SERVICE"

    @Volatile var recording: Boolean = false
        private set
    @Volatile var startedAt: Long = 0L
        private set
    @Volatile var recordPid: Int = -1
        private set
    @Volatile var recordPath: String = ""
        private set

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    @Synchronized
    fun screenshot(): String {
        val name = "BandBridge_${stamp()}.png"
        val path = "$SCREENSHOT_DIR/$name"
        val r = ShellExecutor.exec(
            "mkdir -p $SCREENSHOT_DIR; screencap -p $path; test -s $path && echo OK"
        )
        AppLog.i(TAG, "screenshot -> $r path=$path")
        return if (r.startsWith("ok:") && r.contains("OK")) {
            "ok:screenshot=$path"
        } else {
            "error:screenshot-failed ${r.removePrefix("error:").take(80)}"
        }
    }

    @Synchronized
    fun startRecording(): String {
        if (recording || systemRecordingActive()) {
            recording = true
            if (startedAt <= 0L) startedAt = System.currentTimeMillis()
            if (recordPath.isBlank()) recordPath = latestRecordPath()
            return "ok:record=on"
        }

        val start = ShellExecutor.exec(
            "am start-foreground-service -n $SYSTEM_RECORDER_SERVICE " +
                "-a $SYSTEM_RECORDER_ACTION --ez is_start_immediately true"
        )
        AppLog.i(TAG, "system recorder start -> $start")
        if (!start.startsWith("ok:")) {
            return "error:system-recorder-start ${start.removePrefix("error:").take(80)}"
        }

        // am 只是把启动请求发出去，确认 MediaProjection 真的建立后再报成功
        val check = ShellExecutor.exec(
            "sleep 1; dumpsys media_projection | grep -q 'packageName: $SYSTEM_RECORDER_PKG' && echo ACTIVE"
        )
        if (!check.contains("ACTIVE")) {
            return "error:system-recorder-not-active"
        }

        recording = true
        startedAt = System.currentTimeMillis()
        recordPid = -1
        recordPath = latestRecordPath()
        AppLog.i(TAG, "system recorder active path=$recordPath")
        return "ok:record=on"
    }

    @Synchronized
    fun stopRecording(): String {
        if (!recording && !systemRecordingActive()) return "ok:record=off"

        val before = recordPath
        val r = ShellExecutor.exec(
            "am stopservice -n $SYSTEM_RECORDER_SERVICE; sleep 2; " +
                "dumpsys media_projection | grep -q 'packageName: $SYSTEM_RECORDER_PKG' && echo STILL || echo STOPPED"
        )
        AppLog.i(TAG, "system recorder stop -> $r before=$before")

        recording = false
        recordPid = -1
        startedAt = 0L
        recordPath = latestRecordPath().ifBlank { before }
        return "ok:record=off"
    }

    fun stateJson(): JSONObject {
        val elapsed = if (recording && startedAt > 0L) {
            ((System.currentTimeMillis() - startedAt) / 1000L).toInt().coerceAtLeast(0)
        } else 0
        return JSONObject()
            .put("recording", recording)
            .put("recordSeconds", elapsed)
            .put("recordPath", recordPath)
    }

    /** 系统录屏服务被用户从通知/系统 UI 停掉时，避免手环一直显示录屏中 */
    fun isAlive(): Boolean {
        if (!recording) return false
        return systemRecordingActive()
    }

    private fun systemRecordingActive(): Boolean {
        val r = ShellExecutor.exec(
            "dumpsys media_projection | grep -q 'packageName: $SYSTEM_RECORDER_PKG' && echo ACTIVE"
        )
        return r.contains("ACTIVE")
    }

    private fun latestRecordPath(): String {
        val r = ShellExecutor.exec(
            "ls -t $SYSTEM_RECORDER_DIR/Screenrecorder-*.mp4 2>/dev/null | head -n 1"
        )
        return r.removePrefix("ok:").trim().lineSequence().firstOrNull()?.trim().orEmpty()
    }

    @Synchronized
    fun markStopped() {
        recording = false
        recordPid = -1
        startedAt = 0L
        recordPath = latestRecordPath().ifBlank { recordPath }
    }
}
