package com.example.bandbridge

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.Locale

/**
 * 手机端控制台。
 *
 * 面向最终用户的界面只包含两个分区（控制 / 显示），
 * 高级调试能力收在右上角入口内，首次启动会引导完成连接与授权。
 *
 * 设计约定（深色极光 + 玻璃材质）：
 * - 背景为深色极光渐变与柔光光斑，卡片为半透明玻璃 + 顶部高光
 * - 强调色青绿 #7FE0D0，主按钮为青绿到蓝紫的渐变
 * - 布局保留：双分区、常用应用卡片、手环布局开关、右上角调试入口
 * - 渲染文本只面向最终用户，开发说明仅存在于代码注释中
 */
class MainActivity : Activity() {

    /** 设计 token：深色极光 + 玻璃材质配色 */
    private object Ui {
        val BG = 0xFF07151A.toInt()
        val CARD = 0x16FFFFFF
        val BORDER = 0x2BFFFFFF
        val TEXT_PRIMARY = 0xFFF4FBFF.toInt()
        val TEXT_SECONDARY = 0xFF9FB2BF.toInt()
        val TEXT_TERTIARY = 0xFF8FA6B3.toInt()
        val BLUE = 0xFF7FE0D0.toInt()
        val BLUE_LIGHT = 0x337FE0D0
        val BLUE_BORDER = 0x807FE0D0.toInt()
        val GREEN_DARK = 0xFF7FE0D0.toInt()
        val GREEN_LIGHT = 0x267FE0D0
        val GREEN_BORDER = 0x667FE0D0.toInt()
        val ORANGE_DARK = 0xFFF4FBFF.toInt()
        val ORANGE_LIGHT = 0x33E3A94C
        val ORANGE_BORDER = 0x99E3A94C.toInt()
        val GRAY = 0xFFA9BCC8.toInt()
        val GRAY_LIGHT = 0x12FFFFFF
        val SEG_BG = 0x1AFFFFFF
        val CONSOLE_BG = 0x0A000000
        // 深色样式补充 token
        val TEXT_TITLE = 0xFFF2F8FB.toInt()
        val TEXT_MAIN = 0xFFF4FBFF.toInt()
        val TEXT_BODY = 0xFFDCEAF2.toInt()
        val TEXT_HINT = 0xFF8FA6B3.toInt()
        val TEXT_MUTED = 0xFFC9D8E2.toInt()
        val ACCENT = 0xFF7FE0D0.toInt()
        val ON_DARK = 0xFF07151A.toInt()
        val DOT_OFF = 0xFF4C6270.toInt()
        val GLASS_FILL = 0x1AFFFFFF
        val GLASS_STROKE = 0x2FFFFFFF
        val CHIP_ON = 0x337FE0D0
        val CHIP_ON_BORDER = 0x807FE0D0.toInt()
        val CHIP_OFF = 0x0DFFFFFF
        val CHIP_OFF_BORDER = 0x22FFFFFF
    }

    companion object {
        private const val TAG = "BandBridge"
        private const val REQ_SHIZUKU = 100
        private const val KEY_GUIDE_SHOWN = "guide_shown"
        /** 隐私政策与免责声明的同意标记：v1 只升版本才重新弹，改条款就换 key */
        private const val KEY_PRIVACY_AGREED = "privacy_agreed_v1"
        private const val KEY_MUSIC_CARD = "music_card_enabled"
        private const val KEY_MUSIC_APPS = "music_apps"
        /** 上次手环上报的版本号：冷启动那几秒 [BridgeService.bandVer] 为空时用它兜底 */
        private const val KEY_BAND_VER_CACHE = "band_ver_cache"
        /** 用户点过「忽略此版本」的版本号：该端在这个版本不再提示，直到出现更高版本 */
        private const val KEY_SKIP_PHONE = "skip_update_phone"
        private const val KEY_SKIP_BAND = "skip_update_band"
        private const val MAX_CALL_CONTACTS = 12
        private const val MAX_CALL_PHRASES = 8
        private val VERSION_TOKEN = Regex("""(\d+\.\d+\.\d+)""")

        /** 首次启动必须同意的条款正文；改内容请同时升 KEY_PRIVACY_AGREED 的版本号 */
        private val PRIVACY_TEXT = """
一、数据只在本机
手环端只通过蓝牙与本应用通信，不联网、不上传、不保存你的任何数据。手机上只记录“已完成手环连接授权”和“你已同意本条款”两个标记，卸载应用即全部清除。本应用不含统计、广告与崩溃上报 SDK。

二、本应用会读取哪些信息
· 设备状态：电量、媒体与铃声音量、屏幕亮度、WiFi / 热点 / 飞行模式、蜂窝信号、屏幕亮灭、手电筒状态。
· 媒体信息：当前在播应用的包名、歌名与歌手，来源是系统媒体会话，需你授予“通知使用权”。
· 通讯录：仅在你主动点击“导入通讯录”时读取一次，只取姓名与号码，保存在手机本地，不上传。
· 通话与短信：仅在你于手环上点按拨号或快捷短信时执行，不做后台监听，不读取短信内容。

三、权限用途
· 定位：Android 11 起读取 WiFi 名称需要定位权限，只用于显示当前连接的 WiFi。
· 电话状态：读取信号格数与运营商。
· 通知使用权：读取正在播放的音乐信息。
· Shizuku / 修改系统设置：亮度、WiFi、热点、飞行模式等系统开关。
拒绝任一权限只会让对应功能不可用，其余功能不受影响。

四、免责声明
本项目为个人开发的辅助工具，非小米官方产品，与小米公司无隶属关系。手环远程操作可能因系统版本差异出现误触（锁屏、挂断通话、发送短信、截屏录屏等），请在安全场景下使用，重要操作以手机实际状态为准。因使用本工具造成的任何直接或间接损失，由使用者自行承担。

五、联系方式
邮箱 2160823054@qq.com　QQ 群 1131041593
点“同意并继续”表示你已阅读并同意以上全部条款。
""".trimIndent()

        private val STATUS_ITEMS = listOf(
            "battery" to "电量",
            "music" to "媒体音量",
            "ring" to "铃声音量",
            "brightness" to "亮度",
            "wifi" to "WiFi 状态",
            "screen" to "屏幕状态",
            "cellular" to "蜂窝数据"
        )
        private val BUTTON_ITEMS = listOf(
            "airplane" to "飞行模式",
            "torch" to "手电筒",
            "hotspot" to "热点",
            "screen" to "锁屏/亮屏",
            "screenshot" to "截屏",
            "record" to "录屏",
            "gesture" to "手势滑动",
            "apps" to "应用列表"
        )
    }

    private lateinit var prefs: SharedPreferences
    private val statusChips = mutableMapOf<String, TextView>()
    private val buttonChips = mutableMapOf<String, TextView>()
    private lateinit var pillService: TextView
    private lateinit var pillControl: TextView
    private lateinit var pillBand: TextView
    private lateinit var layoutSwitch: Switch
    private lateinit var labelSingle: TextView
    private lateinit var labelDouble: TextView
    private lateinit var tabControl: TextView
    private lateinit var tabDisplay: TextView
    /** 标题右侧两个图标：个人设置 / 调试。进自己那页时就地变成返回箭头 */
    private lateinit var profileBtn: ImageView
    private lateinit var debugBtn: ImageView
    private lateinit var sectionControl: LinearLayout
    private lateinit var sectionDisplay: LinearLayout
    private lateinit var sectionDebug: LinearLayout
    /** 个人设置：标题右侧头像图标进入，公告 / 关于 / 反馈 / 开源许可 / 条款都在这里 */
    private lateinit var sectionAbout: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var rootView: FrameLayout
    private lateinit var saveBar: FrameLayout
    private lateinit var saveScrim: View
    private lateinit var favoriteSummary: TextView
    private lateinit var favoriteGrid: LinearLayout
    private lateinit var consoleText: TextView
    private lateinit var consoleState: TextView
    private lateinit var consoleStartBtn: TextView
    private lateinit var consoleCopyBtn: TextView
    private var consoleCapturing = false
    /** 「检查更新」行右侧那段提示文字，检查完要回写 */
    private var updateHintView: TextView? = null
    private var favoritePackages = mutableListOf<String>()
    private var launchableApps: List<AppEntry> = emptyList()
    private var columns = 2
    private var currentSection = 0

    // 音乐卡片（跟随系统活跃媒体会话，不绑定固定包名）
    private var musicMeta: TextView? = null
    private var musicTitle: TextView? = null
    private var musicArtist: TextView? = null
    private var musicPlayBtn: TextView? = null
    private var musicPrevBtn: TextView? = null
    private var musicNextBtn: TextView? = null
    private var musicAuthBtn: TextView? = null
    private var musicControls: LinearLayout? = null
    private var musicCardView: LinearLayout? = null
    private var musicBody: LinearLayout? = null
    private var musicAppLabel: TextView? = null
    private var musicSwitch: Switch? = null
    /** 用户自己维护的音乐应用清单，选择器里只列这些 */
    private var musicAppPkgs: MutableList<String> = mutableListOf()
    private var musicCardEnabled = true
    /** true = 跟随系统当前会话；false = 只认 musicTargetPkg */
    private var musicFollowSystem = true
    private var musicTargetPkg: String? = null

    // 手势与可操控区间
    private var opMode = "gesture"
    private var padW = 168
    private var padTouchH = 240
    private var insetX = 0
    private var insetY = 0
    private lateinit var chipOpSwipe: TextView
    private lateinit var chipOpClick: TextView
    private lateinit var padSizeText: TextView
    private lateinit var screenSizeText: TextView
    private lateinit var insetXText: TextView
    private lateinit var insetYText: TextView
    private var applyingConfig = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var guideOverlay: View? = null
    /** "手环版本"那一行的值，手环上报版本后原地改文案 */
    private var bandVerView: TextView? = null
    /** 连点「检查更新」只认最后一次：每次调用都拿新 token，旧的延时回调自己作废 */
    private var updateCheckToken = 0
    /** 首次启动的隐私门禁遮罩；非空表示还没同意 */
    private var privacyGate: View? = null

    private data class AppEntry(val packageName: String, val label: String)

