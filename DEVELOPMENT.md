# XFW 开发基准与维护交接手册

> 适用工程：`XFW`（X For Webview，包名 `com.xfw.webview`）
> 最近更新：2026-12-29
> 当前工程版本：`versionName 1.5.0` / `versionCode 8`（GitHub 正式发布版；详情见「版本与交付状态」）

这份文件是给后续维护者或 AI 的**开发基准**：先读它，再动代码。它记录当前功能边界、关键实现位置、参数默认值与范围、构建签名方式、已知坑和改动检查清单。**本文件不包含任何签名口令或密钥内容**，也不要把密钥、密码、附件里的密钥文件写进仓库或文档。

---

## 1. 项目概览

XFW 是非官方 X（Twitter）Android 客户端替代方案：

- 后台全尺寸 WebView 打开 `x.com`，注入 `assets/xfw_hook.js` 观察页面自己的 `fetch` / XHR GraphQL 请求；
- 把帖子、用户、媒体、评论等数据归一化后，交给原生 Java + XML（RecyclerView、Activity）渲染；
- 同时保留完整 WebView 兜底模式、未登录演示模式；
- 纯 Java + XML 业务代码，AndroidX + Media3 ExoPlayer；`minSdk 26`，`target/compileSdk 34`，Java 17。

核心目录（相对工程根 `XFW/`）：

| 路径 | 作用 |
| --- | --- |
| `app/src/main/java/com/xfw/webview/` | 业务源码 |
| `app/src/main/res/layout/`、`values/`、`drawable/` | XML 布局、字符串、主题、图标与背景 |
| `app/src/main/assets/xfw_hook.js` | X 网页数据拦截与归一化脚本 |
| `app/src/main/assets/xfw_overlay_guard.js` | 网页覆盖层/空白页守卫脚本 |
| `app/src/main/assets/demo/` | 演示模式内置图片与 `demo_clip.mp4` |
| `app/src/main/java/com/xfw/webview/data/` | `Prefs`、`FeedStore`、`OfflineStore`、帖子模型与评分/去重 |
| `app/src/main/java/com/xfw/webview/ui/` | 列表适配器、图片加载、Dock、滑杆、数值行等 UI |
| `app/src/main/java/com/xfw/webview/util/` | 主题、翻译、日志、清晰度、回顶球、Toast 等 |
| `app/src/main/java/com/xfw/webview/net/`、`web/` | 连通性探测、代理拉起、Web 引擎控制器/事件总线 |
| `FocusDemo/`（工程同级目录） | 液态玻璃/夏夏设计风 UI 实验场，不参与 XFW 构建；Dock 与滑杆方案从这里验收后移植 |

**重要约束（务必遵守）**

1. 默认只做本地签名个人测试包；**不要主动 commit、push、上传 GitHub 或发版**，只有用户明确要求时才做。
2. 小修复/本地测试包**不升版本号**；只有用户明确要求升版本/发布时才改 `versionCode` / `versionName` 并同步其他文件。
3. 用户要求所有交流、进度汇报用**中文**；简洁口语化。
4. 界面与逻辑不要赶工；改完至少完整自查，跑 `assembleRelease lintRelease`（Lint 必须 0 error）。
5. 签名沿用同一张旧证书（见「构建与签名」），不要换证书，也不要把口令写入文档/代码/回复。

---

## 2. 当前版本与交付状态（2026-12-29）

| 项目 | 状态 |
| --- | --- |
| `app/build.gradle` | `versionCode 8`，`versionName "1.5.0"`（2026-12-29 正式发布版） |
| GitHub Release | `v1.5.0`：`XForWebview-1.5.0.apk`（5,706,646 bytes，SHA-256 `ec7565d9417982558e2aba62f48dce131cf66b309ac142b3e8f747ac113b154d`，旧证书签名） |
| 历史交付 | `XForWebview-1.5.1-settings-test.apk`（设置改版本地测试包，vc7/1.5.1）、`XForWebview-1.5.1.apk`（vc7，修复 Dock 高光）、`XForWebview-1.5.0.apk` 旧测试包已被正式 1.5.0 覆盖、`XForWebview-1.3.0.apk` 为上一正式版 |
| `XFW/update.json` | 已同步为 1.5.0 / versionCode 8，URL 指向 v1.5.0 Release，sha256 与正式包一致 |
| `XFW/README.md` | 版本徽章已更新为 1.5.0，已补充 1.5 新功能列表 |
| Git | 已在 `main` 提交并推送至 `ChenXi2903/XForWebview`（正式发布提交） |
| 真机验证 | 无设备/模拟器，设置二级页/滑杆/About 链接/Dock 标签隐藏等仍待真机确认（已随 1.5.0 分发） |

**版本记录摘要**

