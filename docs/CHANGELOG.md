# band-remote — 小米手环 10 Pro ⇄ 手机（状态面板 + 控制）

手环侧 Vela 快应用 ↔ 手机侧 Bridge App，通过小米 `interconnect` 双向通信：
- **手环页面可见时**：进入立即拉一次电量 / 媒体 / 铃声 / 亮度 / WiFi，停留期间每 30s 再拉一次
- **手环页面退出/息屏**：定时器立即清掉，手机侧没有后台轮询，不产生状态包
- **手环 → 手机**：音量 ± / 亮度 ± / 飞行 / 热点 / WiFi / 数据 / 锁亮屏 等控制指令，手机直接执行

## 关于「必须播放音乐才能调音量」

这是手环**原生音乐控制**的限制：它走 `STREAM_MUSIC` + 媒体会话，10 Pro 加了「有媒体播放才允许调」的判断（手环 7 不依赖这个）。

**本 Demo 绕过了这个限制**：手机端 `BridgeService.executeVolume()` 直接调 `AudioManager.setStreamVolume(STREAM_MUSIC, next, FLAG_SHOW_UI)`，不看媒体会话。手环点音量按钮随时可生效。同时额外支持铃声音量（`volume_ring_up/down`）。

## 目录结构

```
band-remote/
├── quickapp/                  # 手环侧 Vela 快应用
│   ├── src/manifest.json      # 包名 com.example.bandbridge，声明 system.interconnect
│   ├── src/pages/index/index.ux   # 状态面板 + 控制按钮
│   ├── src/utils/interconn.js    # interconnect 封装
│   └── src/common/icon.png
└── android/                   # 手机侧 Bridge App
    ├── app/libs/xms-wearable-lib_1.4_release.aar
    └── app/src/main/java/com/example/bandbridge/
        ├── MainActivity.kt    # 启动服务 + 申请权限
        ├── BridgeService.kt   # 收指令 / 推状态 / 执行控制
        └── StatusCollector.kt # 电量/音量/亮度/WiFi 采集
```

## 已查证的技术事实（非猜测）

- 手环侧：`import interconnect from '@system.interconnect'` → `interconnect.instance()` → `conn.send({data, success, fail})` / `conn.onmessage` / `conn.getApkStatus()`
- 手机侧：`Wearable.getMessageApi(ctx)` → `addListener(tag, OnMessageReceivedListener)` → `onMessageReceived(nodeId, byte[])`；`NodeApi.getConnectedNodes()`；`AuthApi.checkPermission/requestPermission`
- **两端包名和签名必须一致**，否则消息静默丢失（最常见坑）
- 手机端 AAR 从 `youshen2/com.bandbbs.ebook-android` 提取，API 用 javap 反编译核实
- 手环侧 API 模式来自 `youshen2/com.bandbbs.ebook`（已跑通的电子书项目）
- 状态推送协议：`{"tag":"status","battery":{...},"volume":{...},"brightness":{...},"wifi":{...},"ts":...}`

## 环境要求

- 电脑：Android SDK + JDK 17
- 手机：小米 15S Pro，USB/无线调试已开，临时 root
- 手环：小米手环 10 Pro，已配对
- 工具：AIoT-IDE（打包 rpk）、adb、Android Studio 或 gradle

## 步骤 1：手机 Bridge App

```bash
cd band-remote/android
./gradlew installDebug
adb shell pm grant com.example.bandbridge android.permission.WRITE_SETTINGS
```

打开 App：
- 点「启动 Bridge 服务」，通知栏出现常驻通知
- 首次会弹定位权限 → **允许**（否则 WiFi 只显示「需定位权限」，看不到 SSID）
- 亮度控制需手动开「修改系统设置」：设置 → 应用 → Band Bridge → 修改系统设置

盯日志：

```bash
adb logcat -s BandBridge
```

## 步骤 2：手环快应用

1. AIoT-IDE 打开 `band-remote/quickapp`
2. `manifest.json` 里 `designWidth: 168`（对应 10 Pro 的 336px 宽屏）
3. 打包 `.rpk`，**签名要和手机 App 一致**
4. 装到手环（二选一）：
   - 表盘自定义工具：设备选「小米手环 10 Pro」→ AuthKey 读取 → 蓝牙一键安装
   - minstall：小米运动健康 → 我的 → 关于 → 连点图标导出日志 → zip 里取 `encryptKey` → 安装 rpk

## 步骤 3：验证

1. 手环打开「腕控 · 手机状态」，应显示四五行进度条和 WiFi
2. 手机 logcat 每 3 秒出现一次推送（成功时静默，失败才打日志）
3. 点手环「音量 +」，logcat 出现：
   ```
   I/BandBridge: volume music 7 -> 8 (max=15)
   I/BandBridge: ack sent: ok:music=8/15
   ```
   **不用播放音乐也能生效** ← 这就是要验证的核心点
4. 点「亮度 +」，出现 `I/BandBridge: brightness 128 -> 153`
5. 手环顶部状态显示 `ok:...` 表示收到回执

## 排查顺序

收不到消息时依次检查：

1. **包名**：手环 manifest `package` == 手机 `PEER_PACKAGE`
2. **签名**：两端签名证书必须相同（最常见静默失败原因）
3. **服务是否运行**：通知栏有没有常驻通知
4. **权限**：logcat 看 `permission DEVICE_MANAGER granted=`
5. **手环 App 是否装上**：手环应用列表找「腕控」
6. **状态显示 `no bridge app`**：说明 `getApkStatus()` 找不到手机 companion
7. **WiFi 显示 `no-permission`**：定位权限没给或位置服务没开

## 已知限制

- **手环快应用退到后台后收不到状态**，本 Demo 设计为打开 App 时显示；页面可见时每 30 秒拉一次，退出即停
- **临时 root 重启后失效**，WRITE_SETTINGS 授权也可能被重置
- **状态轮询间隔**：`index.ux` 里 `setInterval(..., 30000)`，改小更实时、更耗电
- `deviceTypeList: ["band"]` 待真机验证；若打包报错可试 `"watch"`

## 参考来源

- 手环端 interconnect：`https://github.com/youshen2/com.bandbbs.ebook`
- 手机端 SDK/AAR：`https://github.com/youshen2/com.bandbbs.ebook-android`
- Vela 快应用文档：`https://iot.mi.com/vela/quickapp/zh/`
- 双向链路实测：`https://linux.do/t/topic/2297992/4`

## 2026-12-02 修复与玻璃 UI 改版（本机实测）

- **配置下发修复**：此前 `MainActivity` 把勾选存成逗号串，`BridgeService.sendConfig()` 直接 `JSONArray(逗号串)` 抛 `JSONException`，配置从没生效过。现在存 JSON 数组，`readPrefArray()` 兼容旧格式。日志验证：`config sent: cols=3`，无异常。
- **亮度**：HyperOS 里 `WRITE_SETTINGS` appop 为 `ignore`，`Settings.System.canWrite` 为 false。改为 `settings put system screen_brightness_mode 0` + `settings put system screen_brightness N`，走 Shizuku 通道；实测可写并回读成功。
- **飞行模式 + 蓝牙**：`cmd connectivity airplane-mode enable` 会把蓝牙关掉（`curState=OFF`），原代码的 `svc bluetooth enable` 在此机返回 Success 但并不生效。现在开启飞行前若蓝牙是开的，随后循环 `cmd bluetooth_manager enable` 拉回；实测飞行模式下可保持 `curState=On` 超过 12 秒。关闭飞行时按开启前状态恢复 WiFi / 蓝牙。
- **HyperOS 的 `svc` 只剩 power/usb/nfc**：WiFi 改 `cmd wifi set-wifi-enabled enabled|disabled`；移动数据改 Shizuku binder 调 `ITelephony.setDataEnabledForReason`（`cmd phone data` 实测不改状态）。
- **手机端 UI**：极光渐变背景 + 半透明玻璃卡片 + Ripple 高光；所有按钮加 Toast 与带时间戳的状态行；配置推送结果由 `BridgeService` 广播回 `MainActivity`（成功/失败都能看到）。原先 RadioButton/CheckBox 继承黑字导致「手环布局」文字看不清的问题一并修掉。
- **手环端 UI**：玻璃卡片状态块 + 三列/四列按钮（默认三列，14 个按钮一屏放得下）；按钮点击 `prompt.showToast` 反馈，失败类 ack 才弹提示。
- **自检 shell 通道**：输出 `uid=0(root) gid=0(root) context=u:r:ksu:s0` → 本机 Shizuku 是 **KernelSU root 启动**，不是无线调试（无线调试启动时是 shell uid 2000）。
- **产物**：APK `0.3.0`（`android/app/build/outputs/apk/debug/app-debug.apk`）；rpk `0.2.0`（已推送到手机 `/sdcard/Download/bandbridge/com.example.bandbridge.debug.0.2.0.rpk`，手环端需用 AstroBox 重新侧载覆盖）。

## 2026-12-02 第二轮（布局 / 屏幕 / 多卡 / 包体）

- **列数改回 1 / 2 列**：默认两列，手机端选择器改为「两列 / 一列」，旧 3/4 列配置自动回落两列。手环端 `index.ux` 根部换成 `scrollview`，一列放不下时可上下滑。
- **新增手机状态**：
  - `screenOn`：`PowerManager.isInteractive`，手环显示「亮屏 / 息屏」。
  - `cellular`：按 `activeSubscriptionInfoList` 遍历每张卡，输出运营商、`level`(0-4)、`dbm`、该卡数据状态；手环用「卡1 中国广电 · 3/4」两行显示，双卡时显示两行。
  - `READ_PHONE_STATE` 由 Bridge 启动时用 Shizuku 执行 `pm grant` 自动授予（`READ_BASIC_PHONE_STATE` 也在 manifest 声明）。没权限时明确返回 `error:no-permission`，不伪造。
- **锁屏/亮屏合并**：按钮键 `screen`，动作前读当前屏幕状态——亮着就 `input keyevent 223` 锁，息屏就 `224` 亮。旧配置里的 `lock`/`wake` 自动迁移成 `screen`，旧 rpk 的 `lock_screen`/`wake_screen` action 仍兼容。
- **包体**：
  - 移除未真正使用的 `androidx.appcompat`（`ContextCompat` 换成系统 API）。
  - release 开启 R8 + `shrinkResources`，debug 由 3.25 MB 降到 **1.06 MB**，release **157 KB**（`app/build/outputs/apk/release/app-release.apk`，用 debug 证书签名，已实测安装后配置/状态/Shizuku 自检均正常）。
- **耗电**：
  - 状态推送间隔改为自适应：亮屏 3s、息屏 10s；`ACTION_SCREEN_ON/OFF` 广播触发立即补推并重排下一次。
  - 手环离线时直接跳过采样（不再每 3 秒跑电池/Telephony 查询），节点恢复时补推一次。
  - 实测 `dumpsys batterystats`（本机 5399mAh）：整包 3.76mAh，其中前台 2.43mAh/44 分钟（调试截图占用）、后台 0.358mAh。按后台占比估算日常 <1%/天；BLE 射频开销部分记在系统蓝牙 UID，无法完全归到本 App。
- **产物**：APK `0.4.0`（debug + release）；rpk `0.3.0` 已推送 `/sdcard/Download/bandbridge/com.example.bandbridge.debug.0.3.0.rpk`。

## 2026-12-02 图标改版（rpk 0.3.1）

- 保留 108×108 正圆 + 透明四角；去掉原来的近黑底 `#0F1720`。
- 新底为薄荷→天蓝对角渐变（`#A9F2E3 → #8FB4FF`），左上柔光、外圈细高光；表体改深墨绿 `#06222A`、屏幕米白、三格电量条与 WiFi 弧同色，缩到 108 仍清晰。
- 生成脚本与候选：`quickapp/tools/BandIcon.cs`、`quickapp/tools/icon_candidates/`（A 薄荷渐变 / B 深青 / C 藏蓝 / D 暖橙，2×2 预览 `_contact.png`）。
- rpk：`quickapp/dist/com.example.bandbridge.debug.0.3.1.rpk`（28,503 B，已推送手机 `/sdcard/Download/bandbridge/`）。

## 2026-12-02 第三轮（0.4.2 / 0.3.2：按需查询 + 开关修复 + 字号）

- **状态推送改为按需**：删除固定 3s/10s 定时器、60s 观看租约、屏幕亮灭补推；只有手环进入页面发 `get_status` 或点“刷新”时才采样回包，控制动作后补推一次。后台不再产生任何 BLE 状态包。
- **手环 UI 放大**：恢复旧版可读性（label 11 / value 12 / brand 15 / btn 13 / bar 6），状态 tile 两列 48%、单列 100%、WiFi 整行；应用列表页字号/行高同步放大；页面保留 scrollview。
- **媒体/铃声统一百分比**：不再显示 0/150 与 0/15，两个都输出 `Math.round(value*100/max)+'%'`，铃声保留 静音/振动 后缀。
- **WiFi 状态**：连接判断改用 `ConnectivityManager` + `NetworkCapabilities.TRANSPORT_WIFI`（不再用被脱敏的 networkId）；SSID 为空时用 `cmd wifi status` 兜底；信号 `calculateSignalLevel(rssi,5)` 输出 0-4，UI 用 `on/connected` 区分已关闭/未连接/已连接。
- **移动数据**：匹配真机四参 `ITelephony.setDataEnabledForReason(subId, reason=0, enable, package)`；实测手环命令路径 setDataEnabled via binder ok sub=1 target=false/true，mDataConnectionState 2→0→2，直接用 adb 广播调 debug 入口验证通过。
- **热点**：HyperOS 实际是 `ITetheringConnector`，start 传 `TetheringRequestParcel`、stop 传 type=1，动态 Proxy 实现 `IIntResultListener`；状态读 `dumpsys tethering`。实测开：hotspot -> true、关：hotspot -> false，不再跳设置页。关闭是异步的，改为最多 5s 轮询，避免误报 need-permission。
- **调试入口**：src/debug 增加 `DebugCmdReceiver`（仅 debug 包含，release 已确认无该组件），用 `am broadcast -n com.example.bandbridge/.DebugCmdReceiver` 验证，不进入正式包。
- **产物**：APK 0.4.2 / versionCode 6（159,336 B，已安装）；rpk 0.3.2（28,605 B，已推送手机 /sdcard/Download/bandbridge/，0.3.1 已删）。
- **开源参考**：Shizuku（RikkaApps/Shizuku）提供 system_server binder 通道；Tetherbug（github.com/xav-ie/Tetherbug）用 Shizuku 无 root 开关热点，验证同类路径可行。


## 2026-12-02 第三轮补充（0.3.3：前台 30s 轮询）

- 手环页 onShow 进入立即 get_status，之后每 30s 请求一次；onHide 立即 clearInterval，服务端仍无定时器，退出/被杀后零状态包。
- 选择 30s 而不是 3s/10s：状态字段（电量、音量、WiFi、热点）大多变化慢；BLE 每次传输都会唤醒射频，30s 是“可见时够及时、又比 3s 少 10 倍包量”的折中。官方 Wear OS 也明确不建议高频周期 ping，优先传状态变化。
- 动作后仍立即补推，所以调音量/亮度/开关不需要等 30s。
- rpk 0.3.3（28,701 B）已推手机；0.3.2 已删。

## 2026-12-02 第四轮（0.4.4 / 0.3.4：可见 30s 轮询 + 热点方向 + 应用名 + 大字号）

- **状态推送最终形态**：手环 `onShow` 立即 `ping` + `get_status`，停留期间 30s 一次；`onHide`/`onDestroy` 清定时器。手机服务端无 `watchRunnable`/`watchUntil`/`screenReceiver`，后台零状态包。代价是页面一直停留时电量/屏幕最多 30s 才跳变，点“刷新”或重进立即更新。
- **链路健康检查**：手环 `onShow` 先显示“连接中”；4s 内没有 `status`/`pong`/任意 ack 就置为 `close`（显示“已断开”），不再用 `getApkStatus()` 直接当“已连接”。控制命令 15s 看门狗，慢命令先回 `airplane:working`/`data:working`/`hotspot:working`。
- **飞行模式**：`cmd connectivity airplane-mode enable` 后无条件 `cmd bluetooth_manager disable` → 等 1.6s → `enable`（最多 3 次）→ 再等 2.5s，不再依赖 `BluetoothAdapter.isEnabled`（飞行模式下可能仍为 true）。实测 16:32:39 开启飞行，16:33:00 手环重新 `get_status`，ACL BR/EDR:Y，链路恢复。
- **热点根因**：Android 17 的 `TETHERING_WIFI` 常量是 **0**，不是 1；旧代码用 1 调 `startTethering` 实际失败。另 `dumpsys tethering` 的 `Upstream wanted:true` 会被 USB 网络共享污染。现在：
  - `Builder(0)` + `setSoftApConfiguration(当前配置，经 Shizuku 读 IWifiManager)`；
  - `stopTethering(type=0)`；
  - 状态读 `dumpsys wifi | grep -m1 'Wifi Soft AP state is'`，读不到才退回 `ap0 - TetheredState`；
  - 16:31:21 实测 `hotspot -> true` / `ok:hotspot=on`，16:31:27 `hotspot -> false` / `ok:hotspot=off`，全程直开直关、不跳设置页。