    private val shizukuPermListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            runOnUiThread {
                refreshPills()
                toast(
                    if (grantResult == PackageManager.PERMISSION_GRANTED)
                        "系统控制已开启" else "系统控制未开启"
                )
            }
        }

    private val uiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // msg 为空是"静默刷新"（比如手环版本刚上报），只更新界面不弹提示
            val msg = intent?.getStringExtra("msg")
            if (!msg.isNullOrBlank()) toast(msg)
            refreshPills()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(applicationContext)
        prefs = getSharedPreferences("band_cfg", Context.MODE_PRIVATE)
        AppLog.stop()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        // 深色极光背景铺在最底层，内容层叠在其上
        rootView = FrameLayout(this).apply { addView(AuroraView(this@MainActivity), match()) }
        scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(36))
        }
        scroll.addView(content, match())
        rootView.addView(scroll, match())

        // 底部悬浮条：保存按钮不再跟着内容滚，永远贴在窗口底部（微信/闲鱼那种大按钮）
        saveScrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xF005080A.toInt(), 0x0005080A)
            )
        }
        rootView.addView(saveScrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(112), Gravity.BOTTOM
        ))
        saveBar = FrameLayout(this).apply {
            setPadding(dp(18), dp(8), dp(18), dp(10))
        }
        rootView.addView(saveBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        ))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rootView.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                // 底部多留一条的高度，滚动到底时最后一张卡不会被悬浮条盖住
                content.setPadding(dp(18), bars.top + dp(14), dp(18), bars.bottom + dp(108))
                saveBar.setPadding(dp(18), dp(8), dp(18), bars.bottom + dp(10))
                (saveScrim.layoutParams as? FrameLayout.LayoutParams)?.let {
                    it.height = bars.bottom + dp(112)
                    saveScrim.layoutParams = it
                }
                insets
            }
        }

        buildHeader(content)
        buildPills(content)
        buildTabs(content)

        sectionControl = section(content)
        sectionDisplay = section(content)
        sectionDebug = section(content)
        sectionAbout = section(content)

        launchableApps = loadLaunchableApps()
        favoritePackages = loadFavoritePackages()
        buildFavoritesCard(sectionControl)
        buildCallCard(sectionControl)
        buildButtonCard(sectionControl)
        buildGestureCard(sectionControl)
        buildMusicCard(sectionDisplay)
        buildLayoutCard(sectionDisplay)
        buildStatusCard(sectionDisplay)
        buildConnectCard(sectionDebug)
        buildConsoleCard(sectionDebug)
        buildAboutSection(sectionAbout)
        selectSection(0)
        buildSaveButton(saveBar)

        setContentView(rootView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.windowInsetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }

        loadConfig()

        // 首次启动：先过隐私与免责这一关。同意之前不申请权限、不启服务、不发任何指令
        if (prefs.getBoolean(KEY_PRIVACY_AGREED, false)) {
            beginSession()
        } else {
            showPrivacyGate()
        }
    }

    /** 隐私同意之后的正常启动流程（原来 onCreate 尾部那一段） */
    private fun beginSession() {
        maybeShowFirstRunGuide()

        // 媒体会话回调来自系统，统一甩回主线程再刷 UI
        MediaWatcher.observe { n -> runOnUiThread { renderMusic(n) } }

        requestNotificationPermissionIfNeeded()
        requestLocationPermissionIfNeeded()
        requestBluetoothPermissionIfNeeded()
        startBridge()

        // 启动后主动推一次配置，手环不必等下次 get_config
        mainHandler.postDelayed({
            startService(
                Intent(this, BridgeService::class.java)
                    .setAction(BridgeService.ACTION_PUSH_CONFIG)
                    .putExtra("silent", true)
            )
        }, 1500)
        // 通讯配置同样主动推一版，手环首页的「通讯」按钮靠它决定显不显示
        mainHandler.postDelayed({ pushCallCfgToBand() }, 1800)
        // 版本检查放最后：避开首次引导和配置下发，真有新版才弹窗，没网就静默
        mainHandler.postDelayed({ checkUpdate(manual = false) }, 3500)
    }

    // ---------- 首次启动：隐私政策与免责声明 ----------
    /**
     * 全屏门禁：不同意只能退出，不提供"稍后再说"。
     * 用全屏遮罩而不是 AlertDialog，是为了让长条款能滚动读完，并且挡住底部保存条。
     */
    private fun showPrivacyGate() {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0xF205070C.toInt())
            isClickable = true
        }
        privacyGate = overlay

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(18))
            background = glassCard()
            clipToOutline = true
        }
        card.addView(TextView(this).apply {
            text = "隐私政策与免责声明"
            textSize = 19f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, match())
        card.addView(TextView(this).apply {
            text = "BandPilot 腕舵 · 更新于 2026-12-05"
            textSize = 11f
            setTextColor(Ui.TEXT_HINT)
            setPadding(0, dp(6), 0, dp(12))
        }, match())

        val body = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        body.addView(TextView(this).apply {
            text = PRIVACY_TEXT
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(5).toFloat(), 1f)
        }, match())
        card.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        val deny = TextView(this).apply {
            text = "不同意，退出"
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setTextColor(Ui.TEXT_MUTED)
            background = ripple(glass(16, Ui.GLASS_FILL, 0x33FFFFFF), 16)
            setOnClickListener { finishAndRemoveTask() }
        }
        val agree = TextView(this).apply {
            text = "同意并继续"
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setTextColor(Ui.ON_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = ripple(primaryGradient(), 16)
            setOnClickListener {
                prefs.edit().putBoolean(KEY_PRIVACY_AGREED, true).apply()
                val gate = privacyGate
                // 注意：在 View.apply 里直接写 rootView 会命中 View.getRootView()，必须显式限定
                if (gate != null) this@MainActivity.rootView.removeView(gate)
                privacyGate = null
                beginSession()
            }
        }
        actions.addView(deny, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(5)
        })
        actions.addView(agree, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
            leftMargin = dp(5)
        })
        card.addView(actions, match())

        overlay.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            topMargin = dp(56)
            bottomMargin = dp(24)
        })
        rootView.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    /**
     * 退出时从最近任务中移除卡片（A 方案）。
     * 只结束界面所在 task，BridgeService 前台服务不受影响，继续在后台运行。
     */
    @Suppress("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishAndRemoveTask()
    }

    override fun onResume() {
        super.onResume()
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        } catch (e: Throwable) {
            // Shizuku 不可用时忽略
        }
        refreshPills()
        // 从"通知使用权"页返回时授权可能刚生效，重抓一次会话；
        // 已授权但没绑上（更新/强停之后）就让系统重挂一次
        MediaWatcher.ensureBound(this)
        MediaWatcher.refresh()
        renderMusic(MediaWatcher.now)
    }

    override fun onPause() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (e: Throwable) {
        }
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(BridgeService.ACTION_UI_EVENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(uiReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(uiReceiver, filter)
        }
    }

    override fun onStop() {
        try {
            unregisterReceiver(uiReceiver)
        } catch (e: Exception) {
        }
        super.onStop()
    }

    // ---------- 头部 / 状态 ----------
    private fun buildHeader(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = "腕舵"
            textSize = 32f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = 0.06f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // 标题右侧两个图标：个人设置、调试。
        // 谁进去谁的图标就地变成返回箭头，另一个保持原样——返回永远在"你刚点的那个位置"。
        profileBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_profile)
            setColorFilter(Ui.ACCENT)
            contentDescription = "个人设置"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ripple(glass(14, 0x00FFFFFF, 0), 14)
            setOnClickListener {
                tick()
                if (currentSection == 3) selectSection(0) else selectSection(3)
            }
        }
        row.addView(profileBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            rightMargin = dp(2)
        })

        // 调试图标（小虫子）。三个点没人看得懂，换成图形一眼就知道
        debugBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_debug)
            setColorFilter(Ui.ACCENT)
            contentDescription = "连接与调试"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = ripple(glass(14, 0x00FFFFFF, 0), 14)
            setOnClickListener {
                tick()
                if (currentSection == 2) selectSection(0) else selectSection(2)
            }
        }
        row.addView(debugBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply {
            leftMargin = dp(2)
        })
        parent.addView(row, match())
    }

    private fun buildPills(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        pillService = pillView("后台服务 · 运行中")
        pillControl = pillView("系统控制 · 检测中")
        pillBand = pillView("手环 · 检测中")
        row.addView(pillService, weightParams(dp(6)))
        row.addView(pillControl, weightParams(dp(6)))
        row.addView(pillBand, weightParams(0))
        parent.addView(row, match())
    }

    private fun pillView(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        gravity = Gravity.CENTER
        setTextColor(Ui.TEXT_BODY)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = ripple(glass(18, Ui.GLASS_FILL, Ui.GLASS_STROKE), 18)
        maxLines = 1
    }

    private fun weightParams(rightMargin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            this.rightMargin = rightMargin
        }

    // ---------- 分区切换 ----------
    private fun buildTabs(parent: LinearLayout) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        tabControl = segmentView("控制")
        tabDisplay = segmentView("显示")
        bar.addView(tabControl, weightParams(dp(8)))
        bar.addView(tabDisplay, weightParams(0))
        tabControl.setOnClickListener { selectSection(0) }
        tabDisplay.setOnClickListener { selectSection(1) }
        parent.addView(bar, match())
    }

    private fun section(parent: LinearLayout): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(box, match())
        return box
    }

    private fun selectSection(index: Int) {
        currentSection = index
        fadeSection(sectionControl, index == 0)
        fadeSection(sectionDisplay, index == 1)
        fadeSection(sectionDebug, index == 2)
        fadeSection(sectionAbout, index == 3)
        styleSegment(tabControl, index == 0)
        styleSegment(tabDisplay, index == 1)
        // 谁进自己那页，谁的图标就地变成返回箭头；另一个图标保持原样不跟着变
        val backMode = index == 2 || index == 3
        profileBtn.setImageResource(if (index == 3) R.drawable.ic_back else R.drawable.ic_profile)
        profileBtn.contentDescription = if (index == 3) "返回" else "个人设置"
        debugBtn.setImageResource(if (index == 2) R.drawable.ic_back else R.drawable.ic_debug)
        debugBtn.contentDescription = if (index == 2) "返回" else "连接与调试"
        // 调试页只有连接/日志，个人设置页只有信息，都没有需要保存的开关，悬浮保存条在这里收起
        val showSave = !backMode
        if (saveBar.visibility != (if (showSave) View.VISIBLE else View.GONE)) {
            saveBar.animate().cancel()
            saveBar.animate()
                .alpha(if (showSave) 1f else 0f)
                .setDuration(150)
                .withEndAction { saveBar.visibility = if (showSave) View.VISIBLE else View.GONE }
                .start()
            saveScrim.visibility = if (showSave) View.VISIBLE else View.GONE
            if (showSave) saveBar.visibility = View.VISIBLE
        }
        scroll.post { scroll.scrollTo(0, 0) }
    }

    /** 柔和过渡：只做 180ms 淡入，不用位移，避免与滚动冲突 */
    private fun fadeSection(v: View, show: Boolean) {
        // 快速连点 tab 时先取消上一段动画，避免 alpha 停在中间值
        v.animate().cancel()
        if (show) {
            v.visibility = View.VISIBLE
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(180).start()
        } else {
            v.visibility = View.GONE
            v.alpha = 1f
        }
    }

    // ---------- 常用应用 ----------
    private fun buildFavoritesCard(parent: LinearLayout) {
        val card = card(parent, "常用应用")
        favoriteSummary = TextView(this).apply {
            textSize = 13f
            setTextColor(Ui.TEXT_TERTIARY)
            setPadding(0, dp(4), 0, 0)
        }
        card.addView(favoriteSummary, match())

        favoriteGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        card.addView(favoriteGrid, match())
        card.addView(secondaryButton("编辑常用应用") { showFavoriteEditor() }, topMargin(dp(12)))
        renderFavorites()
    }

    private fun renderFavorites() {
        favoriteGrid.removeAllViews()
        if (favoritePackages.isEmpty()) {
            favoriteSummary.text = "尚未添加"
            return
        }
        favoriteSummary.text = "已添加 ${favoritePackages.size}/10"
        favoritePackages.chunked(2).forEachIndexed { rowIndex, rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { i, pkg ->
                val label = launchableApps.firstOrNull { it.packageName == pkg }?.label
                    ?: pkg.substringAfterLast('.')
                val index = rowIndex * 2 + i + 1
                val chip = TextView(this).apply {
                    text = "$index  $label"
                    textSize = 14f
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(Ui.TEXT_PRIMARY)
                    setPadding(dp(12), 0, dp(8), 0)
                    minHeight = dp(44)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    background = ripple(glass(12, Ui.GLASS_FILL, Ui.GLASS_STROKE), 12)
                }
                row.addView(chip, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    rightMargin = if (i == 0 && rowItems.size > 1) dp(8) else 0
                })
            }
            if (rowItems.size == 1) {
                row.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))
            }
            favoriteGrid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = if (rowIndex == 0) 0 else dp(8) })
        }
    }

    private fun showFavoriteEditor() {
        showAppMultiPicker(
            "常用应用",
            "最多 10 个",
            10,
            favoritePackages,
            emptySet()
        ) { picked ->
            val valid = picked.filter { pkg -> launchableApps.any { it.packageName == pkg } }.take(10)
            favoritePackages = valid.toMutableList()
            prefs.edit()
                .putString("favorite_apps", JSONArray(valid).toString())
                .apply()
            renderFavorites()
            startService(
                Intent(this, BridgeService::class.java)
                    .setAction(BridgeService.ACTION_PUSH_APPS)
            )
            toast("常用应用已保存")
        }
    }

    private fun loadLaunchableApps(): List<AppEntry> {
        val pm = packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = HashSet<String>()
        val apps = mutableListOf<AppEntry>()
        pm.queryIntentActivities(query, 0).forEach { ai ->
            val pkg = ai.activityInfo?.packageName ?: return@forEach
            if (!seen.add(pkg)) return@forEach
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                ai.loadLabel(pm)?.toString() ?: pkg.substringAfterLast('.')
            }
            apps.add(AppEntry(pkg, label.trim().ifEmpty { pkg.substringAfterLast('.') }))
        }
        val collator = java.text.Collator.getInstance(Locale.CHINA)
        apps.sortWith { a, b -> collator.compare(a.label, b.label) }
        return apps
    }

    private fun loadFavoritePackages(): MutableList<String> {
        val raw = prefs.getString("favorite_apps", null) ?: return mutableListOf()
        return parseList(raw)
            .filter { pkg -> launchableApps.any { it.packageName == pkg } }
            .take(10)
            .toMutableList()
    }

    // ---------- 连接 / 权限（调试入口内） ----------
    private fun buildConnectCard(parent: LinearLayout) {
        val card = card(parent, "连接与权限")
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(secondaryButton("授权系统控制") {
            try {
                Shizuku.requestPermission(REQ_SHIZUKU)
                toast("正在请求授权")
            } catch (e: Throwable) {
                toast("请先开启系统控制服务")
            }
        }, weightParams(dp(8)))
        btnRow.addView(secondaryButton("重启后台服务") {
            startBridge()
            toast("后台服务已重启")
        }, weightParams(0))
        card.addView(btnRow, topMargin(dp(12)))

        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        testRow.addView(secondaryButton("检测命令通道") {
            Thread {
                val r = ShellExecutor.exec("id")
                mainHandler.post {
                    toast(if (r.startsWith("ok")) "命令通道可用" else "命令通道不可用")
                }
            }.start()
        }, weightParams(dp(8)))
        testRow.addView(secondaryButton("检测状态采集") {
            Thread {
                val j = StatusCollector(this).collect()
                AppLog.i(TAG, "status self-check: $j")
                val screen = if (j.optBoolean("screenOn")) "亮屏" else "息屏"
                val airplane = if (j.optBoolean("airplane")) "开" else "关"
                val data = if (j.optBoolean("dataOn")) "开" else "关"
                val sims = j.optJSONObject("cellular")?.optInt("count", 0) ?: 0
                mainHandler.post {
                    toast("屏幕 $screen · SIM $sims 张 · 飞行 $airplane · 数据 $data")
                }
            }.start()
        }, weightParams(0))
        card.addView(testRow, match())
    }

    // ---------- 运行时日志（调试入口内） ----------
    private fun buildConsoleCard(parent: LinearLayout) {
        val card = card(parent, "运行日志")

        consoleState = TextView(this).apply {
            text = "未采集 · 0 行"
            textSize = 12f
            setTextColor(Ui.TEXT_TERTIARY)
        }
        card.addView(consoleState, match())

        consoleText = TextView(this).apply {
            text = ""
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Ui.TEXT_PRIMARY)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = glass(14, 0x0A000000, 0x2AFFFFFF)
            movementMethod = ScrollingMovementMethod()
            isVerticalScrollBarEnabled = true
            setTextIsSelectable(true)
            height = dp(180)
        }
        card.addView(consoleText, topMargin(dp(10)))

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        consoleStartBtn = secondaryButton("开始采集") { startConsoleCapture() }
        consoleCopyBtn = secondaryButton("结束并复制") { stopConsoleCapture() }
        btnRow.addView(consoleStartBtn, weightParams(dp(8)))
        btnRow.addView(consoleCopyBtn, weightParams(0))
        card.addView(btnRow, match())
        // 采集范围与行数上限见 AppLog；此处不再向用户展示实现说明
        updateConsoleState()
    }

    private fun startConsoleCapture() {
        if (consoleCapturing) return
        consoleCapturing = true
        AppLog.start()
        consoleText.text = ""
        AppLog.onLine = { line ->
            mainHandler.post {
                if (!consoleCapturing) return@post
                consoleText.append(line + "\n")
                consoleText.post {
                    val layout = consoleText.layout ?: return@post
                    val contentBottom = layout.getLineTop(consoleText.lineCount)
                    val viewport = consoleText.height - consoleText.paddingTop - consoleText.paddingBottom
                    if (contentBottom > viewport) {
                        consoleText.scrollTo(0, contentBottom - viewport)
                    }
                }
                updateConsoleState()
            }
        }
        AppLog.i(TAG, "console capture started")
        updateConsoleState()
        toast("已开始采集运行日志")
    }

    private fun stopConsoleCapture() {
        if (!consoleCapturing) return
        AppLog.i(TAG, "console capture stopped")
        val text = AppLog.stop()
        consoleCapturing = false
        consoleText.text = if (text.isBlank()) "（本次没有捕获到日志）" else text
        updateConsoleState()

        if (text.isBlank()) {
            toast("没有可复制的日志")
            return
        }
        copyToClipboard(text)
        toast("运行日志已复制")
    }

    private fun updateConsoleState() {
        val lines = AppLog.lineCount()
        consoleState.text = if (consoleCapturing) "采集中 · $lines 行" else "未采集 · $lines 行"
        consoleState.setTextColor(if (consoleCapturing) Ui.BLUE else Ui.TEXT_TERTIARY)
        consoleStartBtn.isEnabled = !consoleCapturing
        consoleCopyBtn.isEnabled = consoleCapturing
        consoleStartBtn.alpha = if (consoleCapturing) 0.38f else 1f
        consoleCopyBtn.alpha = if (consoleCapturing) 1f else 0.38f
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("BANDPILOT 运行日志", text))
    }

    override fun onDestroy() {
        if (consoleCapturing) {
            AppLog.stop()
            consoleCapturing = false
        }
        super.onDestroy()
    }

    // ---------- 显示分区 ----------

    /**
     * 音乐卡片：内容来自系统当前活跃媒体会话；标题右边那个小圆点后面就是当前绑定的应用，
     * 点一下换；最右上角的开关控制整张卡内的内容显不显示。
     *
     * 手机上同一时刻只有一个"正在播放"的会话，通知栏卡片、锁屏、蓝牙按键控制的都是它，
     * 所以默认跟着系统走：换播放器不用改配置。绑定某个 App 后只认它的会话，
     * 它进程被清掉时按播放会把它叫起来。
     */
    private fun buildMusicCard(parent: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = glassCard()
            elevation = dp(8).toFloat()
            clipToOutline = true
        }
        parent.addView(card, match().apply { topMargin = dp(14) })

        musicCardEnabled = prefs.getBoolean(KEY_MUSIC_CARD, true)
        musicFollowSystem = prefs.getBoolean("music_follow", true)
        musicTargetPkg = prefs.getString("music_target", null)
        musicAppPkgs = loadMusicShortlist()
        MediaWatcher.preferredPackage = if (musicFollowSystem) null else musicTargetPkg

        // 标题行：卡名 / · 当前应用（点开换）/ 右上角开关（收起或展开卡内容）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                tick()
                showMusicTargetPicker()
            }
        }
        header.addView(TextView(this).apply {
            text = "音乐卡片"
            textSize = 12f
            setTextColor(Ui.TEXT_HINT)
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        musicAppLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.ACCENT)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(musicAppLabel, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { leftMargin = dp(8) })

        musicSwitch = Switch(this).apply {
            isChecked = musicCardEnabled
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackDrawable = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), solidTrack(Ui.ACCENT))
                addState(intArrayOf(), solidTrack(0x33FFFFFF))
            }
            setOnCheckedChangeListener { _, checked ->
                musicCardEnabled = checked
                prefs.edit().putBoolean(KEY_MUSIC_CARD, checked).apply()
                applyMusicCardState()
                renderMusic(MediaWatcher.now)
                pushMusicToBand()
                tick()
            }
        }
        header.addView(musicSwitch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(10) })
        card.addView(header, match())

        // 内容单独装一层：关掉开关只收起这一层，标题行和开关还在，否则关了就开不回来
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        musicBody = body

        musicMeta = TextView(this).apply {
            text = "检测中"
            textSize = 11f
            setTextColor(Ui.TEXT_TERTIARY)
            letterSpacing = 0.05f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        body.addView(musicMeta, topMargin(dp(10)))

        musicTitle = TextView(this).apply {
            text = "—"
            textSize = 17f
            setTextColor(Ui.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        body.addView(musicTitle, topMargin(dp(6)))

        musicArtist = TextView(this).apply {
            text = ""
            textSize = 12.5f
            setTextColor(Ui.TEXT_TERTIARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        body.addView(musicArtist, topMargin(dp(3)))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        musicPrevBtn = musicChip("上一首") { MediaWatcher.prev() }
        musicPlayBtn = musicChip("播放") {
            // 指定模式且目标没有会话（进程被清掉/没在播）：拉起它
            if (!musicFollowSystem && MediaWatcher.now?.pkg != musicTargetPkg) {
                launchTargetMusic()
            } else {
                MediaWatcher.playPause()
            }
        }
        musicNextBtn = musicChip("下一首") { MediaWatcher.next() }
        row.addView(musicPrevBtn, musicChipParams(dp(8), 1f))
        row.addView(musicPlayBtn, musicChipParams(dp(8), 1.15f))
        row.addView(musicNextBtn, musicChipParams(0, 1f))
        musicControls = row
        body.addView(row, topMargin(dp(12)))

        musicAuthBtn = secondaryButton("开启通知使用权") {
            // 已授权但系统没绑上：直接请系统重挂，不用再跑一遍设置页
            if (MediaWatcher.isGranted(this)) {
                MediaWatcher.forceRebind(this)
                toast("已请求系统重挂通知监听器")
                Handler(Looper.getMainLooper()).postDelayed({
                    MediaWatcher.refresh()
                    renderMusic(MediaWatcher.now)
                }, 1500L)
            } else {
                grantMediaAccess()
            }
        }
        body.addView(musicAuthBtn, topMargin(dp(12)))

        card.addView(body, match())
        applyMusicCardState()
    }

    /** 开关只管内容；卡名、应用名和开关本身留着，避免收起后无处可开 */
    private fun applyMusicCardState() {
        musicBody?.visibility = if (musicCardEnabled) View.VISIBLE else View.GONE
        // 应用名收起时留空占位，开关才不会跟着标题挤到左边
        if (!musicCardEnabled) musicAppLabel?.text = ""
    }

    private fun musicChip(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setTextColor(Ui.TEXT_MAIN)
        background = ripple(glass(12, Ui.GLASS_FILL, Ui.GLASS_STROKE), 12)
        setOnClickListener {
            tick()
            onClick()
        }
    }

    private fun musicChipParams(rightMargin: Int, weight: Float) =
        LinearLayout.LayoutParams(0, dp(40), weight).apply { this.rightMargin = rightMargin }

    private fun renderMusic(n: MediaWatcher.Now?) {
        val granted = MediaWatcher.isGranted(this)
        // 授权为 true 不代表系统真的绑上了：更新/强停后会出现"已允许但没连接"，
        // 这时所有会话都读不到，界面只会像"没在播放"，必须区分开
        val live = MediaWatcher.isLive()
        val targetLabel = musicTargetPkg?.let { appLabelOf(it) }

        // 标题右边：小圆点 + 当前绑定的应用，点一下换
        musicAppLabel?.text = if (!musicCardEnabled) "" else
            "· " + if (musicFollowSystem) "自动" else (targetLabel ?: musicTargetPkg)

        musicAuthBtn?.visibility = if (granted && live) View.GONE else View.VISIBLE
        musicAuthBtn?.text = if (granted) "通知使用权掉线 · 点此重挂" else "开启通知使用权"
        musicControls?.visibility = if (granted && live) View.VISIBLE else View.GONE

        if (!granted) {
            musicMeta?.text = ""
            musicTitle?.text = "未启用"
            musicArtist?.text = ""
            return
        }

        if (!live) {
            musicMeta?.text = ""
            musicTitle?.text = "监听掉线"
            musicArtist?.text = ""
            return
        }

        // 指定 App 模式：目标包名没有会话，就当它"没在跑"
        val targetIdle = !musicFollowSystem && n?.pkg != musicTargetPkg
        if (targetIdle) {
            musicMeta?.text = ""
            musicTitle?.text = "未在播放"
            musicArtist?.text = ""
            musicPlayBtn?.text = "播放"
            musicPrevBtn?.alpha = 0.4f
            musicNextBtn?.alpha = 0.4f
            return
        }

        if (n == null) {
            musicMeta?.text = ""
            musicTitle?.text = "未在播放"
            musicArtist?.text = ""
            musicPlayBtn?.text = "播放"
            musicPrevBtn?.alpha = 0.4f
            musicNextBtn?.alpha = 0.4f
            return
        }
        musicMeta?.text = if (n.playing) "播放中" else "已暂停"
        musicTitle?.text = n.title.ifBlank { "未知曲目" }
        musicArtist?.text = n.artist.ifBlank { n.app }
        musicPlayBtn?.text = if (n.playing) "暂停" else "播放"
        musicPrevBtn?.alpha = if (n.canPrev) 1f else 0.4f
        musicNextBtn?.alpha = if (n.canNext) 1f else 0.4f
    }

    private fun appLabelOf(pkg: String): String =
        launchableApps.firstOrNull { it.packageName == pkg }?.label ?: pkg.substringAfterLast('.')

    /**
     * 筛出能播音乐的应用：声明了 MediaBrowserService / media3 会话服务，
     * 或者注册了媒体按键接收器的。比把上百个应用全列出来好用得多。
     */
    private fun loadMusicApps(): List<AppEntry> {
        val pkgs = LinkedHashSet<String>()
        listOf(
            "android.media.browse.MediaBrowserService",
            "androidx.media3.session.MediaSessionService"
        ).forEach { action ->
            try {
                packageManager.queryIntentServices(Intent(action), 0)
                    .forEach { pkgs.add(it.serviceInfo.packageName) }
            } catch (e: Throwable) {
                // 包可见性受限时忽略
            }
        }
        try {
            packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON), 0)
                .forEach { pkgs.add(it.activityInfo.packageName) }
        } catch (e: Throwable) {
        }
        return pkgs.mapNotNull { p ->
            try {
                val ai = packageManager.getApplicationInfo(p, 0)
                AppEntry(p, packageManager.getApplicationLabel(ai).toString())
            } catch (e: Throwable) {
                null
            }
        }.distinctBy { it.packageName }.sortedBy { it.label }
    }

    /**
     * 音乐卡片能选的应用清单。
     *
     * 之前是每次现算「谁声明了媒体服务」，但那条路只能捞到部分 App（包可见性 + 声明方式各异），
     * 而且顺序按拼音，常用的翻半天。现在改成用户自己维护：第一次用探测结果打底，
     * 之后在「管理应用」里增删，选择器只列这份清单。
     */
    private fun loadMusicShortlist(): MutableList<String> {
        val raw = prefs.getString(KEY_MUSIC_APPS, null) ?: return mutableListOf()
        return parseList(raw)
            .filter { pkg -> launchableApps.any { it.packageName == pkg } }
            .toMutableList()
    }

    private fun saveMusicShortlist() {
        prefs.edit().putString(KEY_MUSIC_APPS, JSONArray(musicAppPkgs).toString()).apply()
    }

    private fun showMusicTargetPicker() {
        val apps = musicAppPkgs.mapNotNull { pkg -> launchableApps.firstOrNull { it.packageName == pkg } }
        var dialog: Dialog? = null
        dialog = showSheet("音乐卡片") { panel ->
            val autoRow = sheetRow("自动", "跟随系统正在播放的应用", musicFollowSystem, null)
            autoRow.setOnClickListener {
                tick()
                musicFollowSystem = true
                musicTargetPkg = null
                persistMusicTarget()
                dialog?.dismiss()
            }
            panel.addView(autoRow, topMargin(dp(10)))

            if (apps.isEmpty()) {
                panel.addView(TextView(this).apply {
                    text = "还没有添加应用"
                    textSize = 12f
                    setTextColor(Ui.TEXT_HINT)
                    setPadding(dp(12), dp(10), 0, dp(2))
                })
            }
            apps.forEach { app ->
                val selected = !musicFollowSystem && musicTargetPkg == app.packageName
                val row = sheetRow(app.label, null, selected, null)
                row.setOnClickListener {
                    tick()
                    musicFollowSystem = false
                    musicTargetPkg = app.packageName
                    persistMusicTarget()
                    dialog?.dismiss()
                }
                panel.addView(row, topMargin(dp(4)))
            }

            panel.addView(TextView(this).apply {
                text = if (apps.isEmpty()) "＋ 添加应用" else "＋ 管理应用"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Ui.ACCENT)
                minHeight = dp(44)
                background = ripple(glass(13, 0x0EFFFFFF, 0x2BFFFFFF), 13)
                setOnClickListener {
                    tick()
                    dialog?.dismiss()
                    showMusicAppManager()
                }
            }, topMargin(dp(10)))
        }
    }

    private fun persistMusicTarget() {
        prefs.edit()
            .putBoolean("music_follow", musicFollowSystem)
            .putString("music_target", musicTargetPkg)
            .apply()
        MediaWatcher.preferredPackage = if (musicFollowSystem) null else musicTargetPkg
        MediaWatcher.refresh()
        renderMusic(MediaWatcher.now)
        pushMusicToBand()
    }

    /** 绑定/开关变了，让服务把新的音乐状态推给手环，不用等手环下次轮询 */
    private fun pushMusicToBand() {
        try {
            startService(
                Intent(this, BridgeService::class.java)
                    .setAction(BridgeService.ACTION_PUSH_MUSIC)
            )
        } catch (e: Throwable) {
            // 服务没起来时忽略：手环下次 get_music 会自己拉
        }
    }

    // ---------- 弹层：统一深色玻璃风格 ----------

    /** 所有选择类弹层都走这个：深色玻璃面板 + 标题 + 自定义内容 */
    private fun showSheet(
        title: String,
        subtitle: String? = null,
        build: (LinearLayout) -> Unit
    ): Dialog {
        val dialog = Dialog(this)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setDimAmount(0.62f)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = glass(24, 0xF00B191F.toInt(), 0x33FFFFFF)
        }
        panel.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Ui.TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        if (!subtitle.isNullOrBlank()) {
            panel.addView(TextView(this).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(Ui.TEXT_HINT)
                setPadding(0, dp(5), 0, 0)
            })
        }
        build(panel)

        dialog.setContentView(panel)
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.9f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
        return dialog
    }

    private fun sheetRow(
        label: String,
        note: String?,
        checked: Boolean,
        onClick: (() -> Unit)?
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = ripple(glass(14, if (checked) 0x14FFFFFF else 0x05FFFFFF, 0), 14)
        }
        if (onClick != null) row.setOnClickListener { onClick() }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Ui.TEXT_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!note.isNullOrBlank()) col.addView(TextView(this).apply {
            text = note
            textSize = 11f
            setTextColor(Ui.TEXT_HINT)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { rightMargin = dp(10) })

        row.addView(checkDot(checked), LinearLayout.LayoutParams(dp(22), dp(22)))
        return row
    }

    private fun checkDot(checked: Boolean): TextView = TextView(this).apply {
        gravity = Gravity.CENTER
        text = if (checked) "✓" else ""
        textSize = 12f
        setTextColor(Ui.ON_DARK)
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (checked) {
                setColor(Ui.ACCENT)
            } else {
                setColor(0x00000000)
                setStroke(dp(1), 0x66FFFFFF)
            }
        }
    }

    private fun styledSearch(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        setSingleLine()
        textSize = 13.5f
        setTextColor(Ui.TEXT_PRIMARY)
        setHintTextColor(Ui.TEXT_HINT)
        setPadding(dp(12), dp(11), dp(12), dp(11))
        background = glass(12, 0x14FFFFFF, 0x2BFFFFFF)
    }

    private fun sheetFooter(
        onCancel: () -> Unit,
        okLabel: String,
        onOk: () -> Unit
    ): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        bar.addView(TextView(this).apply {
            text = "取消"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.GRAY)
            background = ripple(glass(13, 0x0EFFFFFF, 0x2BFFFFFF), 13)
            setOnClickListener {
                tick()
                onCancel()
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(10) })
        bar.addView(TextView(this).apply {
            text = okLabel
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Ui.ON_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = ripple(primaryGradient(), 22)
            setOnClickListener {
                tick()
                onOk()
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1.25f))
        return bar
    }

    /**
     * 通用应用多选：搜索 + 勾选 + 保存。音乐清单和常用应用共用一套。
     * badge 里的包名多显示一行小字提示（比如「可播放」），不影响能否勾选。
     */
    private fun showAppMultiPicker(
        title: String,
        subtitle: String?,
        maxPick: Int,
        preselect: Collection<String>,
        badge: Set<String>,
        onSave: (List<String>) -> Unit
    ) {
        val all = launchableApps.filter { it.packageName != packageName }
        if (all.isEmpty()) {
            toast("没有找到可添加的应用")
            return
        }
        val chosen = LinkedHashSet(preselect)
        var filtered: List<AppEntry> = all
        var dialog: Dialog? = null

        lateinit var adapter: BaseAdapter
        adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): Any = filtered[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val e = filtered[position]
                val row = sheetRow(
                    e.label,
                    if (badge.contains(e.packageName)) "可播放" else null,
                    chosen.contains(e.packageName),
                    null
                )
                row.setOnClickListener {
                    tick()
                    when {
                        chosen.contains(e.packageName) -> chosen.remove(e.packageName)
                        chosen.size >= maxPick -> toast("最多 $maxPick 个，先取消一个")
                        else -> chosen.add(e.packageName)
                    }
                    adapter.notifyDataSetChanged()
                }
                return row
            }
        }

        dialog = showSheet(title, subtitle) { panel ->
            val search = styledSearch("搜索应用名 / 拼音 / 首字母")
            panel.addView(search, topMargin(dp(12)))
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString()?.trim().orEmpty()
                    filtered = if (q.isEmpty()) all else all.filter { matchesApp(it, q) }
                    adapter.notifyDataSetChanged()
                }
            })

            val pickList = ListView(this).apply {
                divider = ColorDrawable(0x10FFFFFF)
                dividerHeight = dp(1)
                setPadding(0, 0, 0, 0)
                clipToPadding = false
            }
            pickList.adapter = adapter
            panel.addView(pickList, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(330)
            ).apply { topMargin = dp(8) })

            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "保存",
                onOk = {
                    onSave(chosen.toList())
                    dialog?.dismiss()
                }
            ))
        }
    }

    private fun showMusicAppManager() {
        val mediaPkgs = try {
            loadMusicApps().map { it.packageName }.toSet()
        } catch (e: Throwable) {
            emptySet<String>()
        }
        showAppMultiPicker(
            "管理音乐应用",
            "最多 8 个",
            8,
            musicAppPkgs,
            mediaPkgs
        ) { picked ->
            musicAppPkgs = picked.toMutableList()
            saveMusicShortlist()
            // 绑定过但被移出清单的，退回自动
            if (!musicFollowSystem && musicTargetPkg != null &&
                !musicAppPkgs.contains(musicTargetPkg)
            ) {
                musicFollowSystem = true
                musicTargetPkg = null
                persistMusicTarget()
            }
            toast("已保存 ${musicAppPkgs.size} 个应用")
        }
    }

    /** 拼音索引缓存：包名 → (全拼, 首字母)，避免每次敲键都重算 */
    private val pinyinCache = HashMap<String, Pair<String, String>>()

    private fun pinyinIndex(app: AppEntry): Pair<String, String> = pinyinCache.getOrPut(app.packageName) {
        try {
            val t = android.icu.text.Transliterator
                .getInstance("Han-Latin; Latin-ASCII; Lower")
            val syllables = t.transliterate(app.label)
                .split(Regex("[^A-Za-z]+"))
                .filter { it.isNotEmpty() }
            Pair(
                syllables.joinToString(""),
                syllables.mapNotNull { it.firstOrNull()?.toString() }.joinToString("")
            )
        } catch (e: Throwable) {
            Pair("", "")
        }
    }

    /** 搜中文、搜拼音全拼、搜首字母、搜包名都能命中 */
    private fun matchesApp(app: AppEntry, q: String): Boolean {
        if (app.label.contains(q, true)) return true
        if (app.packageName.contains(q, true)) return true
        if (Regex("[A-Za-z]").containsMatchIn(q)) {
            val lower = q.lowercase().replace(" ", "")
            val (full, initials) = pinyinIndex(app)
            return full.startsWith(lower) || full.contains(lower) || initials.startsWith(lower)
        }
        return false
    }

    /**
     * 把绑定的应用叫醒并开始播放。先走静默路，失败了才动界面：
     *
     * 1. 静默：给它导出的 MediaButtonReceiver 发一条"媒体播放"按键广播。
     *    系统把进程拉起来、播放器开始播，界面一动不动——这是真正意义上的后台拉起。
     * 2. 兜底：广播没人接（App 没导出接收器、或被杀到 stopped 状态）才拉起界面，
     *    起来后立刻按 HOME 退回桌面，播放留在通知栏，代价是闪一下。
     *
     * 为什么兜底一定要动界面：Activity 一起来就是前台，Android 没有"后台启动界面"这回事，
     * 能被静默唤醒的只有服务和广播接收器。汽水音乐的 PlayerService 又被签名级权限锁着，
     * 所以广播这条路先试、不行才闪屏。
     */
    private fun launchTargetMusic() {
        val pkg = musicTargetPkg ?: return
        musicMeta?.text = "启动中…"
        Thread {
            val ok = MusicLauncher.wake(this, pkg)
            MediaWatcher.refresh()
            val finalNow = MediaWatcher.now
            runOnUiThread {
                if (!ok) toast("没能叫起 ${appLabelOf(pkg)}")
                renderMusic(finalNow)
            }
        }.start()
    }

    /**
     * 开通知使用权：优先用 Shizuku/shell 直接写白名单（用户已经装了就省一次跳转），
     * 没有 shell 通道再跳系统设置让用户手点。
     */
    private fun grantMediaAccess() {
        val id = MediaWatcher.componentId(this)
        if (ShellExecutor.shizukuAlive()) {
            val r = ShellExecutor.exec("cmd notification allow_listener $id")
            if (r.startsWith("ok")) {
                toast("通知使用权已开启")
                mainHandler.postDelayed({
                    MediaWatcher.refresh()
                    renderMusic(MediaWatcher.now)
                }, 800)
                return
            }
            AppLog.w(TAG, "allow_listener 失败: $r")
        }
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            toast("在列表里找到「腕舵 Bridge」并打开")
        } catch (e: Throwable) {
            toast("请到 系统设置 → 通知 → 通知使用权 中开启")
        }
    }

    private fun buildLayoutCard(parent: LinearLayout) {
        // 和「音乐卡片」一样只占一行：卡名在左，单列 / 开关 / 双列 全塞进同一行
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = glassCard()
            elevation = dp(8).toFloat()
            clipToOutline = true
        }
        parent.addView(card, match().apply { topMargin = dp(14) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setMinimumHeight(dp(44))
        }

        row.addView(TextView(this).apply {
            text = "排列布局"
            textSize = 12f
            setTextColor(Ui.TEXT_HINT)
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        labelSingle = TextView(this).apply {
            text = "单列布局"
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(labelSingle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        layoutSwitch = Switch(this).apply {
            isChecked = columns == 2
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                columns = if (checked) 2 else 1
                styleLayoutChoice(checked)
                // 配置回放时不要震动，避免每次打开 App 莫名反馈一下
                if (!applyingConfig) tick()
            }
        }
        row.addView(layoutSwitch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(6); rightMargin = dp(6) })

        labelDouble = TextView(this).apply {
            text = "双列布局"
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(labelDouble, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        card.addView(row, match())
        styleLayoutChoice(columns == 2)
    }

    /**
     * 开关颜色指向当前方案：单列=蓝紫、双列=青绿，轨道与对应标签同色。
     * 不用 trackTintList：系统 track 在 unchecked 态自带 alpha，会把浅色压成深灰，
     * 两档颜色几乎无差别。这里换成自定义纯色 drawable，保证两态都清晰可辨。
     */
    private fun styleLayoutChoice(double: Boolean) {
        val singleColor = 0xFF8FB4FF.toInt()
        val doubleColor = Ui.ACCENT
        val muted = Ui.GRAY
        labelSingle.setTextColor(if (double) muted else singleColor)
        labelDouble.setTextColor(if (double) doubleColor else muted)
        val track = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), solidTrack(doubleColor))
            addState(intArrayOf(), solidTrack(singleColor))
        }
        layoutSwitch.trackDrawable = track
    }

    private fun solidTrack(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(11).toFloat()
        setColor(color)
    }

    // ---------- 手势与分辨率 ----------

    /**
     * 操作方式与两端分辨率。手环尺寸决定手势复刻的归一化基准，换手环时必须能改；
     * 手机尺寸默认实时读 wm size，手动值只在特殊机型上用。
     */
    private fun buildGestureCard(parent: LinearLayout) {
        val card = card(parent, "手势滑动设置")

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        modeRow.addView(TextView(this).apply {
            text = "操作方式"
            textSize = 13f
            setTextColor(Ui.GRAY)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        chipOpSwipe = modeChip("整页滑动")
        chipOpClick = modeChip("方向键")
        chipOpSwipe.setOnClickListener {
            opMode = "gesture"
            styleOpMode()
            tick()
        }
        chipOpClick.setOnClickListener {
            opMode = "click"
            styleOpMode()
            tick()        }
        modeRow.addView(chipOpSwipe)
        modeRow.addView(chipOpClick, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(8) })
        card.addView(modeRow)

        val padRow = sizeRow("手环可触摸区") { padSizeText = it }
        padRow.setOnClickListener {
            editSize("手环可触摸区（宽 × 高）", padW, padTouchH, false) { w, h ->
                if (w in 60..900 && h in 60..900) {
                    padW = w
                    padTouchH = h
                    renderSizes()
                } else {
                    toast("宽高需在 60–900 之间")
                }
            }
        }
        card.addView(padRow)

        val screenRow = sizeRow("手机可操控区") { screenSizeText = it }
        card.addView(screenRow)

        val insRow = sizeRow("内缩（左右 / 上下）") { insetXText = it }
        insRow.setOnClickListener { editInset() }
        card.addView(insRow)

        renderSizes()
        styleOpMode()
    }

    private fun modeChip(label: String) = TextView(this).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(7), dp(14), dp(7))
    }

    private fun styleOpMode() {
        listOf(chipOpSwipe to "gesture", chipOpClick to "click").forEach { (chip, m) ->
            val on = opMode == m
            chip.setTextColor(if (on) 0xFF101614.toInt() else Ui.GRAY)
            chip.background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(if (on) Ui.ACCENT else 0x1AFFFFFF)
                if (!on) setStroke(dp(1), 0x33FFFFFF)
            }
        }
    }

    private fun sizeRow(label: String, bind: (TextView) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setMinimumHeight(dp(46))
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Ui.GRAY)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val value = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFE8F2F7.toInt())
            gravity = Gravity.END
        }
        bind(value)
        row.addView(value)
        return row
    }

    private fun renderSizes() {
        padSizeText.text = "$padW × $padTouchH"
        val (w, h) = GestureTools.screenSize(this)
        // 必须按内存里的 insetX/insetY 算，不能走 GestureTools.usableRect()：
        // 那个读的是 prefs，而改动要等「保存并同步」才写盘，于是改完数字可操控区不动。
        val ix = insetX.coerceIn(0, w / 2 - 1)
        val iy = insetY.coerceIn(0, h / 2 - 1)
        val uw = (w - ix * 2).coerceAtLeast(1)
        val uh = (h - iy * 2).coerceAtLeast(1)
        screenSizeText.text = if (ix == 0 && iy == 0) "$w × $h（全屏）" else "$uw × $uh"
        insetXText.text = "$ix / $iy px"
    }

    private fun editInset() {
        val (sw, sh) = GestureTools.screenSize(this)
        val defX = GestureTools.defaultInsetX(sw)
        showGlassInput(
            "手机可操控区内缩",
            "0 = 用满整块屏幕",
            listOf(
                "左右各内缩（像素）" to insetX.toString(),
                "上下各内缩（像素）" to insetY.toString()
            ),
            null
        ) { v ->
            // 清空输入框按默认值处理，而不是掉成 0（0 是「用满整屏」这个明确选项）
            insetX = (v[0].toIntOrNull() ?: defX).coerceIn(0, sw / 2 - 1)
            insetY = (v[1].toIntOrNull() ?: 0).coerceIn(0, sh / 2 - 1)
            renderSizes()
        }
    }

    private fun editSize(title: String, w: Int, h: Int, allowAuto: Boolean, onOk: (Int, Int) -> Unit) {
        showGlassInput(
            title,
            null,
            listOf(
                "宽（像素）" to (if (w > 0) w.toString() else ""),
                "高（像素）" to (if (h > 0) h.toString() else "")
            ),
            if (allowAuto) "自动" else null
        ) { v ->
            onOk(v[0].toIntOrNull() ?: 0, v[1].toIntOrNull() ?: 0)
        }
    }

    private fun buildStatusCard(parent: LinearLayout) {
        val card = card(parent, "手环状态显示")
        card.addView(chipGrid(STATUS_ITEMS, statusChips, 3), topMargin(dp(12)))
    }

    private fun buildButtonCard(parent: LinearLayout) {
        val card = card(parent, "手环按钮显示")
        card.addView(chipGrid(BUTTON_ITEMS, buttonChips, 3), topMargin(dp(12)))
    }

    private fun chipGrid(items: List<Pair<String, String>>, store: MutableMap<String, TextView>, columns: Int = 2): LinearLayout {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.chunked(columns).forEachIndexed { index, chunk ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEachIndexed { i, (key, label) ->
                val chip = chipView(label)
                store[key] = chip
                chip.setOnClickListener { toggleChip(chip) }
                row.addView(chip, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    rightMargin = if (i < chunk.size - 1) dp(8) else 0
                })
            }
            repeat(columns - chunk.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))
            }
            wrap.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = if (index == 0) 0 else dp(8) })
        }
        return wrap
    }

    private fun chipView(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        minHeight = dp(44)
        isSelected = true
        setTextColor(Ui.TEXT_MAIN)
        background = ripple(chipBackground(true), 14)
        compoundDrawablePadding = dp(7)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCompoundDrawablesWithIntrinsicBounds(dot(true), null, null, null)
    }

    private fun toggleChip(tv: TextView) {
        tv.isSelected = !tv.isSelected
        styleChip(tv)
        tick()
    }

    private fun styleChip(tv: TextView) {
        val selected = tv.isSelected
        tv.background = ripple(chipBackground(selected), 14)
        tv.setTextColor(if (selected) Color.WHITE else Ui.GRAY)
        tv.setCompoundDrawablesWithIntrinsicBounds(dot(selected), null, null, null)
    }

    private fun chipBackground(selected: Boolean): Drawable =
        glass(14,
            if (selected) Ui.CHIP_ON else Ui.CHIP_OFF,
            if (selected) Ui.CHIP_ON_BORDER else Ui.CHIP_OFF_BORDER)

    private fun dot(selected: Boolean): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(if (selected) Ui.ACCENT else Ui.DOT_OFF)
        setSize(dp(7), dp(7))
    }

    // ---------- 保存（底部悬浮条） ----------
    private fun buildSaveButton(parent: ViewGroup) {
        val btn = TextView(this).apply {
            text = "保存并同步到手环"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Ui.ON_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.04f
            minHeight = dp(54)
            background = ripple(primaryGradient(), 26)
            elevation = dp(10).toFloat()
        }
        btn.setOnClickListener {
            saveAndPush()
            btn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        parent.addView(btn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(54)
        ))
    }

    private fun primaryGradient(): Drawable = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0xFF8FE9D8.toInt(), 0xFF8FB4FF.toInt())
    ).apply { cornerRadius = dp(26).toFloat() }

    private fun saveAndPush() {
        val statusJson = JSONArray(statusChips.filter { it.value.isSelected }.keys.toList()).toString()
        // 按钮网格还没建好时（例如从兜底入口触发保存）buttonChips 是空的，
        // 此时保存会写出只剩 wifi/data 的残配置，手环端于是只剩截屏/录屏。
        // 没建好就按全选处理，避免把空配置写进 prefs。
        val selectedButtons = if (buttonChips.isEmpty()) {
            BUTTON_ITEMS.map { it.first }
        } else {
            buttonChips.filter { it.value.isSelected }.keys.toList()
        }
        val buttonsJson = JSONArray(selectedButtons).toString()
        prefs.edit()
            .putInt("columns", columns)
            .putString("op_mode", opMode)
            .putInt("pad_w", padW)
            .putInt("pad_touch_h", padTouchH)
            .putInt("screen_w", 0)
            .putInt("screen_h", 0)
            .putInt("inset_x_v1", insetX)
            .putInt("inset_y_v1", insetY)
            .putString("status", statusJson)
            .putString("buttons", buttonsJson)
            .apply()
        AppLog.i(TAG, "config saved: cols=$columns op=$opMode pad=${padW}x$padTouchH inset=${insetX}x$insetY status=$statusJson buttons=$buttonsJson")
        startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_PUSH_CONFIG))
        toast("已保存并同步")
    }

    // ---------- 配置读取 ----------
    private fun loadConfig() {
        columns = prefs.getInt("columns", 2)
        if (columns !in 1..2) columns = 2
        opMode = prefs.getString("op_mode", "gesture") ?: "gesture"
        if (opMode != "click") opMode = "gesture"
        padW = prefs.getInt("pad_w", 168).coerceIn(60, 900)
        padTouchH = prefs.getInt("pad_touch_h", 240).coerceIn(60, 900)
        val (sw, sh) = GestureTools.screenSize(this)
        insetX = prefs.getInt("inset_x_v1", GestureTools.defaultInsetX(sw)).coerceIn(0, sw / 2 - 1)
        insetY = prefs.getInt("inset_y_v1", 0).coerceIn(0, sh / 2 - 1)
        if (::chipOpSwipe.isInitialized) {
            styleOpMode()
            renderSizes()
        }
        applyingConfig = true
        layoutSwitch.isChecked = columns == 2
        styleLayoutChoice(columns == 2)
        applyingConfig = false

        // 配置只认当前格式：prefs 里没有就全选，不做任何历史值迁移
        val statusSet = prefs.getString("status", null)?.let { parseList(it) }?.toMutableSet()
        statusSet?.add("screen")
        statusSet?.add("wifi")
        statusSet?.add("cellular")

        val buttonSet = prefs.getString("buttons", null)?.let { parseList(it) }?.toMutableSet()
        // 手环端对这三项有兜底，收起它们手环也会画出来，先固定选中保持两端一致
        buttonSet?.add("screen")
        buttonSet?.add("screenshot")
        buttonSet?.add("record")

        statusChips.forEach { (k, chip) ->
            chip.isSelected = statusSet?.contains(k) ?: true
            styleChip(chip)
        }
        buttonChips.forEach { (k, chip) ->
            chip.isSelected = buttonSet?.contains(k) ?: true
            styleChip(chip)
        }
    }

    private fun parseList(raw: String): List<String> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }

    // ---------- 首次引导 ----------
    private fun maybeShowFirstRunGuide() {
        if (prefs.getBoolean(KEY_GUIDE_SHOWN, false)) return
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { dismissGuide() }
        }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = glassCard()
        }
        bubble.addView(TextView(this).apply {
            text = "先连上手环"
            textSize = 15f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, match())
        bubble.addView(TextView(this).apply {
            text = "去连接"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Ui.ON_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minHeight = dp(44)
            background = ripple(primaryGradient(), 12)
            setOnClickListener {
                dismissGuide()
                selectSection(2)
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })
        overlay.addView(bubble, FrameLayout.LayoutParams(dp(232), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(70)
            rightMargin = dp(14)
        })
        guideOverlay = overlay
        rootView.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun dismissGuide() {
        guideOverlay?.let { rootView.removeView(it) }
        guideOverlay = null
        prefs.edit().putBoolean(KEY_GUIDE_SHOWN, true).apply()
    }

    // ---------- 个人设置（手机端） ----------
    /**
     * 手环那块屏放不下条款和公告，所以这些都收到手机端：
     * 公告、版本、作者、源码、反馈、开源许可、条款全文都在这一页。
     */
    private fun buildAboutSection(parent: LinearLayout) {
        val ver = card(parent, "版本")
        // 用户只关心是哪个版本，versionCode 是给排查用的
        ver.addView(infoRow("手机版本", BuildConfig.VERSION_NAME), topMargin(dp(6)))
        // 手环版本是运行时才知道的（手环每条消息里都带 ver），所以这一行要留句柄，收到上报就改文案
        val bandRow = infoRow("手环版本", currentBandVer().ifBlank { "—" })
        bandVerView = bandRow.getChildAt(1) as? TextView
        ver.addView(bandRow, match())
        // 进这一页就探一手：不然冷启动后要等手环自己 ping 才看得到版本
        if (currentBandVer().isBlank()) pingBandVersion()
        // 版本检查结果写回这一行右侧，和下面几行的「›」风格一致
        val updateRow = tapRow("检查更新", "检查 ›") { checkUpdate(manual = true) }
        updateHintView = updateRow.getChildAt(1) as? TextView
        ver.addView(updateRow, match())

        val about = card(parent, "关于")
        about.addView(infoRow("作者", "哈哈宫本武藏*酷安"), topMargin(dp(6)))
        about.addView(tapRow("查看源代码", "GitHub ›") { openRepo() }, match())
        about.addView(tapRow("问题反馈", "邮箱 / QQ 群 ›") { showFeedback() }, match())
        about.addView(tapRow("开放源代码许可", "致谢 ›") { showLicenses() }, match())
        about.addView(tapRow("隐私与免责声明", "查看 ›") { showPrivacyDoc() }, match())

        // 公告放最底下：只在最上面塞版本信息，正文长得能滚，不挤排版
        buildAnnouncementCard(parent)
    }

    /**
     * 更新公告：只放**当前这一版**的说明，内容取 GitHub 上同名 tag 的 Release。
     * 高度上限是屏高 28%，内部自己滚；内容比上限短就贴着内容，不留大片空白。
     * 外层整页也是滚动容器，所以内层要抢走手势，否则一滑就带着整页一起跑。
     */
    private fun buildAnnouncementCard(parent: LinearLayout) {
        val box = card(parent, "更新公告")
        val viewport = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            setOnTouchListener { v, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        viewport.addView(body, match())
        val maxH = (resources.displayMetrics.heightPixels * 0.28f).toInt()
        box.addView(
            viewport,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        )

        renderAnnouncement(body, null, true)
        UpdateChecker.fetchNote(BuildConfig.VERSION_NAME) { note ->
            if (isFinishing || isDestroyed) return@fetchNote
            renderAnnouncement(body, note, false)
            limitAnnouncement(viewport, body, maxH)
        }
    }

    /** note 为空且 loading 为 true 表示还在请求 */
    private fun renderAnnouncement(body: LinearLayout, note: UpdateChecker.Note?, loading: Boolean) {
        body.removeAllViews()
        if (note == null) {
            body.addView(hintText(if (loading) "加载中…" else "这一版没有更新说明"), topMargin(dp(4)))
            return
        }
        body.addView(TextView(this).apply {
            text = if (note.title.contains(note.version)) note.title else "${note.version} · ${note.title}"
            textSize = 13f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        body.addView(TextView(this).apply {
            text = note.body
            textSize = 11.5f
            setTextColor(Ui.TEXT_BODY)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(5), 0, 0)
        })
    }

    /** 只有内容超过屏高 28% 才限高并允许内滚；短的贴着内容走，不留空白 */
    private fun limitAnnouncement(viewport: ScrollView, body: LinearLayout, maxH: Int) {
        body.post {
            if (body.height > maxH) {
                viewport.layoutParams = viewport.layoutParams.apply { height = maxH }
                viewport.requestLayout()
            }
        }
    }

    private fun hintText(s: String): TextView = TextView(this).apply {
        text = s
        textSize = 12f
        setTextColor(Ui.TEXT_HINT)
    }

    private fun infoRow(k: String, v: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(TextView(this).apply {
            text = k
            textSize = 12.5f
            setTextColor(Ui.TEXT_HINT)
            minWidth = dp(72)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply {
            text = v
            textSize = 12.5f
            gravity = Gravity.END
            setTextColor(Ui.TEXT_MAIN)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun tapRow(title: String, hint: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(13))
            setOnClickListener {
                tick()
                onClick()
            }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(Ui.TEXT_MAIN)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = hint
            textSize = 11.5f
            setTextColor(Ui.ACCENT)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }

    // ---------- 版本检查（非强制，两端分开判） ----------
    /**
     * 一次请求同时判两端：手机端比 APK 资产版本，手环端比 RPK 资产版本。
     * 手环版本来自 [BridgeService.bandVer]（手环每条消息都带 ver），拿不到就不对手环下结论。
     *
     * @param manual 手动点「检查更新」时为 true：无论结果如何都给一句 toast。
     * 自动检查只在真有新版、且没被「忽略此版本」时弹一次窗。
     */
    private fun checkUpdate(manual: Boolean) {
        AppLog.i("BandBridge", "checkUpdate manual=$manual current=${BuildConfig.VERSION_NAME}")
        if (manual) {
            updateHintView?.text = "检查中…"
            toast("正在检查更新")
        }
        // 手环版本未知时先探一手：手环回包要几百毫秒，等一拍再下结论，
        // 否则刚启动那几秒永远读到「未知」，手环端的更新就被漏掉。
        pingBandVersion()
        val token = ++updateCheckToken
        val delay = if (currentBandVer().isBlank()) 900L else 0L
        mainHandler.postDelayed({ if (token == updateCheckToken) doUpdateCheck(manual) }, delay)
    }

    /** 主动问一次手环版本：手环收到 ack 会回 diag，1.0.15 起每条消息都带 ver */
    private fun pingBandVersion() {
        try {
            startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_PING_BAND))
        } catch (e: Exception) {
            // 服务没起来就算了：手环自己下一次 ping 也会带版本上来
        }
    }

    private fun doUpdateCheck(manual: Boolean) {
        UpdateChecker.fetch { info ->
            if (info == null) {
                if (manual) {
                    updateHintView?.text = "检查失败 ›"
                    toast("网络不可用，稍后再试")
                }
                return@fetch
            }
            val curPhone = BuildConfig.VERSION_NAME
            val curBand = currentBandVer()
            val phoneNew = info.apkVersion.isNotBlank() && UpdateChecker.isNewer(info.apkVersion, curPhone)
            // 手环版本未知（未连接 / 手环端还是老包）时不判它，避免瞎催
            val bandNew = curBand.isNotBlank() && info.bandVersion.isNotBlank() &&
                UpdateChecker.isNewer(info.bandVersion, curBand)

            updateHintView?.text = when {
                phoneNew && bandNew -> "两端可更新 ›"
                phoneNew -> "手机端可更新 ›"
                bandNew -> "手环端可更新 ›"
                else -> "已是最新 ›"
            }
            if (!phoneNew && !bandNew) {
                if (manual) toast("已是最新：手机 $curPhone，手环 ${curBand.ifBlank { "未知" }}")
                return@fetch
            }
            // 被「忽略此版本」过的，只有出现更高版本才再提
            val askPhone = phoneNew && notIgnored(KEY_SKIP_PHONE, info.apkVersion)
            val askBand = bandNew && notIgnored(KEY_SKIP_BAND, info.bandVersion)
            if (!askPhone && !askBand) {
                if (manual) toast("已忽略该版本，暂无更新版本")
                return@fetch
            }
            showUpdateDialog(info, askPhone, askBand, curPhone, curBand)
        }
    }

    private fun notIgnored(key: String, version: String): Boolean {
        val skipped = prefs.getString(key, "").orEmpty()
        if (skipped.isBlank()) return true
        return UpdateChecker.isNewer(version, skipped)
    }

    /**
     * 手环版本：优先用本次连接上报的值；App 冷启动那几秒 [BridgeService.bandVer] 还是空的，
     * 退回上次上报的缓存 —— 手环换包要过 AstroBox，缓存不会自己变旧。
     */
    private fun currentBandVer(): String {
        val live = cleanVer(BridgeService.bandVer)
        if (live.isNotBlank()) {
            if (prefs.getString(KEY_BAND_VER_CACHE, "") != live) {
                prefs.edit().putString(KEY_BAND_VER_CACHE, live).apply()
            }
            return live
        }
        return prefs.getString(KEY_BAND_VER_CACHE, "").orEmpty()
    }

    /** 版本号只留 1.0.15 这种三段式，手环若多带了后缀也剥掉；剥不出来就原样用 */
    private fun cleanVer(raw: String): String {
        val t = raw.trim()
        if (t.isBlank()) return ""
        return VERSION_TOKEN.find(t)?.groupValues?.get(1) ?: t
    }

    private fun showUpdateDialog(
        info: UpdateChecker.Latest,
        phoneNew: Boolean,
        bandNew: Boolean,
        curPhone: String,
        curBand: String
    ) {
        val notes = UpdateChecker.plainNotes(info.notes)
        val body = buildString {
            if (phoneNew) {
                append("手机端  ")
                append(curPhone)
                append(" → ")
                append(info.apkVersion)
            }
            if (phoneNew && bandNew) append("\n")
            if (bandNew) {
                append("手环端  ")
                append(curBand)
                append(" → ")
                append(info.bandVersion)
                append("（用 AstroBox 安装 rpk）")
            }
            if (notes.isNotBlank()) {
                append("\n\n")
                append(notes)
            }
        }
        val title = when {
            phoneNew && bandNew -> "两端都有新版本"
            phoneNew -> "手机端有新版本 ${info.apkVersion}"
            else -> "手环端有新版本 ${info.bandVersion}"
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (phoneNew) {
            actions += ("更新手机" to {
                prefs.edit().putString(KEY_SKIP_PHONE, info.apkVersion).apply()
                // 直接下 APK；万一资产被删了才退回 Release 页面
                openUrl(info.apkUrl ?: info.pageUrl.ifBlank { "https://github.com/fuchaobing666-cbfu/BandPilot/releases" })
            })
        }
        if (bandNew) {
            actions += ("下载手环包" to {
                prefs.edit().putString(KEY_SKIP_BAND, info.bandVersion).apply()
                openUrl(info.bandUrl ?: info.pageUrl.ifBlank { "https://github.com/fuchaobing666-cbfu/BandPilot/releases" })
            })
        }
        actions += ("忽略此版本" to {
            val e = prefs.edit()
            if (phoneNew) e.putString(KEY_SKIP_PHONE, info.apkVersion)
            if (bandNew) e.putString(KEY_SKIP_BAND, info.bandVersion)
            e.apply()
        })
        showGlassDialog(title, body, actions)
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("没有能打开链接的浏览器")
        }
    }

    private fun openRepo() {
        openUrl("https://github.com/fuchaobing666-cbfu/BandPilot")
    }

    private fun showFeedback() {
        showGlassDialog(
            "问题反馈",
            "邮箱：2160823054@qq.com\nQQ 群：1131041593\n\n反馈时请附上手机型号以及应用日志。",
            listOf(
                "复制邮箱" to { copyToClipboard("2160823054@qq.com") },
                "复制群号" to { copyToClipboard("1131041593") },
                "关闭" to {}
            )
        )
    }

    /**
     * 开源许可是用来道谢和交代借鉴来源的，不是拿来摆资格。
     * 内容分三段：随包分发的开源库 → 随包分发的闭源组件 → 借鉴过的思路。
     */
    private fun showLicenses() {
        showGlassDialog(
            "开放源代码许可",
            "这个应用能跑起来，靠的是下面这些开源项目，感谢它们的作者与社区。\n\n" +
                "Kotlin 标准库 2.1.20\n" +
                "Apache License 2.0 · JetBrains 与 Kotlin 社区\n" +
                "应用本身用 Kotlin 写，运行时依赖它。\n\n" +
                "Shizuku API / Provider 13.1.5\n" +
                "Apache License 2.0 · github.com/RikkaApps/Shizuku\n" +
                "借 shell 身份执行系统命令，音量、亮度、开关这类控制靠它。\n\n" +
                "AndroidX Annotation 1.3.0\n" +
                "Apache License 2.0 · Android Open Source Project\n\n" +
                "JetBrains Annotations 13.0\n" +
                "Apache License 2.0 · JetBrains\n\n" +
                "另外打包了不开源的组件：\n" +
                "小米穿戴 SDK 1.4 — 小米官方组件，负责与手环通信，以 AAR 形式随包提供。" +
                "版权与使用条款归小米，本项目只调用它对外暴露的接口，未改动其实现；" +
                "个人自用，商用请自行从小米官方渠道获取 SDK 与授权。\n\n" +
                "上手阶段参考了 youshen2 的 com.bandbbs.ebook 与 com.bandbbs.ebook-android，手环侧 interconnect 写法和 SDK 调用方式来自这两个项目，一并致谢。\n\n" +
                "手环端是自研的 Vela 快应用，没有打包第三方库；Vela 框架由手环系统自带。",
            listOf("知道了" to {})
        )
    }

    /**
     * 深色玻璃弹窗：系统 AlertDialog 是白底，和整页深色极光放在一起很跳，
     * 所有纯文字提示统一走这里。
     */
    private fun showGlassDialog(
        title: String,
        body: String,
        actions: List<Pair<String, () -> Unit>>
    ) {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0xD905070C.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = dialogCard()
            clipToOutline = true
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, match())

        val bodyScroll = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        bodyScroll.addView(TextView(this).apply {
            text = body
            textSize = 12.5f
            setTextColor(Ui.TEXT_BODY)
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(0, dp(12), 0, dp(4))
        }, match())
        card.addView(bodyScroll, match())
        // 长文案自己滚动，短文案不要撑出空白：量出内容高再决定要不要限高
        bodyScroll.post {
            val content = bodyScroll.getChildAt(0) ?: return@post
            val limit = dp(380)
            if (content.height > limit) {
                bodyScroll.layoutParams = bodyScroll.layoutParams.apply { height = limit }.also {
                    bodyScroll.requestLayout()
                }
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        actions.forEachIndexed { i, (label, action) ->
            val primary = i == 0 && actions.size > 1
            val btn = TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = dp(46)
                if (primary) {
                    setTextColor(Ui.ON_DARK)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    background = ripple(primaryGradient(), 14)
                } else {
                    setTextColor(Ui.TEXT_MAIN)
                    background = ripple(glass(14, Ui.GLASS_FILL, 0x33FFFFFF), 14)
                }
                setOnClickListener {
                    tick()
                    this@MainActivity.rootView.removeView(overlay)
                    action()
                }
            }
            row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = if (i == 0) 0 else dp(8)
            })
        }
        card.addView(row, match())

        overlay.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(18)
            rightMargin = dp(18)
        })
        this@MainActivity.rootView.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    /**
     * 深色玻璃输入弹窗：和 [showGlassDialog] 同一套皮肤，只是中间换成输入框。
     * 之前这几处还用系统 AlertDialog，白底在整页深色里格外跳。
     */
    private fun showGlassInput(
        title: String,
        note: String?,
        fields: List<Pair<String, String>>,
        autoLabel: String?,
        onOk: (List<String>) -> Unit
    ) {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0xD905070C.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = dialogCard()
            clipToOutline = true
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 17f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, match())
        if (!note.isNullOrBlank()) {
            card.addView(TextView(this).apply {
                text = note
                textSize = 11.5f
                setTextColor(Ui.GRAY)
                setLineSpacing(dp(4).toFloat(), 1f)
                setPadding(0, dp(8), 0, 0)
            }, match())
        }

        val inputs = fields.map { (hintText, initial) ->
            EditText(this).apply {
                hint = hintText
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(initial)
                textSize = 14f
                setTextColor(0xFFE8F2F7.toInt())
                setHintTextColor(0x66FFFFFF)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = glass(12, 0x14FFFFFF, 0x33FFFFFF)
            }.also { et ->
                card.addView(et, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) })
            }
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        data class Btn(val label: String, val primary: Boolean, val action: () -> Unit)
        val buttons = mutableListOf(Btn("确定", true) {
            onOk(inputs.map { it.text.toString().trim() })
        })
        if (autoLabel != null) buttons.add(Btn(autoLabel, false) { onOk(inputs.map { "0" }) })
        // 取消永远放最后，且只有「确定」是高亮主按钮
        buttons.add(Btn("取消", false) { })
        buttons.forEachIndexed { i, b ->
            val btn = TextView(this).apply {
                text = b.label
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = dp(46)
                if (b.primary) {
                    setTextColor(Ui.ON_DARK)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    background = ripple(primaryGradient(), 14)
                } else {
                    setTextColor(Ui.TEXT_MAIN)
                    background = ripple(glass(14, Ui.GLASS_FILL, 0x33FFFFFF), 14)
                }
                setOnClickListener {
                    tick()
                    this@MainActivity.rootView.removeView(overlay)
                    b.action()
                }
            }
            row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = if (i == 0) 0 else dp(8)
            })
        }
        card.addView(row, match())

        overlay.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(18)
            rightMargin = dp(18)
        })
        this@MainActivity.rootView.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        // 弹出来直接聚焦第一格，省一次点击；数字键盘跟着起
        inputs.firstOrNull()?.let {
            it.requestFocus()
            it.post {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    /** 只读条款：已经同意过的用户也能随时回来看，不写任何标记 */
    private fun showPrivacyDoc() {
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(0xF205070C.toInt())
            isClickable = true
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            background = dialogCard()
            clipToOutline = true
        }
        card.addView(TextView(this).apply {
            text = "隐私政策与免责声明"
            textSize = 18f
            setTextColor(Ui.TEXT_TITLE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }, match())
        card.addView(TextView(this).apply {
            text = "BandPilot 腕舵 · 更新于 2026-12-05"
            textSize = 11f
            setTextColor(Ui.TEXT_HINT)
            setPadding(0, dp(6), 0, dp(12))
        }, match())
        val body = ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        }
        body.addView(TextView(this).apply {
            text = PRIVACY_TEXT
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(5).toFloat(), 1f)
        }, match())
        card.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        card.addView(TextView(this).apply {
            text = "关闭"
            textSize = 13f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setTextColor(Ui.ON_DARK)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = ripple(primaryGradient(), 16)
            setOnClickListener { this@MainActivity.rootView.removeView(overlay) }
        }, topMargin(dp(14)))

        overlay.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            leftMargin = dp(14)
            rightMargin = dp(14)
            topMargin = dp(56)
            bottomMargin = dp(24)
        })
        this@MainActivity.rootView.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    // ---------- 基础组件 ----------
    private fun card(parent: LinearLayout, title: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = glassCard()
            elevation = dp(8).toFloat()
            clipToOutline = true
        }
        parent.addView(card, match().apply { topMargin = dp(14) })
        card.addView(TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(Ui.TEXT_HINT)
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, match())
        return card
    }

    private fun segmentView(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12.5f
        gravity = Gravity.CENTER
        setPadding(0, dp(11), 0, dp(11))
        setTextColor(Ui.TEXT_MUTED)
        background = ripple(glass(14, Ui.CHIP_OFF, Ui.CHIP_OFF_BORDER), 14)
    }

    private fun styleSegment(tv: TextView, selected: Boolean) {
        tv.background = ripple(
            glass(14,
                if (selected) 0x3D7FE0D0 else Ui.CHIP_OFF,
                if (selected) 0x997FE0D0.toInt() else Ui.CHIP_OFF_BORDER),
            14
        )
        tv.setTextColor(if (selected) Ui.TEXT_MAIN else Ui.GRAY)
        tv.typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
    }

    private fun secondaryButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setTextColor(Ui.TEXT_MAIN)
        background = ripple(glass(14, Ui.GLASS_FILL, 0x33FFFFFF), 14)
        setOnClickListener {
            tick()
            onClick()
        }
    }

    /** 弹窗专用卡片：必须不透底，否则下面的正文会透上来 */
    private fun dialogCard(): Drawable {
        val base = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(0xFF0D181E.toInt())
            setStroke(dp(1), 0x3DFFFFFF)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x1FFFFFFF, 0x00FFFFFF)
        ).apply { cornerRadius = dp(24).toFloat() }
        return LayerDrawable(arrayOf(base, sheen))
    }

    /** 玻璃材质：半透明填充 + 细描边 + 顶部高光 sheen */
    private fun glass(radiusDp: Int, fill: Int, stroke: Int): Drawable {
        val base = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            if (stroke != 0) setStroke(dp(1), stroke)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x1FFFFFFF, 0x00FFFFFF)
        ).apply { cornerRadius = dp(radiusDp).toFloat() }
        return LayerDrawable(arrayOf(base, sheen))
    }

    private fun glassCard(): Drawable {
        val base = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(0x16FFFFFF)
            setStroke(dp(1), 0x2BFFFFFF)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x26FFFFFF, 0x00FFFFFF)
        ).apply { cornerRadius = dp(26).toFloat() }
        return LayerDrawable(arrayOf(base, sheen))
    }

    private fun ripple(content: Drawable, radiusDp: Int): Drawable {
        val mask = GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask)
    }

    private fun match(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun topMargin(px: Int): LinearLayout.LayoutParams = match().apply { topMargin = px }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------- 通讯卡片（手环拨号 / 快捷短信） ----------

    private data class Contact(val name: String, val number: String)

    private var callEnabled = false
    private var callSimMode = "ask"
    private var callSimSubId = -1
    private var callContacts: MutableList<Contact> = mutableListOf()
    private var callPhrases: MutableList<String> = mutableListOf()
    private var callBody: LinearLayout? = null
    private var callHeadLabel: TextView? = null
    private var callSwitch: Switch? = null

    private val defaultPhrases = listOf("在忙，稍后回你", "好的，收到", "快到了", "不方便接电话")

    private fun loadCallContacts(): MutableList<Contact> {
        val out = mutableListOf<Contact>()
        try {
            val arr = JSONArray(prefs.getString("call_phones", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val number = o.optString("number", "").trim()
                if (number.isEmpty()) continue
                val name = o.optString("name", "").trim().ifEmpty { number }
                out.add(Contact(name, number))
            }
        } catch (e: Throwable) {
            AppLog.w(TAG, "load call contacts failed", e)
        }
        return out
    }

    private fun saveCallContacts(list: List<Contact>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("number", it.number)) }
        prefs.edit().putString("call_phones", arr.toString()).apply()
        callContacts = list.toMutableList()
        renderCallCard()
        pushCallCfgToBand()
    }

    private fun loadCallPhrases(): MutableList<String> {
        val out = mutableListOf<String>()
        try {
            val arr = JSONArray(prefs.getString("call_phrases", "null"))
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
        } catch (e: Throwable) {
            // 首次运行：用默认四条
        }
        if (out.isEmpty()) out.addAll(defaultPhrases)
        return out
    }

    private fun saveCallPhrases(list: List<String>) {
        val clean = list.map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_CALL_PHRASES)
        val arr = JSONArray()
        clean.forEach { arr.put(it) }
        prefs.edit().putString("call_phrases", arr.toString()).apply()
        callPhrases = clean.toMutableList()
        renderCallCard()
        pushCallCfgToBand()
    }

    private fun pushCallCfgToBand() {
        try {
            startService(
                Intent(this, BridgeService::class.java)
                    .setAction(BridgeService.ACTION_PUSH_CALLCFG)
            )
        } catch (e: Throwable) {
            AppLog.w(TAG, "push callcfg failed", e)
        }
    }

    /**
     * 通讯卡片。开关只管卡内容；卡名右上角小字显示已配的联系人数，
     * 与音乐卡片同一套排布（开关在标题行右侧，不单独占一行）。
     */
    private fun buildCallCard(parent: LinearLayout) {
        callEnabled = prefs.getBoolean("call_enabled", false)
        callSimMode = prefs.getString("call_sim_mode", "ask") ?: "ask"
        callSimSubId = prefs.getInt("call_sim_sub", -1)
        callContacts = loadCallContacts()
        callPhrases = loadCallPhrases()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = glassCard()
            elevation = dp(8).toFloat()
            clipToOutline = true
        }
        parent.addView(card, match().apply { topMargin = dp(14) })

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "通讯"
            textSize = 12f
            setTextColor(Ui.TEXT_HINT)
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        callHeadLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.ACCENT)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(
            callHeadLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(8) }
        )

        callSwitch = Switch(this).apply {
            isChecked = callEnabled
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackDrawable = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), solidTrack(Ui.ACCENT))
                addState(intArrayOf(), solidTrack(0x33FFFFFF))
            }
            setOnCheckedChangeListener { _, checked ->
                callEnabled = checked
                prefs.edit().putBoolean("call_enabled", checked).apply()
                renderCallCard()
                pushCallCfgToBand()
                tick()
            }
        }
        header.addView(
            callSwitch, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(10) }
        )
        card.addView(header, match())

        callBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(callBody, match())
        renderCallCard()
    }

    private fun renderCallCard() {
        val body = callBody ?: return
        callHeadLabel?.text =
            if (!callEnabled) "" else "· ${callContacts.size} 位 · ${callPhrases.size} 条短语"
        body.visibility = if (callEnabled) View.VISIBLE else View.GONE
        if (!callEnabled) return

        body.removeAllViews()

        val sims = if (TelecomTools.has(this, Manifest.permission.READ_PHONE_STATE)) {
            TelecomTools.sims(this)
        } else {
            emptyList()
        }
        val simText = when {
            !TelecomTools.has(this, Manifest.permission.READ_PHONE_STATE) -> "需要电话权限"
            sims.isEmpty() -> "未检测到 SIM"
            sims.size == 1 -> "单卡 · ${sims.first().label}"
            callSimMode == "ask" -> "双卡 · 每次手环选"
            else -> "双卡 · 固定 " + (sims.firstOrNull { it.subId == callSimSubId }?.label ?: "默认卡")
        }
        body.addView(callRow("SIM 卡", simText) {
            when {
                !TelecomTools.has(this, Manifest.permission.READ_PHONE_STATE) ->
                    requestTelecomPermissions()
                sims.size >= 2 -> showSimModePicker(sims)
                else -> toast("单卡设备不用选，直接走默认卡")
            }
        }, topMargin(dp(10)))

        body.addView(callRow("联系人", "${callContacts.size} / $MAX_CALL_CONTACTS") {
            showCallContacts()
        }, topMargin(dp(10)))

        body.addView(callRow("快捷短语", "${callPhrases.size} / $MAX_CALL_PHRASES") {
            showPhraseEditor()
        }, topMargin(dp(10)))

        val missing = !TelecomTools.canCall(this) || !TelecomTools.canSms(this)
        if (missing) {
            val btn = secondaryButton("开启通话与短信权限") { requestTelecomPermissions() }
            body.addView(btn, topMargin(dp(12)))
        }
    }

    private fun callRow(title: String, value: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = ripple(glass(13, 0x0DFFFFFF, Ui.GLASS_STROKE), 13)
            setOnClickListener {
                tick()
                onClick()
            }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(Ui.TEXT_PRIMARY)
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 12.5f
            setTextColor(Ui.ACCENT)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { leftMargin = dp(8) })
        return row
    }

    private fun requestTelecomPermissions() {
        val list = ArrayList<String>()
        if (!TelecomTools.canCall(this)) list.add(Manifest.permission.CALL_PHONE)
        if (!TelecomTools.canSms(this)) list.add(Manifest.permission.SEND_SMS)
        if (!TelecomTools.has(this, Manifest.permission.READ_PHONE_STATE)) {
            list.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (list.isEmpty()) {
            toast("通话与短信权限都已开启")
            return
        }
        requestPermissions(list.toTypedArray(), 4)
    }

    /** 双卡时的取卡策略：每次问，或固定在某一卡 */
    private fun showSimModePicker(sims: List<TelecomTools.Sim>) {
        var dialog: Dialog? = null
        var mode = if (sims.size >= 2) callSimMode else "ask"
        var sub = callSimSubId
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            box.removeAllViews()
            box.addView(
                sheetRow("每次在手表选", "手环打开通讯页时先问一次", mode == "ask", null).apply {
                    setOnClickListener {
                        tick()
                        mode = "ask"
                        rebuild()
                    }
                }, topMargin(dp(4))
            )
            sims.forEach { s ->
                val note = listOf(s.carrier, "卡${s.slot + 1}").filter { it.isNotEmpty() }
                    .joinToString(" · ")
                box.addView(
                    sheetRow("固定 · ${s.label}", note, mode == "fixed" && sub == s.subId, null)
                        .apply {
                            setOnClickListener {
                                tick()
                                mode = "fixed"
                                sub = s.subId
                                rebuild()
                            }
                        }, topMargin(dp(4))
                )
            }
        }
        rebuild()

        dialog = showSheet(
            "双卡取卡方式"
        ) { panel ->
            panel.addView(box, topMargin(dp(10)))
            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "保存",
                onOk = {
                    callSimMode = mode
                    callSimSubId = if (mode == "fixed") sub else -1
                    prefs.edit()
                        .putString("call_sim_mode", callSimMode)
                        .putInt("call_sim_sub", callSimSubId)
                        .apply()
                    renderCallCard()
                    pushCallCfgToBand()
                    dialog?.dismiss()
                }
            ))
        }
    }

    private fun showCallContacts() {
        var dialog: Dialog? = null

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = callContacts.size
            override fun getItem(position: Int): Any = callContacts[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val c = callContacts[position]
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(9), dp(8), dp(9))
                    background = ripple(glass(14, 0x05FFFFFF, 0), 14)
                }
                val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(this@MainActivity).apply {
                    text = "${position + 1}. ${c.name}"
                    textSize = 13.5f
                    setTextColor(Ui.TEXT_PRIMARY)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                col.addView(TextView(this@MainActivity).apply {
                    text = c.number
                    textSize = 11f
                    setTextColor(Ui.TEXT_HINT)
                })
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(this@MainActivity).apply {
                    text = "移除"
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Ui.TEXT_MUTED)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setOnClickListener {
                        tick()
                        callContacts.removeAt(position)
                        notifyDataSetChanged()
                        renderCallCard()
                    }
                })
                return row
            }
        }

        dialog = showSheet(
            "手环联系人", "最多 $MAX_CALL_CONTACTS 位"
        ) { panel ->
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            bar.addView(secondaryButton("从通讯录导入") {
                dialog?.dismiss()
                showContactPicker()
            }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(8) })
            bar.addView(secondaryButton("手动添加") {
                dialog?.dismiss()
                showManualContact()
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
            panel.addView(bar)

            val list = ListView(this).apply {
                divider = ColorDrawable(0x10FFFFFF)
                dividerHeight = dp(1)
                clipToPadding = false
            }
            list.adapter = adapter
            panel.addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300)
            ).apply { topMargin = dp(10) })

            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "完成",
                onOk = {
                    saveCallContacts(callContacts.toList())
                    dialog?.dismiss()
                }
            ))
        }
    }

    /** 从系统通讯录多选：与音乐应用选择器同一套搜索/勾选逻辑 */
    private fun showContactPicker() {
        if (!TelecomTools.canContacts(this)) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 5)
            toast("允许读取通讯录后，再点一次「从通讯录导入」")
            return
        }
        val all = ContactsRepo.query(this)
        if (all.isEmpty()) {
            toast("通讯录里没有带号码的联系人")
            return
        }
        val chosen = LinkedHashSet<String>()
        var filtered: List<ContactsRepo.Person> = all
        var dialog: Dialog? = null

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): Any = filtered[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val p = filtered[position]
                val key = "${p.name}|${p.number}"
                val row = sheetRow(p.name, p.number, chosen.contains(key), null)
                row.setOnClickListener {
                    tick()
                    if (chosen.contains(key)) {
                        chosen.remove(key)
                    } else {
                        val room = MAX_CALL_CONTACTS - callContacts.size
                        if (chosen.size >= room) {
                            toast("手环最多 $MAX_CALL_CONTACTS 位，先取消一个")
                        } else {
                            chosen.add(key)
                        }
                    }
                    notifyDataSetChanged()
                }
                return row
            }
        }

        dialog = showSheet(
            "导入联系人"
        ) { panel ->
            val search = styledSearch("搜索姓名 / 号码 / 拼音 / 首字母")
            panel.addView(search, topMargin(dp(12)))
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    filtered = ContactsRepo.search(all, s?.toString().orEmpty())
                    adapter.notifyDataSetChanged()
                }
            })
            val list = ListView(this).apply {
                divider = ColorDrawable(0x10FFFFFF)
                dividerHeight = dp(1)
                clipToPadding = false
            }
            list.adapter = adapter
            panel.addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(330)
            ).apply { topMargin = dp(8) })

            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "添加",
                onOk = {
                    val add = chosen.mapNotNull { key ->
                        all.firstOrNull { "${it.name}|${it.number}" == key }
                    }.map { Contact(it.name, it.number) }
                    saveCallContacts((callContacts + add).distinctBy { ContactsRepo.digits(it.number) + it.name }
                        .take(MAX_CALL_CONTACTS))
                    toast("已添加 ${add.size} 位")
                    dialog?.dismiss()
                }
            ))
        }
    }

    private fun showManualContact() {
        var dialog: Dialog? = null
        val name = styledSearch("昵称，例如「老妈」")
        val phone = styledSearch("手机号，例如 13800138000").apply {
            inputType = InputType.TYPE_CLASS_PHONE
        }
        dialog = showSheet("手动添加联系人") { panel ->
            panel.addView(name, topMargin(dp(12)))
            panel.addView(phone, topMargin(dp(8)))
            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "添加",
                onOk = {
                    val num = ContactsRepo.digits(phone.text.toString())
                    val nm = name.text.toString().trim()
                    when {
                        num.length < 3 -> toast("号码太短了")
                        callContacts.size >= MAX_CALL_CONTACTS -> toast("已经满 $MAX_CALL_CONTACTS 位")
                        else -> {
                            saveCallContacts(callContacts + Contact(nm.ifEmpty { num }, num))
                            toast("已添加 ${nm.ifEmpty { num }}")
                            dialog?.dismiss()
                        }
                    }
                }
            ))
        }
    }

    private fun showPhraseEditor() {
        var dialog: Dialog? = null

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = callPhrases.size
            override fun getItem(position: Int): Any = callPhrases[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(8), dp(10))
                    background = ripple(glass(14, 0x05FFFFFF, 0), 14)
                }
                row.addView(TextView(this@MainActivity).apply {
                    text = callPhrases[position]
                    textSize = 13f
                    setTextColor(Ui.TEXT_PRIMARY)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(this@MainActivity).apply {
                    text = "移除"
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(Ui.TEXT_MUTED)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setOnClickListener {
                        tick()
                        callPhrases.removeAt(position)
                        notifyDataSetChanged()
                        renderCallCard()
                    }
                })
                return row
            }
        }

        dialog = showSheet(
            "快捷短语", "最多 $MAX_CALL_PHRASES 条"
        ) { panel ->
            val list = ListView(this).apply {
                divider = ColorDrawable(0x10FFFFFF)
                dividerHeight = dp(1)
                clipToPadding = false
            }
            list.adapter = adapter
            panel.addView(list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)
            ).apply { topMargin = dp(10) })

            val input = styledSearch("输入新短语")
            panel.addView(input, topMargin(dp(10)))

            val addBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            addBar.addView(secondaryButton("加一条") {
                val t = input.text.toString().trim()
                when {
                    t.isEmpty() -> toast("先写一句")
                    callPhrases.size >= MAX_CALL_PHRASES -> toast("最多 $MAX_CALL_PHRASES 条")
                    else -> {
                        callPhrases.add(t)
                        input.setText("")
                        adapter.notifyDataSetChanged()
                        renderCallCard()
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
            panel.addView(addBar)

            panel.addView(sheetFooter(
                onCancel = { dialog?.dismiss() },
                okLabel = "保存",
                onOk = {
                    saveCallPhrases(callPhrases.toList())
                    dialog?.dismiss()
                }
            ))
        }
    }

    // ---------- 状态 ----------
    private fun startBridge() {
        val intent = Intent(this, BridgeService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        AppLog.i(TAG, "bridge service start requested")
        refreshPills()
    }

    private fun refreshPills() {
        // 手环版本跟着一起刷：手环上报后 BridgeService 会发一条空 msg 的 UI 事件
        val bandVer = currentBandVer()
        bandVerView?.text = bandVer.ifBlank { "—" }
        pillService.text = "后台服务 · 运行中"
        stylePill(pillService, 2)

        when {
            ShellExecutor.shizukuReady() -> {
                pillControl.text = "系统控制 · 已开启"
                stylePill(pillControl, 2)
            }
            ShellExecutor.shizukuAlive() -> {
                pillControl.text = "系统控制 · 待开启"
                stylePill(pillControl, 1)
            }
            else -> {
                pillControl.text = "系统控制 · 不可用"
                stylePill(pillControl, 0)
            }
        }

        try {
            com.xiaomi.xms.wearable.Wearable.getNodeApi(this).connectedNodes
                .addOnSuccessListener { nodes ->
                    val online = nodes.firstOrNull() != null
                    pillBand.text = if (online) "手环 · 已连接" else "手环 · 未连接"
                    stylePill(pillBand, if (online) 2 else 0)
                }
                .addOnFailureListener {
                    pillBand.text = "手环 · 未连接"
                    stylePill(pillBand, 0)
                }
        } catch (e: Throwable) {
            pillBand.text = "手环 · 未连接"
            stylePill(pillBand, 0)
        }
    }

    /** level: 2=就绪(青绿) 1=待开启(橙) 0=不可用(灰) */
    private fun stylePill(tv: TextView, level: Int) {
        val (fg, fill, stroke) = when (level) {
            2 -> Triple(0xFFF4FBFF.toInt(), 0x267FE0D0, 0x667FE0D0)
            1 -> Triple(0xFFF4FBFF.toInt(), 0x33E3A94C, 0x99E3A94C.toInt())
            else -> Triple(0xFFA9BCC8.toInt(), 0x12FFFFFF, 0x26FFFFFF)
        }
        tv.setTextColor(fg)
        tv.background = ripple(glass(18, fill, stroke), 18)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 轻震动反馈：弹层里点行、点按钮时统一走这里 */
    private fun tick() {
        runCatching {
            window?.decorView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_SHIZUKU && grantResults.isNotEmpty()) {
            toast(
                when (requestCode) {
                    4 -> if (grantResults.all { it == PackageManager.PERMISSION_GRANTED })
                        "通话与短信权限已开启" else "部分权限未授予，手环发起的通话/短信会失败"
                    5 -> if (grantResults[0] == PackageManager.PERMISSION_GRANTED)
                        "通讯录已可读" else "未授予通讯录权限"
                    else -> "已更新权限"
                }
            )
        }
        renderCallCard()
        refreshPills()
    }

    private fun requestLocationPermissionIfNeeded() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 2)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun requestBluetoothPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 3)
        }
    }

    // ---------- 背景：深色极光渐变 + 柔光光斑 ----------
    private class AuroraView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            paint.shader = LinearGradient(
                0f, 0f, w * 0.6f, h,
                intArrayOf(0xFF05070C.toInt(), 0xFF071620.toInt(), 0xFF0A2430.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)

            paint.shader = RadialGradient(
                w * 0.12f, h * 0.10f, w * 0.95f,
                intArrayOf(0x667FE0D0, 0x2A7FE0D0, 0x007FE0D0),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(w * 0.12f, h * 0.10f, w * 0.95f, paint)

            paint.shader = RadialGradient(
                w * 0.95f, h * 0.55f, w * 0.85f,
                intArrayOf(0x558FB4FF, 0x228FB4FF, 0x008FB4FF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(w * 0.95f, h * 0.55f, w * 0.85f, paint)

            paint.shader = RadialGradient(
                w * 0.15f, h * 0.95f, w * 0.7f,
                intArrayOf(0x3320C9A8, 0x1120C9A8, 0x0020C9A8),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(w * 0.15f, h * 0.95f, w * 0.7f, paint)

            paint.shader = null
        }
    }
}
