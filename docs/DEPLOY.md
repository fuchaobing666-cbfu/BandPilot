# 真机部署步骤（小米 15S Pro + 手环 10 Pro）

## 实测进展（2026-12-01）

### 已验证通过 ✅

| 项 | 结果 |
|---|---|
| adb / 手机 | ✅ 已连接 `25042PN24C`，Android 17，1440×3200 |
| Android SDK | ✅ `E:\Sdk`，android-36 + build-tools 35 |
| JDK / Gradle | ✅ JDK 17.0.12 + **Gradle 9.5.0**（已下载解压到临时目录） |
| APK 编译 | ✅ BUILD SUCCESSFUL，装上手机无崩溃 |
| Bridge 服务 | ✅ 常驻运行，进程稳定 |
| 手环识别 | ✅ `connected node: id=2239133715 name=小米手环10 Pro 陶瓷版` |
| 状态推送定时器 | ✅ 每 3 秒触发一次 `pushStatus()` |

### 唯一剩余卡点 ⚠️

手机推送状态到手环时报错：
```
W/BandBridge: send status failed
com.xiaomi.xms.wearable.exception.AppNotInstalledException: app not installed
W/BandBridge: register listener failed  (同原因)
W/BandBridge: checkPermission failed  (not bond, 同原因)
```
**根因：手环侧 rpk 还没装**。装上手环 App 后这三类错误会自动消失，双向通信即可建立。这是预期行为，不是 bug。

### 仍未解决 ⚠️

- **AIoT-IDE**：本机未安装，手环 rpk 打包必须你手动操作
- **权限授权**：HyperOS 禁止 shell 执行 `pm grant`（`Neither user 2000 nor... has GRANT_RUNTIME_PERMISSIONS`），权限需在 App 内弹框授予或系统设置里开

---

## 分工

- **手机端（已完成）**：APK 已编译、已安装、服务已跑、已验证识别到手环
- **你来做**：安装 AIoT-IDE → 打包 rpk → 装到手环 → 点按钮验证双向链路

---

## Part A：手机端（已完成，供复现）

### A1. 编译 APK

```bash
cd /d/cbfu/HyperFly/band-remote/android
JAVA_HOME="/c/Program Files/Java/jdk-17" \
ANDROID_HOME="E:/Sdk" \
GRADLE_USER_HOME="/c/Users/EDY/.gradle" \
/c/Users/EDY/AppData/Local/Temp/vela-ref/gradle-9.5.0/bin/gradle.bat \
  assembleDebug --no-daemon
```
产物：`app/build/outputs/apk/debug/app-debug.apk`（已生成，3.0 MB）

> 版本锁定：**Gradle 9.5.0 + AGP 8.11.1**。Gradle 9.6+ 移除了 AGP 8.x 依赖的内部 API，会编译失败，切勿升级。

### A2. 安装 + 启动

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.example.bandbridge
adb shell am start -n com.example.bandbridge/.MainActivity
```
App 首次打开先弹「隐私政策与免责声明」，点「同意并继续」后才会申请权限并启动 Bridge 服务；不同意直接退出，服务也不会在后台启动（`BridgeService.onCreate` 同样有门禁，堵住开机自启）。同意之后每次打开自动启动服务，通知栏出现常驻通知即成功。

### A3. 权限（HyperOS 特殊）

`pm grant` 在此机被拒。用以下替代方式：

- **修改系统设置（WRITE_SETTINGS，亮度控制需要）**：系统设置 → 应用管理 → 腕舵 → 修改系统设置 → 允许。或者 App 界面有提示文字。
- **定位权限（WiFi SSID 需要）**：App 首次启动会弹框，点允许。
- **通知权限**：App 首次启动会弹框，点允许（否则前台服务通知异常）。

### A4. 盯日志

```bash
adb logcat -s BandBridge
```

健康日志（装上 rpk 后应该出现）：
```
I/BandBridge: permission DEVICE_MANAGER granted=true
I/BandBridge: message listener registered, tag=cmd
I/BandBridge: connected node: id=... name=小米手环10 Pro 陶瓷版
I/BandBridge: status push started, interval=3000ms
```

---

## Part B：手环端（必须你操作）

### B1. 安装 AIoT-IDE

官方文档页：`https://iot.mi.com/vela/quickapp/zh/guide/start/use-ide.html`

历史版本网盘（密码 `99E6`）：
`https://kpan.mioffice.cn/webfolder/ext/j6SfQsarf8I%40?n=0.18700074913007825`

### B2. 打包 rpk

1. 打开 AIoT-IDE → 文件 → 打开项目 → 选 `D:\cbfu\HyperFly\band-remote\quickapp`
2. **正常情况**：打开后顶部应出现 banner 按钮栏（打包/发布/模拟器…），右侧出现「开发向导」面板。若无 → 见下方「IDE 没识别项目」排查。
3. 按右侧开发向导装依赖（点「安装依赖」或终端 `npm i`）；已配 `.npmrc` 走国内镜像
4. 点顶部 banner「**打包**」按钮
5. 生成 `dist/` 目录，里面有 `.debug.rpk`（debug 包不需要签名）

#### ✅ 已实现命令行打包（不用 IDE 也能出 rpk）

依赖已装好（`npm install`，node_modules 就位），可直接在终端打包：

```bash
cd D:\cbfu\HyperFly\band-remote\quickapp
npm run build
```

产物：`quickapp\dist\com.example.bandbridge.debug.1.0.0beta.rpk`（约 78 KB，debug 包免签名）。
> 构建日志里会先显示临时路径 `.temp_quickapp\dist\...`，随后 "Migrate temporary project" 迁移到上面的正式路径。