- **应用列表**：手机端改用 `ApplicationInfo` + `getApplicationLabel`，过滤包名/`com.` 前缀；手环页 `item in apps`，去掉字母头像，改 14px 彩色圆点，名称 14px。16:32:22 实测前 8 个标签：`123云盘|172号卡|4399游戏盒|58同城|阿里巴巴|阿里云盘|爱回收|爱加速`，不再是一串包名/编号。
- **WiFi 判定**：不再只信 `ConnectivityManager.activeNetwork`（手机同时连 WiFi 和蜂窝、默认网络是蜂窝时会误判“未连接”）；WiFi 开启时执行 `cmd wifi status`，以 `Wifi is connected to "SSID"` 为准，RSSI 只在 WifiInfo 行取。
- **UI 放大**：状态 tile 改成上下两行（label 12 / value 15 / bar 8px），tile 44px、celltile 58px；按钮 15px；brand 17；应用页 header 32、名称 14、圆点 14、行高 40。媒体/铃声/亮度全部百分比，不再出现 0/150、0/15 两个分母。
- **版本/产物**：APK `0.4.4 / versionCode 8`（release 已 `adb install -r`）；rpk `0.3.4 / versionCode 7`（29,280 B，已推手机 `/sdcard/Download/bandbridge/`，AstroBox 安装任务 0%→100%）。
- **注意**：手环实际是否已加载 0.3.4，以打开「腕控」后顶部/字号和 30s 轮询为准；旧 0.3.x 会继续显示 `媒体 0/150`，这不是源码问题。

## 2026-12-02 第五轮（0.4.5 / 0.3.6：常用应用 + 手机端分区 + 飞行数据）

- **手机端不再是一条长信息流**：顶部拆成「控制 / 显示 / 维护」三块，各自只显示相关卡片；控制页是常用应用 + 手环按钮，显示页是布局 + 状态项，维护页是权限/自检。切换时回到页首，不再需要一直往下滑。
- **常用应用前 10**：手机端新增「常用应用 · 手环前 10」卡片和编辑弹窗，最多选 10 个，按选择顺序保存在 `band_cfg.favorite_apps`；手环请求应用列表时，手机端把常用应用排到最前，其余仍按中文名称排序。保存后立即发 `ACTION_PUSH_APPS`，不用等下一次重进。
- **手机端按钮/状态项改三列**：只压缩手机端编辑器的高度，手环字号不变；按钮 13 项从 7 行降到 5 行，状态 7 项从 4 行降到 3 行。
- **飞行模式下的移动数据**：`StatusCollector.isDataEnabled()` 先判断 `AIRPLANE_MODE_ON`，飞行模式开启直接返回 false，不再沿用飞行前的 `TelephonyManager.isDataEnabled` 缓存；手环会显示“数据关”，点数据按钮仍返回 `data:airplane-on`。
- **应用名称显示修复**：`apps.ux` 名称改为外层 `div` 占剩余宽度 + `text` 100% 宽、显式颜色，并加 `tid="package"`；同时保留 `app.name -> app.package -> 未命名` 回退。0.3.6 实测应用页圆形和点击正常、名称可显示。
- **产物**：APK `0.4.5 / versionCode 9`（release 已安装）；rpk `0.3.6 / versionCode 9`（29,418 B，已推手机 `/sdcard/Download/bandbridge/`，需 AstroBox 手动侧载）。

## 2026-12-02 第六轮（0.4.6 / 0.3.7：手电筒状态）

- **手电开关能开能关，但按钮不亮**：根因不在 `setTorchMode`，而是状态取值不可靠。`CameraManager` 没有公开 `getTorchMode()`，旧代码只靠 `PhoneState.torchOn` + `TorchCallback`，HyperOS 多摄/回调时序下会把状态覆盖成 false。
- **手机端改为读相机服务真实状态**：`StatusCollector.readTorchState()` 执行 `dumpsys media.camera | grep 'Torch for camera id' | head -n 1`（该输出是**新到旧**，必须 `head` 不是 `tail`），解析最后一条 `turned on/off`；读不到才退回 `PhoneState.torchOn`。
- **动作后短保护**：`PhoneState.torchUpdatedAt` 记录最近一次手电动作，1.5s 内状态直接采用动作结果，避免相机服务日志尚未落盘时把刚开的手电读成关；`toggle_torch` 的 `pushStatus` 延后 300ms。
- **手环端乐观更新**：`onAck` 收到 `ok:torch=on/off` 立即改 `this.torch`，不再只等 status 包；按钮打开色从 0.30 提到 0.45，字号未动。
- **实测**：状态自检 JSON 已包含 `torch:false`；`dumpsys` 解析返回 `Torch for camera id 0 turned off`，手机日志 `push status torch=false`。手电打开路径已有历史日志 `torch -> true` + `ok:torch=on`，状态包现在会跟随真实值。
- **产物**：APK `0.4.6 / versionCode 10`（release 已 `adb install -r` 并启动）；rpk `0.3.7 / versionCode 10`（29,434 B，已推手机 `/sdcard/Download/bandbridge/`，需 AstroBox 手动侧载）。

## 2026-12-02 第七轮（0.4.7 / versionCode 11：运行时日志控制台）

- 维护页新增「运行时日志」卡片：固定 200dp 等宽日志窗口 + 状态行 +「开始采集」「结束并复制」两个按钮；状态显示 `○ 未采集 · N 行` / `● 采集中 · N 行`。
- 新增 `AppLog.kt` 内存环形缓冲（最多 800 行、`@Volatile capturing`、`onLine` 实时回调）；`start()` 清空并开始，`stop()` 返回全文并关闭。现有 4 个 Kotlin 文件里的 85 处 `Log.*` 全部改为 `AppLog.*`，日志仍同时写入 logcat。
- 维护页点击「开始采集」会清空旧缓冲并实时追加；「结束并复制」停止采集，把全文写入 `ClipboardManager.setPrimaryClip(ClipData.newPlainText("腕控运行日志", text))`，提示“运行日志已复制”。离开 Activity 或 Activity 重建会自动停止上一次采集。
- 实测：初始 `未采集 · 0 行`；开始后 `采集中 · 31 行`（进程刚启动状态日志较多），自检后 45~98 行；结束后 `未采集 · 46 行`，底部反馈“运行日志已复制 · 98 行”。控制台窗口可滚动、可选择文字，不混入控制/显示页。
- **边界**：只采集本 App 自身日志，不用 `READ_LOGS`/Shizuku，也不包含系统其他进程；适合调试 Bridge/状态链路，不适合抓第三方应用崩溃。
- 产物：APK `0.4.7 / versionCode 11`（168,248 B，release 已 `adb install -r` 并启动）；手环端无 UI 改动，仍为 `0.3.7 / versionCode 10`，rpk 已在手机下载目录待侧载。

## 2026-12-02 第八轮（0.4.8 / 0.3.8：截屏 + 录屏 + 手环超级岛状态）

- **截屏**：手环新增「截屏」按钮，手机端 `ScreenTools.screenshot()` 走 Shizuku shell 的 `screencap -p`，保存到 `/sdcard/Pictures/Screenshots/BandBridge_<时间>.png`；回执 `ok:screenshot=...`。
- **录屏**：手环新增「录屏/停止录屏」按钮，手机端 `ScreenTools.startRecording()` 用 `screenrecord --time-limit 1800 --bit-rate 12M` 后台录制到 `/sdcard/Movies/BandBridge/`；停止用 `kill -2 PID`，让 `screenrecord` 正常写完整 MP4。录制期间 `BridgeService` 每秒推轻量 `record` 包，不每秒全量采集状态。
- **超级岛**：手环顶栏上方新增黑色胶囊状态条（红点 + “录屏中” + 计时 + 停止），点击胶囊直接停止；录屏按钮同步变红并显示“停止录屏”。这是手环内的仿超级岛，不是 HyperOS 手机系统状态栏的超级岛。
- **兼容迁移**：手机端旧配置自动补入 `screenshot` / `record` 按钮并推送；手环端 `onConfig` 也兜底补按钮，旧配置升级后不用重新编辑。
- **手机端维护页**新增「屏幕工具」卡片，方便不带手环时验收截屏/录屏，状态每秒刷新（未录制/录屏中 00:12）。
- **实测**：手机端截屏生成 `1440×3200` PNG；录屏生成 `1440×3200` MP4，约 11 秒 / 1.3 MB，ffprobe 可读；停止后 `screenrecord` 进程消失；手环端 0.3.8 rpk 已构建并推到手机下载目录，待 AstroBox 侧载。
- **限制**：`screenrecord` 只录画面，不录声音；需要 Shizuku 或 root shell；到 1800 秒上限或进程退出时，服务端每 10 秒检查并自动把状态改回未录制。
- **产物**：APK `0.4.8 / versionCode 12`（171,724 B，已 `adb install -r` 并启动）；rpk `0.3.8 / versionCode 11`（30,491 B，已推 `/sdcard/Download/bandbridge/`，需手动侧载）。


## 第九轮（0.4.9 / 0.3.9）：WiFi/蜂窝数据合并进状态卡

用户要求：不要单独的 WiFi/移动数据按钮，直接把开关合并进「WiFi 状态」和「移动信号」两张状态卡；「移动信号」改名为「蜂窝数据」。

实现：
- 手环 `index.ux`：`WiFi` 状态卡 `onclick="cmdWifi"`，`蜂窝数据` 卡 `onclick="cmdData"`，点击整卡直开直关；删除 `grid` 里的独立 `WiFi` / `数据` 按钮。
- `DEFAULT_BUTTONS` 移除 `wifi`、`data`；手机 `BUTTON_ITEMS` 同步移除；`STATUS_ITEMS` 的 `cellular` 标签改为「蜂窝数据」。
- 老配置迁移：手机 `loadConfig` 给旧 `status` 补 `wifi/cellular/screen`，从旧 `buttons` 移除 `wifi/data`，写回并推送；手环 `onConfig` 继续补 `screenshot/record`。

构建 / 验证：
- APK `app-release.apk` 171,944 B，`versionName=0.4.9`、`versionCode=13`，18:43 安装并启动。
- rpk `com.example.bandbridge.debug.0.3.9.rpk` 30,419 B，18:35 构建，已推 `/sdcard/Download/bandbridge/`，待 AstroBox 侧载。
- 兼容处理：`buttons` 配置仍保留 `wifi`、`data` 两个键给旧版手环用，新模板不渲染；旧包不会因为升级手机端而丢掉这两个开关。
- 手机控制页按钮列表已无 WiFi/数据：媒体/铃声/亮度/飞行/手电/热点/锁亮屏/截屏/录屏/应用；显示页状态项为「电量 / 媒体音量 / 铃声音量 / 亮度 / WiFi 状态 / 屏幕状态 / 蜂窝数据」。
- 手环状态卡点击与录屏胶囊仍待在真机手环上验收（rpk 未侧载）。


## 第十轮（0.5.0 / 14）：录屏改用小米系统录屏器

用户提出“录屏不是可以通过调用系统的那个方案吗，尝试一下”。

实测结论：可以直接通过 Shizuku shell 拉起 `com.miui.screenrecorder` 的 `RecorderService`，不需要 App 自己申请 MediaProjection，也不会每次弹授权框；系统录屏器会建立 MediaProjection、生成带 AAC 音轨的 MP4，并显示它自己的顶部悬浮胶囊（`StableScreenRecorderCore`，382×175）。

命令：
- 开始：`am start-foreground-service -n com.miui.screenrecorder/.service.RecorderService -a miui.intent.screenrecorder.RECORDER_SERVICE --ez is_start_immediately true`
- 停止：`am stopservice -n com.miui.screenrecorder/.service.RecorderService`
- 状态：`dumpsys media_projection | grep -q 'packageName: com.miui.screenrecorder'`
- 输出：`/sdcard/DCIM/ScreenRecorder/Screenrecorder-<时间>.mp4`

代码改动：
- `ScreenTools.kt` 删除 `screenrecord` 进程/PID 方案，改为启动/停止系统录屏服务；`isAlive()` 改查 MediaProjection；`recordPath` 取系统录屏目录最新文件。
- 保留 `ACTION_RECORD_TOGGLE` / `record_*` 协议，手环 UI 不用改。

实测：
- 系统录屏服务启动成功，`dumpsys media_projection` 显示 `packageName: com.miui.screenrecorder`，录制 6.4 秒生成 `sysrec_test.mp4`，4,820,178 B；`ffprobe` 显示 HEVC 1440×3200 + AAC 44.1kHz 单声道，确认有音轨。
- `am stopservice` 后 MediaProjection 归零，MP4 可正常读取；系统录屏器自身有顶部悬浮胶囊窗口，不需要手环端再额外做手机端胶囊。
- 手机端 0.5.0 / versionCode 14，171,908 B，19:03 安装；手环端 0.3.9 rpk 不变。

注意：
- 系统录屏的声音来源跟随系统录屏器设置（麦克风/内录/无），不是 App 强制指定；测试音轨为静音是环境无声，不代表没有音频轨。
- 手环端仍保留页面内胶囊计时和停止入口；系统录屏器的手机顶部胶囊由系统自己显示。


## 第十一轮（0.5.1 / 0.3.10）：去掉维护页屏幕工具，手环操作后 5 秒拉配置

用户要求：
- 手机端「维护」页不再放「截屏」「开始录屏」入口，屏幕操作统一走手环。
- 手环操作后 5 秒主动向手机拉一次 `get_config`，不要等页面 30 秒轮询。

实现：
- `MainActivity.kt` 删除 `buildScreenToolsCard`、`updateScreenToolCard`、`screenToolTick` 以及维护页调用；维护页只保留「连接与权限」「运行时日志」。
- `index.ux` 新增 `configTimer`、`scheduleConfigPull()`、`clearConfigTimer()`；`send()` 末尾统一安排 5 秒后 `get_config` 一次，连续操作会重新计时；`onHide/onDestroy` 清理定时器。
- 手环端 0.3.10 / versionCode 13；手机端 0.5.1 / versionCode 15。

验证：
- 手机端 0.5.1 已安装（19:14:48）；维护页 UI dump 只剩「连接与权限 / 运行时日志」，没有「屏幕工具」。
- 0.3.10 rpk 已推 `/sdcard/Download/bandbridge/`；编译产物中确认 `configTimer` 与 `5000ms` 逻辑存在，待侧载后真机验证。


## 第十二轮（0.6.0 / 0.4.0）：信号显示 dBm + 手环四向滑动

用户要求：
- 蜂窝数据卡在 `3/4` 后补上实际 dBm，别再只看厂商满格图标。
- 手环远程操控手机上下左右滑动，做成一个开关；打开后整体变成十字箭头。

实现：
- `index.ux` 的 `sim1/sim2` 在 `level/4` 后追加 `dbm`，格式为 `卡1 广电 · 3/4 · -105dBm`；`-999` 时不显示。
- 新增 `GestureTools.kt`：
  - `input swipe` 注入当前前台应用；
  - 屏幕尺寸从 `wm size` 取当前 size（30 秒缓存），不写死 1440×3200；
  - 纵向 78%→28%，横向 82%→18%，320ms；
  - 息屏返回 `error:screen-off`，锁屏返回 `error:locked`；服务端 260ms 内只认一次。
- `BridgeService.kt` 新增 `swipe` 命令，读取 `dir=up/down/left/right`。
- 手环 UI 新增 `gesture` 按钮“手势”；点击后隐藏状态卡和普通按钮，只显示 3×3 十字箭头面板（↑ / ← 退出 → / ↓），再点“关闭/退出”返回。
- 手环 `swipeGesture` 350ms 防连点；发送 `swipe` 后仍走 5 秒 `get_config`。
- 手机配置新增 `gesture` 按钮；旧配置用 `gesture_migrated` 标记只迁移一次，用户主动关掉后不会重开。

版本：
- 手机 0.6.0 / versionCode 16，release APK 175,808 B，22:00:02 构建。
- 手环 0.4.0 / versionCode 14，rpk 32,020 B，21:59:50 构建。
- 手机未连接，两个包均未安装/推送到手机；明天实测。

注意：
- 这是手动四向滑动，不做无人值守的循环连刷；自动连刷容易被抖音风控，不建议默认做。
- 系统注入需要屏幕亮着且已解锁；否则会明确回 `screen-off` / `locked`。

## 第十三轮（0.6.1 / 0.4.2）：循环滑动方案 + 手环全屏滑动判断

用户要求：
- 十字面板右上角加“设置”，可自行配置循环方案，例如一直下滑，触发间隔随机。
- 手环端 0.4.1 实测十字面板挤压严重，方向键/退出/hint 全挤在一行。
- 手环点击目标太小，改为直接在手环屏幕上滑动判断；UI 尽量简约。
- AstroBox 侧载必须用户手动操作，代码侧只负责构建和把 rpk 放到手机下载目录。

根因：
- `.gpad` 没有 `flex-direction: column`，Vela 的 div 默认 row，导致 header、三行方向键和 hint 横向挤在一行。

实现：
- `.gpad` 改为 column，新增 `.gcol` 包裹十字/设置内容。
- 移除方向键 click 逻辑；主面板改为一个 116px 高的滑动触控区，`ontouchstart/ontouchend` 判断位移：
  - 上滑→`up`，下滑→`down`，左滑→`left`，右滑→`right`；位移小于 24 视为误触。
  - 触控区只显示静态箭头和“上下滑翻页 · 左右滑切换”，不承担点击。
- 保留右上角“设置/关闭”和“返回/关闭”，设置面板内保留方向四选一、最短/最长随机间隔、次数（无限/5/10/20/30/50/100）、开始/停止。
- `send()` 透传 `minSec/maxSec/count`；`loop_start` 参数完整送达手机。
- `BridgeService.kt`：
  - `startAutoLoop` 在 `low..high` 秒随机间隔执行 `GestureTools.swipe`；
  - `count=0` 无限，有限次数完成置 `loopDone`；
  - 息屏/锁屏/触发过快时记录 `loopError` 并停止；
  - 旧线程 `finally` 只在 `loopThread === currentThread()` 时改状态，避免重启时旧线程把新循环停掉。
