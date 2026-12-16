# BandPilot 腕舵

把小米手环 10 Pro 当成手机的副屏和遥控器。

手环侧是 Vela 快应用，手机侧是 Kotlin 前台服务，两端通过小米 `interconnect` 走 BLE 双向通信：手环展示状态、接收操作，手机负责采集数据并执行控制。

- 当前版本：手机 `1.0.19`（versionCode 71）、手环 `1.0.15`（versionCode 54）
- 两端包名统一 `com.example.bandbridge`，签名一致
- 发布页：[Releases](https://github.com/fuchaobing666-cbfu/BandPilot/releases)，最新 `v1.0.19`

## 功能

**状态显示**：电量、屏幕亮灭、媒体音量、铃声音量、亮度、WiFi（SSID / 格数 / dBm）、蜂窝（每张卡的运营商 / 格数 / dBm / 是否数据卡）；手电与热点按钮带开关底色。

**控制**：

| 类别 | 操作 |
|---|---|
| 音量 / 亮度 | 媒体 ±、铃声 ±、亮度 ±（收在卡片二级页） |
| 系统开关 | 飞行模式、WiFi、移动数据、热点、手电、锁屏 / 亮屏 |
| 屏幕工具 | 截屏、录屏（开始 / 停止，手环上显示计时） |
| 应用 | 应用列表、常用应用置顶、直接拉起 |
| 通讯 | 拨号、快捷短信、联系人 |
| 音乐 | 播放 / 暂停、上一首、下一首、唤起播放器 |
| 手势 | 四向滑动、自动循环滑动、触摸区校准 |

**配置**：按钮与状态项的取舍、单列 / 双列布局、操作方式（整页滑动或十字方向键）、手环可触摸区尺寸与手机可操控区内缩，全部在手机上编辑后同步到手环。

**版本与更新**：手机个人页显示两端版本号，检查更新时分别判断手机与手环并说明是哪一端有新版本；页面底部显示当前版本的更新公告。

## 架构

```
手环 quickapp（Vela 快应用，designWidth 168）
  └─ system.interconnect ──BLE── 手机 Bridge App（Kotlin，前台服务）
                                   ├─ StatusCollector   电量/音量/亮度/WiFi/蜂窝/手电采集
                                   ├─ BridgeService     收指令、推状态、执行控制（Shizuku shell + binder）
                                   ├─ MediaWatcher / MusicLauncher  媒体会话与拉起
                                   ├─ GestureTools      坐标化滑动注入与自动循环
                                   ├─ TelecomTools      通话 / 短信 / 联系人
                                   ├─ UpdateChecker     版本检查（手机 / 手环分端）
                                   ├─ AppLog            运行时日志与控制台采集
                                   └─ MainActivity      分区 UI、配置编辑、调试与公告
```

链路以 `ping` / `get_status` 的真实应答判定在线，socket 开关只作诊断。手环页面可见时按需拉取状态（动作后立即补推），退出或息屏后手机侧停止轮询；节点 45 秒没有应答就回收并重连蓝牙。

## 环境要求

- 手机：小米 15S Pro（HyperOS / Android 15），开发者选项与 USB 调试已开，Shizuku 可用（无线调试 shell 身份或 KernelSU root）
- 手环：小米手环 10 Pro，已与小米运动健康配对
- 电脑：Android SDK + JDK 17；手环打包用 AIoT-IDE 或命令行

## 安装

**1. 手机端**

```bash
cd android
gradle assembleRelease        # Gradle 9.5.0 + AGP 8.11.1，版本锁定
adb install -r app/build/outputs/apk/release/app-release.apk
```

首次启动会先出隐私政策与免责声明，同意后才申请权限并启动服务。授权时把 Shizuku、通知使用权、定位、通话、短信、联系人、修改系统设置都给上。

**2. 手环端**

```bash
cd quickapp
npm install
npm run build                 # 产物 quickapp/dist/*.rpk
```

把 rpk push 到手机 `/sdcard/Download/`，用 **AstroBox** 安装（不用 Minstall）。

装之前先断开小米运动健康的设备连接，装完把 AstroBox 从后台划掉——侧载会占用手环的 BLE 通道，不释放会连不上。

**3. 首次连接**

打开手机 App，三个状态胶囊全部变绿后打开手环上的「腕舵」。手环进入即发 `get_config` 拉取配置；节点只在手环打开腕舵时在线。

## 通信协议

| tag | 方向 | 用途 |
|---|---|---|
| `status` | 手机 → 手环 | 电量 / 音量 / 亮度 / WiFi / 屏幕 / 蜂窝 / 手电 |
| `config` | 手机 → 手环 | 按钮、状态项、布局、操作方式、触摸区尺寸、`appVer` |
| `apps` | 手机 → 手环 | 应用列表（常用置顶） |
| `music` | 手机 → 手环 | 音乐会话：标题 / 歌手 / 播放状态 |
| `callcfg` | 手机 → 手环 | SIM、联系人、快捷短语、权限状态 |
| `loop` | 手机 → 手环 | 自动循环滑动：次数 / 时长 / 下次 |
| `record` | 手机 → 手环 | 录屏计时 |
| `ack` | 手机 → 手环 | 命令回执，`ok:<action>=<result>` / `error:<action>-<reason>` |
| `cmd` | 手环 → 手机 | 全部控制命令与查询（`get_status`、`get_config`、`toggle_*`、`swipe`、`launch_app` 等）；`action=diag` 时手环只把内部状态打到手机 logcat，不回包 |

## 目录

| 路径 | 说明 |
|---|---|
| `quickapp/src/` | 手环页面、`interconnect` 封装、图标 |
| `quickapp/tools/` | 图标生成脚本 |
| `android/app/src/` | 手机端 Kotlin 源码、Manifest、res |
| `android/app/libs/` | 本地 AAR 依赖（小米穿戴 SDK 1.4，闭源，版权归小米） |
| `tools/` | 跨端脚本 |
| `docs/` | 部署、仓库规则、工程笔记、迭代记录 |

## 排障

收不到消息按顺序核对：包名 → 签名 → 服务是否常驻 → 运行时权限 → 手环 App 是否已装 → 蓝牙节点是否在线。

链路「看着连着但没反应」时，把手环上打开腕舵、手机蓝牙关一下再打开即可恢复。

```bash
adb logcat -s BandBridge
# 或把落盘日志拉到 logs/
pwsh tools/pull-logs.ps1 -Lines 120
```

细节见 [docs/DEPLOY.md](docs/DEPLOY.md)，平台相关坑见 [docs/工程笔记.md](docs/工程笔记.md)。

## 已知限制

- 控制能力依赖 Shizuku 或 root；无该权限时只能读部分状态。
- 发短信会弹系统确认页，属 HyperOS 厂商侧拦截，应用无法绕过。
- 录屏只录画面，不含声音。
- 音乐卡片只显示当前曲目的标题与歌手，不提供歌词。
- 手环快应用退到后台或页面不可见时手机侧停止推送，回到腕舵才恢复。
- 手环 RPK 侧载期间占用 BLE 通道，装完要把 AstroBox 断开才能连回小米运动健康或腕舵。
- 两端版本需配套：手环包与手机端出自同一轮改动，混装会出现命令无回执。

## 文档

- [docs/DEPLOY.md](docs/DEPLOY.md) — 部署步骤与卡点
- [docs/手机部署教程-小米.md](docs/手机部署教程-小米.md) — 真机部署教程
- [docs/工程笔记.md](docs/工程笔记.md) — 平台限制与踩坑结论
- [docs/CHANGELOG.md](docs/CHANGELOG.md) — 版本记录
- [docs/REPOSITORY-RULES.md](docs/REPOSITORY-RULES.md) — 目录约定与入库边界

## 依赖与致谢

这个项目能用起来，靠的是下面这些人和项目，谢谢他们。

随包分发的开源库：

| 项目 | 许可 | 用在哪 |
|---|---|---|
| [Kotlin 标准库](https://github.com/JetBrains/kotlin) 2.1.20 | Apache-2.0 | 手机端整个用 Kotlin 写，运行时依赖它 |
| [Shizuku](https://github.com/RikkaApps/Shizuku) API / Provider 13.1.5 | Apache-2.0 | 借 shell 身份执行系统命令，音量、亮度、开关类控制靠它 |
| [AndroidX Annotation](https://developer.android.com/jetpack/androidx) 1.3.0 | Apache-2.0 | Shizuku 的传递依赖 |
| [JetBrains Annotations](https://github.com/JetBrains/java-annotations) 13.0 | Apache-2.0 | Kotlin 标准库的传递依赖 |

随包分发但不开源：小米穿戴 SDK 1.4，小米官方组件，负责与手环通信，以 AAR 形式放在 `android/app/libs/`。版权与使用条款归小米，详见下一节。

### 关于小米穿戴 SDK

`android/app/libs/xms-wearable-lib_1.4_release.aar` 是小米的闭源组件，版权属于小米，使用条款以小米官方为准。本项目只调用它对外暴露的接口，没有改动其实现，也不因收录该文件对它主张任何权利。

放在仓库里是为了 clone 下来能直接编译：少了这个 AAR，`assembleRelease` 会直接失败。

**许可边界**：本仓库自身的代码可自由使用，但这个 AAR 不适用本项目的许可。个人学习、自用没问题；商用或对外发布产品，需要自行从小米官方渠道获取 SDK 与授权。

上手阶段参考过的项目：

- [youshen2/com.bandbbs.ebook](https://github.com/youshen2/com.bandbbs.ebook) — 手环侧 `interconnect` 的写法来自这里
- [youshen2/com.bandbbs.ebook-android](https://github.com/youshen2/com.bandbbs.ebook-android) — 手机侧 SDK 调用方式与 AAR 来源
- [Vela 快应用文档](https://iot.mi.com/vela/quickapp/zh/) — 官方文档，大量布局与生命周期结论出自这里

开发期工具链（不打进安装包）：`aiot-toolkit`、`@aiot-toolkit/velasim`、Gradle、Android Gradle Plugin。

手环端是自研的 Vela 快应用，没有打包第三方库；Vela 框架由手环系统自带。

## 反馈

邮箱 `2160823054@qq.com`，QQ 群 `1131041593`。反馈时请附上手机型号以及应用日志。
