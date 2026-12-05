package com.example.bandbridge

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * App 内置运行日志。
 *
 * 两套用途：
 * 1. 维护页控制台：start()/stop() 期间把日志收进内存环形缓冲，供整段复制。
 * 2. 内测留痕：init() 之后**所有**日志无条件追加到外部私有目录
 *    /sdcard/Android/data/com.example.bandbridge/files/logs/，
 *    不受控制台开关影响，进程被杀也不丢已写入内容，可直接 adb pull 出来排查。
 *
 * 文件按天切分，单文件超过 8MB 自动改名存档，最多保留 12 个文件（约一周）。
 */
object AppLog {
    private const val MAX_LINES = 800
    private const val MAX_FILE_BYTES = 8L * 1024 * 1024
    private const val KEEP_FILES = 12
    private const val TAG_FILE = "BandBridge"

    private val lock = Any()
    private val buffer = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val fileTimeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var capturing = false

    @Volatile
    var onLine: ((String) -> Unit)? = null

    @Volatile
    private var logDir: File? = null

    // 单线程串行写盘：保证行序，且不阻塞调用方（多为 UI/服务线程）
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AppLogIO").apply { isDaemon = true }
    }

    /** 尽早调用一次即可，后续重复调用无副作用。 */
    fun init(context: Context) {
        if (logDir != null) return
        synchronized(lock) {
            if (logDir != null) return
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(base, "logs")
            if (!dir.exists()) dir.mkdirs()
            logDir = dir
        }
        installCrashHandler()
        io.execute {
            prune()
            writeLine("===== session start v${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) =====")
        }
    }

    /** 内测期崩溃必须留痕：进程死前的堆栈同步写盘，不经过异步队列。 */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val dir = logDir
                if (dir != null) {
                    val text = buildString {
                        append("${fileTimeFormat.format(Date())} E/CRASH: thread=${thread.name}\n")
                        append(Log.getStackTraceString(error))
                        append("\n")
                    }
                    File(dir, "crash-${dayFormat.format(Date())}.log").appendText(text)
                }
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 当前日志目录，供 UI 展示或导出。 */
    fun logDir(): File? = logDir

    fun start() {
        synchronized(lock) {
            buffer.clear()
            capturing = true
        }
    }

    fun stop(): String {
        val text = synchronized(lock) {
            capturing = false
            buffer.joinToString("\n")
        }
        onLine = null
        return text
    }

    fun isCapturing(): Boolean = capturing

    fun lineCount(): Int = synchronized(lock) { buffer.size }

    fun snapshot(): String = synchronized(lock) { buffer.joinToString("\n") }

    fun d(tag: String, msg: String) {
        Log.d(tag, msg)
        record("D", tag, msg)
    }

    fun i(tag: String, msg: String) {
        Log.i(tag, msg)
        record("I", tag, msg)
    }

    fun w(tag: String, msg: String) {
        Log.w(tag, msg)
        record("W", tag, msg)
    }

    fun w(tag: String, msg: String, tr: Throwable) {
        Log.w(tag, msg, tr)
        record("W", tag, "$msg\n${Log.getStackTraceString(tr)}")
    }

    fun e(tag: String, msg: String) {
        Log.e(tag, msg)
        record("E", tag, msg)
    }

    fun e(tag: String, msg: String, tr: Throwable) {
        Log.e(tag, msg, tr)
        record("E", tag, "$msg\n${Log.getStackTraceString(tr)}")
    }

    private fun record(level: String, tag: String, msg: String) {
        val memLine = if (capturing) {
            synchronized(lock) {
                val value = "${timeFormat.format(Date())} $level/$tag: $msg"
                buffer.addLast(value)
                while (buffer.size > MAX_LINES) buffer.removeFirst()
                value
            }
        } else null

        // 落盘与控制台解耦：只要 init 过，就一直记
        if (logDir != null) {
            val fileLine = "${fileTimeFormat.format(Date())} $level/$tag: $msg"
            io.execute { writeLine(fileLine) }
        }

        if (memLine != null) onLine?.invoke(memLine)
    }

    private fun writeLine(line: String) {
        val dir = logDir ?: return
        try {
            val day = dayFormat.format(Date())
            val file = File(dir, "bandbridge-$day.log")
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
                file.renameTo(File(dir, "bandbridge-$day-$stamp.log"))
            }
            file.appendText(line + "\n")
        } catch (t: Throwable) {
            // 磁盘满、被清理等场景不能反过来拖垮业务
            Log.w(TAG_FILE, "log write failed: ${t.message}")
        }
    }

    private fun prune() {
        val dir = logDir ?: return
        try {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith("bandbridge-") }
                ?.sortedByDescending { it.lastModified() } ?: return
            files.drop(KEEP_FILES).forEach { it.delete() }
        } catch (_: Throwable) {
        }
    }
}