- 打开手势面板时请求 `loop_status` 取回手机侧真实循环状态；`ok:loop=status` 不再覆盖底部提示。

版本：
- 手机 0.6.1 / versionCode 17，APK 177,012 B；已覆盖安装到 `25042PN24C`。
- 手环 0.4.2 / versionCode 16，rpk 35,387 B；已放手机 `/sdcard/Download/band_remote_0.4.2.rpk`，待用户手动 AstroBox 侧载。
- 手环 0.4.1 由用户手动侧载后确认了挤压问题；0.4.2 修复布局并改为滑动判断，待复测。

注意：
- 循环在手机侧线程执行，手环退出页面不会停止；手机息屏/锁屏会中止。
- 循环次数和间隔可改，但修改后需要重新点“开始循环”才生效。

## 第十四轮（0.6.2 / 0.4.3）：修右滑退出、返回栈、全页滑动与循环状态

用户实测 0.4.2 后提出 7 个问题：
- 从手势页返回直接退到应用外；右滑被手环系统“返回上一页”吃掉，直接退出。
- 循环任务不生效，滑动观感像“先点击再滑动”。
- 手势页子元素太多，真正能触发滑动的区域太小。
- 息屏再亮屏回到腕控主页；循环任务存在，但重新进设置页显示“开始运行”，状态不对；任务日志也不准。

根因与修复：
- `index.ux` 新增 `onBackPress()`：手势页右滑/实体返回时发送手机 `right` 并 `return true`，阻止系统退页；设置页右滑先退回手势页；只有点右上角“关闭”才回腕控主页。
- 触控从 116px 的 `.gswipe` 移到根 `scrollview`，整页 `ontouchstart/ontouchend` 都参与判断；手势页隐藏 topbar、录屏胶囊和 footer，真正全屏可滑。
- 手势页子元素精简为一句主提示 + 两行小字，不再放十字箭头；`.gswipe` 放大到 150px。
- `onShow`/`onHide` 不再重置 `gestureMode/gestureSettings`，息屏/亮屏后保持原页面；`onShow` 立即 + 1.2 秒后各请求一次 `loop_status`，`checkLink` 成功后再补一次，避免蓝牙刚唤醒丢包。
- 手环本地每秒递减 `loopNextSec`，循环“下次 Ns”不再静止；`ok:loop=start/stop` 同步启停计时器。
- 手机 `startAutoLoop` 在每次 `input swipe` 返回后增加 `loopThread === currentThread` 检查，旧线程不会把结果记到新任务；避免重启循环时次数/完成状态错乱。
- `GestureTools` 滑动坐标从 78%↔28% / 82%↔18% 收窄到 68%↔32% / 70%↔30%，时长 320→420ms，避开系统边缘返回/主页手势，减少“先点后滑”的观感。

版本：
- 手机 0.6.2 / versionCode 18，APK 177,028 B；已覆盖安装并启动。
- 手环 0.4.3 / versionCode 17，rpk 35,646 B；已放 `/sdcard/Download/band_remote_0.4.3.rpk`，待用户手动 AstroBox 侧载。
- AstroBox 仍然只由用户手动操作，代码侧不自动打开/连接。

## 第十五轮（0.6.3）：修复循环状态 0 次 0s

用户实测：循环正常运行，手环设置页一直显示“运行中 · 0 次 · 0s”。

根因：
- 手机 `loopStateJson()` 没有写 `tag` 字段；手环 `Interconn` 按 `msg.tag` 分发监听，`loop` 消息全被丢掉，`onLoop` 从未执行，页面只能显示默认的 0/0。
- 日志里 `sent loop to 2239133715` 多次出现，但手环无对应 `loop` 事件处理。

修复：
- `loopStateJson()` 增加 `.put("tag", "loop")`，与 `status/record/config` 的协议一致。
- `sendLoopState()` 增加 `running/sent/next` 日志，后续可直接核对手机侧真实状态。

版本：
- 手机 0.6.3 / versionCode 19，APK 177,092 B；已覆盖安装到 `25042PN24C` 并启动，`BridgeService` 前台运行。
- 手环 0.4.3 / versionCode 17，rpk 不变；本次是手机侧协议修复，不需要重刷手环。

## 第十六轮（0.6.4 / 0.4.4）：循环时间改为运行时长

用户要求把“运行中 · N 次 · Xs”里的 X 从“下次倒计时”改成“任务已运行总时长”。

实现：
- 手机 `BridgeService` 新增 `loopStartedAtMs` 和 `loopElapsedSec`；循环启动时记录 `SystemClock.elapsedRealtime()`，每次推送/查询 `loop` 状态时计算 `elapsedSec`。
- `loopStateJson()` 增加 `elapsedSec`；循环结束/出错/手动停止时冻结最终时长。
- 手环 `index.ux` 增加 `loopElapsedSec`，`onLoop` 接收 `elapsedSec`；本地 ticker 每秒递增，不再递减 `nextSec`。
- 设置页状态行和手势页循环胶囊都显示“运行中 · N 次 · Xs”；有限次数完成显示“已完成 N 次 · Xs”。

版本：
- 手机 0.6.4 / versionCode 20，APK 177,224 B；已覆盖安装并启动。
- 手环 0.4.4 / versionCode 18，rpk 35,672 B；已放 `/sdcard/Download/band_remote_0.4.4.rpk`，待用户手动 AstroBox 侧载。

## 第十七轮（0.4.7）：手势坐标化与链路应答判定

- 手环 `PAD_W=168`、`PAD_H=320`，按实际触点把滑动起点归一化为 `sx/sy`，行程比例 `len` 一起发给手机；手机 `GestureTools.swipeAt()` 再按自身屏幕尺寸换算坐标，避免手环触点位置和手机滑动位置对不上。
- 手环链路状态改为看 `lastAckAt`：只有 `ping/get_status` 的真实应答才算在线，socket 的 open/close 仅作诊断，不再直接改“在线/断开”。
- 新增 `rebindDispatcher()`，页面重新可见时重绑消息分发，避免息屏/亮屏后消息回调丢失。
- 手环 0.4.7 / versionCode 21，rpk 36,636 B；已放 `/sdcard/Download/band_remote_0.4.7.rpk`。

## 第十八轮（0.6.5 / 0.4.8）：断开时屏幕状态显示“未知”

问题：手机/链路已断开后，手环“屏幕”仍默认显示“亮屏”。

根因：
- `index.ux` private 里 `screenOn: true`，初始就是亮屏。
- `onStatus()` 原来执行 `this.screenOn = msg.screenOn !== false`，状态包没带 `screenOn` 也会变成 true，无法表达“未知”。
- `markLost()`、`checkLink()` 无桥接分支、`onShow()` 都没有清掉屏幕状态可信标志。

修复：
- 增加 `screenKnown: false`，`screenOn` 默认改为 `false`。
- `onShow()`、`markLost()`、`checkLink()` 的 `!conn.available` 分支都置 `screenKnown = false`。
- `onStatus()` 只有在 `typeof msg.screenOn === 'boolean'` 时才写入 `screenOn` 并置 `screenKnown = true`。
- `screenText()` 在未知时返回“未知”；`cmdScreen()` 未知时提示“切换屏幕…”，不再按默认值误判为“锁屏…”。
- 手机源码同步重建：`GestureTools.swipeAt` 已进入 0.6.5，与手环 0.4.7 的 `sx/sy/len` 协议对齐。

版本：
- 手机 0.6.5 / versionCode 21，APK 179,184 B；已覆盖安装到 `25042PN24C` 并启动。
- 手环 0.4.8 / versionCode 22，rpk 36,705 B；已放 `/sdcard/Download/band_remote_0.4.8.rpk`，待用户手动 AstroBox 侧载。

## 第十九轮（0.4.9）：修手势坐标参数被丢弃

问题：0.4.7 已按手环触点计算 `sx/sy/len/dur`，但手势页滑动仍和原来一样，像固定坐标。

根因：
- `onPadEnd()` 已算出 `geo`，`swipeGesture()` 也写进 `extra`，但 `send()` 只白名单复制 `dir/minSec/maxSec/count`，`sx/sy/len/dur` 全部被丢掉。
- 手机只收到 `{action:"swipe",dir}`，`hasGeo` 为 false，始终回退老 `GestureTools.swipe()` 固定比例。

修复：
- `send()` 增加 `sx/sy/len/dur` 透传。
- `len` 按滑动主轴归一化：横向除以 `PAD_W`，纵向除以 `PAD_H`，避免竖向行程被放大 1.9 倍。

版本：
- 手环 0.4.9 / versionCode 23，rpk 36,758 B；已放 `/sdcard/Download/band_remote_0.4.9.rpk`，待用户手动 AstroBox 侧载。
- 手机保持 0.6.5 / 21，无需重装。

## 第二十轮（0.6.6）：手势手感收敛

实测日志：手环 `sx=0.786, sy=0.738, len=0.75, dur=191` 被手机原样映射成 `1131,2360 -> 51,2360`，一次手环横滑扫掉 1080px，终点贴到屏幕 3.5% 位置，容易过冲或触发边缘返回。

调整：
- 起点向屏幕中心收拢（`0.5 + (raw-0.5)*0.6`），保留位置感但不贴边。
- 行程压缩到屏宽的 20%–48%，短滑不至于扫掉大半屏，长滑仍能滚一屏。
- 时长限制 180–320ms，长按不会被拖成慢动作。
- `GestureTools.swipeAt` 终点也 clamp 到 8%–92%，避开系统边缘手势区。
- 日志增加 `swipe map raw -> mapped`，方便继续按手感调系数。

版本：
- 手机 0.6.6 / versionCode 22，APK 约 179 KB；已覆盖安装并启动。
- 手环保持 0.4.9 / 23，无需重新侧载。

## 第二十一轮（0.6.7 / 0.4.10）：手势改为 1:1 复刻

用户反馈：要的不是“滑得冲不冲”，而是位置、距离、速度能不能复刻——在手环屏幕底部中间往上滑，手机上应该就是屏幕底部中间往上滑。

上一轮的方向是错的：把起点向中心收拢 0.6 倍、行程压到 20%–48%，等于把“底部中间”改成了“屏幕中下部”，复刻关系直接断掉。

调整：
- 手机 `BridgeService` 删掉 `mappedSx/mappedSy/mappedLen/mappedDur`，`sx/sy/len/dur` 原样交给 `GestureTools.swipeAt`。
- `GestureTools` 边界从 8%–92% 放宽到 4%–96%，行程 5%–94%，时长 60–2000ms，连滑限流 260ms→120ms。
- 手环 `onPadMove` 记录首次移动时刻，`dur` 改为“首次移动→松手”，按住不动的等待时间不再算进速度。
- 手环 `len` 下限 0.12→0.06，短滑也能如实反映。

版本：
- 手机 0.6.7 / versionCode 23，已覆盖安装并启动。
- 手环 0.4.10 / versionCode 24，rpk 36,799 B；已放 `/sdcard/Download/band_remote_0.4.10.rpk`，待用户手动 AstroBox 侧载。

已知物理限制：
- Android 手势导航的底部上滑/边缘内滑由系统先拦截，起点必须留 4% 内缩，否则手环最底边起滑会变成 Home/返回。
- 手环屏幕 168×320（比例 0.525），手机 1440×3200（0.45），宽高比不同，斜向手势的视觉角度会有细微差异。

## 第二十二轮（0.6.9 / 0.6.10）：全程日志落盘

内测需要“每次都能回看日志”，原来 `AppLog` 只在维护页 `start()` 时进内存 800 行，进程一死就没了。

实现：
- `AppLog.init(context)` 在 `MainActivity.onCreate` 和 `BridgeService.onCreate` 调用，之后**所有** `AppLog` 输出无条件追加到
  `/sdcard/Android/data/com.example.bandbridge/files/logs/bandbridge-yyyy-MM-dd.log`，与控制台开关解耦。
- 每次进程启动写一行 `===== session start vX.Y.Z(code) =====`，方便区分版本和会话。
- 单文件超 8MB 改名存档，最多保留 12 个文件（约一周）；每天一个文件。
- 注册 `UncaughtExceptionHandler`，崩溃堆栈**同步**写 `crash-yyyy-MM-dd.log`，不走异步队列，保证进程死前落盘。
- 手环 `diag` 心跳占屏太狠：`onMessageReceived`、`action=` 两处对 diag 跳过，只保留 `BAND-DIAG` 一行，日志量降到 1/3。
- 新增 `tools/pull-logs.ps1`：一条命令拉日志到项目 `logs/` 目录，可 `-Lines N` 直接看尾部。

版本：
- 手机 0.6.10 / versionCode 26，已覆盖安装并启动。
- 手环保持 0.4.10 / 24，无改动。

注意：
- 日志在 Android/data 下，部分文件管理器看不到，用 `adb pull` 或脚本读取。
- 清除 App 数据会把日志一起删掉。

## 第二十三轮（0.6.11 / 0.4.11）：底部手势真正落到底

日志抓到的关键数据：用户在手环“屏幕底下中间”上滑，上报的 `sy` 稳定在 **0.7375–0.75**（clientY≈236–240），从来到不了 1.0。

说明手环触摸坐标的可达高度不是 320，底部约 25% 摸不到（圆角 + 系统区）。原来按 `PAD_H=320` 归一化，手环“底部”只换算成手机 75% 高度（y≈2400，距底 800px），自然触发不了 Home。

修复：
- 手环新增 `PAD_TOUCH_H = 240`，`sy` 和纵向 `len` 改用这个实测可达高度归一化；手环最底边 → `sy=1.0`。
- `GestureTools` 边界从 4%–96% 放宽到 0.5%–99.5%，行程 3%–98%，让 `sy=1.0` 能落到 y=3184。

实测确认（adb 直接注入）：`input swipe 720 3184 720 1200 120` 从 `com.example.bandbridge` 切到 `com.miui.home`，即底部上滑确实会回桌面。

版本：
- 手机 0.6.11 / versionCode 27，已覆盖安装并启动。
- 手环 0.4.11 / versionCode 25，rpk 36,816 B；已放 `/sdcard/Download/band_remote_0.4.11.rpk`，待用户手动 AstroBox 侧载。

副作用（复刻的必然结果）：
- 手环底部上滑 = 手机 Home 手势，会直接回桌面。
- 手环顶部下滑 = 手机状态栏下拉。

## 第二十四轮（0.6.12）：AstroBox 与小米运动健康共存

用户希望内测期间一直挂着 AstroBox，不要每次都切回小米运动健康。

实测（adb 查进程与日志）：
- `moe.astralsight.astrobox` 16:39 启动、`com.mi.health` 16:41 启动，两者 20 多分钟同时存活。
- 期间 16:46 手环手势正常上报，17:02 仍有 `ack:pong` / `ack:status-sent`，说明 AstroBox 已连接手环时，腕控的 AppLink 照常工作。
- 结论：不需要切回小米运动健康；蓝牙 ACL 由多 App 共享，AstroBox 的安装通道和 AppLink 不互斥。

加固：
- `applyKeepAliveWhitelist()` 现在同时把 `com.mi.health` 加入 doze 白名单并设 `active` bucket。AppLink 由米健康承载，它被冻结就等于链路静默断掉。
- 已在真机执行并确认 `doze=ok:Added: com.mi.health bucket=ok:`。

版本：
- 手机 0.6.12 / versionCode 28，已覆盖安装并启动。
- 手环保持 0.4.11 / 25。

真正会导致掉线、需要重新连接的情况：
- 手环快应用被系统挂起或重新加载；手环重启；蓝牙重连。
- 这些由腕控的 `checkLink()` 自动重拉 `ping/get_status`，不需要打开小米运动健康。

## 第二十五轮（0.6.13）：节点丢失自愈

上一轮的结论是错的。补测发现：AstroBox 真正连上手环后（GATT client 17:03:49 注册），腕控立刻拿不到节点：

```text
17:07:58.960 D/BandBridge: no connected node, skip config
```

即便把 AstroBox 进程 force-stop，一分钟后仍然 `no connected node` —— 因为 AstroBox 把会话顶掉后，小米运动健康不会自己重连，Wearable SDK 的 `connectedNodes` 一直是空。这才是“必须切回小米运动健康”的真正原因。

实测可行解：`cmd bluetooth_manager disable` → 1.2 秒 → `enable`，17:12:10 立刻恢复 `connected node: id=2239133715`。

实现：
- 节点轮询从 30 秒缩到 **5 秒**。
- 节点消失后先记 `node lost`；距上次见到节点超过 **45 秒**才动手自愈。
- 自愈 = 关蓝牙 1.2 秒再打开，让运动健康和手环重新握手。
- 节流：**10 分钟最多一次**；息屏、循环任务运行中都不折腾。
- 节点回来后立刻 `ensureListener` + 重发配置，手环不用等自己的 30 秒轮询。

实测自愈过程：

```text
17:14:27.245 W/BandBridge: node lost
17:15:07.293 W/BandBridge: node missing 45055ms, recycle bluetooth to rebind
17:15:08.644 I/BandBridge: bluetooth recycled, waiting node
17:15:41.605 BAND-DIAG msg=check:ping|alive=false
17:15:42.076 BAND-DIAG msg=ack:pong
17:15:42.172 I/BandBridge: sent config to 2239133715
```

从断开到恢复约 75 秒，全程无需打开小米运动健康。

代价：
- 自愈那 1–2 秒会断开其它蓝牙设备（耳机/车机），连上后系统会自动重连。
- 恢复前的那 40–80 秒腕控不可用。