- **1.5.0（versionCode 6，本地测试）**：把已验收的 FocusDemo 液态玻璃 Dock 合入主线；Dock 常态灰色选中胶囊，按压在手指位置透出大块墨色玻璃，松手单向滑回并缩成灰胶囊（不双弹）；加入 5 标签文字；设置新增「Dock 液态玻璃」开关与「暖橙」「清新浅绿」两种强调色。
- **1.5.1（versionCode 7，本地测试）**：删除 Dock 大玻璃里所有直线白线高光，改为沿圆角胶囊外弧/内弧的曲面高光（左上主弧、左上内弧、右上短弧、左下冷白弧、右下主题色细色散弧），柔化外沿与内倒角。
- **设置改版（本地测试 vc7）**：设置首页拆五大板块；新增 `SettingsSectionActivity`；高级参数弹窗与离线参数弹窗全部平铺到二级页；新增 `XfwSlider` + `NumberSettingView`；新增 Dock 标签开关、信息流文字缩放、信息流自动播放总开关、离线媒体/文本条数上限（接入抓取逻辑）；关于页改为姓名+蓝色可点/可长按复制的项目链接+版本号+检查更新。
- **1.5.0 正式版（versionCode 8，2026-12-29 发布）**：汇总以上全部改动正式发布；`update.json`、README 徽章、DEVELOPMENT.md 同步；GitHub Release `v1.5.0` 上传 `XForWebview-1.5.0.apk`。

---

## 3. 总体架构与核心流程

### 3.1 入口与运行模式

`MainActivity` 是单任务（`singleTask`）核心壳，约 3000 行，负责：

- 设置主题、初始化底栏 `LiquidDockView`（5 个标签：主页/搜索/通知/消息/我）、信息流与搜索 `RecyclerView`、下拉刷新、回顶球、WebView 覆盖层与登录流；
- **工作模式三选一**（`Prefs.workMode()`）：
  - `0 原生渲染`：隐藏 WebView 加载数据，原生卡片展示；推荐；
  - `1 完整 WebView`：整个界面显示 X 移动网页；
  - `2 演示模式`：免登录，用 `DemoContent` + `assets/demo/` 展示示例帖子/图片/视频；
- 工作模式或主题签名（`Prefs.themeSignature()` = `accent:bg`）在设置页改过后，返回 `MainActivity.onResume` 会比较并 `recreate()`；
- 返回键二级语义：主页返回先提示再退出。

### 3.2 数据抓取与渲染

- `web/EngineController.java`：管理后台 WebView（UA、Cookie、注入脚本、重建、登录态检测 `hasAuthCookie()`）。`MainActivity` 创建并持有主引擎；离线缓存用 `OfflineEngineHost` 按需复用或临时创建无界面引擎。
- `web/EngineBus.java`：引擎与 UI 间的回调/事件总线（帖子、详情、评论等）。
- `web/WebPermissionHelper.java`：WebView 权限请求处理。
- `assets/xfw_hook.js`：拦截 X 页面 GraphQL 响应，按 `Prefs.getQueries()/putQueries()` 记录接口编号，归一化成 `Tweet`/用户/媒体/评论。**X 私有 GraphQL 接口和字段会变，这是功能脆弱性的根源，不是 GraphQL 本身的问题**；拦截失效时优先查 hook 日志与接口编号。
- `ui/TweetAdapter.java`：信息流/搜索/离线列表卡片绑定、媒体槽位、自动播放引擎、文字字号缩放；`ui/ImageLoader.java`：图片加载与持久缓存；`MediaViewerActivity`：全屏媒体查看；`TweetDetailActivity`：帖子详情/评论/互动；`ProfileActivity`：个人主页（先预填充主页已加载的头像/姓名，再异步加载其余信息）；`WebBrowserActivity`：网页弹窗。

### 3.3 信息流缓存、翻译与自动播放

