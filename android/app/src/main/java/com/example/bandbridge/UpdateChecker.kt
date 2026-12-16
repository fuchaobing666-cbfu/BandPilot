package com.example.bandbridge

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 版本检测：读 GitHub Release 列表，分别以 **APK 资产** 和 **RPK 资产** 的名字判定
 * 「手机端有没有新版」和「手环端有没有新版」。
 *
 * 为什么不看 tag：这个仓库一条 Release 同时管手机 APK 和手环 rpk，很多版本只有手环改动
 * （v1.0.12 / 1.0.13 / v1.0.14 都只换 rpk），tag 一直往上走，但手机端根本没有对应的包。
 * 早先拿 tag 和本机 versionName 比，就会出现"提示有新版本、点进去又没得下"。
 *
 * 版本号取自资产名（BandPilot-phone-1.0.14.apk / BandPilot-band-1.0.15.rpk）而不是 tag ——
 * 因为偶尔会出现 v1.0.12 的 Release 里装的是 1.0.11 的包，这时应判"没有更新"。
 *
 * 两端各自独立取"最新一条带该资产的 Release"，所以一个只更新手环的版本也能被正确识别。
 *
 * 非强制更新——只提示，不拦人。用户点过「忽略此版本」的，该端在这个版本范围内不再提示，
 * 直到出现更高版本。
 */
object UpdateChecker {

    private const val TAG = "BandBridge"
    private const val API =
        "https://api.github.com/repos/fuchaobing666-cbfu/BandPilot/releases?per_page=20"

    private val VERSION_IN_NAME = Regex("""(\d+\.\d+\.\d+)""")

    data class Latest(
        /** 手机 APK 的版本，取自资产名；空串表示还没发过带 APK 的 Release */
        val apkVersion: String,
        /** 手环 RPK 的版本，取自资产名；空串表示还没发过带 RPK 的 Release */
        val bandVersion: String,
        val tagVersion: String,
        val title: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,
        val bandUrl: String?
    )

    /** 公告栏用的单条 Release：版本、标题、已清洗成纯文本的说明 */
    data class Note(val version: String, val title: String, val body: String)

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var notesCache: List<Note> = emptyList()

    @Volatile
    private var notesAt = 0L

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
                    AppLog.i(
                        TAG,
                        "update check ok phone=${result?.apkVersion.orEmpty()} band=${result?.bandVersion.orEmpty()} tag=${result?.tagVersion.orEmpty()}"
                    )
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

    /** 公告栏：最近 limit 条 Release 的标题与说明；5 分钟内复用上一次结果，避免反复进页面狂刷 API */
    fun fetchNotes(limit: Int, callback: (List<Note>) -> Unit) {
        val now = System.currentTimeMillis()
        if (notesCache.isNotEmpty() && now - notesAt < 5 * 60_000L) {
            callback(notesCache)
            return
        }
        executor.execute {
            var list: List<Note> = emptyList()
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
                    list = parseNotes(JSONArray(body), limit)
                    AppLog.i(TAG, "notes ok n=${list.size}")
                } else {
                    AppLog.w(TAG, "notes http ${conn.responseCode}")
                }
            } catch (e: Throwable) {
                AppLog.w(TAG, "notes failed", e)
            } finally {
                try {
                    conn?.disconnect()
                } catch (e: Throwable) {
                    // ignore
                }
            }
            val result = list
            main.post {
                if (result.isNotEmpty()) {
                    notesCache = result
                    notesAt = System.currentTimeMillis()
                }
                callback(result)
            }
        }
    }

    /** 公告栏只要当前这一版的说明：按 tag 精确匹配，匹配不到才退回最新一条 */
    fun fetchNote(version: String, callback: (Note?) -> Unit) {
        fetchNotes(20) { list ->
            if (list.isEmpty()) callback(null)
            else callback(list.firstOrNull { it.version == version } ?: list.first())
        }
    }

    private fun parseNotes(arr: JSONArray, limit: Int): List<Note> {
        val out = ArrayList<Note>()
        for (i in 0 until arr.length()) {
            if (out.size >= limit) break
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft")) continue
            if (o.optBoolean("prerelease")) continue
            val tag = o.optString("tag_name").removePrefix("v")
            if (tag.isBlank()) continue
            val body = plainNotes(o.optString("body"))
            if (body.isBlank()) continue
            out.add(Note(tag, o.optString("name").ifBlank { "v$tag" }, body))
        }
        return out
    }

    /** 从 Release 列表里分别挑出「最新的手机 APK」和「最新的手环 RPK」；两样都没有就返回 null。
     * 说明文字取最新一条带资产的 Release（两端都带时就是同一条）。
     */
    private fun pick(arr: JSONArray): Latest? {
        var apkVer = ""
        var apkUrl: String? = null
        var bandVer = ""
        var bandUrl: String? = null
        var notesFrom: JSONObject? = null

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft")) continue
            if (o.optBoolean("prerelease")) continue
            var aUrl: String? = null
            var aVer = ""
            var rUrl: String? = null
            var rVer = ""
            val assets = o.optJSONArray("assets")
            if (assets != null) {
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    val n = a.optString("name")
                    if (n.endsWith(".apk", true) && aUrl == null) {
                        aUrl = a.optString("browser_download_url")
                        aVer = VERSION_IN_NAME.find(n)?.groupValues?.get(1).orEmpty()
                    }
                    if (n.endsWith(".rpk", true) && rUrl == null) {
                        rUrl = a.optString("browser_download_url")
                        rVer = VERSION_IN_NAME.find(n)?.groupValues?.get(1).orEmpty()
                    }
                }
            }
            if (aUrl == null && rUrl == null) continue
            if (notesFrom == null) notesFrom = o
            if (apkUrl == null && aUrl != null) {
                apkUrl = aUrl
                apkVer = aVer
            }
            if (bandUrl == null && rUrl != null) {
                bandUrl = rUrl
                bandVer = rVer
            }
            if (apkUrl != null && bandUrl != null) break
        }

        val src = notesFrom ?: return null
        val tagVersion = src.optString("tag_name").removePrefix("v")
        return Latest(
            apkVersion = apkVer.ifBlank { if (apkUrl != null) tagVersion else "" },
            bandVersion = bandVer.ifBlank { if (bandUrl != null) tagVersion else "" },
            tagVersion = tagVersion,
            title = src.optString("name").ifBlank { "v$tagVersion" },
            notes = src.optString("body"),
            pageUrl = src.optString("html_url"),
            apkUrl = apkUrl,
            bandUrl = bandUrl
        )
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

    /** Release 说明是 Markdown，弹窗和公告栏里都是纯文本：去掉标题符号、粗体/反引号、表格线，压到 10 行内 */
    fun plainNotes(md: String): String {
        val lines = md.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { !it.startsWith('|') }
            .filter { !it.startsWith("```") }
            .filter { !it.all { ch -> ch == '-' || ch == ' ' } }
            .map { line ->
                val head = if (line.startsWith("#")) line.trimStart('#').trim() else line
                head.replace("**", "").replace("`", "")
            }
        return lines.take(10).joinToString("\n")
    }
}