## 第二十六轮（0.6.14 / 手环 0.4.12）：操作方式与分辨率可配

**左→右滑不生效的真因**：日志里所有 `right` 都是同一个固定坐标 `(432,1600)->(1008,1600)`，而 `left/up/down` 是随手指变化的动态坐标。说明右滑根本没走触摸板 —— 手环的「从左边边缘往右滑」被系统当成返回手势，快应用只收到 `onBackPress()`，而那里原本发的是**不带坐标**的 `{dir:"right"}`，手机走老路径从 30% 滑到 70%，起点压根不在左边缘，触发不了小米的侧边返回。

其余三个方向没有系统手势冲突，触摸板能收到真实起点，所以正常。

修复：`onBackPress()` 改为发 `FIXED_GEO.right`（起点 3.5%，贴左边界）。

**新增：操作方式可配**
- 手机「手势与分辨率」卡片里切换：`整页滑动` / `方向键`，随配置下发 `opMode`。
- `方向键`=十字四键，每键发固定比例坐标，与两端分辨率无关：
  - 上滑 50%,86% → 行程 52%；下滑 50%,14% → 行程 52%
  - 左滑 96.5%,50% → 行程 62%；右滑 3.5%,50% → 行程 62%（贴边才能触发返回）
  - 时长固定 200ms
- 方向键模式连点限流 120ms（整页滑动仍是 350ms）。

**新增：分辨率可配**
- 手机：默认 `wm size` 实时读（换手机零配置），可手动覆盖 `screen_w/screen_h`。
- 手环：`padW` / `padTouchH` 由手机下发，默认 168×240；手环「循环方案」页新增「校准屏幕」，从左上角划到右下角，终点坐标即实测可触摸区，自动上报并回写手机配置。
- 校验收到的值走 `calib` 消息，手机存 `pad_w/pad_touch_h` 后立即回推配置。

**新增：可操控区间（0.6.15）**

“分辨率”这个词容易误导，这里其实是三个不同的东西：

| 概念 | 手机 | 手环 |
|---|---|---|
| 屏幕分辨率 | `wm size` = 1440×3200 | 物理 480 级，快应用拿不到 |
| 坐标空间 | 同上（输入注入也用这套） | clientX/clientY，最大约 168×240 |
| 可操控区间 | 映射目标矩形，默认全屏 | 手指真正摸得到的部分（底部 25% 摸不到） |

手环的 sx/sy 是比例，落到手机上要乘一个矩形：`x = left + sx × 宽`。矩形就是可操控区间。

默认矩形 = 整块屏幕，左右/上下各可内缩：

```text
inset_x = 150 → 可操控区 x ∈ [150, 1290]
手环最左边缘滑 (sx=0) → 手机 x=150，已在返回手势区（约 60–90px）之外
```

注意：左右内缩只影响左右滑动；想屏蔽左右返回就缩 `inset_x`，缩 `inset_y` 反而会让上滑起点够不到底部 Home 区。

**分辨率/区间怎么获取**
- 手机：`wm size` 实时读，Shizuku 可直接执行，换手机零配置。
- 手环：官方 API 拿不到（manifest 未声明 system.device，且 clientX 是逻辑坐标）。只能实测 —— 从左上角划到右下角，终点即右下边界，也就是「校准屏幕」。

版本：手机 0.6.17/33，手环 0.4.12/26（37,892 B）。

**0.6.20 / 手环 0.4.13：版本与模式可观测**
- 手环新增 `APP_VER` 常量，`onShow` 与收到配置后各打一条诊断：`ver=0.4.13|mode=click|pad=168x240`。
- 手机 `config queued` 日志补上 `op=` / `pad=`，能直接对照两端。
- 目的：以后判断「手环装的是哪一版、当前应用哪个模式」不用再靠猜。

**0.5.1 / 0.6.22 屏幕状态留空 + 布局卡压行**
- 基线：本次基于另一轮会话产出的手环 0.5.0/29（音乐卡片、去掉屏幕 tile、标题右侧 `· 亮屏`）继续改，未回退其内容；手机侧同基线为 versionCode 38 / 0.6.21。
- 手环：屏幕状态拿不到时（未连接 / 刚回前台未刷新）不再写「未知」，`screenText` 返回空串，且标题旁那段连圆点一起隐藏（`if="{{ showScreenStatus && screenKnown }}"`），不再出现孤零零的 `· `。
- 手机：「排列布局」卡从「标题 + 内容两行」压成一行——左侧卡名「排列布局」，右侧一次排「单列布局 / 开关 / 双列布局」，与「音乐卡片」同结构；卡片上下内边距 16→10dp，字号统一 12sp。

**0.4.14 / 0.6.21 手环端屏幕状态改位（纠偏）**
- 先前把「屏幕状态挪到标题右侧」误做成手机端，实际需求在手环端。手机端已整体回滚：标题只留「腕控」+ 副标题，无 `· 亮屏` badge、无 2 秒轮询；「手环状态显示」恢复 7 格（含屏幕状态）；`saveAndPush` 不再强制附加 `screen`。
- 手环首页：删掉「屏幕」tile（7 格→6 格，两列三行），改为标题右侧小字 `· 亮屏 / · 息屏`，10px（标题 17px、副标题 8px），色 `#7f97a6`，`margin-left:3px` 与标题底对齐（`.brandrow` flex-end）。
- 语义保留：「手环状态显示 → 屏幕状态」开关改控标题旁小字是否出现（`if="{{ showScreenStatus }}"`），不再是无效果的开关。
- 屏状态数据源未变，仍由手机 `screen` 状态经 `config` 下发，值与手环自身屏幕无关。

**0.6.19 修正**
- 上一版说「可操控区只对整页滑动生效」是错的：方向键发的也是比例坐标，同样经过 `swipeAt` 的可操控区映射，内缩对两种模式都生效。
- 取消隐藏逻辑，三行常显，说明文案改为「两种模式都生效」。

**0.6.18 头部整合**
- 「手环状态显示」卡片去掉「屏幕状态」一格，卡片由 3 行压到 2 行。
- 屏幕状态改为标题右侧常驻：`腕控 · 亮屏`，13sp、灰色、圆点分隔，2 秒刷新一次。
- 保存时仍强制下发 `screen`，手环上的屏幕状态显示不受影响。

**0.6.16–0.6.17 调整**
- 卡片标题改为「手势滑动设置」。
- （已作废，见 0.6.19）曾尝试切到「方向键」时隐藏手环可触摸区 / 手机可操控区 / 内缩三行；该假设错误，三行现已常显。
- 内缩上限统一：UI 与 `GestureTools` 都按「面板宽/高的一半减一」截断，之前 UI 允许 800 而实际只生效 480，会出现「填 500 显示 480」。上限从 1/3 放宽到 1/2。

---

## 手环音乐卡片（手机 0.6.20 / 手环 0.5.0）

手环首页新增一张音乐卡片，位置在标题栏下面、磁贴上面，显示：

```
音乐 · 汽水音乐            播放中
歌名（超 16 字截断）
歌手（超 18 字截断）
[ 上一 ] [  暂停  ] [ 下一 ]
```

卡片只在手机端「显示 → 音乐卡片」开关打开时出现（手机推 `on:true` 才渲染），不占独立开关位。

### 数据协议（tag = `music`，手机 → 手环，单向下发）

```json
{ "tag":"music", "on":true, "granted":true, "follow":false, "target":"汽水音乐",
  "active":true, "playing":true, "app":"汽水音乐",
  "title":"...", "artist":"...", "canPrev":true, "canNext":true }
```

- `active` = 有可用会话且（跟随模式 或 会话包名 == 绑定的包名）。`active=false` 时手环显示「未在跑 → 点播放叫它起来」。
- `granted=false`（通知使用权没开）时手环只提示去手机端授权，不发控制命令。
- 推送时机：媒体会话变化（800ms 节流、内容不变 30s 内不重发）、手环 `get_music`、`get_status`、节点重连、手机端改绑定或改开关（`ACTION_PUSH_MUSIC`）。

### 控制（手环 → 手机，`cmd` tag）

| action | 手机行为 | 应答 |
| --- | --- | --- |
| `get_music` | 立刻回一版 `music` | `ok:music-state` |
| `music_toggle` | 有会话→播放/暂停；无会话且绑定了 App→直接拉起 | `ok:music=play/pause` |
| `music_next` / `music_prev` | 走 `TransportControls` | `ok:music=next/prev` |
| `music_wake` | 拉起绑定 App 并起播（先回 `music:waking`，完成后回最终态） | `ok:music=woke` / `error:music-wake-failed` |

### 和原有卡片的关系

- 新增独立 tag，`status` / `config` / `apps` / `loop` / `record` 协议一字未改，手环旧逻辑照原样工作。
- `MediaWatcher` 的观察者拆成两个口：界面 `sink`（MainActivity 刷新 UI）与服务 `stateListener`（BridgeService 推手环）。服务启动不再把手机界面的刷新顶掉。
- 拉起逻辑抽到 `MusicLauncher`（广播唤醒 → `am start` + 350ms HOME 兜底 → 等会话），手机界面与手环调用同一份，不会出现两套行为不一致。

### 拉起仍会闪一下前台

`music_wake` 走的是同一套：先给目标的 MediaButtonReceiver 发播放广播（静默），汽水音乐挡掉了；兜底只能 `am start` 后立刻 HOME，约 350ms 的前台切换无法消除，这是 Android 对第三方 Activity 的限制。

---

## 手环通讯：主动通话与快捷短信（手机 0.6.23 / 手环 0.5.2）

手机端「控制」区新增「通讯」卡片（开关在卡名右侧，与音乐卡片同款排布）。打开后手环首页 grid 末尾出现「通讯」入口，点进去是四步：

```
① 选 SIM 卡（仅双卡且取卡方式=每次问时才出现）
② 选联系人（手机端配好的列表，最多 12 位）
③ 选动作：通话 / 短信
④ 短信：选一条快捷短语（最多 8 条），点一下直接发
```

### 手机端配置项

- **联系人**：优先「从通讯录导入」（多选，搜索支持姓名/号码/拼音/首字母，复用应用选择器那套 `Transliterator`），其次「手动添加」（昵称 + 号码）。存 `band_cfg` 的 `call_phones`（`[{"name","number"}]`）。
- **快捷短语**：预置「在忙，稍后回你 / 好的，收到 / 快到了 / 不方便接电话」，可增删改，存 `call_phrases`（纯字符串数组）。点短语即发，不做二次确认。
- **双卡取卡**：`call_sim_mode` = `ask`（默认，每次手环选）或 `fixed` + `call_sim_sub`（固定某张卡的 subId）。

### 协议（tag = `callcfg`，手机 → 手环，整包下发）

```json
{ "tag":"callcfg", "on":true, "simMode":"ask", "simSub":-1,
  "sims":[{"subId":1,"slot":0,"name":"卡1","carrier":"中国移动","def":true}],
  "contacts":[{"name":"老妈","number":"13800138000"}],
  "phrases":["在忙，稍后回你","好的，收到"],
  "granted":{"call":true,"sms":true,"contacts":true} }
```

- `on=false` 时手环不显示入口，已打开的通讯页只提示"手机端未开启"。
- `sims` 为空通常是缺 `READ_PHONE_STATE`；`granted` 逐项告诉手环哪个能力不可用，手环据此把「通话/短信」按钮变成提示而不是发出去再报错。

### 命令（手环 → 手机，仍是 `cmd` tag）

| action | 手机行为 | 应答 |
| --- | --- | --- |
| `get_callcfg` | 立刻回一版 `callcfg` | `ok:callcfg` |
| `call` | `TelecomManager.placeCall` + 指定卡 | `ok:call=dialing` / `error:call-perm` / `error:call-failed` |
| `sms` | `SmsManager` 按 subId 发送，带 PendingIntent 回执 | 先 `ok:sms=queued`，真发出后补 `ok:sms=sent`，失败 `error:sms=failed:<code>` |

### 拨号为什么不用 ACTION_CALL

`placeCall` 直接交给系统通话栈，不经过"后台启动 Activity"的限制，所以手环在手机锁屏/息屏时点一下也能拨出去；`ACTION_CALL` 走 `startActivity`，从后台服务发起会被 BAL 静默吞掉（调用成功但不弹界面）。`placeCall` 抛错时才退到 shell：`am start -a android.intent.action.CALL` + `--ei com.android.phone.extra.slot`，shell uid 不受 BAL 限制。

### 双卡怎么对上号

主键一律用 **subId**（不用卡槽，天然兼容 eSIM 多端口），PhoneAccountHandle 按四级降级匹配：

1. 反射 `PhoneAccount#getSubscriptionId()`（AOSP 设置页的映射方式，公开 API 里没有）；
2. `handle.id` 与 ICCID 完全相同；
3. 运营商名/卡名唯一对上；
4. 账户数与卡数一致时按顺序对应（最弱）。

四级都不中就不带 handle，走系统默认卡——**能拨出去比卡选对更重要**。手环上发 `probe_telecom` 可把四级的命中结果打进日志，真机排查直接看 `probe` 那一行。

### 权限

`CALL_PHONE`、`SEND_SMS`、`READ_CONTACTS`、`READ_PHONE_STATE` 均为运行时权限，首次在手机端「通讯」卡片点「开启通话与短信权限」时申请。通讯录只在导入时读，读完不缓存号码列表。

### 风险点

- HyperOS 的省电策略可能冻住后台进程，通话/短信命令就没人接。遇到"手环发了没反应"，先确认手机端 App 还在前台服务列表里。
- MIUI/HyperOS 对第三方 App 后台发短信有风控（频率高的会被拦），失败码会通过 `error:sms=failed:<code>` 返回。
- 短信回执只代表"交给了运营商"，不代表对方收到。


---

# 2026-12-05 · 手环 1.0.0beta（37）/ 手机 1.0.0beta（47）：首个对外发包（定名 + 个人设置 + 手机隐私门禁）

> 该版本作为首个对外分享的包：两端版本号统一 `1.0.0beta`，手环 versionCode 37、手机 versionCode 47，包名仍是 `com.example.bandbridge`。

## 发包前的收尾（用户逐条提的）

- **页面统一**：手机端「问题反馈」「开放源代码许可」原来是系统 `AlertDialog`，白底白光，跟深色极光页面完全两张皮。改成自绘深色弹窗 `showGlassDialog()`：遮罩 `0xD905070C` + 不透明卡片 `dialogCard()`（`0xFF0D181E` / 圆角 24 / 1dp 描边 + 顶部 sheen），按钮沿用原来的玻璃底与青绿渐变；正文超过 380dp 才滚，短文案不留空白。隐私条款页同样换成 `dialogCard()`。
- **项目公告 → 使用方式**：手环屏放不下公告，公告挪到手机端也没人读，改成 6 步使用说明（装 App 给权限 → AstroBox 装同名 rpk → 三个胶囊变绿 → 控制页 → 显示页 → 保存同步）。
- **反馈文案**：两端统一为「反馈时请附上手机型号以及应用日志。」
- 手机端「关于与支持」的手环版本行同步为 `1.0.0beta（37）`。
- **调试入口换图标**：右上角原来是一个「···」，用户反馈「三个点不好理解」。改成自绘小虫子图标（`res/drawable-nodpi/ic_debug.png`，GDI+ 画的 96×96：圆头 + 椭圆身体 + 三对腿 + 触角，运行时 `setColorFilter(Ui.ACCENT)`）。首次引导气泡与使用方式第 3 条的「右上角的按钮 / 「···」」也一并改成「小虫子」。
- **图标交互改为「就地变返回」**：第一版是「图标隐藏 + 旁边出现一个『‹ 返回』文本」，实际点开个人设置却看到返回箭头长在旁边（调试图标的位置），点开调试页同理，用户直接指出「我点的位置没变，旁边那个变了，逻辑反了」。现在改成两个图标各自就地切换：进个人设置 → 头像位变 `ic_back`、虫子不动；进调试页 → 虫子位变 `ic_back`、头像不动；再点一下同一个位置即返回。两个按钮统一 40dp、6dp padding，`headerAction` 字段与互斥显隐逻辑全部删除。
- **两个图标视觉体量对齐**：用户指出「这两个图标大小不一致」，实测 `ic_profile` 有效覆盖 3884 像素当量、旧 `ic_debug` 只有 3066 且内容偏上（y0-76）。虫子重画为 y3-88、腿加粗到 7px、身体拉长到 58，`ic_back` 笔画加粗到 12px 并放大到 x20-72 / y8-88，三个图标在 40dp 框内视觉占位基本一致。
- **可操控区内缩给了默认值**：以前默认 0（= 整屏），现在左右默认内缩**屏幕宽度的 1/3**（1440 宽 → 480），上下仍默认 0。`GestureTools.defaultInsetX(w) = w / 3`，`usableRect()` 与 `MainActivity.loadConfig()` 共用同一个函数；prefs 键改成 `inset_x_v1` / `inset_y_v1`，否则已经存过 `inset_x=0` 的旧值会把默认盖掉。填 0 仍是「用满整屏」，输入框清空回落默认值。界面上不加任何说明文字，只改数值。
- **最后两个白底弹窗也统一了**：「手环可触摸区」「内缩」这两个输入弹窗还在用系统 `AlertDialog`，是仅剩的白底。新增 `showGlassInput()`（`showGlassDialog` 同一套 `dialogCard()` 皮肤 + 深色输入框 + 玻璃次按钮），弹窗自动聚焦第一格并拉起数字键盘。至此 `MainActivity` 里不再有 `AlertDialog` 引用。

## 定名