- `data/FeedStore.java` + `PostScoring`：主页缓存按分数计（纯文本 1 / 纯图片 2 / 纯视频 5 / 图片+视频混合 6），上限 `Prefs.homeScoreLimit()`（120–2000，默认 420），满额按最旧优先清理最旧 40 条；媒体帖分值 `homeScoreMedia`（1–50，默认 5）与纯文本帖分值 `homeScoreText`（1–20，默认 1）可调，需保证媒体分值 >= 文本分值。
- `util/TranslationService.java`：自动翻译（`autoTranslate` 默认开）+ 单帖手动翻译；超时 `translateTimeoutSeconds`（4–15，默认 8），重试 `translateMaxRetries`（0–5，默认 5）；译文与状态缓存本地；优先保留后续接入 X 官方翻译的方向（当前第三方兜底）。
- `ui/TweetAdapter.java` 自动播放：
  - `videoDwellSeconds`（1–15，默认 3）：视频停留多久才起播；
  - `videoStartPercent`（50–100，默认 80）与 `activeKeepPercent`（0–50，默认 10，必须 < 开始比例）：开始播放/保持播放的可见比例；
  - `gifStartPercent`（10–100，默认 35）：GIF 自动循环门槛；
  - `videoTimeoutSeconds`（3–30，默认 12）/ `videoMaxRetries`（0–5，默认 3）；`gifTimeoutSeconds`（2–30，默认 8）/ `gifMaxRetries`（0–5，默认 5）；
  - **总开关** `Prefs.autoplayEnabled()`（默认 true）：在 `evaluateAutoplay()` 与 `startAutoplay()` 双重拦截；关掉后视频/GIF 不再自动播，仍可手动点开；
  - 解析视频清晰度用 `util/VideoQuality.java`：按设备屏幕短边/分辨率匹配相近画质（720P 锁 720P，1080P/1.2K/1.5K 限制约 1080–13xxP 不选 2160P，2K 可向上，识别 12XX/13XX 非标准分辨率，无法识别降级 1080P）。
- 信息流文字大小：`Prefs.feedTextScale()`（85–125，默认 100）在 `TweetAdapter` 里缩放正文、译文、引用帖字号；`MainActivity.onResume` 检测变化后 `notifyDataSetChanged()` 刷新 `feedAdapter` / `searchAdapter`。

### 3.4 离线缓存与手动缓存

- **离线缓存（默认关闭，标记测试功能）**：`OfflineCacheActivity`（独立 UI，左右两个标签页：默认缓存 / 手动缓存）、`OfflineCacheManager`（抓取/逐帖完整落盘流水线）、`OfflineCacheService`（前台服务通知）、`OfflineEngineHost`、`OfflineAutoCacheScheduler`/`OfflineAutoCacheJobService`（WiFi 自动刷新）、`OfflineStore`、`OfflineActionQueue`、`util/OfflineVideoStore`、`net/OfflineNetworkMonitor`。
- 逐帖完整落盘：评论、图片、视频/GIF 全部完成后立即写入 `OfflineStore`，进度按帖子数量显示；中断/暂停/退出后已完成的帖子仍可浏览；停止缓存只由当前存活 Activity 持有、Activity/进程消失即终止。
- 默认缓存受预算与有效期影响，过期自动清理，可按条数从末尾清理与单条删除；**手动缓存**（`ManualCacheManager`）是独立空间，不受有效期影响，只支持手动删除/批量删除。
- 离线缓存参数（都在设置 → 离线缓存 二级页，改动即时保存；`Prefs` 中有范围夹紧）：

| 参数 | Prefs 方法 | 默认 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| 启用离线缓存 | `offlineCacheEnabled` | false | — | 关闭后禁止新缓存，已有内容可管理 |
| 非文本帖条数上限 | `offlineMediaLimit` | 40 | 0–200 | 图片/视频/混合帖最多条数；0=不限；`OfflineCacheManager.selectPosts()/selectableStats()` 已接入 |
| 纯文本帖条数上限 | `offlineTextLimit` | 120 | 0–500 | 纯文本帖最多条数；0=不限；同上 |
| 分数预算 | `offlineScoreLimit` | 420 | 1–5000 | 文本 1 / 图片 2 / 视频 5 / 混合 6；达到即停止抓取 |
| 缓存有效期 | `offlineMaxAgeDays` | 7 | 1–30 天 | 默认缓存过期清理；手动缓存不受影响 |
| 保留评论 | `offlineKeepComments` | true | — | 关闭后不抓评论 |
| 每帖评论条数上限 | `offlineCommentLimit` | 15 | 1–200 | 保留评论且未开「全部评论」时生效 |
| 尽量全部评论 | `offlineAllComments` | false | — | 忽略条数上限，单帖硬上限 `OFFLINE_ALL_COMMENTS_HARD_MAX=300` |
| 保留作者信息 | `offlineIncludeAuthor` | true | — | 关闭后剥离作者信息 |
| 离线点赞/收藏/回复 | `offlineInteractions` | false | — | 离线操作入队，联网补发，上限 `OFFLINE_ACTION_QUEUE_MAX=50` |
| 仅 WiFi 自动更新 | `offlineAutoWifi` | false | — | 仅未计费 WiFi，JobScheduler 每 15 分钟检查；空/过期/进入提前量时自动刷 |
| 有效期前提前刷新 | `offlineAutoLeadHours` | 24 | 1–24 小时 | 距过期还有这么多小时时允许自动刷新 |

- 条数上限逻辑：`selectableStats()` 在同一预算/条数规则下统计选中分数、文本数、媒体数；`quotaReached()` 在分数达标，或**同时**设置了非零文本/媒体上限且两类都装满时结束抓首页。只设一种上限时，另一种继续按预算/最大页数抓取。

