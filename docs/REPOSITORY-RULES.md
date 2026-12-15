# 仓库目录与入库规则（后续开发必须遵守）

> 本仓库用 git 管理**源码、配置、文档**；截图、抓包 dump、历史安装包、反编译产物、构建产物都属于本地调试材料，不入库。新增文件前先对照本表归类。
>
> **开发交付纪律（交付即装上、界面只留状态与动作、三方体验同时变好、开发阶段不留历史兼容）统一写在仓库根 `AGENTS.md`，改代码前先读它。** 本文件只管"文件放哪、进不进库"。

## 1. 顶层目录结构

```
band-remote/
├── README.md                 # 项目总览（入口）
├── AGENTS.md                 # 开发规则：交付纪律、文案底线、三端体验（改代码前必读）
├── .gitignore                # 忽略规则（与本文件一致）
├── docs/                     # 文档（入库）
│   ├── DEPLOY.md             # 真机部署步骤（手机端 / 手环端 / 排坑）
│   ├── REPOSITORY-RULES.md    # 本文件：目录约定与入库边界
│   ├── CHANGELOG.md          # 逐轮版本迭代记录（历史，不再回写 README）
│   └── 手机部署教程-小米.md     # 面向真机的部署图文教程
├── quickapp/                 # 手环侧 Vela 快应用（源码入库）
│   ├── src/pages/             # index（首页+隐私门禁）、about（个人设置）、apps、phone
│   ├── src/common/            # 图标：icon.png（桌面）、profile.png（个人设置入口）
│   ├── src/utils/             # interconnect 封装
│   ├── tools/                # 图标生成脚本与候选图标等设计源文件
│   ├── sign/debug/           # 调试证书（certificate.pem 入库，private.pem 忽略）
│   ├── package.json
│   ├── package-lock.json
│   └── .npmrc
├── android/                   # 手机侧 Bridge App（源码入库）
│   ├── app/src/              # Kotlin 源码、Manifest、res 资源
│   ├── app/libs/             # 本地 AAR 依赖（xms-wearable-lib，入库）
│   ├── app/proguard-rules.pro
│   ├── build.gradle / settings.gradle / gradle.properties
├── tools/                     # 跨端本地脚本（入库），如 pull-logs.ps1
├── debug/                     # 【忽略】本地调试材料，按类别分文件夹存放
│   ├── screenshots/         # 手机 / 手环截图（png、jpg）
│   ├── ui-dumps/             # UI 层级 XML dump
│   ├── apk/                  # 历史 APK、第三方安装包
│   ├── packages/             # 历史 RPK、zip 等打包产物
│   ├── dumps/                # dexdump、manifest、日志导出等大文本
│   ├── video/                # 录屏 mp4
│   ├── rpk-snapshots/        # 各版本 RPK 解包快照（rpk_check_*）
│   └── apk-extracted/        # APK 反编译 / 解包目录
├── logs/                      # 【忽略】手机端拉回的运行日志
└── .workbuddy/               # 【忽略】Agent 本地工作目录（记忆、临时脚本）
```

## 2. 入库 vs 忽略边界

| 类别 | 入库 | 忽略（本地保留，不提交） |
|---|---|---|
| 快应用源码 | `quickapp/src/`、`quickapp/tools/`、`package.json`、`package-lock.json`、`.npmrc` | `node_modules/`、`build/`、`dist/`、签名私钥 |
| 手机 App 源码 | `android/app/src/`、`app/libs/*.aar`、gradle 配置、proguard | `android/.gradle/`、`.kotlin/`、`build/`、`app/build/` |
| 文档 | `docs/` 下全部 `.md` | — |
| 调试材料 | 一律不入库，放 `debug/` 对应子目录 | 截图、XML dump、APK/RPK/zip、录屏、dexdump、解包目录、版本快照 |
| 日志 | — | `logs/`、`*.log` |
| 密钥 | 仅调试公钥证书 `certificate.pem` | 所有私钥：`private.pem`、`*.key`、`*.keystore`、`*.jks` |

## 3. 新增文件怎么放

1. **写代码**：手环代码进 `quickapp/src/`，手机代码进 `android/app/src/`；通用脚本放 `tools/`。
2. **截图 / dump / 安装包**：不要扔在根目录。按扩展名或用途放进 `debug/` 对应子目录；`debug/` 已整体忽略，不会污染暂存区。
3. **文档**：新说明写进 `docs/`；README 只放项目总览、架构、快速入口，**逐轮迭代记录写到 `docs/CHANGELOG.md`**，不再往 README 里堆长段落。
4. **构建产物**：`quickapp/dist/*.rpk`、`android/app/build/outputs/**` 由工具生成，忽略即可，不要手动复制进源码目录。
5. **本地配置**：含个人路径、token、私钥的文件不要入库；确需模板时放一份脱敏样例。

## 4. 命名约定

- 调试截图：`<页面或功能>_<序号>.<png|jpg>`，例如 `console2.png`；缩略图加 `_small` 后缀。
- UI dump：`<标识>.xml`，统一放 `debug/ui-dumps/`。
- 版本快照目录：`rpk_check_<版本号>`，放 `debug/rpk-snapshots/`。
- 源码目录名用小写英文；文档文件名可中文，但不要带空格和特殊符号。

## 5. 提交前自检

```powershell
git status --short          # 确认暂存区没有截图/APK/日志/node_modules
git check-ignore -v <文件>  # 某文件没被忽略时，用这条查命中的规则
```

- 若 `git status` 里出现 `.png/.jpg/.xml/.apk/.rpk/.zip/.mp4/.txt`，说明放错位置了，先归置到 `debug/` 再提交。
- 首次提交前确认 `quickapp/sign/debug/private.pem`、`logs/`、`debug/`、`.workbuddy/` 都在忽略列表内。

## 6. 关键技术约束（改动时不要破坏）

- 两端包名必须一致：`com.example.bandbridge`（手环 `quickapp/src/manifest.json` ↔ 手机 `applicationId`）。
- 两端签名必须一致，否则消息静默丢失；release 包必须用同一证书。
- 状态 / 控制协议 tag：`status`、`config`、`apps`、`loop`、`record`、`music`、`callcfg`、`cmd`，新增消息类型要在 `docs/CHANGELOG.md` 记录协议字段。
- Gradle 9.5.0 + AGP 8.11.1 为锁定版本，Gradle 9.6+ 会移除 AGP 8.x 依赖的内部 API，不要随意升级。