#### IDE 没识别项目（中间空白、无 banner、无向导）

**现象**：只看到左侧文件树 + 中间 VS Code 欢迎页，没有打包按钮和开发向导。

**根因**：`package.json` 必须是真正的 Vela 快应用配置（含 `aiot-toolkit` 依赖和 `aiot build` 脚本）。占位版（只有 echo）不会被识别。

**已修复**：本项目 `package.json` 已换成真实配置；`src/manifest.json` 的 `deviceTypeList` 从 `band` 改为 `watch`（IDE 建项目时选的是 watch 卡片）；补了 `.npmrc`。

**操作**：在 IDE 里 `文件 → 关闭文件夹` 后重新打开 `quickapp` 目录，或 `Ctrl+Shift+P` → `Developer: Reload Window`。重新识别后 banner 和向导就会出现。

### B3. 安装 rpk 到手环

> 本项目统一用 **AstroBox**（免费开源，`moe.astralsight.astrobox`）。Minstall 已弃用，只在下面留一条历史记录，不再按它操作。

**AstroBox 方案**

1. 把打好的包推到手机下载目录：

   ```bash
   adb push quickapp\dist\com.example.bandbridge.debug.1.0.0beta.rpk /sdcard/Download/
   ```

2. 手机上先退出小米运动健康的设备连接（它占着蓝牙通道），再打开 AstroBox。
3. 连手环：点「自动检测」读 AuthKey；读不到就手动取——小米运动健康 → 我的 → 关于 → 连点最上方 App 图标 → 导出日志 → `Download/wearablelog/*.zip` 里的 `encryptKey`（32 位 hex）。
4. **设备 → 安装应用 → 本地文件** → 选这个 rpk → 加入队列 → **一键安装**，等 5～15 秒手环出进度条。
5. 手环应用列表出现「腕舵」即成功。**装完退出 AstroBox**：它连着 GATT 时腕舵拿不到节点，链路会显示「no bridge」。

**旧方案（已弃用）**：Minstall（`com.minstall.app`）也能装 rpk，但本项目统一改用 AstroBox，不再使用；下方「卡在连接中」的 RFCOMM 排坑对两个工具都适用，保留作参考。

#### ⚠️ 卡在"连接中..."的解决（实测踩坑，2026-12-01）

**现象**：authkey 已读出（`read_authkey 状态: FOUND`）、设备已扫描到（`bondState=12`），但点连接后一直转圈。

**根因（logcat 证据）**：`BleRfcomm: socket created, connecting...` 后无响应，卡在 `BluetoothSocket.connect()`。官方 `com.mi.health:device` 占着 RFCOMM 通道（`syncTimeToConnectedDevices` 持续通信）。Minstall 的"顶掉"机制在 connect **失败后**才触发（removeBond+createBond），但这里 connect 是**阻塞卡住**不返回，所以走不到失败分支 → 死锁。

**关键事实**：Minstall 源码注释明确——解除系统配对**不影响 authkey**（authkey 存手环固件，与系统配对无关）。所以解绑是安全的。

**解决步骤（必须手机手动，shell 无蓝牙开关权限）**：
1. 手机下拉快捷开关 → **关蓝牙**（强制断开所有 RFCOMM 连接，让 Minstall 卡住的 connect 失败）
2. 等 3 秒 → **开蓝牙**
3. Minstall 里**退出连接页重进**（或杀掉重开 App）→ 重新点「连接并认证」
   - 这次 connect 快速失败 → 触发 Minstall 的 removeBond + createBond 顶掉 → 系统弹配对确认，点允许
4. 连上后再装 rpk

> 注意：`am force-stop com.mi.health` / `kill -9` 都无效——它有系统守护会立刻重启。`svc bluetooth disable` 也被 HyperOS 拒绝（uid 2000 无 UPDATE_APP_OPS_STATS）。只有用户在系统 UI 里手动关蓝牙才行。

### B4. 验证

1. 手环装好后打开「腕舵」，直接显示电量/音量/亮度进度条（手环端无条款、无公告，不拦任何操作）
2. 点「音量 +」→ 手机 logcat 出现：
   ```
   I/BandBridge: volume music 7 -> 8 (max=15)
   I/BandBridge: ack sent: ok:music=8/15
   ```
   **手机没播音乐也能生效** ← 核心验证点
3. 手环顶部显示 `ok:...` 回执

---

## 收不到消息时

1. 手机 logcat 出现 `AppNotInstalledException: app not installed` → 手环 rpk 没装，回到 B3
2. 包名：手环 `manifest.json` 的 `package` == 手机 `PEER_PACKAGE`（都是 `com.example.bandbridge`）
3. 签名：debug 包两边都不签，理论上一致；若用 release 包则必须同证书
4. logcat 看 `permission DEVICE_MANAGER granted=`，false 要在手环上确认授权弹窗
5. WiFi 显示 `no-permission` → 定位权限没给或位置服务没开

## 已知限制

- 手环快应用退到后台可能收不到推送，本 Demo 打开 App 时显示
- 临时 root 重启失效；WRITE_SETTINGS 授权可能被重置
- 状态推送间隔 3 秒，改 `BridgeService.PUSH_INTERVAL_MS`
- `deviceTypeList: ["band"]` 待真机验证；打包报错就改 `"watch"`
- **HyperOS 禁止 shell `pm grant`**，所有权限必须在 App 内或系统设置里授予