### 3.5 其他功能与约束

- `net/ConnectivityProbe.java` + `ClashLauncher`：启动探测 `x.com` 连通性（`probeOnStart` 默认开）；不通时可自动拉起代理应用（`autoClash` 默认关，默认包名 `com.github.kr328.clash`，支持填写/选择任意应用）；手动探测与打开应用在设置 → 网络与数据。
- `clash` 入口文案按所选应用区分：默认 Clash 显示「打开Clash/正在打开Clash」，其它应用显示「打开梯子/正在打开梯子」。
- 网页标签守卫 `tabGuard`（默认开）：网页自带底栏里的主页/搜索点击后返回 XFW 原生页。
- 回顶球：`util/FloatingBackToTop.java`，主页与离线缓存界面右下角可拖动；设置可开关（`backToTopEnabled` 默认开）。点一次提示再点、双击直接回顶。
- 焦点通知：已按用户真机测试结果删除小米超级岛专属逻辑，只保留 Android 原生焦点通知链路；更新下载在焦点通知里显示进度/百分比，完成后发普通通知，点击弹窗走系统安装请求。
- 应用内更新：`UpdateManager`（读取 GitHub 更新清单）、`UpdateDownloadService`（下载到私有目录）、`UpdateInstallActivity`（安装请求）；`update.json` 当前仍旧，不要自行修改。
- 日志：`util/LogBus` + `LogSpec` + `LogEngine`，流式日志 + 分模块编号，可在设置 → 网络与数据查看引擎日志或导出 txt 分享。

---

## 4. 设置系统（1.5.1 后重点）

### 4.1 结构总览

- `SettingsActivity`（首页，`activity_settings.xml`）：顶部返回 + 标题 + 说明 + **5 个板块卡片**，每个卡片带实时摘要（12sp 主题强调色小字）：
  1. **外观与主题** → `SECTION_APPEARANCE (0)`
  2. **内容与播放** → `SECTION_CONTENT (1)`
  3. **网络与数据** → `SECTION_NETWORK (2)`
  4. **离线缓存** → `SECTION_OFFLINE (3)`
  5. **关于** → `SECTION_ABOUT (4)`
- `SettingsSectionActivity`（`activity_settings_section.xml`）：五个板块共用，Intent extra `section` 选择；布局只有公共顶部栏（`btnSectionBack`、`tvSectionTitle`）+ `ScrollView` 的 `sectionBody`，各板块内容用 Java 代码按统一辅助方法构建（`addGroupTitle` / `addCard` / `addSwitchRow` / `addNumberRow` / `addButtonRow`…），保证主题与深色圆角风格一致。
- 首页 `onResume` 会更新摘要；如果在二级页切换了强调色/底色，回首页时 `themeSignature` 不同会 `recreate()`；二级页切换强调色/底色后自己 `recreate()` 立即生效。
- `OfflineCacheActivity` 顶部「参数」按钮原来弹旧参数对话框，现在改为 `SettingsSectionActivity.openSection(this, SECTION_OFFLINE)`；旧 `showParamsDialog` 已删除。
- 旧设置首页的高级参数弹窗 `showAdvancedDialog` 已删除，11 项参数全部平铺到「内容与播放」二级页。

### 4.2 各二级页内容

**外观与主题**
- 强调色 5 选 1：`X 蓝 / 冰蓝 / 紫雾 / 暖橙 / 清新浅绿`（`Prefs.themeAccent` 0..4；选中后 `recreate()`）；
- 底色 2 选 1：`AMOLED 纯黑 / 深灰`（`themeBg` 0..1；`recreate()`）；
- `Dock 液态玻璃`（`dockGlassEnabled`，默认 true）；
- `Dock 文字标签`（`dockLabelsEnabled`，默认 true；关闭后 Dock 只保留 5 图标并垂直居中）；
- `悬浮回到顶部滑块`（`backToTopEnabled`，默认 true）；`MainActivity.onResume` 通过 `updateAutoplayForTab()` → `updateBackToTopVisibility()` 同步；
- `信息流文字` → `帖子文字大小` 滑杆 85–125%（`feedTextScale`，默认 100；`TweetAdapter.scaledSp()` 接入，返回主页即刷新列表）。

