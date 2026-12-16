package com.example.bandbridge

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 版本检测：读 GitHub Release 列表，**以 APK 资产为准**判定"手机端有没有新版"。
 *
 * 为什么不看 tag：这个仓库一条 Release 同时管手机 APK 和手环 rpk，很多版本只有手环改动
 * （v1.0.12 / 1.0.13 / v1.0.14 都只换 rpk），tag 一直往上走，但手机端根本没有对应的包。
 * 早先拿 tag 和本机 versionName 比，就会出现"提示有新版本、点进去又没得下"。
 *
 * 现在只认名字里带版本号、后缀 .apk 的资产（BandPilot-phone-1.0.14.apk），从新到旧翻，
 * 找到第一个就停；版本号取自资产名而不是 tag —— 因为偶尔会出现 v1.0.12 的 Release 里装的是
 * 1.0.11 的包，这时应判"没有更新"。
 *
 * 非强制更新——只提示，不拦人。用户点过「稍后」的版本记住，下次启动不再弹，
 * 但手动点「检查更新」时仍然会弹出来。
 */
object UpdateChecker {

    private const val TAG = "BandBridge"
    private const val API =
        "https://api.github.com/repos/fuchaobing666-cbfu/BandPilot/releases?per_page=20"

    private val APK_VER = Regex("""(\d+\.\d+\.\d+)""")

    data class Latest(
        /** 手机 APK 的版本，取自资产名；空串表示还没发过带 APK 的 Release */
        val apkVersion: String,
        val tagVersion: String,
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
                    result = pick(JSONArray(body))
                    AppLog.i(TAG, "update check ok apk=${result?.apkVersion.orEmpty()} tag=${result?.tagVersion.orEmpty()}")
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

    /** 从 Release 列表里挑出"带手机 APK 的最新一条"；一条都没有就返回 null */
    private fun pick(arr: JSONArray): Latest? {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft")) continue
            if (o.optBoolean("prerelease")) continue
            var apk: String? = null
            var apkVer = ""
            var rpk: String? = null
            val assets = o.optJSONArray("assets")
            if (assets != null) {
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    val n = a.optString("name")
                    if (n.endsWith(".apk", true)) {
                        apk = a.optString("browser_download_url")
                        apkVer = APK_VER.find(n)?.groupValues?.get(1).orEmpty()
                    }
                    if (n.endsWith(".rpk", true)) rpk = a.optString("browser_download_url")
                }
            }
            // 没有 apk 资产的 Release 是给手环发的，跳过继续往前找
            if (apk == null) continue
            val tagVersion = o.optString("tag_name").removePrefix("v")
            return Latest(
                apkVersion = apkVer.ifBlank { tagVersion },
                tagVersion = tagVersion,
                title = o.optString("name").ifBlank { "v$tagVersion" },
                notes = o.optString("body"),
                pageUrl = o.optString("html_url"),
                apkUrl = apk,
                bandUrl = rpk
            )
        }
        return null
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