中文「腕舵」、英文「BandPilot」正式定稿。改的是**贴皮**：`quickapp/src/manifest.json` 的 `name`、首页标题、`AndroidManifest.xml` 的 `android:label`（含音乐卡片 label）、`BridgeService` 前台通知标题、手机端头部标题与剪贴板标签、文档与部署教程。

包名仍然 `com.example.bandbridge`，没有跟着改名：改包名等于两端都要卸载重装、Shizuku 重新授权、手环节点权限重给，唯一收益是名字好看，不划算。

## 手环个人设置页（新增 `pages/about/about.ux`）

- 入口：首页 `.brandrow` 内新增 `.brandhit`，「腕舵」文字 + 15px 头像图标同属一个热区，点任意一处进设置页。图标是 GDI+ 现画的 48×48 透明 PNG（`src/common/profile.png`），不用字形，避免 Vela 字体缺字渲染成方块。
- 页内三块：关于与支持（项目名称 / 版本号 / 作者 哈哈宫本武藏*酷安）、问题反馈、开放源代码许可。**第一版曾放「项目公告」，后按实际使用砍掉**：手环屏一行十来个字，公告放不下也没人会在表盘上读，公告归手机端。
- 版本号：手环读 `APP_VER`；手机版本来自 `config.appVer`（本轮给 `sendConfig` 新增字段），没连手机显示「未连接」。
- 查看源代码：手环没浏览器，发 `cmd{action:"open_url", url:...}`，手机 `openUrl()` 用 `ACTION_VIEW` 打开；只放行 http/https，拒绝其它 scheme。新增回执 `ok:url=opened` / `error:url-invalid` / `error:url-failed`。
- 问题反馈：展开显示邮箱 `2160823054@qq.com`、QQ 群 `1131041593`。
- 开放源代码许可：Shizuku 13.1.5（Apache-2.0）、小米穿戴 SDK 1.4（官方组件，非开源）、Vela 快应用框架（系统内置）。

## 手机端个人设置（`sectionAbout`，第 4 个分区）

- 起因：手环上做了入口，用户拿手机 App 找不到，问「怎么没有个人设置入口」。手机上原本只有右上角「···」进调试页，没有任何关于/反馈入口。
- 入口：标题「腕舵」右侧新增头像图标（`res/drawable-nodpi/ic_profile.png`，GDI+ 现画的 96×96 白色圆环人像，运行时 `setColorFilter(Ui.ACCENT)`）。与手环同位置、同视觉。
- 分区：不占 tab，`selectSection(3)` 切换；进入后右上角入口原地变「‹ 返回」，底部悬浮保存条同时收起（这一页没有要保存的开关）。
- 内容：项目公告（3 条，定名 / 手环端取消条款 / 手环入口说明）、关于与支持（项目名、手机版本取 `BuildConfig`、手环版本、作者）、查看源代码（直接 `ACTION_VIEW`）、问题反馈（Dialog，可一键复制邮箱/群号）、开放源代码许可（Dialog）、隐私与免责声明全文（全屏只读，随时可看，不写任何标记）。
- 后续注意：`sectionAbout` 必须在 `selectSection(0)` 之前建好，否则首次 `fadeSection` 会 NPE。

## 隐私政策与免责声明（仅手机端）

- 手环端**不做门禁、不放条款、不存同意标记**，`manifest.json` 里为此加的 `system.storage` 一并撤掉。手环只走蓝牙、不联网不落盘，条款在 168×~320 的屏上放不下，放上去也只是摆设。
- 手机：`SharedPreferences("band_cfg").privacy_agreed_v1`。`onCreate` 拆出 `beginSession()`，未同意不执行；不同意走 `finishAndRemoveTask()`。全屏遮罩不用 AlertDialog，条款才能滚动读完并挡住底部保存条。
- `BridgeService.onCreate` 同样判这个 key：堵住 `BootReceiver` 开机自启绕过门禁的路径（先 `startForegroundCompat()` 再 `stopSelf()`，避免前台服务超时崩）。

## 踩坑

- `MainActivity` 里在 `TextView.apply {}` 内直接写 `rootView.removeView(...)` 编译不过：`rootView` 命中了 `View.getRootView()`，必须写 `this@MainActivity.rootView`。

# 2026-12-05 下午 · 1.0.0beta 定稿补丁：手环主页去个人入口 + 配置空值兜底

> 版本号不变（手环 37 / 手机 47），只改行为。两端产物重新打包：rpk 73,084 B、APK 221,312 B。

## 手环端 UI

- **删掉主页「个人」入口**：用户明确「个人界面只属于手机端 App」。去掉 `.brandhit` 热区与 `profile.png` 图标，标题行只剩「腕舵」+ 屏幕状态；`pages/about` 移出 router，`about.ux` 与 `common/profile.png` 一并删除。
- **副标题截断**：`BANDPILOT · PHONE GLASS` 在 168 设计宽下超出 brandbox 可用宽被裁掉，改为纯 `BANDPILOT`。

## 修「切回小米运动健康后只剩截屏/录屏」

根因不在链路，在配置下发空值：`prefs["buttons"]` 只有点过「保存并同步」才写入，全新安装/清数据时读到空数组，手环 `onConfig` 照单全收成 `cfgButtons = []`，只补回自己两个兜底按钮，于是整页只剩「截屏」「录屏」；`status: []` 同理让状态卡片全空。手机日志可佐证：出问题那段 `config saved` 一条都没有。

三处兜底：

1. `BridgeService.resolvedPrefArray()`：空值、或只剩 `["wifi","data"]` 的历史残配置，一律回落出厂默认（7 状态 + 14 按钮）并写回 prefs，空数组不再出现在报文里。
2. `MainActivity.saveAndPush()`：按钮网格未建好时 `buttonChips` 为空，以前会写出残配置；现在按全选处理。`loadConfig()` 遇到只剩兼容项的旧配置也恢复成全选。
3. 手环 `onConfig`：空数组不采纳，维持出厂默认，状态行显示「手机端暂无配置 · 用出厂默认」；诊断回包增加 `btn=` / `st=` 计数。

## interconn 两处加固

- `available` 改为严格判定 `getApkStatus() === 'CONNECTED'`（原来直接把字符串当布尔返回，任何非空值都为真，「未连接」也会显示「连接中」）。
- `send()` 增加 3 秒超时兜底：底层通道挂掉时 `success`/`fail` 可能都不回调，Promise 会永久 pending，页面因此永停「连接中」。

## 连接问题的结论（供后续参考）

1.0.0beta 装好后「连不上」实测为 **BLE 链路整条断开**，非协议/混淆/签名回归：系统蓝牙日志 `eventid 917020102 ErrorCode=1`，`dumpsys bluetooth_manager` 里手环各 Profile `Connected count: 0`；App 自愈执行 `cmd bluetooth_manager disable/enable` 后节点恢复，手环立刻回 `st=ready`、`ack:pong` 全回流。触发源是 AstroBox 侧载占用 BLE 通道后小米运动健康不自愈，恢复手段见 `docs/工程笔记.md`。

## 清理

- 删除 `debug/`（336 MB 截图/dump/历史包/反编译目录）、`logs/`、`.workbuddy/`、双端构建目录、手环端死源码；`.workbuddy/memory` 里的平台踩坑结论已整理进 `docs/工程笔记.md`。

# 2026-12-05 傍晚 · 1.0.0beta 补丁：修手势面板返回后主页布局上下颠倒

> 手环 versionCode 38，手机端不变（47），协议无改动。

## 现象

从主页进「手势」面板再点关闭退回主页，主页各组件上下顺序颠倒。

## 根因与改法

主页原来把顶部栏 / 状态卡 / 音乐卡 / 按钮网格 / 底栏分别挂了 6 个独立的 `if="{{ !gestureMode }}"`，手势面板是夹在它们中间的另一个条件节点。手势开关一次，Vela 会销毁并重建这一整串条件兄弟节点；条件节点批量重建时子节点顺序没有按原文档流复位，表现为主页上下颠倒。

- 主页整块收进单个 `.mainwrap` 条件容器（`if="{{ !gestureMode }}"`），内部子节点不再参与条件销毁/重建；手势面板作为唯一另一个条件兄弟。
- 录屏条、音乐卡的显隐仍走各自原有条件，只是外层不再叠 `!gestureMode`。
- 手环 versionCode 37 → 38，便于 AstroBox 识别为更新包。

# 2026-12-05 晚 · 1.0.0beta 补丁：内缩数值不刷新 + 许可清单补全（手机 48）

> 手环仍是 38，手机端 47 → 48，协议无改动。

## 内缩改完「手机可操控区」不动

现象：设置里「内缩（左右 / 上下）」填 400，右侧可操控区显示 640 × 3200（1440 屏，正确）；改成 500，左侧数字变成 500 / 0，右侧可操控区还是 640 × 3200。

根因：`renderSizes()` 里可操控区宽高取自 `GestureTools.usableRect()`，而它读的是 SharedPreferences 的 `inset_x_v1` / `inset_y_v1`；`editInset()` 只改内存字段 `insetX` / `insetY`，要到「保存并同步」才写盘。所以左列跟着内存变，右列永远慢一拍。

改法：`renderSizes()` 直接用内存值算 `w - insetX*2`、`h - insetY*2`，并复用与 `editInset()` 相同的 `coerceIn(0, 半边-1)` 边界，显示与实际注入坐标一致。

## 开放源代码许可

原文末句「除上述组件外，本应用未打包其它第三方开源库」是错的：Kotlin 标准库、Shizuku 的 aidl/shared、AndroidX Annotation、JetBrains Annotations 都在包里。

按 `gradle :app:dependencies --configuration releaseRuntimeClasspath` 与实际 dex 复核后重写：

- 随包开源：Kotlin 标准库 2.1.20、Shizuku API/Provider 13.1.5（Apache-2.0）
- 随包闭源：小米穿戴 SDK 1.4（AAR）
- 传递依赖：AndroidX Annotation 1.3.0、JetBrains Annotations 13.0
- 借鉴来源：`youshen2/com.bandbbs.ebook`、`com.bandbbs.ebook-android`

文案改为致谢口吻（「感谢它们的作者与社区」），不再自我标榜。README 的「参考」段同步改成「依赖与致谢」，补齐缺失项与开发期工具链。关于页该项标签从「3 项 ›」改为「致谢 ›」，手环版本行同步为 38。


# 2026-12-05 夜 · 1.0.0beta 补丁：交代小米穿戴 SDK 的版权边界（手机 49）

> 手环仍是 38，手机端 48 → 49，协议无改动。

android/app/libs/xms-wearable-lib_1.4_release.aar 是小米闭源组件，随源码库公开后需要在文档侧把边界说清楚。选的是「保留 + 说明」，不动 git 历史。

- README 新增「关于小米穿戴 SDK」一节：版权属于小米，本项目只调用其对外接口、未改动实现；放在仓库里是让 clone 下来能直接编译，不主张任何权利；个人自用可以，商用请自行从小米官方渠道取 SDK 与授权；小米若认为不妥，知会即删。
- README 目录表该行标注「闭源，版权归小米」。
- 应用内「开放源代码许可」弹窗同步同一段话。

# 2026-12-05 深夜 · 1.0.0beta：关于页读实测手环版本（手机 51）+ 首发 GitHub Release

> 手环仍是 38，手机端 49 → 51，协议无改动。50 是本地中间构建，改完后整包被手环改动回退带走，补回提交时一并跳到 51。

## 手环版本号不再写死

关于页「手环版本」原来固定 `1.0.0beta（38）`，手环每发一版就得在手机端改一次常量，漏改就写错。

手环读不到自己的 versionCode，diag 里只带 `ver=<versionName>`。`BridgeService` 收 `diag` 时用 `rememberBandVer()` 从 `msg` 里抓 `ver=`，存进 `@Volatile bandVer`（手环在 `onShow` 和配置回执里各带一次）；关于页直接显示它，空值显示「未上报（手环没连）」。

`diag` 分支仍然刻意不回 ack，避免触发手环 `markReady` 污染状态机诊断。

## GitHub Release

- 标签 `v1.0.0-beta.1` 指向本版；首发 Release 附件为 `BandPilot-phone-1.0.0beta.apk` 与 `BandPilot-band-1.0.0beta.rpk`，标注 prerelease。
- 附件名用 ASCII，中文名在 Windows 下经 gh 传参会被截断成 `-.-1.0.0beta.apk`；显示 label 仍是中文。
- README 顶部版本行对齐为手环 38 / 手机 51，并补发布页入口。

# 2026-12-05 夜 · 1.0.0beta 补丁：通知监听器掉线自愈，音乐卡片不再假死（手机 53）

> 手环仍是 38，手机端 51 → 53，协议只加一个 `live` 字段（手环可忽略）。

## 现象

手机在放歌，手环和手机端都显示"没有应用在播放"。重启 App 也没用。

## 根因

通知使用权在系统里是"已允许"（`enabled_notification_listeners` 有 MediaWatcher），
但系统并没有把它绑定上——`dumpsys notification` 的 Live listeners 里查不到它，
于是 `getActiveSessions()` 一条会话都读不到。APK 覆盖安装、应用被强停之后都会这样。

## 修法

- `MediaWatcher` 新增 `isLive()`：区分"已授权"和"真的绑上了"。
- `ensureBound()`：先走系统 `requestRebind()`；3 秒后仍不在线，用 Shizuku 的 shell 身份
  `cmd notification disallow_listener/allow_listener` 摘掉再挂回。实测 HyperOS 上
  `requestRebind()` 对强停过的监听器无效，只有 shell 重挂能救回来。
- `BridgeService` 节点巡检里顺带调一次（30 秒节流，shell 那条 60 秒节流）。
- 音乐卡：掉线时显示「通知使用权掉线了」，按钮变「点此重挂」，点了直接救，不跳设置页。
- `music` 状态包加 `live` 字段；未绑定时不再报 `active=true`，避免手环显示空歌名。

## 验证

强停 App 复现（live=0）→ 启动后日志出现 `请求重挂` → 3 秒后 `shell 重挂通知监听器 off=ok: on=ok:` → live=1，
`push music active=true ... title=...` 恢复。

# 2026-12-05 夜 · 1.0.0beta 补丁：首进页面状态卡延迟刷新（手环 39 / 手机 54）

> 手环 38 → 39，手机 53 → 54；协议无新增字段。

## 现象

进入手环应用，右上角已显示"已连接"，但电量、亮度、WiFi、蜂窝等状态卡一直停在占位值（`--`），
要等很久，或息屏再亮一次才刷出来。

## 根因

状态包是按需拉取：手环发 `get_status`，手机才回 `status`。

- `get_status` 只有 `refresh()` 一处发送，`refresh()` 只被 `checkLink()` 调用；
- 首进页面瞬间 `getApkStatus()` 还没返回 CONNECTED，`checkLink()` 在 `!available` 分支提前 return，`refresh()` 被跳过；
- `onShow()` 直接拉了 music/loop/callcfg/config，唯独没拉 status；
- socket `onopen` 只打诊断日志，通道后开时没有补拉；
- 手机侧节点恢复时只补 config 和音乐状态，也没补 status。

## 修法

- 手环 `onShow()` 直接发 `get_status`，并隔 1.2 秒补发一次（与 loop_status 同口径，避开唤醒丢包）；
- socket `open` 后延时 300ms 跑一次 `checkLink()`，覆盖"进页面时通道还没开"的场景；
- 新增 `requestStatus()` 及其定时器清理，`onHide()` 一并清掉；
- 手机侧节点从掉线恢复时，除 config、音乐状态外补推一次 `pushStatus()` 兜底。

## 验证状态

- 手环 RPK 构建通过（71,995 B）；手机 release APK 构建通过，versionCode 54（223,012 B）。
- 已装机实测：进入应用连上后电量、亮度等状态卡首屏即出，无需息屏再亮；日常操作未复现异常。

# 2026-12-15 · 1.0.1：通讯页交互修正 + 蜂窝信号口径修正（手环 40 / 手机 55）

> 手环 39 → 40，手机 54 → 55；协议字段未变，`cellular.sims[].level / dbm` 取值口径变了。

## 一、手环通讯页（`quickapp/src/pages/phone/phone.ux`）

**现象**：选完联系人进入"通话 / 短信"页，底部有"取消"，和左上角"返回"功能重复；点左上角"返回"直接弹回手环应用主页，而不是退回上一级联系人列表；"通话"和"短信"两个按钮贴得太近；选卡页有"卡1/卡2"徽标、联系人页却是纯文字，两页不像一套 UI。

**修法**：
- 删掉 `.pcancel` 按钮及其样式，快捷短语页底部同样重复的"‹ 换个联系人"一并去掉；
- `goBack()` 改为逐级退回：`action` / `phrase` → 联系人列表；双卡待选状态下联系人列表 → 选卡页；其余才 `router.back()` 退出；
- "通话 / 短信"间距 6px → 12px，按钮 34px → 36px 高、76% → 84% 宽；
- 字号层级对齐列表页：标题 16 → 15、号码 11 → 10、按钮 14 → 13；
- 联系人行补序号徽标（`1 / 2 / 3`），与选卡页"卡 1 / 卡 2"同款式。

## 二、蜂窝信号强度（`StatusCollector.kt`）

**现象**：手环上蜂窝格数很少到 4/4，也从来没显示过 dBm 数值。

**实测证据**（小米 15S Pro / HyperOS，同一时刻同一张卡）：

```
mSignalStrength=SignalStrength:{... mNr=CellSignalStrengthNr:{
  ssRsrp = -77   ssRsrq = -11   ssSinr = 23
  miuiLevel = 4  level = 3  ...}}
```

