package com.example.bandbridge

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

/**
 * 远程手势：用 Shizuku shell 向当前前台应用注入上下左右滑动。
 *
 * 手环只发方向，坐标由手机按当前屏幕尺寸计算，避免把 1440×3200 写死。
 * 这个能力是“手动四向滑动”，不做无人值守的循环连刷。
 */
object GestureTools {
    private const val TAG = "BandBridge"
    private val DIRS = setOf("up", "down", "left", "right")

    @Volatile private var cachedW = 0
    @Volatile private var cachedH = 0
    @Volatile private var cachedAt = 0L
    @Volatile private var lastSwipeAt = 0L

    // 老协议：手环只发方向，坐标按屏幕比例固定（按钮触发 / 旧版快应用走这里）
    @Synchronized
    fun swipe(context: Context, direction: String): String {
        val dir = direction.trim().lowercase()
        if (dir !in DIRS) return "error:bad-direction"
        val geo = when (dir) {
            "up" -> floatArrayOf(0.5f, 0.68f, 0.36f)
            "down" -> floatArrayOf(0.5f, 0.32f, 0.36f)
            "left" -> floatArrayOf(0.70f, 0.5f, 0.40f)
            else -> floatArrayOf(0.30f, 0.5f, 0.40f)
        }
        return swipeAt(context, dir, geo[0], geo[1], geo[2], 420)
    }

    /**
     * 坐标化滑动：sx/sy 为起点在屏幕的归一化位置(0-1)，len 为行程占对应边长的比例，
     * dur 为滑动时长(ms)。任一参数非法时回退到该方向的默认值，保证"不全填也能用"。
     */
    @Synchronized
    fun swipeAt(
        context: Context,
        direction: String,
        sx: Float,
        sy: Float,
        len: Float,
        dur: Int
    ): String {
        val dir = direction.trim().lowercase()
        if (dir !in DIRS) return "error:bad-direction"

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return "error:screen-off"
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isKeyguardLocked) return "error:locked"

        val now = System.currentTimeMillis()
        if (now - lastSwipeAt < 120L) return "error:too-fast"
        lastSwipeAt = now

        val (w, h) = screenSize(context)
        if (w <= 0 || h <= 0) return "error:no-display"

        // 映射目标不是整块屏幕，而是“可操控区间”：默认等于全屏，左右/上下可内缩，
        // 用来避让系统手势区（比如内缩后从最左滑也不会触发返回）。
        val r = usableRect(context, w, h)
        val l = r[0]
        val t = r[1]
        val rr = r[2]
        val bb = r[3]
        val uw = (rr - l).coerceAtLeast(1)
        val uh = (bb - t).coerceAtLeast(1)

        // 位置按手环比例 1:1 复刻。只留 0.5% 的边界保护：
        // 手环滑到最底要能真的落到手机导航手势区，否则永远触发不了 Home。
        val safeSx = sx.coerceIn(0f, 1f)
        val safeSy = sy.coerceIn(0f, 1f)
        val travel = if (len > 0f) len.coerceIn(0.03f, 0.98f) else 0.36f
        val duration = if (dur > 0) dur.coerceIn(60, 2000) else 420

        val x1 = (l + uw * safeSx).toInt().coerceIn(l, rr - 1)
        val y1 = (t + uh * safeSy).toInt().coerceIn(t, bb - 1)
        val minX = l
        val maxX = rr
        val minY = t
        val maxY = bb
        val x2: Int
        val y2: Int
        when (dir) {
            "up" -> {
                x2 = x1
                y2 = (y1 - uh * travel).toInt().coerceIn(minY, maxY)
            }
            "down" -> {
                x2 = x1
                y2 = (y1 + uh * travel).toInt().coerceIn(minY, maxY)
            }
            "left" -> {
                x2 = (x1 - uw * travel).toInt().coerceIn(minX, maxX)
                y2 = y1
            }
            else -> {
                x2 = (x1 + uw * travel).toInt().coerceIn(minX, maxX)
                y2 = y1
            }
        }

        val r2 = ShellExecutor.exec("input swipe $x1 $y1 $x2 $y2 $duration")
        AppLog.i(TAG, "swipeAt $dir ($x1,$y1)->($x2,$y2) d=$duration size=${w}x$h area=$l,$t-$rr,$bb -> $r2")
        return if (r2.startsWith("ok:")) "ok:swipe=$dir" else {
            "error:swipe-failed ${r2.removePrefix("error:").take(80)}"
        }
    }

    /**
     * 左右内缩的默认值：屏幕宽度的 1/3。
     * 手机两侧都有系统手势区（返回/后退），默认贴着屏幕边缘滑很容易被系统抢走，
     * 所以默认不铺满整屏，留出左右各 1/3，中间 1/3 是「安全操作带」。
     */
    fun defaultInsetX(w: Int): Int = (w / 3).coerceIn(0, w / 2 - 1)

    /** 可操控区间 [left, top, right, bottom]，左右内缩默认屏幕宽度 1/3，上下默认全屏 */
    fun usableRect(context: Context, w: Int, h: Int): IntArray {
        val p = context.getSharedPreferences("band_cfg", Context.MODE_PRIVATE)
        val ix = p.getInt("inset_x_v1", defaultInsetX(w)).coerceIn(0, w / 2 - 1)
        val iy = p.getInt("inset_y_v1", 0).coerceIn(0, h / 2 - 1)
        return intArrayOf(ix, iy, w - ix, h - iy)
    }

    /**
     * 当前用于换算滑动的屏幕尺寸。默认实时读 `wm size`，换手机零配置；
     * 用户手动指定后（screen_w/screen_h）优先用手动值。
     */
    fun screenSize(context: Context): Pair<Int, Int> {
        val p = context.getSharedPreferences("band_cfg", Context.MODE_PRIVATE)
        val ow = p.getInt("screen_w", 0)
        val oh = p.getInt("screen_h", 0)
        if (ow > 0 && oh > 0) return ow to oh
        return displaySize(context)
    }

    private fun displaySize(context: Context): Pair<Int, Int> {
        val now = System.currentTimeMillis()
        if (cachedW > 0 && cachedH > 0 && now - cachedAt < 30_000L) {
            return cachedW to cachedH
        }
        val out = ShellExecutor.exec("wm size").removePrefix("ok:")
        val sizes = Regex("""(\d+)\s*x\s*(\d+)""").findAll(out).toList()
        val last = sizes.lastOrNull()
        val w = last?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val h = last?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        if (w > 0 && h > 0) {
            cachedW = w
            cachedH = h
            cachedAt = now
            return w to h
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }
}