**内容与播放**
- 工作模式三选一（原生/WebView/演示）+ 说明；
- `自动翻译非中文帖子`（`autoTranslate`）；
- `信息流自动播放`（`autoplayEnabled`，默认 true）；
- 主页缓存预算：`主页缓存分数上限`（120–2000，默认 420）、`媒体帖分值`（1–50，默认 5）、`纯文本帖分值`（1–20，默认 1）；媒体>=文本联动：文本调高超过媒体会自动抬媒体，媒体调低会被夹回文本值并回写滑块；
- 自动播放：`视频自动播放前停留`（1–15 秒，默认 3）、`视频开始自动播放的可见比例`（50–100%，默认 80）、`当前视频保持播放的最低可见比例`（0–50%，默认 10，自动保持 < 开始比例）、`GIF 自动播放的可见比例`（10–100%，默认 35）、`视频首帧超时`（3–30 秒，默认 12）、`视频首帧最多重试`（0–5，默认 3）、`GIF 首帧超时`（2–30 秒，默认 8）、`GIF 首帧最多重试`（0–5，默认 5）；
- 翻译：`单次翻译超时`（4–15 秒，默认 8）、`翻译异常/超时最多重试`（0–5，默认 5）。

**网络与数据**
- 连通性与代理：`启动时检测 X 连通性`（`probeOnStart`）、`X 不通时自动打开代理应用`（`autoClash`）、代理应用包名输入框（`clashPkg`，默认 `com.github.kr328.clash`）、从已安装应用选择（`showAppPicker`）、手动打开该应用、立即检测、探测结果文本；`拦截网页自带底栏的主页/搜索`（`tabGuard`）；
- User-Agent：多行输入 `customUa`、说明、恢复默认 UA 按钮；
- 数据与缓存：强制刷新当前界面（保存输入并通过 `MainActivity` `singleTask` + `CLEAR_TOP/SINGLE_TOP` 回到主页 + `requestForceRefresh()`）、清除主页与详情缓存（FeedStore + `cache/imgcache`）、清除搜索历史（`Prefs.clearSearchHistory`）、退出登录并清除全部数据（Cookie/WebStorage/FeedStore/OfflineStore/Manual/OfflineVideoStore/OfflineActionQueue/ImageLoader 离线缓存/transient/LogBus）；
- 诊断日志：查看引擎日志对话框、导出日志为 `getExternalFilesDir(null)/logs/xfw-log-时间.txt` 并 FileProvider 分享；
- 代理包名与 UA 在 `onPause` 自动写入 `Prefs`。

**离线缓存**
- 见 3.4 参数表；卡片分组：离线缓存（开关/打开管理/实时摘要）、缓存范围与预算、评论与内容、WiFi 自动更新；
- 联动禁用：关闭「保留评论」→「尽量抓取全部评论」禁用、「每帖评论条数上限」禁用；开启「全部评论」→ 条数上限禁用；关闭「仅 WiFi 自动更新」→「有效期前提前刷新」禁用；
- 改动会调用 `OfflineAutoCacheScheduler.sync(this)` 或刷新摘要；下次开始缓存/自动更新时生效。

**关于**
- 最上方：维护者名称 `晨曦_ChenXi`（`SettingsSectionActivity.AUTHOR_NAME`，来自 README 署名；若用户要求更正再改）；
- 下方蓝色小字项目地址：`https://github.com/ChenXi2903/XForWebview`（`PROJECT_URL`，颜色 `0xFF1D9BF0`，下划线）；
  - 点击：`Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL))` 交给系统浏览器/应用；
  - 长按：`TextView.setTextIsSelectable(true)` 原生选词复制；自定义 `OnTouchListener` 区分短按跳转与长按选择，并在已有选区时抑制误跳转；已加 `@SuppressLint("ClickableViewAccessibility")`（因为短按 UP 会 `performClick()`）；**不要改用 `LinkMovementMethod`**，会破坏选词；
- 版本号行（PackageManager 读取 `versionName`/`versionCode`）；应用行；说明；
- 检查更新：复用 `UpdateManager` 原逻辑（状态/详情/检查/更新按钮 + 500ms 下载进度 ticker + 点击安装）；
- 反馈与帮助：`https://github.com/ChenXi2903/XForWebview/issues` 按钮，同样用 ACTION_VIEW 打开。

### 4.3 滑杆与数值行

- **设计来源**：夏夏设计工坊 `xiaxia-design` v2.0.1（Zip 下载地址：`https://github.com/xiaxia-motion/xiaxia-design-skill/releases/download/v2.0.1/xiaxia-design.zip`，如工作区 `.skills` 被清空可按此地址重新拉取；FocusDemo 里保留了其浅色 `LiquidSlider` 实现）。本轮选择其「液态玻璃滑杆」方案，并按 XFW 深色主题适配为 `ui/XfwSlider.java`。
- `XfwSlider`：
  - 圆角胶囊轨道（高 7.5dp，深色 `surfaceHigh` + 1dp `border` 描边）；
  - 填充：强调色横向渐变（暗强调色 → 强调色 → 略亮强调色）+ 顶部细高光；
  - 滑块：玻璃液滴（径向白→浅蓝白→强调色微染），投影、强调色外环、白色内环、左上高光点；
  - 交互：拖动实时回调整数；按下 150ms decelerate 放大 1.14 倍，松手 190ms 回落并发一次 `VIRTUAL_KEY` 触感；禁止父布局拦截；只接受整数；禁用时整体 0.42 透明度且不响应；
  - 性能：径向渐变在构造时预创建，轨道渐变在 `onSizeChanged`/值变化时重建，`onDraw` 不新建对象；按压缩放通过画布缩放实现。