而应用上报的是 `"level":3,"dbm":-999`。两个独立问题：

1. **格数偏低**：HyperOS 把 AOSP `CellSignalStrengthNr.level` 的阈值调严了，`-77 dBm` 这种优秀信号只给 3 格；系统状态栏用的是自家的 `miuiLevel=4`。直接用 AOSP level 必然和用户看到的格子对不上。
2. **dBm 恒 -999**：原代码反射的是 `SignalStrength.getCellSignalStrength()`（单数，hidden API），系统直接拦掉，永远取不到值，手环端 `dbm > -200` 过滤后就什么都不显示。

**修法**：
- 改调公开 API `SignalStrength.getCellSignalStrengths()`（API 29+，返回 `List<CellSignalStrength>`），取第一个 `dbm > -200` 的项；
- 用 dBm 自算格数（RSRP 口径：`≥-85` 四格、`≥-95` 三格、`≥-105` 两格、`≥-115` 一格、更低为 0），取不到 dBm 时才回退 `ss.level`。

**验证状态**：

- 装机实测同一张卡由 `"level":3,"dbm":-999` 变为 `"level":4,"dbm":-77`，与系统状态栏满格一致。
- 手环 RPK 构建通过（71,945 B，versionCode 40）；手机 release APK 构建通过（223,120 B，versionCode 55）。

# 2026-12-15 · 1.0.2：蜂窝卡与 WiFi 同口径 + 音量控制收进卡片二级页（手环 41 / 手机 56）

> 手环 40 → 41，手机 55 → 56；协议字段未变。

## 一、蜂窝数据卡与 WiFi 对齐

**问题**：底色已经在表达开关（开=蓝、关=灰），右侧还写"数据开 / 数据关"，和 WiFi 卡的口径不一致——WiFi 是"开=SSID+信号，关=已关闭"。

**改法**：`dataStateText` 换成 `dataRightText()`，与 `wifiText()` 同一套规则：

| 状态 | 右侧 | 下方 SIM 行 |
|---|---|---|
| 关闭 | 已关闭 | 隐藏 |
| 开启 · 单卡 | 运营商名（如 中国广电） | 卡1 中国广电 · 4/4 · -77dBm |
| 开启 · 双卡 | 双卡 | 卡1 / 卡2 各一行，各带档位与 dBm |
| 开启 · 无卡 | 无 SIM 卡 / 需电话权限 | 同左 |

## 二、媒体 / 铃声 / 亮度加减收进卡片二级页

**问题**：6 个加减按钮平铺在首页按钮网格里，和层级无关，且手机端还能逐个控制显示与否，配置项越来越长。

**改法**：

- 首页"媒体 / 铃声 / 亮度"三张卡改为可点（标签带 `›`），点开进二级页：顶部标题 + 当前值 + 上下两个大按钮（上 `－` 下 `＋`）+ 一行提示；
- 二级页 `ctlKind` 为 `media / ring / bright`，加减直接复用原有 `cmdMediaUp/Down` 等，不新增协议；
- 首页按钮网格移除这 6 个按钮；
- 手环 `DEFAULT_BUTTONS` 与手机端 `BUTTON_ITEMS` 同步移除 `media_* / ring_* / bright_*`，手机端"手环按钮显示"由 14 项降到 8 项，不再控制这三个入口的存在。

**验证状态**：

- 手机端装机后"手环按钮显示"只剩：飞行模式 / 手电筒 / 热点 / 锁屏亮屏 / 截屏 / 录屏 / 手势滑动 / 应用列表。
- 手环 RPK 构建通过（72,471 B，versionCode 41）；手机 release APK 构建通过（223,016 B，versionCode 56）。
- 手环端 UI 需装 RPK 后在表上确认（本次未在真表回归）。

# 2026-12-15 · 1.0.3：双卡按卡选上网（手环 42 / 手机 57）

> 手环 41 → 42，手机 56 → 57。协议新增两个字段：状态包里 `cellular.sims[].subId`、`cellular.dataSub`；命令 `toggle_data` 新增可选 `sub`。

## 一、双卡「选卡上网」

**背景**：原来的 `executeToggleData()` 不接收参数，`setDataEnabled()` 里写死 `SubscriptionManager.getDefaultDataSubscriptionId()`，插双卡时只能切「当前默认那张」，没法指定卡 1 还是卡 2。

**设备能力实测（本机小米 15S Pro，Android 17）**：

```
persist.radio.multisim.config = dsds
mPhoneCapability = mMaxActiveVoiceSubscriptions=2 mMaxActiveDataSubscriptions=1
```

即**同一时间只有一张卡能承载数据**，两张各自独立开数据物理上不成立（那是 DSDA 双通）。因此产品形态定为「选卡上网」：点未承载流量的那张 = 切过去并开数据；点正在上网的那张 = 关数据。

**实测结论（真机双卡：subId=1 中国广电槽1 / subId=3 中国电信槽2）**：

| 动作 | 调用 | 结果 |
|---|---|---|
| 切默认数据卡 | `ISub.setDefaultDataSubId(3)` | 成功，`multi_sim_data_call` 与 `dumpsys isub defaultDataSubId` 同步变 3，上网 APN 从 `cbnet`(sub1) 迁到 `ctnet`(sub3)，无系统确认框 |
| 关某张卡数据 | `ITelephony.setDataEnabledForReason(3, 0, false, pkg)` | `ctnet` 断开，只剩 IMS |
| 开某张卡数据 | 同上 `true` | `ctnet` 重新连上 |
| 直接改 `settings put global multi_sim_data_call 3` | — | **无效**：setting 变了但运行时 `defaultDataSubId` 仍为 1，必须走 ISub binder |

权限：`com.android.shell` 已持有 `MODIFY_PHONE_STATE`（`granted=true`），Shizuku 即 shell 身份，**不需要 root**。

**踩坑**：`SubscriptionManager.setDefaultDataSubscriptionId(int)` 在 HyperOS 上反射会 `NoSuchMethodException`（运行时确实没有该方法）；`ITelephony` 也没有 `getDefaultDataSubId/setDefaultDataSubId`。只能直接调 `isub` 服务的 `ISub.setDefaultDataSubId`。

**改法**：

- `BridgeService.executeToggleData(targetSub: Int = -1)`：`<=0` 走默认卡（单卡路径与旧版完全一致）；指定另一张卡时先 `switchDefaultDataSub()` 再开数据，轮询 `dataSub` 与 `dataOn` 最多 6s；
- `setDataEnabled(enable, subId)`：用传入的 subId，不再写死默认卡；
- `switchDefaultDataSub()`：`SystemServiceHelper.getSystemService("isub")` → `ISub$Stub.asInterface(ShizukuBinderWrapper)` → `setDefaultDataSubId(int)`，取不到 binder 时回退反射 `ServiceManager.getService("isub")`；
- `StatusCollector.collectCellular()`：每张卡补 `subId`，顶层补 `dataSub`（默认数据卡），并加一行 `cellular sims=N dataSub=X dataOn=Y` 诊断日志。

## 二、手环端交互

- **点击区域拆开**：原来整张蜂窝卡一个 `onclick`，现在标题行（`trow`）管开关，两张卡的行管选卡，避免事件冒泡导致一条命令发两次；
- **当前上网卡高亮**：亮青色 `#8ef0d2` + 左侧 2px 竖条，另一张灰 `#93a7b5`；
- **右上角文案**：双卡时显示「卡N 上网」，替代原来的「双卡」；
- **数据关闭时也显示两行卡**（全灰），点任一行即切到该卡并开数据，不必先开默认卡再切；
- `pickDataCard(i)` 按状态给三种提示：`关闭卡N数据…` / `开启卡N数据…` / `切卡N上网…`。

## 验证状态

- 手机端装机（1.0.3 / 57）后实测日志：`cellular sims=2 dataSub=1 dataOn=true`，默认数据卡取值正确（`app_process` 里读是 -1，应用进程内正常）。
- binder 三个动作均在真机验证通过（见上表），测试后已恢复为「卡1 广电上网」。
- 手环 RPK 构建通过（72,993 B，versionCode 42）；手机 release APK 构建通过（223,812 B，versionCode 57）。
- **手环端双卡两行与高亮未在真表回归**，需装 1.0.3 后在表上点一次确认。

# 2026-12-15 · 1.0.4：手机端版本检查（手环保持 1.0.3 / 42）

> 只改手机端：57 → 58。手环 rpk 这轮零改动，仍是 1.0.3（42），**不用重装**。

## 一、启动自动检查 + 手动检查

- 新增 `UpdateChecker.kt`：拉 GitHub `releases/latest`（draft / prerelease 由 GitHub 自动排除），解析 tag、说明、页面地址、apk / rpk 资产地址；
- 版本比较按段比数字（`1.0.10 > 1.0.9`），非数字段按字符串兜底，不会把 beta 判成更新；
- 启动后 3.5s 自动查一次（排在首次引导和配置下发之后），只在真有新版时弹窗，没网静默失败；
- 「个人设置 → 关于与支持」新增一行「检查更新」，右侧实时回写状态：`检查中…` / `已是最新 ›` / `v1.0.4 可更新 ›` / `检查失败 ›`。

## 二、非强制

- 弹窗复用现有 `showGlassDialog`，与全站深色玻璃皮肤统一；正文是当前版本 → 最新版本 + Release 说明（Markdown 清洗成纯文本，取前 10 行）+ 一行安装提示；
- 两个按钮：`去下载`（打开 Release 页）/ `稍后`；
- 点过「稍后」的版本号记进 `skip_update_version`，同版本不再自动弹；手动点「检查更新」仍会弹出来，不会被记忆挡住。

## 验证状态（真机已过）

- 手机端装机（1.0.4 / 58）后启动无异常，远端 latest 为 v1.0.3 时判定「无更新」，不弹窗。
- 远端 latest 临时抬到 `v1.0.99` 后启动：3.5s 自动检查触发，弹窗「发现新版本 1.0.99」，正文「当前 1.0.4 → 最新 1.0.99」，表格行与代码块被过滤，`##` 前缀已去掉，两个按钮「去下载 / 稍后」。
- 点「稍后」→ 重启不弹（`skip_update_version=1.0.99` 生效），「关于与支持」行回写「v1.0.99 可更新 ›」。
- 进「个人设置」手动点「检查更新」→ 仍弹窗，不被记忆挡住。
- 验证用的临时 Release `v1.0.99` 与 tag 已删除，`releases/latest` 已回到 `v1.0.4`。
- 保留两行常驻诊断日志：`checkUpdate manual=… current=…`、`update check ok latest=…`，排查「没弹窗」时看这条即可区分「没触发」和「请求失败」。

# 2026-12-15 · 界面文案做减法 + 删除历史兼容分支（未发布）

> 不升版本号：仍是手机 1.0.4（58）、手环 1.0.3（42）。发版时统一提。

## 一、删掉的文案（原则：界面只留状态和动作，不留解释）

- 头部副标题「BANDPILOT · 手环与手机联动」、页脚「BandPilot 腕舵 · 掌控，领航」——纯标语；
- 个人设置整张「使用方式」卡（6 条操作说明）——把和用户对话里的解释直接写进了界面，属于文档，不该占设置页；
- 「关于与支持」卡里的「项目名称」行（标题已有「腕舵」，重复）；手环版本无值从「未上报（手环没连）」改为「—」；
- 更新弹窗里「Android 包直接装；手环 rpk 用 AstroBox 装，两边版本要一致」「非强制更新，可以先用着」两句旁白，正文只留 `当前 → 最新` 加 Release 说明（无说明就不写）；
- 各弹层副标题：`最多 N 个` 这类约束保留，`同步到手环，作为快捷入口`、`点一下切换 · 后面那个「管理」里加应用`、`固定在手机上后，手环不再每次问你`、`手环按这里的顺序显示`、`勾选后加到列表末尾…`、`手环上点一下就发出去…`、`昵称会显示在手环列表里` 全部删除；
- 手势卡里「可操控区两种模式都生效；内缩后从最边缘滑也不会碰到系统边缘手势」整行删除；
- 音乐卡空态从「音乐卡片待启用 / 开启通知使用权后显示正在播放，并遥控切歌」之类压成 `未启用` / `监听掉线` / `未在播放`；
- 首次引导气泡：正文说明删掉，只留「先连上手环」+「去连接」。

## 二、布局随之调整

- 个人设置页删掉长文卡后只剩一卡、下半屏空掉，按功能拆成「版本」（手机版本 / 手环版本 / 检查更新）与「关于」（作者 / 源码 / 反馈 / 许可 / 隐私）两张卡。

## 三、删除为旧数据写的历史兼容分支（开发阶段不再背旧数据）

- `BridgeService.LEGACY_BUTTONS`（`wifi` / `data` 伪按钮）整体删除；手环端早已改成独立的 WiFi 状态磁贴，这两个键已无接收方；
- `resolvedPrefArray(key, defaults, legacyOnly)` 去掉 `legacyOnly` 参数，只剩「空 → 用出厂默认并写回」；
- `readPrefArray` 去掉「兼容旧版逗号串」的兜底，只认 JSON 数组；
- `MainActivity.loadConfig` 删掉整套迁移判断（`needsStatusMerge` / `needsRestoreButtons` / `needsScreenButtons` / `needsGestureButton` / `needsLegacyButtons` 及 `gesture_migrated` 标记与自动写回），改为「prefs 里没有就全选」，不再偷偷改用户配置；
- `saveAndPush` 不再往 `buttons` 里追加 `wifi` / `data`；
- `parseList` 去掉逗号串兜底，解析失败返回空表。

## 验证

- 真机（1.0.4 / 58）装机：头部、设置页、显示页、调试页逐屏截图复核，无空标题、无错位；
- 点「保存并同步到手环」：`config saved: buttons=["airplane","torch","hotspot","screen","screenshot","record","gesture","apps"]`（8 个，无兼容键），手环回执 `cfg|...|btn=8|st=7`，推送正常；
- 版本检查：latest 已回到 1.0.4，与本地相同 → 「已是最新」，不弹窗。

# 2026-12-15 · 1.0.5（59）+ 手环 1.0.4（43）：蜂窝卡重排、音量亮度口径统一、规则入仓

> 手环包 1.0.4 / 43 已推 `/sdcard/Download/BandPilot-band-1.0.4.rpk`，用 AstroBox 装；手机 1.0.5 / 59 已在主机上。

## 一、蜂窝卡：双卡被挤成一团（真机复现，布局问题）

- 根因：`.celltile` 写死 `height: 68px`，里面是"标题行 + 两张卡各一行"，而每行文本是 `卡1 中国广电 · 3/4 · -95dBm` 这种 20 字，11px 字号在 168 逻辑宽里必然折行，超出部分被裁掉 —— 所以看到的既挤又乱，SIM 行还被挤出可视区，点不到（这就是"手环上切换不了上网卡"的直接原因，`pickDataCard` 逻辑本身没问题）。
- 改法：卡片高度改成自适应（`padding: 6px 0 7px`），标题行换成 `crow` 单行左右布局（左「蜂窝」右状态），两张卡各占一行 `height:20px` 且整行可点；卡面只留 `卡N 运营商 信号格`，**dBm 不再上卡面**（次要标签，需要时看手机端）。
- 顺带修掉卡号错乱：`collectCellular()` 下发的 `slot = info.simSlotIndex + 1`（**已是 1 起**），旧代码 `s.slot || 1` 本身没问题；真正的错乱来自上一轮误判成 0 起又多加了 1，已改回直接用 `s.slot`。

## 二、音量 / 亮度：弹出的数字和卡片不一致

- 根因：卡片和二级页大数字按百分比算（`music*100/musicMax`），而调节时的提示直接拼原始档位（`媒体 8`、`亮度 120`）—— 同一件事两套数字，用户看到就是"弹出的和显示的不一样"。
- 改法：`hintVolume` / `hintBrightness` 统一输出百分比（`媒体 53%`、`亮度 47%`），与卡片、进度条、二级页同一口径；步长仍与手机端 `executeVolume`（±1 档）/ `executeBrightness`（±30，clamp 5–255）保持一致。
- 二级页底部的「点一下调一档 · 亮度会跟着变」说明删掉（模板 + computed + 样式）。

## 三、手环诊断版本号一直报 1.0.0beta

- `index.ux` 的 `APP_VER` 常量写在代码里，从 1.0.0 之后再没同步过，手机端 `rememberBandVer` 记下的是错的，排查两端版本一致时会被误导。
- 新增 `quickapp/tools/sync-version.js`，并在 `package.json` 挂 `prebuild`：每次 `npm run build` 先把 manifest 的 `versionName` 写进 `APP_VER`，值不一致才落盘，不会产生无意义 diff。

## 四、开发规则入仓

- 新增仓库根 `AGENTS.md`：交付即装上（手机端装机的同一步把手环 rpk 推到 Download，AstroBox 装）、界面只留状态与动作（删完看不懂就重排而不是加回说明）、三端体验同时变好、开发阶段不留历史兼容分支、收口标准（编译 / 装机 / 推包 / 真机链路 / CHANGELOG / 提交信息）。
- `docs/REPOSITORY-RULES.md` 顶部加指引并补目录树条目，明确"规则看 AGENTS.md，本文只管文件放哪"。

## 验证

- 手环构建：`1.0.4 / 43`，72,982 B，构建日志确认 `APP_VER -> 1.0.4`；
- 手机构建：`1.0.5 / 59`，223,664 B，装机后 `dumpsys` 版本号一致，双卡状态正常下发、手环回执 `btn=8|st=7`；
- 蜂窝卡新版式按三态出图对照：`docs/手环蜂窝卡改版.png`（脚本 `docs/draw-cellcard.ps1`）；
- 未验证：手环上的实际点击（表在用户手上），装机后需确认点卡 2 是否弹出「切卡2上网…」并真的切过去。

