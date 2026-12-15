package com.example.bandbridge

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 版本检测：读 GitHub 最新 Release（draft / prerelease 由 GitHub 自动排除）。
 *
 * 非强制更新——只提示，不拦人。用户点过「稍后」的版本记住，下次启动不再弹，
 * 但手动点「检查更新」时仍然会弹出来。
 */
object UpdateChecker {

    private const val TAG = "BandBridge"
    private const val API =
        "https://api.github.com/repos/fuchaobing666-cbfu/BandPilot/releases/latest"

    data class Latest(
        val version: String,
        val title: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,
        val bandUrl: String?
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** 网络请求走子线程，回调切回主线程；失败回调 null（不抛给调用方，避免更新检查把首页搞挂） */
    fun fetch(callback: (Latest?) -> Unit) {
        executor.execute {
            var result: Latest? = null
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "BandPilot-Android")
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val o = JSONObject(body)
                    val version = o.optString("tag_name").removePrefix("v")
                    var apk: String? = null
                    var rpk: String? = null
                    val assets = o.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            val n = a.optString("name")
                            if (n.endsWith(".apk")) apk = a.optString("browser_download_url")
                            if (n.endsWith(".rpk")) rpk = a.optString("browser_download_url")
                        }
                    }
                    result = Latest(
                        version = version,
                        title = o.optString("name").ifBlank { "v$version" },
                        notes = o.optString("body"),
                        pageUrl = o.optString("html_url"),
                        apkUrl = apk,
                        bandUrl = rpk
                    )
                    AppLog.i(TAG, "update check ok latest=$version")
                } else {
                    AppLog.w(TAG, "update check http ${conn.responseCode}")
                }
            } catch (e: Throwable) {
                AppLog.w(TAG, "update check failed", e)
            } finally {
                try {
                    conn?.disconnect()
                } catch (e: Throwable) {
                    // ignore
                }
            }
            val finalResult = result
            main.post { callback(finalResult) }
        }
    }

    fun isNewer(latest: String, current: String): Boolean = compare(latest, current) > 0

    /** 逐段比数字；遇到非数字段（beta 之类）按字符串比，够用且不会误判 1.0.10 < 1.0.9 */
    private fun compare(a: String, b: String): Int {
        val pa = a.split('.', '-', '+')
        val pb = b.split('.', '-', '+')
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val sa = pa.getOrNull(i) ?: ""
            val sb = pb.getOrNull(i) ?: ""
            val x = sa.toIntOrNull()
            val y = sb.toIntOrNull()
            if (x != null && y != null) {
                if (x != y) return if (x > y) 1 else -1
            } else {
                val c = sa.compareTo(sb)
                if (c != 0) return if (c > 0) 1 else -1
            }
        }
        return 0
    }

    /** Release 说明是 Markdown，弹窗里是纯文本：去掉标题符号、表格线、代码围栏，压到 10 行内 */
    fun plainNotes(md: String): String {
        val lines = md.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { !it.startsWith('|') }
            .filter { !it.startsWith("```") }
            .filter { !it.all { ch -> ch == '-' || ch == ' ' } }
            .map { line ->
                if (line.startsWith("#")) line.trimStart('#').trim() else line
            }
        return lines.take(10).joinToString("\n")
    }
}