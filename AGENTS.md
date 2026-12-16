# 开发规则（每次改动都必须遵守）

> 给人和 AI 一起用：接手这个仓库先读这里。规则的落点是"下次少解释、少返工"，不是形式。

## 1. 交付即装得上：手机端更完，手环包同步推到手机

每次代码改动完成，必须让用户当场能测，不用等、不用问。

```powershell
# 手环端（prebuild 会自动把 manifest 的 versionName 同步进 APP_VER）
cd quickapp; npm run build

# 手机端
$env:JAVA_HOME='C:\Program Files\Java\jdk-17'
cd android; gradle assembleRelease

# 装机 + 把手环包推到手机 Download
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb push quickapp/dist/com.example.bandbridge.debug.<版本>.rpk /sdcard/Download/BandPilot-band-<版本>.rpk
```

- 手环包统一由用户用 **AstroBox** 安装，不用 Minstall；不要替用户在表上装。
- 两端版本号一起提，并在 `docs/CHANGELOG.md` 写清这轮两端各是什么版本。

## 2. 界面上只留状态和动作，不留解释

- 禁止：标语 / slogan、标题下的口号副标题、"使用方式"式长文卡片、把和用户对话里的提醒原样写进 UI。
- 弹层副标题只允许放真约束（`最多 10 个`、`60–900` 这类），不允许放解释性句子。
- 次要标签（dBm、重复的开关状态文字、"项目名称"这种和标题重复的行）不上界面。
- **删完如果看不懂，说明布局本身有问题：重排布局，而不是把说明文字加回去。**
- 新文案先自问：这行字用户不读会不会做错操作？不会就别写。

## 3. 一次改动，三端体验同时变好

| 视角 | 合格线 |
|---|---|
| 用户体验 | 打开就懂、点得到、数字口径统一（同一件事只有一种表达，如音量统一百分比） |
| 开发体验 | 少状态机、少特判；配置只认当前格式；删比加优先 |
| AI / 排查体验 | 关键路径有可检索日志（`config queued`、`config saved`、`checkUpdate`），日志能区分"没触发"和"失败了" |

三者不能靠牺牲其中一个换另一个；**也不允许为了改一处而影响现有功能**——改完必须真机走一遍主链路。

## 4. 开发阶段不为旧数据留兼容分支

- 不写 `needsXxx` 迁移判断、不写"兼容旧格式"的解析兜底、不留只为旧值存在的伪字段。
- 旧数据直接丢弃，用新数据重新测；格式变了就改两端，不背历史。
- 只有当"旧数据仍在生产环境跑且无法重置"时才例外，且必须在 CHANGELOG 里写明理由。

## 5. 改动的收口标准

1. 两端编译通过；
2. 手机端装机、手环包推到 Download；
3. 主链路真机验证（配置下发 / 状态刷新 / 新增功能各一次），日志留证；
4. `docs/CHANGELOG.md` 记录：改了什么、为什么、验证到哪一步、还差什么；
5. 提交信息说清"用户可见的变化"，不写"update"、"fix bug"这类空话。

## 6. 代码位置速查

- 手机端：`android/app/src/main/java/com/example/bandbridge/`（`BridgeService` 协议与命令、`StatusCollector` 状态、`MainActivity` 全部 UI、`UpdateChecker` 版本检查）
- 手环端：`quickapp/src/pages/index/index.ux`（首页 / 手势 / 二级页，一个文件容纳模板+逻辑+样式）、`phone.ux`（通讯）、`about.ux`（个人设置）
- 协议 tag：`status`、`config`、`apps`、`loop`、`record`、`music`、`callcfg`、`cmd`；新增类型必须同步两端 + CHANGELOG。
- 目录与入库边界见 `docs/REPOSITORY-RULES.md`。

## 7. Vela 写法红线（踩过的坑）

- **computed 之间只能读值，不能当函数调用。** `computed` 里每个方法都被包装成 getter：`this.sim1()` 实际是先取 `this.sim1` 的值再调用，值不是函数 → 抛异常 → **整个子树渲染中断**（症状：卡片只剩标题，下面几行和右侧文字全消失）。需要共用逻辑就各自内联，或把 helper 放 `methods`（`methods` 里可以互相调用）。
- 同类症状排查顺序：卡片塌陷只剩一行 → 先怀疑 computed 炸了，再怀疑数据没到（看手机端日志 `cellular sims=N`）。

## 8. Release 说明只写用户看得见的变化

`docs/CHANGELOG.md` 是给开发和 AI 看的（可以写类名、日志、踩坑过程）；GitHub Release 是给装包的人看的。两者口径必须分开，别把前者原样贴到后者。

- 标题写成 `版本号 · 一句话`，一句话概括这一版用户能感觉到什么，不堆改动点、不带 versionCode。
- 正文固定两段式：先一行「动词 + 对象」的概括（`优化公告显示布局` / `修复断连显示` / `新增版本查看`），再列 2～3 条极短要点，每条一个动作或一处变化。
- 正文一律第二人称视角、生活词，不解释原因、不讲做法、不写「因为…所以…」。参照样板：

  ```
  优化公告显示布局
  - 精简显示，去掉历史部分
  - 优化公告栏显示位置
  - 优化交互逻辑
  ```

- 禁止出现：内部实现（类名、方法名、字段名、队列、回调、状态机、日志片段、`WRAP_CONTENT`、`fetchNote`、`tag 精确匹配` 这类词）、versionCode、资产清单（页面下方已经自动列 Assets）、需求原文与任务口吻（「已按要求」「需求：…」）、官方腔（「本次更新包含以下内容」）。
- 只保留"不读会做错操作"的约束：手环包用 AstroBox、两端要配套装、混装会连不上。
- 写完自问两句：这句是给装包的人看的，还是给自己看的？装包的人看完知道能干什么吗？答不上就重写。