# 2026-12-15 · 手环 1.0.5（44）：修 1.0.4 装机后蜂窝卡两行全部消失

> 手环包 `/sdcard/Download/BandPilot-band-1.0.5.rpk`（72,886 B），手机端不变（1.0.5 / 59，`collectCellular` 未动）。

## 现象

装 1.0.4 后真机截图：蜂窝卡只剩「蜂窝」两个字，右侧状态和「卡1 / 卡2」两行全没了，卡片高度塌到只够一行；同一帧 WiFi 卡 `Xiaomi_Damai 4/4`、铃声 60% / 亮度 43% 都正常。

## 根因（我上一轮引入的，不是数据问题）

`sim1()` / `sim2()` 里写了 `this.slotNo(s, i)`，`sim1Class()` 里写了 `this.isDataCard(0)` —— **Vela 的 computed 每个方法都被包装成 getter，`this.xxx()` 是"先取 this.xxx 的值再调用"**，取到的不是函数 → 抛异常 → 整棵子树渲染中断。所以不是 sims 为空，而是蜂窝卡里除 `.crow` 之外的东西全没渲染出来（点击也一并失效，因为 `pickDataCard` 里调了同一个 helper）。

手机端日志同时给出反证：`12-15 18:47:06.785 I BandBridge: cellular sims=2 dataSub=1 dataOn=true`，数据两条卡完整到达。

另一个真错：上一轮把 slot 当成 0 起又 +1，卡号会整体偏 1；`collectCellular` 里其实是 `info.simSlotIndex + 1`，本来 1 起。

## 改法

- `slotNo` / `simText` / `isDataCard` 三个跨 computed 调用的 helper 全部删除，逻辑内联进 `dataRightText` / `sim1` / `sim2` / `sim1Class` / `sim2Class` / `pickDataCard`（`pickDataCard` 在 methods 区，本来就能调 methods）。
- 卡号直接用手机端给的 `s.slot`（1 起）。
- `.crow` 补 `width: 100%`；`.celltile` 改用左右 padding（`6px 8px 7px`），`.simline` 去掉自身左右 padding —— 避免 `space-between` 在宽度塌陷时把右侧文字挤成 0 宽。
- `this.dataOn` 改从 `cellular.dataOn` 取（顶层只是兜底），开关色和「已关闭」判断不再依赖可能缺失的顶层字段。
- 音乐卡：`未在跑 / 点播放叫它起来 / 没有应用在播放` 三种说法收敛成一句「未在播放」，副标题只在真在播时显示曲名。
- `AGENTS.md` 新增第 7 节「Vela 写法红线」，把这条坑写死。

## 验证

- 手环构建 `1.0.5 / 44`，72,886 B，`prebuild` 日志 `APP_VER -> 1.0.5`；
- 手机端日志 `cellular sims=2 dataSub=1 dataOn=true`，两卡数据完整（反证渲染层问题）；
- 已推 `/sdcard/Download/BandPilot-band-1.0.5.rpk`；
- 待用户装包确认：卡1 / 卡2 两行是否都在、当前上网卡是否高亮、点卡 2 是否切过去。

# 2026-12-15 · 手机 1.0.6（60）+ 手环 1.0.6（45）：蜂窝卡重做、信号格数对齐手机

> 手机 APK 已装机（223,788 B），手环包已推 `/sdcard/Download/BandPilot-band-1.0.6.rpk`（73,687 B）。

## 一、蜂窝卡重做（1.0.4 的版式信息密度太低）

1.0.4 的形态是「标题行 + 两行纯文字」，一行里塞 `卡1 中国广电 4/4`，既看不出哪张在跑流量，也没有明确的切换入口。

新形态，一行一张卡：

```
蜂窝                        （正常时右侧留白，只在关闭/无卡时出现文字）
卡1 中国广电  ▮▮▮▮  [上网中]   ← 实心亮胶囊 = 当前承载流量的卡
卡2 中国电信  ▮▮▮▮  [ 切换 ]   ← 描边胶囊 = 点这行就切过去
```

- 信号改成 4 根高度递增的竖条（`sig b1..b4`），亮起根数 = 格数，比 `4/4` 这种文字快得多。
- 切换按钮直接做在卡行右侧：当前卡是实心亮胶囊「上网中」，另一张是描边「切换」，整行可点（`pickDataCard`）。
- 单卡时按钮位留空（没有"切换"这回事）；无卡 / 无权限时仍走 `simEmpty` 一行提示。
- 标题行右侧只在「已关闭」「需电话权限」「无 SIM」时出字，其余留白 —— 底色已经在表达开关。
- 方案图：`docs/手环蜂窝卡改版.png`（三态：走卡1 / 走卡2 / 数据关闭），脚本 `docs/draw-cellcard.ps1`。

## 二、卡2 一直 3 格、手机是满格

- 根因：格数用 dBm 自算（`-85/-95/-105` 分档），而 HyperOS 状态栏画格用的是自家 `miuiLevel`，两者不是一套刻度。真机实测卡2 `-92dBm`：AOSP `level=1`、自算 `3`、`miuiLevel=4`（手机显示满格）。
- 取数位置也踩了一次坑：`miuiLevel` 挂在 `CellSignalStrengthNr` 上（`dumpsys telephony.registry` 里可见 `CellSignalStrengthNr:{ ... miuiLevel = 4 ... }`），不在 `SignalStrength` 上，所以要从 `cellSignalStrengths` 里的单元对象反射 `getMiuiLevel()`，取不到再退回 `SignalStrength`。
- `getMiuiLevel()` 是小米加的方法，不在 AOSP hiddenapi 名单里；已从真机 `/system/framework/framework.jar` 里 grep 到该符号，普通应用可反射。
- 兜底链：`miuiLevel` → 按 dBm 自算 → AOSP `level`。
- 常驻诊断日志：`sim slot=1 dbm=-72 aosp=3 miui=4 shown=4`，格数再对不上先看这行。

## 验证

- 手环构建 `1.0.6 / 45`，73,687 B，`[sync-version] APP_VER -> 1.0.6`；
- 手机构建 `1.0.6 / 60`，223,788 B，`dumpsys` 版本一致；
- 真机采集（手机端「调试 → 检测状态采集」触发）：
  `sim slot=1 dbm=-72 aosp=3 miui=4 shown=4`、
  `sim slot=2 dbm=-92 aosp=1 miui=4 shown=4`、
  `cellular sims=2 dataSub=1 dataOn=true` —— 两卡格数与状态栏一致；
- 待用户装包确认：新卡片版式、点「切换」是否真的切过去。

# 2026-12-15 · 手机 1.0.7（61）+ 手环 1.0.7（46）：加减键上移、修连点数字来回跳

> 手机 APK 已装机（223,968 B），手环包已推 `/sdcard/Download/BandPilot-band-1.0.7.rpk`（73,833 B）。

## 一、加减键顺序

二级页（媒体 / 铃声 / 亮度）改成「＋」在上、「－」在下，符合往上调、往下减的直觉。

## 二、点快了数字来回跳（三个来源叠在一起）

1. **每条命令都推一个完整状态包**：`volume_*` / `brightness_*` 分支执行完直接 `pushStatus()`。`collect()` 要查 wifi、蜂窝、电量，单次一百多毫秒；连点 5 下就是 5 个包并发采集，到达顺序不定，旧包覆盖新值 → 数字回跳。
2. **状态包没有新旧判断**：手环 `onStatus` 无条件覆盖，晚到的旧包照样生效。
3. **`send()` 每次都弹 toast**：连点 5 下弹 5 次「媒体 53%」，toast 连闪本身就像数字在跳。

改法：

- 手机端新增 `pushStatusSoon()`：150ms 内多次触发只保留最后一次，包少、且一定是最新快照。
- 手环端用手机下发的 `ts`（采集开始时刻）做单调守卫：`ts <= lastStatusTs` 的包整包丢弃；倒退超过 60s 视为手机重启/改时间，照常接受，避免卡死。
- 手环端本地点了加减后 900ms 内（`volHoldUntil`）不让状态包改写 `music/ring/brightness`，乐观值先稳住，等真值包到了再校准。
- `send()` 对 `volume_*` / `brightness_*` 不再弹 toast —— 二级页大数字就是反馈。

## 验证

- 手环构建 `1.0.7 / 46`，73,833 B；手机构建 `1.0.7 / 61`，223,968 B，装机后 `dumpsys` 版本一致；
- 待真机确认：连点 ＋ 五次，大数字应单调上升、不再回跳。

# 2026-12-15 · 手机 1.0.8（62）+ 手环 1.0.8（47）：音量步长改按百分比

> 手机 APK 已装机（224,036 B），手环包已推 `/sdcard/Download/BandPilot-band-1.0.8.rpk`（73,854 B）。

## 现象

铃声一点跳一大格，媒体一点只挪一点，手感完全不是一回事。

## 根因（真机日志）

```
volume music 64 -> 63 (max=150)
volume ring 15 -> 14 (max=15)
```

HyperOS 的 `STREAM_MUSIC` 有 **150 档**，`STREAM_RING` 只有 **15 档**。代码对两路都是固定 `±1`：

- 媒体：1/150 = 0.67%/次，点 150 下才走完；
- 铃声：1/15 = 6.7%/次，一下就是一格大跳。

## 改法

步长改成按比例，每点一次走 10% 档位：`step = max(1, round(max * 0.10))`

- 媒体 `max=150` → step 15（10%/次，10 下走完）；
- 铃声 `max=15` → step 2（13%/次）。

常量 `VOL_STEP_RATIO = 0.10f` 在 `BridgeService` 里，手环 `hintVolume` 用同一个比例算乐观值 —— 两边不同步的话，手环上的预估百分比会和手机真值打架，又变成"数字跳"。

## 验证

- 手环构建 `1.0.8 / 47`，73,854 B；手机构建 `1.0.8 / 62`，224,036 B，装机 `Success`；
- 待真机确认：媒体连点两下应走 20% 左右，铃声连点两下同样接近 20%。

# 2026-12-15 · 手机 1.0.9（63）+ 手环 1.0.9（48）：断链不再替手机下结论

> 手机 APK 已装机（224,036 B），手环包已推 `/sdcard/Download/BandPilot-band-1.0.9.rpk`（74,006 B）。

## 现象

手环没连上手机时，蜂窝卡显示「无 SIM 卡」，电量/媒体/铃声/亮度显示上一次的旧值；点「蜂窝网络」还会照常发命令，界面回「切换数据…」，看起来像在切卡，其实什么也没发生。

## 根因

手环端所有状态 computed 都直接读上一次收到的状态包缓存，`status`（链路状态）只用于顶部那颗连接胶囊，没参与任何卡片的渲染判断。缓存是"最后一次已知值"，链路断了它并不会变成空 —— 于是"没数据"被当成了"数据是空的"，自动翻译成「无 SIM 卡」。

`send()` 也没有链路守卫，命令照发，落到 15 秒超时才失败。

## 改法（只在 `index.ux`）

- 新增 `linkLive`：`close`（看门狗判定无应答）/ `no-bridge`（无通道）/ `init`（未握手）才算断。**`checking` 不算** —— 那是每 30s 看门狗发 ping 的中间态，若把它算断，卡片每 30 秒就会闪一次「未知」。
- 所有状态 computed 加离线守卫：电量 / 媒体 / 铃声 / 亮度 / WiFi 文本统一走「未知」，进度条宽度归零；`sim1` / `sim2` / `simEmpty` / 两个「切换」胶囊返回空串 —— 不知道就什么都不说，不猜。
- `send()` 开头拦断链：`toast('未连接手机')` 直接返回，不再产生"看起来成功"的假反馈。
- 模板 `{{ !sim1 && simEmpty }}` 收紧，避免离线时留一行 20px 空白。
- `hintVolume` / `hintBrightness` 在 hold（900ms）结束后 `setTimeout(950ms)` 主动 `refresh()` 一次：hold 期间的状态包会被丢弃，不补这一拉，乐观值可能一直挂到下次进页面。

## 关于「手环上媒体还是减 1」

手环端音量入口只有一个 `hintVolume`，1.0.8 起已按 `max * 10%` 算步长（媒体 15 / 铃声 2）。1.0.7 的包仍是 ±1 —— 现场装的若是 1.0.7，看到的就还是「减 1」。本版连同离线态一起重出，装 1.0.9 后即为百分比步长。

## 验证

- 手环构建 `1.0.9 / 48`，74,006 B；手机构建 `1.0.9 / 63`，224,036 B，装机 `Success`，`dumpsys` 版本一致；
- 待真机确认：手环断连（关手机蓝牙）后，各卡片应显示「未知」，点蜂窝行应只弹「未连接手机」。

# 2026-12-15 · 手机 1.0.10（64）+ 手环 1.0.10（49）：通讯页标题折行把整块布局压塌

> 手机 APK 已装机，手环包已推 `/sdcard/Download/BandPilot-band-1.0.10.rpk`（73,907 B）。

## 现象

动作页顶部标题「通话 / 短信」折成两行，第二个字「信」掉到 header 下面，压住右边的运营商角标，整块内容被往下挤；两个按钮之间看着还是贴在一起。

## 根因

header 是 `back + title(flex:1) + badge(≤42px)` 三件套，168 设计宽度下标题只剩约 70px，「通话 / 短信」约 100px，必然折行。header 高度写死 32px，折出来的第二行溢出到列表区 —— 间距并没有改错（`.pbtn` 一直是 `margin-bottom: 12px`），是被这行溢出盖住了视觉。

## 改法（`phone.ux`）

- 动作页标题改成「通讯」：下面两个按钮已经写着「通话」「短信」，标题再重复一遍正是折行的原因。
- 删掉 header 右侧运营商角标（`.badge` + `simBadge` computed）：选卡页已经写着运营商，夹在标题右边只抢宽度。
- `.title` 加 `lines: 1; text-overflow: ellipsis`，`.back` 定宽 46px，标题在剩余空间真正居中。
- 两个按钮间距 `12px → 18px`，大于「号码 → 按钮」的 12px，主次拉开。

## 验证

- 手环构建 `1.0.10 / 49`，73,907 B；手机构建 `1.0.10 / 64`，装机 `Success`；
- 待真机确认：动作页标题单行居中，「通话」「短信」之间留出明显缝。

# 2026-12-16 · 手机 1.0.18（70）：公告只看当前版，挪到最底

> 手环端无改动，仍是 1.0.15（54）。

- 「更新公告」由「最近 6 条历史」改为「当前版本这一条」：新增 `UpdateChecker.fetchNote(version)`，按 tag 精确匹配 `BuildConfig.VERSION_NAME`，匹配不到才退回最新一条。
- 位置从版本卡下方移到「关于」卡之后（个人页最底），不再打断版本 → 关于的信息流。
- 高度改为内容自适应 + 上限屏高 28%：初始 `WRAP_CONTENT`，渲染完若内容超过 28% 才限高并允许内滚。之前是「固定 28% 再往下收」，实测收不干净，短公告仍留一大片空白。
- 验证：真机公告卡显示「1.0.18 · 公告改成只看这一版」并在关于卡下方，卡片高度贴合内容；`notes ok n=12`。
- 踩坑：v1.0.18 刚建完 Release 立刻进页面，接口列表还没刷新（返回 11 条、不含新版本），公告按兜底退回 1.0.17；过一分钟再进才对上。看公告对不上版本先怀疑 API 缓存，别急着改逻辑。

# 2026-12-16 · 手机 1.0.17（69）：版本号去括号 + 更新公告

> 手环端无改动，仍是 1.0.15（54）。本轮按用户要求不装机：手机留在 1.0.16，用来测「发现新版本」弹窗。

## 一、版本号只给版本

- 「手机版本」由 `1.0.17（69）` 改为 `1.0.17`。versionCode 是排查用的，不进用户界面。
- 「手环版本」走 `cleanVer()`，用 `(\d+\.\d+\.\d+)` 只留三段式；手环上报若带后缀也剥掉，剥不出来才原样用。

## 二、个人设置页新增「更新公告」

- 位置：版本卡下方、关于卡上方。
- 高度固定为屏高 28%，内部 `ScrollView` 独立滚动。外层整页也是滚动容器，所以内层在 `ACTION_DOWN/MOVE` 时 `requestDisallowInterceptTouchEvent(true)`，否则一滑就带着整页一起跑。
- 内容取 GitHub Release：`UpdateChecker.fetchNotes(6)` 拿最近 6 条，`plainNotes()` 清掉 Markdown 标记后按「标题 + 正文」渲染。
- 进程内缓存 5 分钟（`notesCache`/`notesAt`），反复进出个人页不会重复打 GitHub API。
- `plainNotes()` 顺带补了去 `**` 与反引号：之前公告里会直接显示 `**手机 1.0.16**`。

## 三、验证

- 真机：个人页显示 `1.0.17` / `1.0.15`；公告卡加载出 6 条，在卡内上滑能翻到 1.0.10，右侧滚动条正常，整页基本不动。
- logcat：`notes ok n=6`。
- 更新弹窗未在本轮验证：手机停在 1.0.16，Release 发布后由用户自己触发。

# 2026-12-16 · 手机 1.0.16（68）：更新检查分两端 + 忽略此版本

> 手环端这次没有改动，仍是 1.0.15（54）。APK 已装机（`dumpsys` 报 `1.0.16` / 68）。

## 一、一次检查，两端都判

之前只判手机端，手环改了 rpk 发版时手机端毫无感知；而且 `pick()` 只挑"带 APK 的 Release"，遇到只换 rpk 的版本会直接跳过。

