# X For Webview

> 非官方 X（Twitter）Android 客户端：后台 WebView 承载 X 移动网页并拦截 GraphQL，上层使用原生 Java + XML 界面。

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Android-8.0%2B-green.svg)]()
[![Version](https://img.shields.io/badge/version-1.3.0-black.svg)]()

## 项目简介

X For Webview（包名 `com.xfw.webview`，工程名 XFW）是一个侧载优先的 Android 第三方 X 客户端。应用使用隐藏的后台 WebView 加载 `x.com`，通过注入脚本观察 X 网页自身的 `fetch` / `XMLHttpRequest` GraphQL 请求，再把归一化后的帖子、用户、媒体和评论数据交给原生 RecyclerView、详情页与媒体查看器渲染。

项目目前以 **Java + XML** 为主，没有引入 Kotlin 业务代码；`minSdk 26`，`targetSdk 34`，使用 AndroidX、Media3 ExoPlayer 和 WebView。

核心功能已经基本定版，后续会持续补充小功能、修复 X 网页结构变化带来的兼容问题。

## 功能特性

- 原生主页信息流、下拉刷新、触底加载、缓存秒开与分数预算淘汰。
- 原生搜索：全部、最新、用户、媒体四个分栏，支持持续分页。
- 原生个人主页 `ProfileActivity`：点击主页、帖子详情、评论区、搜索用户或底栏「我」的头像 / 昵称进入；显示背景图、头像、名称、简介、位置、网站、关注 / 粉丝 / 帖子数，支持关注、私信跳转、下拉刷新和帖子分页。
- 帖子详情与评论列表，支持点赞、转推、收藏、回复和发帖。
- 全屏媒体查看器：多图 / 多视频 / GIF 左右滑动、双指缩放、双击放大、拖动关闭。
- Media3 ExoPlayer 分段缓冲、清晰度切换、倍速、长按 2X、GIF 循环播放。
- 信息流外层 GIF 静音自动播放，视频停留后静音自动播放，并按可见比例切换当前播放器。
- 离线下载（测试功能，默认关闭）：独立的离线缓存界面与存储，不混入主界面普通缓存；支持按媒体帖 / 文本帖配额手动缓存、评论开关与条数上限 / 全部加载、作者头像与显示名开关、图片持久缓存、可调有效期自动清理、按条数从末尾清理、单条删除。
- 离线缓存后台化与悬浮操作面板：离开离线缓存界面后继续在后台构建缓存（前台服务通知栏可查看进度 / 停止），仅主动停止或进程被杀时结束；操作区可收起为右上角悬浮球，支持拖动与锁定。
- WiFi 自动缓存更新：可设置缓存有效期前 1–24 小时或过期后，仅在未计费 WiFi 下自动刷新离线缓存（JobScheduler 周期检查；应用在前台时复用主引擎，否则使用短时后台无界面引擎）。
- 登录 / 网页覆盖层稳定性：支持 Google 等 OAuth 弹窗（多窗口）、覆盖层空白页检测与自动重试、渲染进程崩溃自动重建，以及主框架加载错误重试界面。
- 离线互动（测试功能，默认关闭）：离线缓存详情内可点赞 / 回复，操作进入本地队列（最多 50 条，同帖点赞合并），联网且后台引擎就绪后自动顺序补发。
- WebView 媒体权限：内置浏览器与覆盖层网页请求摄像头 / 麦克风时会提示来源并走系统运行时权限；无界面的后台引擎一律拒绝摄像头 / 麦克风请求。
- 帖子翻译：自动翻译与手动翻译，支持 Google、DeepL、DeepLX 等第三方端点回退、超时重试和 429 冷却。
- 高级参数二级入口：主页缓存分数、媒体 / 文本帖分值、自动播放阈值、首帧超时、重试次数、翻译超时与重试次数等。
- 通知、消息、我等页面复用 X 网页覆盖层，并提供原生底栏守卫。
- 完整 WebView 模式作为兜底，可直接显示 X 网页。
- 可选代理应用唤起：默认 Clash，也支持手动填写任意包名或从已安装应用列表选择。
- 设置页可导出运行日志，便于反馈接口和播放问题。

## 工作原理

```text
x.com 移动网页
   │ 后台 engine WebView 全尺寸加载
   ▼
xfw_hook.js（document-start 注入）
   ├─ 观察 fetch / XHR 中的 GraphQL 请求与响应
   ├─ 提取 operationName、queryId、headers、features、variables 模板
   ├─ 归一化帖子、用户、媒体、评论等数据
   └─ 通过 JS Bridge 调用原生方法
   ▼
EngineController
   ├─ queryId 注册表与脚本扫描
   ├─ GraphQL 指令下发
   └─ 事件总线连接主页、搜索、详情和媒体页
   ▼
原生 UI（RecyclerView / TweetDetailActivity / MediaViewerActivity）
```

登录态直接复用 WebView 的 Cookie 和 X 网页请求头，应用不内置固定 Bearer Token，也不保存用户密码。

## 构建方式

### 环境要求

- JDK 17
- Android SDK Platform 34
- Android SDK Build-Tools 34.0.0
- Gradle 8.9（仓库附带 Wrapper 后可直接使用 `./gradlew`）
- Android 8.0（API 26）及以上设备

### 调试构建

```bash
./gradlew assembleDebug
```

产物路径：

```text
app/build/outputs/apk/debug/app-debug.apk
```

### Release 构建

```bash
./gradlew assembleRelease
```

Release 包默认不包含签名配置；正式签名需要自行配置 keystore，不要把 `.jks`、`.keystore` 或密码提交到仓库。

### 安装到设备

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

安装后打开应用并登录 X 账号。若当前网络无法直连 X，可在设置中开启代理应用自动唤起，或切换到完整 WebView 模式排查。

## 已知限制与风险

1. **X 私有 GraphQL 接口不稳定**

   X 网页端的 `queryId`、`operationName`、`features`、`data-testid` 和 DOM 结构都可能随时变化。项目会自动扫描并缓存 queryId，但无法保证所有操作长期可用。若某个功能突然失效，欢迎在 GitHub Issues 反馈，并附上设置页导出的日志。

2. **翻译目前不是 X 官方 Grok 翻译链路**

   当前翻译功能使用 Google、DeepL、DeepLX 等第三方公共端点作为回退，可能受到网络、限流、地区和接口变更影响。X 官方 Grok 翻译的具体请求格式尚未接入；后续若完成真机抓包和接口确认，会优先改为官方链路，第三方端点仅作为兜底。

3. **媒体地址具有时效性**

   X 的图片和视频 CDN 地址通常带签名或时效参数。旧缓存中的媒体可能过期，刷新主页或详情后会获取新地址。

4. **没有推送服务**

   当前版本不包含后台推送，引擎 WebView 也不会在应用进程被系统回收后常驻。前台浏览、主页刷新和详情加载不受影响。

5. **离线下载为测试功能**

   离线下载内容只存放在独立 `OfflineStore` 中，只能从「设置 → 离线下载」进入的独立界面查看，不会出现在原生主页，也不会与主页普通缓存合并。图片 / 头像 / 媒体缩略图会持久保存；视频与 GIF 本体也会完整下载到私有目录（优先最高画质，占用空间较多），离线播放自动优先使用本地文件。离线点赞 / 回复为实验队列，最多排队 50 条，删除或过期对应帖子时会同时移除相关待同步操作。WiFi 自动更新由 JobScheduler 调度，系统可能按省电策略延迟触发；部分国产 ROM 需要允许自启动 / 后台运行并关闭对 XFW 的省电限制。

6. **代理应用列表权限**

   为了在设置页列出已安装代理应用，清单中包含 `QUERY_ALL_PACKAGES`。若未来上架 Google Play，需要按商店政策说明用途，或改为更窄的 `<queries>` 声明。

7. **非官方项目**

   本项目与 X Corp. 没有隶属、背书或合作关系。X、Twitter 及相关图标、名称和商标归其权利人所有。

## 反馈与交流

- GitHub Issues：<https://github.com/ChenXi2903/XForWebview/issues>
- B 站维护者：**晨曦_ChenXi**
- QQ 群：目前尚未建立；后续若开放，会在本 README 和 Release 页面补充群号。

提交 Bug 时建议附上：

1. 手机机型与 Android 版本；
2. XFW 版本号；
3. 复现步骤；
4. 设置页导出的日志；
5. 相关截图或录屏（如界面显示异常）。

## 贡献

欢迎提交 Issue、日志、修复和小功能 PR。提交代码前请确保：

- 不提交 `local.properties`、keystore、Token、APK、构建产物或本地缓存；
- 改动尽量聚焦，避免混入无关格式化；
- 涉及 GraphQL 或 X 网页结构时，尽量附上真机日志和请求信息。

## License

本项目使用 [Apache License 2.0](LICENSE) 开源。