- `NumberSettingView`（`ui/NumberSettingView.java`）：
  - 结构：标题（15sp 中等字重）+ 描述与范围（12sp 暗字，自动拼 `范围 min–max 单位`）+ `XfwSlider`（weight 1）+ `EditText` 自定义输入框（64dp×38dp，背景 `bg_pill_input`，最多 6 位数字）+ 单位；
  - **双向同步**：拖滑杆 → 更新输入框并立刻 `onValueChanged` 保存；输入框输入合法范围内数字 → 立刻移动滑杆并 `onValueChanged`；输入超范围时先不抢改，失焦或按输入法完成时夹回范围并 `XfwToast` 提示；`setValueFromOutside()` 用于联动约束回写（不触发回调）；`setControlsEnabled(false)` 前会先结算输入并禁用滑杆/输入框、整体 0.45 透明；
  - 新增数值行统一用 `SettingsSectionActivity.addNumberRow(card, divider, 标题, 描述, 单位, min, max, 当前值, v -> prefs.setXxx(v))`；
  - 所有滑杆/输入修改即时写入 `Prefs`，**没有保存按钮**；页面文案已说明「改动即时保存」。

### 4.4 如何新增一个设置（清单）

1. `data/Prefs.java`：加 key 常量、默认/范围常量、getter（用 `bounded`/简单 boolean）与 setter（用 `putBounded` 或 `apply()`）；
2. 在对应 `SettingsSectionActivity` 的 `setupXxx()` 里放控件（开关用 `addSwitchRow`，数值用 `addNumberRow`，按钮用 `makeButton`+`addButtonRow`），监听写 Prefs（需要调度/摘要刷新的一并调用）；
3. 在真实功能点读取该 Pref 并让设置生效（不要只摆 UI）：如列表适配器、`MainActivity`、`OfflineCacheManager`、`TweetAdapter`；
4. 会跨 Activity 立即生效的偏好，在 `MainActivity.onResume`（或目标 Activity 的 `onResume`）检测并刷新/重建；
5. 更新 `SettingsActivity.updateSummaries()` 摘要（如果属于卡片摘要范围）；
6. 更新 `SettingsSectionActivity.buildLogReport()` 诊断输出；
7. 更新本手册第 4 节参数表与第 3 节说明，再编译 Lint。

---

## 5. 主题与 Dock 液态玻璃

### 5.1 主题系统

- `util/ThemeManager.java`：5 强调色 × 2 底色 → 10 个主题 `Theme.XFW.*`（`res/values/themes.xml`）；
  - X 蓝 `0xFF1D9BF0` / soft `0xFF163A55`；冰蓝 `0xFF5CC8FF` / `0xFF15384C`；紫雾 `0xFFA78BFA` / `0xFF2C2547`；暖橙 `0xFFFFA45E` / `0xFF3A2417`；清新浅绿 `0xFF6FE3A1` / `0xFF173829`；
  - 底色 0 = AMOLED 纯黑（`#000000`，surface `#16181C`，surfaceHigh `#1E2024`，border `#2F3336`）；1 = 深灰（bg `#0B0F14`，surface `#151A21`，surfaceHigh `#1E252E`，border `#2A323D`）；
  - 其余页面保持深色圆角，不引入大面积浅色玻璃。
- 新增 Activity 必须在 `onCreate` 的 `super.onCreate` 之前调 `ThemeManager.apply(this)`（已有页面遵循）。主题变化用 `recreate()`，不要只改局部颜色。
- 资源里用主题属性 `?attr/xfwAccent` / `xfwAccentSoft` / `xfwBg` / `xfwSurface` / `xfwSurfaceHigh` / `xfwBorder`（`res/values/attrs.xml`）；滑杆等自定义 View 从 `ThemeManager` 取色。
- 强调色按钮选中背景 `bg_pill_blue` 内部用 `?attr/xfwAccent`，会跟随当前强调色，不要写死蓝色；关于页项目链接按需求固定蓝色 `0xFF1D9BF0`。

### 5.2 LiquidDockView（主线 5 标签液态玻璃 Dock）

文件：`ui/LiquidDockView.java`；布局 `activity_main.xml` 中底部 `com.xfw.webview.ui.LiquidDockView` 高 64dp，**仍在布局流内、不遮挡内容**。