- `UpdateChecker.pick()` 改成分别取「最新一条带 `.apk` 的 Release」和「最新一条带 `.rpk` 的 Release」，两端版本号各自从资产名解析（`BandPilot-phone-1.0.14.apk` / `BandPilot-band-1.0.15.rpk`），`Latest` 增加 `bandVersion`。
- 手环当前版本取 `BridgeService.bandVer`（手环 1.0.15 起每条消息带 `ver`）；冷启动那几秒它是空的，退回 `band_ver_cache` 缓存值，避免刚开机就把手环更新漏掉。
- 手环版本拿不到时（未连接 / 手环端还是老包）**不对手环下结论**，不瞎催。

## 二、说清楚是哪一端要更新

- 状态行分四种：`两端可更新 ›` / `手机端可更新 ›` / `手环端可更新 ›` / `已是最新 ›`。
- 弹窗标题分三种：`两端都有新版本` / `手机端有新版本 1.0.15` / `手环端有新版本 1.0.15`。
- 正文按行列出：`手机端  1.0.14 → 1.0.15`、`手环端  1.0.14 → 1.0.15（用 AstroBox 安装 rpk）`。
- 按钮随端变化：`更新手机`（直接下 APK）/ `下载手环包`（下 rpk）/ `忽略此版本`。

## 三、「忽略此版本」

原来是「稍后」，语义含糊还会在手动检查时反复弹。现在：

- 两端分别记 `skip_update_phone` / `skip_update_band`；
- 忽略后，只要没有比它更高的版本，**自动检查和手动检查都不再弹窗**，手动点只回一句「已忽略该版本，暂无更新版本」；
- 出现更高版本时照常提示，不需要手动清记录。

## 四、顺带修的两处

- 手环版本未知时，检查会先发一条 `ACTION_PING_BAND`（`ack: probe`）探一下，等 900ms 再判；手环收到 ack 会回 diag，1.0.15 起每条消息带 `ver`，回包即知版本。
- 连点「检查更新」只认最后一次（token 自增，旧的延时回调自动作废），不会叠出两个弹窗。

## 五、验证

- `logcat`：`update check ok phone=1.0.15 band=1.0.15 tag=1.0.15` —— 两端版本都解析到了。
- 临时把 versionName 压到 1.0.14 装同一份代码：启动后自动弹「手机端有新版本 1.0.15」，正文「手机端 1.0.14 → 1.0.15」，按钮「更新手机 / 忽略此版本」。
- 点「忽略此版本」后，重启 App 触发自动检查 → 不弹窗，状态行停在「手机端可更新 ›」，手动点只 toast「已忽略该版本，暂无更新版本」。
- 恢复 1.0.16 装机：状态行「已是最新 ›」，冷启动不弹窗。

# 2026-12-16 · 手机 1.0.15（67）+ 手环 1.0.15（54）：手环版本可见

> APK 已装机（`dumpsys` 报 `1.0.15` / 67），手环包已推 `/sdcard/Download/BandPilot-band-1.0.15.rpk`（76,280 B）。

## 一、手环端：点标题看版本

- 主界面标题「腕舵」加 `onclick="openAbout"`，跳 `pages/about`。不挡任何现有元素，也没改标题样式。
- 新页只有一行版本号（`1.0.15`，不带 versionCode），整页可点返回 —— 屏上再加「返回」两个字会把唯一内容淹掉。
- 版本号从 `src/const/version.js` 取，`tools/sync-version.js` 构建前从 `manifest.json` 写入。同时给 sync 脚本加了断言：`index.ux` 里再出现 `const APP_VER` 硬编码就构建失败，防止两份版本号跑偏。

## 二、手机端：手环版本不再永远是「—」

根因有两层：

1. 手环只在 `diag` 里带 `ver=`（onShow 一次、配置回执一次），而 `diag` 是诊断通道，不看日志就等于没上报；
2. 就算 `BridgeService.bandVer` 拿到了，手机端「手环版本」那行是 `buildAboutSection` 时渲染一次的静态文本，之后不会重绘。

改法：

- 手环 `utils/interconn.js` 的 `send()` 统一给每条消息塞 `ver: APP_VER`，不用额外加握手命令；
- `BridgeService.handleMessage` 开头读 `ver`，变了就 `setBandVer()` 落到内存并广播一条 **空 msg** 的 `ACTION_UI_EVENT`；
- `MainActivity` 的 `uiReceiver` 改成「msg 为空则静默刷新」，并在 `refreshPills()` 里顺带把 `bandVerView` 的文案刷成最新值。

## 三、验证

- 手机端：设置页显示「手机版本 1.0.15（67）」「检查更新 已是最新 ›」；
- 手环包内确认 `pages/about/about.js` 与 `index.js` 版本常量都是 `1.0.15`，无残留旧值；
- 手环装上 1.0.15 后任意操作一次，手机端「手环版本」即从 `—` 变为 `1.0.15`（旧包 1.0.14 没有顶层 `ver`，仍需等它 onShow 上报一次）。

# 2026-12-16 · 手机 1.0.14（66）：更新检测只认 APK 资产

> APK 224,508 B 已装机（`dumpsys` 报 `1.0.14` / 66），Release v1.0.14 已补上 `BandPilot-phone-1.0.14.apk` 与 `BandPilot-band-1.0.14.rpk`。

## 一、现象

手机端跑着 1.0.11，弹窗说「发现新版本 1.0.14 / 当前 1.0.11 → 1.0.14」，正文却是「本版仅手环改动…手机端无代码改动」；点「去下载」到 Release 页又确实没有 APK —— 自相矛盾。

## 二、根因

`UpdateChecker` 拿 `releases/latest` 的 **tag_name** 当手机最新版本，和 `BuildConfig.VERSION_NAME` 比。但本仓库一条 Release 同时管两端，v1.0.12 / v1.0.13 / v1.0.14 都只有手环改动、只换了 rpk，tag 照样往上走，手机端就误判。

更糟的是 `apkUrl` 拿到了却没用：「去下载」只打开 Release 网页，用户还得自己找包，那个页面根本没包。

## 三、改法

- 接口从 `/releases/latest` 换成 `/releases?per_page=20`，按发布时间倒序遍历，**跳过没有 `.apk` 资产的 Release**，取第一个带 APK 的。
- 版本号取自资产名（`BandPilot-phone-1.0.14.apk` → `1.0.14`），不用 tag。原因：v1.0.12 那条 Release 里躺的是 1.0.11 的包，按 tag 判会误报。
- `Latest` 增加 `apkVersion`，`MainActivity` 用它比较与展示；「去下载」直接开 `apkUrl`，只有资产被删才退回 Release 页。
- 顺带把 v1.0.14 的 Release 补上了 APK 和 rpk 两个资产。

## 四、验证

- 日志：`update check ok apk=1.0.14 tag=1.0.14`；
- 冷启动 7 秒内未出现「发现新版本」弹窗；
- Release 列表核对：v1.0.14 带 1.0.14 的 APK，v1.0.12 带的是 1.0.11 的 APK（新逻辑会正确判「已是最新」）。

# 2026-12-16 · 手环 1.0.14（53）：断连时页面级入口统一拦在门口

> 手机端无代码改动，仍 `1.0.11 / 65`；手环包已推 `/sdcard/Download/BandPilot-band-1.0.14.rpk`（74,238 B）。

## 一、漏掉的入口

手电/热点/飞行/截屏这些动作走 `send()`，开头有 `linkLive` 守卫，断连点下去会弹「未连接手机」。但**手势、应用、通讯、媒体/铃声/亮度二级页**这四类入口不走 `send()`，它们直接改本地状态或 `router.push`，断连时照样进得去：

- 应用页进去只剩空列表（列表靠手机 `list_apps` 给）；
- 通讯页进去没联系人（靠手机）；
- 二级页进去停在旧值上，加减才弹提示；
- 手势页最别扭：页面能开、能滑，真滑那一下才提示，中间白走一趟。

## 二、改法

新增 `needLink()` 统一守卫，`openCtl / openApps / openCall / cmdGesture` 四个入口开头调用，断连即 `toast('未连接手机')` 返回，清 `lastResult`。

`cmdGesture` 只在「打开」方向拦：手势模式已经开着时按钮语义是「关闭」，那是纯本地动作，断连也得能关掉，所以判断写成 `if (!this.gestureMode && !this.needLink())`。

`refresh` 故意不拦 —— 它就是用来检查连接的。

# 2026-12-16 · 手环 1.0.13（52）：读数收到右侧（4/4 + dBm）、WiFi 卡与蜂窝统一

> 手机端无代码改动，仍 `1.0.11 / 65`；手环包已推 `/sdcard/Download/BandPilot-band-1.0.13.rpk`（74,201 B）。

## 一、读数移到右侧

上一版把 `4/4` 跟在运营商名后面，单卡时右半边仍然空着。改成 `.simrow` 下拆「左运营商 / 右读数组」：

- 左：运营商名（截 5 字）；
- 右：`4/4` + `-92dBm` +（双卡）「上网中 / 切换」胶囊，三者用 `.simright` 横向聚合并靠右。

行宽核算（内容区 152px）：`中国广电` ≈44 + `4/4` ≈19 + `-92dBm` ≈38 + 胶囊 ≈22 + 间距 11 ≈ 134，留 18px 余量。

## 二、dBm 是新上屏的字段

`StatusCollector.collectCellular()` 一直在下发 `dbm`（`CellSignalStrength.dbm`，取不到时写 `-999` 哨兵），之前没有地方用它。新增 `sim1Dbm/sim2Dbm`：`dbm >= 0 || dbm <= -200` 一律返回空串，避免出现 `--999dBm` 这种假读数；断链同样返回空串。

格数和 dBm 分工：格数是概览（青 `#9fe1cb`），dBm 是精确值（灰 `#7f94a3`），字号都是 10px，没有放大。

## 三、WiFi 卡跟蜂窝不统一

根因是 WiFi 卡复用了瓦片专用的 `.trow`，而 `.trow` 是 `flex-direction: column`（电量/媒体/铃声/亮度都要"标签在上、数值在下"），于是 `WiFi` 和 `未知` 被竖着排，还带着 58px 的瓦片高度。

改法：WiFi 卡从 `.tile + .trow` 换成 `.celltile + .crow`，跟蜂窝卡完全同构 —— 一行、左标签右值、高度由 padding 决定（约 33px）。断连时两张卡都是「标签 … 未知」，等高、同色、同圆角。

## 四、清理

`.simleft` 样式删除（改由 `.simright` 承担）；`.simlv` 去掉 `margin-left`（改由父容器聚合定位）。

# 2026-12-16 · 手环 1.0.12（51）：蜂窝卡删信号条，只留 4/4 文本

> 手机端本次无代码改动，保持 `1.0.11 / 65` 不重装；手环包已推 `/sdcard/Download/BandPilot-band-1.0.12.rpk`（74,039 B），AstroBox 安装。

## 一、为什么删信号条

用户否掉了「4 根竖条 + 格数」并存的写法：`4/4` 和 4 根条表达完全同一件事，在同一行里重复占位；单卡时右侧没有胶囊，卡片右半边靠这两样东西撑重量，看着"堆"。

改法：模板里两处 `.sigbox` 整块删除，行结构退化成 `运营商 + 4/4` + 右侧胶囊。

## 二、连带清理

- 样式 `.sigbox` / `.sig` / `.sig.b1..b4` / `.sig.on` 共 9 条规则删除（模板已无引用，留着是死代码）。
- computed `sim1Lv` / `sim2Lv` 删除（它们只为信号条算 0–4，删条后没有任何引用）。
- `.simlv` 从"信号条旁边的补充数字"升为"唯一信号信息"：字号仍是 10px（用户要求手环字号不要放大），颜色 `#8fa6b4 → #9fe1cb` 提亮，`margin-left` 4 → 6px，避免看起来像运营商名的尾巴。

## 三、验收点

- 单卡：`中国广电 4/4`，右侧空；
- 双卡：两行各带格数，当前上网那张右侧实心胶囊，另一张描边「切换」；
- 格数取不到时显示 `--`，不是 `0/4`。

## 四、已知口径

手机端 `StatusCollector` 同时下发 `level`（0–4）与 `dbm`（-999 表示未取到）。本轮按用户「改回 4/4 这种」的最终指令只上屏格数，`dbm` 暂不上屏；若后续要看真实强度，改 `sim1Sig/sim2Sig` 一处即可复用现有字段。

> 手机 APK 已装机（`dumpsys` 报 `1.0.11`，进程存活、crash buffer 为空），手环包已推 `/sdcard/Download/BandPilot-band-1.0.11.rpk`（74,423 B）。

## 一、蜂窝卡：删「卡N」，补格数

- 行首 `'卡' + slot + ' ' + carrier` 改成只留运营商（截 5 字）。双卡两行靠运营商就能分清，卡号前缀纯占宽度。`slot` 字段仍由手机端下发，只是不再上屏。
- 单卡右侧原本空着（胶囊只在 `sims.length >= 2` 时出），补 `sim1Sig/sim2Sig` → `4/4` 这种数字，放在信号条右边，`--` 表示格数未取到。
- 布局变成：`运营商 + ▮▮▮▯ + 3/4`（单卡就此结束）／再加右侧胶囊（双卡）。

## 二、亮度下限 5 → 0

`coerceIn(5, 255)` / `clamp(..., 5, max)` 两端同时改成 0。5/255 ≈ 1.96%，就是手环上"最低只到 2%"的来源；Android 手动模式下 0 是合法的最暗档。

## 三、连点数字乱跳：A + D + B 三层

**A｜手环点击节流 250ms**（`tapGate`）
同一条命令 250ms 内只认一次。只拦"同一条命令"——按下立刻按上是两条不同命令，不拦，所以快速反向调节不卡。250ms 略大于蓝牙一次往返（60–150ms）。

**D｜回执回写真值**（`onAck`）
手机 `executeVolume` 回的是 `ok:music=79/150`、`executeBrightness` 回 `ok:brightness=123/255`，手环直接解析回写，不用等下一次状态包（原来要等 950ms 的校准拉取）。
关键细节：用 `volPending` 计数，只有在飞命令全部回执（归零）时才写 —— 否则早发出的旧回执会盖掉后一次点击的乐观值，又变回跳。发不出去（未连接）或 950ms 校准兜底时计数清零，不会永久卡住。
`fmtAck` 同时把亮度回执从"档位数字"改成百分比，与卡片/二级页同一个口径。

**B｜手机端命令串行**（`cmdHandler`）
`handleMessage` 跑在 sdk 回调线程上，连点时几条命令可能并发进 `executeVolume`，各自读同一个旧值再各自 `+step`，后写覆盖先写 —— 手环累加 3 档、系统只走 1 档。新增独立 `HandlerThread("band-cmd")`，音量和亮度命令按到达顺序串行执行，主线程只负责 `sendAck` 和 `pushStatusSoon`。`onDestroy` 里 `quitSafely()`。

## 验证

- 手环构建 `1.0.11 / 50`，74,423 B；手机构建 `1.0.11 / 65`，装机 `Success`，进程 `pidof` 有值、crash buffer 无记录；
- 待真机确认：蜂窝卡单卡右侧出现 `4/4`；亮度可降到 0%；媒体连点 5 下数字单调、不再回落。

# 2026-12-16 · 手机 1.0.19（71）：忽略此版本只管自动弹窗 + 不再弹空壳弹窗

> 手环不变（1.0.15 / 54）。手机包 `1.0.19 / 71`，227,252 B，已装机，资产已上传 v1.0.19 Release。

## 一、「忽略此版本」不再管住手动检查

- `checkUpdate` 里 `askPhone / askBand` 改成 `phoneNew && (manual || notIgnored(...))`：忽略记录只压「进应用时的自动检查」，用户主动点「检查更新」必须给弹窗。
- 顺带删掉「已忽略该版本，暂无更新版本」这条 toast —— 它就是被忽略记录误伤手动检查时说出来的。

## 二、两端都被忽略时不再弹空壳（真机复现）

- `doUpdateCheck` 在 `askPhone / askBand` 都为 false 时直接 return。此前会把 `false / false` 传进 `showUpdateDialog`：标题落到 `else` 分支显示「手环端有新版本 1.0.15」，正文一行没有、只剩一个「忽略此版本」按钮。
- 复现条件：两端 skip 记录都写过、自动检查命中。标题的 `else` 兜底也从「手环端有新版本 …」改成「有新版本」。

## 三、面向用户的文案

- 隐私声明页（弹层 + 全屏页两处）删掉副标题「BandPilot 腕舵 · 更新于 2026-12-05」：写死日期对用户没信息量。
- `已请求系统重挂通知监听器` → `已重新连接，正在恢复`；`已是最新：手机 X，手环 未知` → `已是最新 · 手机 X · 手环 Y`（手环未知时省略该段）。
- `AGENTS.md` 第 8 条按用户给的口径重写：一句话「动词 + 对象」概括 + 2～3 条极短要点，禁止技术名词与官方腔。

## 验证

- 同码测试包（versionName 压到 1.0.17 / versionCode 71）：自动检查 `manual=false`、两端 skip 都写过 → 不弹；点「检查更新」`manual=true` → 弹「手机端有新版本 1.0.19」，正文 `手机端 1.0.17 → 1.0.19`，手环 1.0.15 已是最新故不列入。
- 日志：`checkUpdate manual=false` / `manual=true`，`update check ok phone=1.0.19 band=1.0.15 tag=1.0.19`。
- 15 条历史 Release 正文按新口径全部重写，1.0.19 新建并上传资产。