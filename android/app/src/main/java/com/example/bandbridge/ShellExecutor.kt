package com.example.bandbridge

import android.util.Log
import rikka.shizuku.Shizuku
import java.io.BufferedReader

/**
 * 通过 Shizuku 执行 shell 命令（shell uid 2000，持有 TETHER_PRIVILEGED 等系统权限）。
 *
 * 已实测可用命令（小米 15S Pro / HyperOS）：
 *   cmd connectivity airplane-mode enable|disable   飞行模式（保留蓝牙，等同 MIUI 控制中心）
 *   svc bluetooth enable|disable                    蓝牙
 *   svc wifi enable|disable                         WiFi
 *   svc data enable|disable                         移动数据
 *   input keyevent 223 / 224                        锁屏 / 亮屏
 *   am start ...                                    启动应用（绕过 BAL 后台启动限制）
 *
 * 降级链：Shizuku -> su（KernelSU）-> 失败返回错误串。
 */
object ShellExecutor {
    private const val TAG = "BandBridge"

    /** Shizuku 是否可用（服务在跑 + 已授权本应用） */
    fun shizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (e: Throwable) {
            false
        }
    }

    /** Shizuku 服务是否在跑（可能未授权本应用） */
    fun shizukuAlive(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * 执行 shell 命令。
     * @return "ok:<stdout>" 或 "error:<原因>"
     */
    fun exec(cmd: String): String {
        // 路径 1：Shizuku（newProcess 在 13.x 被私有化，反射调用）
        if (shizukuAlive()) {
            try {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                val process = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
                val out = process.inputStream.bufferedReader().use(BufferedReader::readText).trim()
                val err = process.errorStream.bufferedReader().use(BufferedReader::readText).trim()
                val code = process.waitFor()
                AppLog.i(TAG, "shizuku exec [$cmd] -> code=$code out=$out err=$err")
                return if (code == 0) "ok:$out" else "error:code=$code $err"
            } catch (e: Throwable) {
                AppLog.w(TAG, "shizuku exec failed", e)
            }
        }
        // 路径 2：su（KernelSU）
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = process.inputStream.bufferedReader().use(BufferedReader::readText).trim()
            val err = process.errorStream.bufferedReader().use(BufferedReader::readText).trim()
            val code = process.waitFor()
            AppLog.i(TAG, "su exec [$cmd] -> code=$code out=$out err=$err")
            return if (code == 0) "ok:$out" else "error:code=$code $err"
        } catch (e: Throwable) {
            AppLog.w(TAG, "su exec failed", e)
        }
        return "error:no-shell-access"
    }
}