- 5 标签：首页/搜索/通知/消息/我；`setOnTabSelectedListener`；`setSelectedIndex` 平滑移向选中；
- 颜色：`setThemeColors(accent, accentSoft, surface, border)`；
- `setGlassEnabled(boolean)`：默认 true；关闭后走 `drawFlat()` 轻量静态底栏（无玻璃高光/形变），更省性能；
- `setLabelsVisible(boolean)`：默认 true；关闭标签后图标垂直居中到 `bodyH*0.5`，玻璃触摸动画保持不变；
- 常态：圆角底栏内的灰色选中胶囊；手指按下在触摸位置生成墨色半透明玻璃（不改变原按钮位置渲染），玻璃内图标放大/位移/变色，主题色淡焦散；
- 形状：玻璃外框按验收调整——宽度约为 tab 宽的 `0.95*(1+0.035e) - 4dp + stretch*0.5`，高度约 `(bodyH+10dp)*(2/3)*(1+0.03e)`，保持**方形圆角不过度椭圆**；不要把它改回「法棍」比例；
- 松手：**单向**滑回目标标签并缩小为灰胶囊，不允许双弹/反复弹跳；`setSelectedIndex` 外部切标签时若释放目标不一致会平滑收回；
- 高光：**没有直线白线**。`drawClearGlass` 的玻璃高光全部沿圆角胶囊左右圆角弧线绘制（左上主弧、左上内弧、右上短弧、左下冷白弧、右下主题色细色散弧），外沿/内倒角柔化；
- 同步点：`MainActivity.setupBottomNav()` 初始化主题色/玻璃/标签并 `setSelectedIndex`；`MainActivity.onResume` 同步 `dockGlassEnabled()`、`dockLabelsEnabled()` 和当前标签；
- 调参前先看 `drawClearGlass` / `drawTouchLens` 和 `Overlay.onDraw` 的注释；改完至少 lint 并对比 FocusDemo 动效手感。

---

## 6. 构建、Lint、签名与交付

### 6.1 构建环境（本云主机）

```bash
export JAVA_HOME=/home/user/toolchain/jdk17
export ANDROID_HOME=/home/user/android-sdk
export ANDROID_SDK_ROOT=/home/user/android-sdk
unset HTTP_PROXY HTTPS_PROXY http_proxy https_proxy ALL_PROXY all_proxy
GRADLE=/home/user/.gradle/wrapper/dists/gradle-8.9-bin/90cnw93cvbtalezasaz0blq0a/gradle-8.9/bin/gradle
cd /home/user/Doubao/chats/38460913210276866/XFW
$GRADLE assembleRelease lintRelease --offline -q
```

- 产物：`app/build/outputs/apk/release/app-release-unsigned.apk`
- Lint 报告：`app/build/reports/lint-results-release.txt`（当前基线 `0 errors`，约 230 条历史 warning；新增代码不应引入 error，尽量别新增 warning）。
- 若 Gradle 锁被已退出进程占用：先确认没有运行中的 GradleDaemon，再清理 `~/.gradle/caches/journal-1/journal-1.lock`、`~/.gradle/caches/8.9/{fileHashes/fileHashes.javaCompile/javaCompile,md-rule/md-rule,md-supplier/md-supplier}.lock`、`~/.gradle/caches/{build-cache-1/build-cache-1,jars-9/jars-9,modules-2/modules-2}.lock` 及工程 `.gradle/.../*.lock`。**不要用 `pkill -f GradleDaemon`（会误杀自身 shell 命令）**。
- 云主机没有 Android 设备/模拟器（`adb devices` 为空）；无法真机验证的地方要在交付里说明「未真机实测」，不要声称已验证。

### 6.2 签名（沿用旧证书）

- 必须保持同一张 XFW 旧证书，证书 SHA-256：`828bbc2b5469ca929b6712cda50fea0a0e4d96c2e01e8f01714691c1bf9e9c0f`（DN：`CN=chenxi, OU=dev, O=android, L=hanchuan, ST=hubei, C=cn`）。**不要把密钥/口令写进任何文件、日志、文档或回复**；需要签名时向用户索取密钥附件或环境内约定的安全传递方式。
- 对齐与签名顺序：`zipalign -f -p 4 in.apk aligned.apk` → `apksigner sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --ks <jks> --ks-key-alias <alias> --out <final.apk> aligned.apk`（口令交互输入或安全方式提供，不落盘）。
- 工具路径：`/home/user/android-sdk/build-tools/34.0.0/{zipalign,apksigner}`；JDK17 供 apksigner 使用。
- 签后校验：`apksigner verify --print-certs --verbose <final.apk>`，核对 SHA-256 与上面指纹一致、v2/v3 true、v1 false；再用 `aapt2 dump badging` 核对包名/版本号。
- **清理**：临时密钥副本、对齐包、临时日志会话结束即安全删除（密钥用 `shred -u -n 3`），不要把密钥复制到项目目录。

### 6.3 交付与命名

- 交付安装包放项目根目录，命名 `XForWebview-<versionName>.apk`；若同版本号的本地重编测试包，加说明后缀（如 `-settings-test`）避免与已交付包混淆。
- 通过 `present_files` 交付最终 APK；回复里简短说明版本、主要改动、构建/Lint 结果与未真机验证项；**不要主动附开发基准文档**，按用户要求等明确说「发」再发。
- 打包源码 zip 时排除：`app/build`、`.gradle`、`local.properties`、`*.apks`、`*.mht`；项目本体包与含 README/MD 的包分开（用户历史要求）。
- **不** `git commit` / `git push` / 改 `update.json` / 改 README 版本徽章，除非用户明确要求。

---

## 7. 已知不一致、风险与待办

1. **版本与清单不同步**：`app/build.gradle` 是 1.5.1(7)，`update.json` 还是 1.3.0(4)，`README.md` 徽章 1.4.0；不要擅自同步，等用户要求升版本时一起处理。
2. **设置改版尚未真机验收**：云主机无设备/模拟器，以下需真机确认：滑杆拖动与输入联动、滑块按压动画与触控热区、各卡片在窄屏上的换行、长按项目链接选词复制/短按跳转、About 更新流程、Dock 标签隐藏后的图标居中、信息流字号 85–125% 下各卡片高度自适应。
3. **潜在布局注意**：`NumberSettingView` 的描述较长时会占多行，页面整体可滚动；单位列宽 `minWidth 24dp`，遇到更长单位注意输入框宽度（当前值最大 5000 / 6 位数字）。
4. **离线条数上限**：`offlineMediaLimit` / `offlineTextLimit` 为本轮新接入 `OfflineCacheManager`；旧版本用户本地已存偏好若为异常值由 `Prefs` `bounded` 夹紧。只设置一种条数上限时不会提前停止抓首页，靠分数预算或 `MAX_HOME_PAGES` 停止。
5. **设置文案资源**：`strings.xml` 中旧 `settings_advanced_*`、`settings_about_text` 已不再被新设置页引用（部分仍保留兼容/其他引用），可后续清理但非必须；新页面大量中文写在 `SettingsSectionActivity` 代码里以便集中维护，若要做多语言需迁移到 string 资源。
6. **X 私有接口脆弱**：功能失效优先查 `assets/xfw_hook.js`、`LogBus` 日志与 `Prefs.getQueries()` 记录编号；不要先怀疑 GraphQL 解析框架。
7. **旧草稿/临时文件**：工程根有 `Edge_*.apks`、`X_*.apks`、`主页 _ X.mht` 等历史大文件，以及项目根 `XFW-README.md`；不要误打进发布包或删除用户文件。
8. **FocusDemo 仅实验**：其浅色玻璃/滑杆代码和变量仅作视觉参考；XFW 主线只保留已适配深色的 `LiquidDockView` / `XfwSlider`，不要把 FocusDemo 的浅色底板直接搬进 XFW。
9. **点击链接的触摸实现**：关于页 `bindSelectableProjectLink` 的 `OnTouchListener` 在 DOWN/UP 上做短按/长按分流，UP 短按时主动 `performClick()` 并 return true；修改时保留「已有选区不打开链接」和「长按不打开链接」，否则会破坏复制。
10. **调试自查**：运行 `lintRelease` 确认 0 error；改动 Prefs 默认值时同时检查 `SettingsActivity` 摘要和 `SettingsSectionActivity.buildLogReport()`。

---

## 8. 快速上手路径（给新的维护者/AI）

1. 读本手册第 1–4 节，再打开 `app/src/main/java/com/xfw/webview/data/Prefs.java` 看全部偏好 key 与范围；
2. 要改设置：按 4.4 清单操作，先看 `SettingsSectionActivity.setupXxx()` 的构建方式，别重新引入弹窗；
3. 要改主题：`ThemeManager` + `themes.xml` + `attrs.xml` + 检查所有用 `?attr/xfw*` 的资源；
4. 要改 Dock：先读 `LiquidDockView` 的 `Overlay.onDraw`、`drawClearGlass`、`drawTouchLens`、`onTouchEvent`，并在 FocusDemo 对照验收标准；
5. 要改离线缓存：`OfflineCacheManager`（抓取流水线）、`OfflineCacheActivity`（UI/双标签）、`ManualCacheManager`（独立手动空间）、`OfflineAutoCacheScheduler`（WiFi 自动刷新）；
6. 每次提交前（用户明确允许提交时）或交付前：`assembleRelease lintRelease` → 检查 lint 0 error → 签名 → verify cert（SHA-256 828bbc...）→ 交付 APK，并汇报未真机验证项。

---

*本文件是开发交接基准，随改动持续更新；不要包含密钥、口令、签名 jks 内容或用户隐私数据。*