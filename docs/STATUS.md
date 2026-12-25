# 项目执行状态

本文件记录当前交付与验证情况。所有后续开发任务由用户指定，不从历史计划中自动选择任务。

## U-55 双击偶发翻页与自动加载上一章跳到上一章首页（DONE）

- 用户反馈：阅读页双击有时跳到下一页；上滑到本章顶部再往上滑，会跳到上一章第一页顶部，期望落在上一章最后一页的底部。
- 根因（在 v2.14.1 代码上核实）：
  - `detectReaderTapGestures` 用 `touchSlop` 判定双击第二下的落点与释放位置。第二下轻微漂移时 `onPanStart` 在 `!zoomState.isZoomed` 分支返回 `null`，手势被标记 canceled 且不消费指针流，交给子 `HorizontalPager` / `LazyColumn` 后变成翻页或 fling。
  - `ContinuousPages` 依赖 LazyColumn 在头部插入时的锚点保持，但头部插入后 `firstVisibleItemIndex` 仍为 0，直接落在上一章第一页顶部；此时 `canScrollBackward == false` 还会再次触发 `onChapterStartReached()` 级联预加载。
- 改动：
  - 双击引入 `doubleTapSlop = touchSlop * 2.5`：放宽第二次点击的落点与释放容差，并在双击候选的第二下吸收 `touchSlop..doubleTapSlop` 之间的轻微滑动（消费事件），不交给子分页器/列表。
  - `ContinuousPages` 通过 `firstPageRef` 变化且 `currentChapterStartIndex > 0` 识别自动 prepend，新增纯函数 `previousChapterBoundaryScroll` 将章节交界置于视口中央（上一章最后一页底部在上方、当前章从下方衔接），用 `requestScrollToItem` 应用；`suppressStartReached` 抑制该次滚动误触发 `onChapterStartReached`。
- 验证：
  - `bash gradlew :feature:reader:testDebugUnitTest :feature:reader:compileDebugKotlin :feature:reader:compileDebugAndroidTestKotlin --console=plain --no-daemon --max-workers=2` — BUILD SUCCESSFUL；`ReaderZoomStateTest` 新增 `previous chapter boundary scroll lands on the end of the prepended chapter`；androidTest 新增 `doubleTapWithSmallDriftZoomsWithoutTurningThePage`（仅编译）。
  - `git diff --check` — PASS。
- 已知限制/风险：未在真机走查双击与上一章衔接手感（本机 `adb devices` 无设备）；待用户安装 2.14.2 验收。
- 决策：纯兼容性修复，版本升至 **2.14.2**（versionCode 2_014_002）。

## U-54 双击放大落点补偿基准错误（DONE）

- 用户反馈：更新 U-52 后双击放大时内容仍会往上跳一下，怀疑是新漫画页加载导致。
- 根因（`ReaderZoomState.animateToggleZoom`）：
  - U-52 在放大动画结束后重规划落点时，用 `landing.screenY - tap.y` 补偿 transient 变换。但动画的 `endY` 来自**初始** plan，动画结束时 tap 点内容实际停在旧 `landing.screenY`；只有滚动未被 clamp 时它才等于 `tap.y`。
  - 当 strip 较短或视口位于列表首尾、落点被滚动边界 clamp 时，旧落点不等于 tap 点，补偿少算/多算一截，提交瞬间出现可见跳变；视口连续变化时误差累积。
  - U-52 的回归用例把 `resolveY` 固定为 `screenY = anchorY`，恰好绕开 clamp 场景，因此没有拦住。
- 改动：新增 `displayedScreenY` 记录当前 transient 下 tap 内容的真实屏幕落点（初值为初始 landing），补偿改为 `landing.screenY - displayedScreenY`，每次补偿后更新基准，连续刷新不再累积误差。
- 测试（断言真实运行）：`ReaderZoomStateTest` 新增 `zoom refresh corrects from the clamped landing instead of the tap point`：初始落点 clamp 到 90（tap=60），页面解析后落点变为 70，断言 preScroll 时 `gestureOffsetY` 为 0（旧实现得到 30）。
- 验证（JDK 17，`--no-daemon --max-workers=2`）：
  - `:feature:reader:testDebugUnitTest` BUILD SUCCESSFUL。XML 实测 6 套件 84 项，0 失败 0 错误（ViewModel 41、ZoomState 22、TapTarget 6、SplitSummary 7、OffsetWindow 5、Timer 3）。
  - `:app:assembleDebug` BUILD SUCCESSFUL；`:feature:reader:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL。
  - `:app:assembleRelease`（`--no-configuration-cache`）BUILD SUCCESSFUL，Release Lint Vital 与 `verifyReleaseApk` 通过。`apksigner verify --print-certs` 的 SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认包名 `dev.veneranative`、版本 2.14.1 / 2014001。发布见 [v2.14.1](https://github.com/lwtor/venera-native/releases/tag/v2.14.1)。
  - 改动文件 `git ls-files --eol` 全部 `w/lf`。
- 决策：纯兼容性修复，按 AGENTS.md §8.0 递增 PATCH 至 **2.14.1**（versionCode 2_014_001）。缩放落点语义仍属 ADR-0004 §11 范畴，本次只修正实现，未新增 ADR。
- 已知限制：真机动画效果待用户验收。本次只修正补偿基准，未改变双击 250ms 动画期间不检查视口的时序；页面若在动画中途加载，仍会等动画结束后再补偿。

## U-53 阅读器工具栏重设计与跨页拆分反馈修复（DONE）

- 用户反馈：长按工具栏不好用；跨页拆分点了没反应，要拖"冗余的比例"、反复上下滑才能看到拆分结果。用户确认按完整重设计执行。
- 根因（逐行核实）：
  1. **点了没反应**：`toggleSplit()` 开启时只把 `splitEnabled` 置真并在后台读取页面尺寸，期间界面无任何反馈；若本章没有跨页（没有宽大于高的页），重建后显示列表完全不变，看起来就是没反应。
  2. **看不到结果**：`ContinuousPages` 的跳转条件是"目标页不在可见项才滚动"，而拆分后锚点页通常仍可见，于是视口停在原处，只能手动上下滑。
  3. **遮挡**：工具栏把翻页方向、解码方式、拆分开关、中缝重叠滑块、拆分顺序全部平铺，开启拆分后盖住大半屏幕。
  4. **"冗余的比例"**是中缝重叠滑块（给装订缝吃画面的漫画做微调的低频项），却被放在一级界面。
  5. **长按菜单与全局开关耦合**：关闭自动拆分时长按只弹工具栏，单页拆分菜单进不去。
- 改动（全部在 `:feature:reader`）：
  - 新文件 `ReaderToolOverlay.kt`：两级工具栏。一级栏三行（章节步进+进度条 / 页码+解码方式 / 方向分段选择+"跨页拆分"入口），默认收起二级面板。二级面板含"自动拆分跨页"开关、**状态行**、默认折叠的"微调"（中缝重叠滑块+拆分顺序）、长按提示。方向选择改为 `SingleChoiceSegmentedButtonRow`；解码方式收为页码旁的可点标签。
  - 新文件 `ReaderSplitPageSheet.kt`：长按单页的底部弹层，替换原纯文字 `AlertDialog`。含缩略图预览（跨页按阅读顺序并排显示两半，非跨页显示整页；每个预览槽位解码宽度上限 480px）、状态说明、主/次按钮。
  - 新文件 `ReaderSplitSummary.kt`：纯函数 `countSplitSourcePages` / `splitOutcome` / `splitPageVerdict` / `splitPreviewSlots` / `splitPreviewTargetWidthPx`。
  - `ReaderUiState` 新增 `splitResolving` / `splitPageCount` / `splitResolveFailed`；`toggleSplit` 开启时置 resolving，完成/失败/取消时复位；关闭时取消仍在运行的解析（否则迟到的结果会拆开用户要求保持整页的页面）；四处章节加载/切换处同步重算 `splitPageCount`。
  - 跳转修复：`ContinuousPages` 的 `pageJump` 在 generation 变化时总是执行 `listState.requestScrollToItem(targetItem)`，去掉"不可见才跳"条件；用 `requestScrollToItem` 而非同步 `scrollToItem`，因为跳转与重建后的列表同帧到达。
  - 长按入口解耦：**工具栏隐藏时，长按只做一件事——呼出工具栏**（删除原 `containsCompact` 第二热区，`ReaderControlsTapTarget` 只剩一个热区）；**工具栏显示时，长按画面上未被遮挡的某一页**打开该页的单页弹层。单页弹层不再依赖 `splitEnabled`；全局关闭且该页是跨页时，弹层只提供"开启自动拆分"而非无效按钮。
- 测试（断言全部真实运行）：
  - `ReaderViewModelTest` 新增 7 项：开关解析进度与计数、无跨页章节保持列表不变且计数为 0、尺寸读取全部失败后 resolving 复位且页面保持未拆、锚点落在阅读顺序第一半（左先/右先）、关闭拆分合并回一页并重新签发跳转、单页排除/恢复计数变化、解析中途关闭拆分会取消解析。
  - 新增 `ReaderSplitSummaryTest` 7 项（计数、outcome 各阶段、verdict、预览槽位与阅读顺序、宽度上限）。
  - `ReaderControlsTapTargetTest` 随单一热区重写为 6 项。
  - Android 测试源码新增 2 项（二级面板默认收起/点击展开/微调折叠、"本章没有跨页"状态行），并把两个早已失配的方向用例补上"长按呼出工具栏"的前置步骤和新文案——这两个用例写于工具栏常驻时期（`5ad2a52`），自 `359a18d` 改为长按呼出后在真机上一直找不到节点。Android 测试仅编译，未在设备上运行。
- 验证（JDK 17，`--no-daemon --max-workers=2`）：
  - `:feature:reader:test` BUILD SUCCESSFUL。XML 实测 6 套件 83 项，0 失败 0 错误（ViewModel 41、ZoomState 21、TapTarget 6、SplitSummary 7、OffsetWindow 5、Timer 3）。
  - `:app:assembleDebug :feature:reader:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL。
  - `:app:assembleRelease`（`--no-configuration-cache`）BUILD SUCCESSFUL，`verifyReleaseSigningIdentity` 与 `verifyReleaseApk` 通过。
  - 改动文件 `git ls-files --eol` 全部 `w/lf`。
- 已知限制与风险：
  - **拆分后当前页对齐到内容区顶部**，页内滚动位置不保留。这是可预期、不迷失的取舍；保留页内比例需要 ViewModel 感知滚动偏移，本次未做。
  - `splitResolveFailed` 实际很难触发：`resolveSourceSizes` 在内部吞掉单页异常并保留占位尺寸，所以"每页都失败"最终表现为"本章没有跨页"而非"识别失败"。该标志只为外层非取消异常兜底，界面文案存在但常态不可达。
  - 单页弹层的长按现在需要两步（先呼出工具栏，再长按页面）。原先可一步直达画面中央的跨页，但那会让"长按正中间"弹出与工具栏不同的面板；权衡后以"长按 = 工具栏"的核心预期优先。
  - 未在真机走查。待验收：长按呼出工具栏的紧凑度；点"跨页拆分"展开二级面板；开关拆分后状态行与视口对齐；工具栏开着时长按页面打开单页弹层及预览解码。
- 决策：本次为 UI 重构，不涉及模块边界，未新增 ADR。版本含功能新增，按 AGENTS.md §8.0 递增 MINOR 至 **2.14.0**（versionCode 2_014_000）。

## U-52 双击时后续页加载导致画面跳变（DONE）

- 页面加载会更新列表高度和可见瓦片。双击缩放在提交前重新核对布局版本和实际滚动位置，并在等待预解码后再核对一次。过期计划改按当前画面重算锚点和目标视口。
- 即使滚动位置未变，布局更新后也会预解码新进入视口的瓦片。新布局受边界限制时，先将动画过渡到可达的落点再提交。
- JDK 17：`:app:assembleDebug :feature:reader:testDebugUnitTest :feature:reader:compileDebugAndroidTestKotlin :app:assembleRelease`（`--no-configuration-cache`）通过。阅读器 69 项单测通过，新增回归覆盖在预解码等待期间后续页先改变滚动位置、再只改变布局版本的两次更新。Android 测试源码编译通过。
- Release Lint Vital 和正式签名校验通过。包名 `dev.veneranative`，版本 2.13.13 / 2013013。实际加载时的动画效果尚待真机验收。发布见 [v2.13.13](https://github.com/lwtor/venera-native/releases/tag/v2.13.13)。

## U-51 自更新迁移到 cuculus-update 库（DONE）

- 迁移：GitHub Release 自更新从本地 `:data:update` 模块切换到 Maven Central 库 `io.github.lwtor:cuculus-update:1.1.1`（该库即从本仓库 `:data:update` 抽取的上游版本），本地不再保留相似实现。
- 迁移映射（以库 1.1.1 源码逐一核对字段名）：`SelfUpdateGateway`→`UpdateGateway`（`checkForUpdate`→`check`、`observeDownloadProgress`→`observeForegroundProgress`、`cancelDownload`→`cancelForegroundDownload`，新增 `rememberDownloadedApk`/`cachedApk` 已在接口上）；`SelfUpdateCheck`→`UpdateCheck`（`NoInstallableApk`→`NoInstallableAsset`；`UpToDate` 确认携带 `release`+`asset`，强制重下载逻辑保留）；`GitHubRelease`→`ReleaseInfo`、`GitHubReleaseAsset`→`ReleaseAsset`（字段名逐一相同）；`ApkInstallResult`→`InstallResult`（`Failure` 带 message）；404 判别确认保留——库 `ReleaseApiException(statusCode, message)`，`problemOf` 的 404→NO_RELEASE 映射不变。
- 接线：`AppGraph` 用 `Updater.create(application, UpdaterConfig(owner="lwtor", repository="venera-native", fileProviderAuthority="$packageName.updater", versionResolver=ReleaseVersionResolver.Or(AssetNameSuffix(), TagScheme())), httpClient=共享 OkHttpClient)`（替代 `UpdateEnvironment.configure` + `SelfUpdateService`，共享代理/DNS 配置经 create 参数注入 Worker）；`checkAndPrefetch` 仍在图内 IO scope 启动（库语义：不抛异常、CE 除外）；AppRoot 徽标收集 `updater.status`（`UpdateAvailable|Downloaded`）；`:feature:profile` 以 `UpdateGateway` 接口传入保持 JVM 可测。
- 删码：`git rm -r data/update`（10 主源文件 + 4 测试 + build 文件）、`SelfUpdateConfiguration.kt`；全仓库 grep 确认无 `dev.veneranative.data.update` 残留引用。version catalog 中 `okhttp-mockwebserver`/`androidx-work-testing` 经 grep 确认被 `:core:image`/`:source:*`/`:data:download` 使用，保留不删。
- Manifest 清理：删除本地 FileProvider（authority `dev.veneranative.selfupdate`）与 `file_paths.xml`、`REQUEST_INSTALL_PACKAGES`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`（库 manifest 自动合并）；**保留** `POST_NOTIFICATIONS`（`:data:download` 通知在用，库合并不能覆盖此用途）与 `INTERNET`/`ACCESS_NETWORK_STATE`（漫画源网络栈自用）。
- 版本号 U-51 说明：派发编号 U-48 与既有 STATUS 条目冲突（U-48/49/50 已被阅读器修复占用），按任务序列顺延为 U-51。
- 验证（真实执行）：`JAVA_HOME=<JDK17> ./gradlew.bat :app:assembleDebug` BUILD SUCCESSFUL；`:feature:profile:test` BUILD SUCCESSFUL（`AboutViewModelTest` 13/13、`ProfileViewModelTest` 4/4，FakeGateway 改实现库 `UpdateGateway` 断言全过）；`:app:assembleRelease` BUILD SUCCESSFUL（Release Lint Vital + 签名校验通过）；`git diff --check` 无空白错误；被改文件全部 `w/lf`。
- 风险：FileProvider authority 从 `dev.veneranative.selfupdate` 变为库默认 `dev.veneranative.updater`；缓存目录/SharedPreferences 键随库 scope 约定变化（`cacheDir/updater/self_update`）——已下载但未安装的旧 APK 缓存失效一次，属一次性可接受。
- 决策与理由见 `docs/adr/0017-github-release-self-update.md` 修订三；版本升至 2.13.12（versionCode 2_013_012）。

## U-50 恢复放大后的双轴拖动（DONE）

- U-49 按起手方向接管拖动，限制了斜向移动。放大时，同一次单指拖动现在用水平分量平移图片、用纵向分量滚动列表，可在手势期间自由改变方向。
- 纵向移动使用列表本身的滚动边界和惯性；松手按纵向速度惯性滚动，再触摸或转为双指手势会停止旧的拖动。适宽状态继续由原有列表和分页器处理滑动。
- JDK 17：`:app:assembleDebug :feature:reader:testDebugUnitTest :feature:reader:compileDebugAndroidTestKotlin :app:assembleRelease`（`--no-configuration-cache`）成功。68 项阅读器单测通过。Android 回归断言纵向起手的斜拖同时改变横纵位置，源码已编译，未在真机执行。
- Release Lint Vital 和正式签名校验通过。包名 `dev.veneranative`，版本 2.13.11 / 2013011。发布见 [v2.13.11](https://github.com/lwtor/venera-native/releases/tag/v2.13.11)。

## U-49 放大后拖动卡顿与位置跳动（DONE）

- 单指拖动越过触摸阈值时确定方向。横拖接管后持续消费水平分量，手指短暂偏向纵向也能继续拖动。纵滑仍交给列表，拖动起手会接管尚在补间或等待解码的缩放。
- 用显式页跳转请求驱动连续列表和横向分页。普通的可见页回报只更新阅读进度，快速滚动期间的旧页码不会反向拖动视口。显式选页、切章和拆页重新定位仍可滚动到目标。
- 横向分页同样按可见瓦片惰性布置长图；连续阅读停稳后只预解码视口前后相邻瓦片，滚动时取消预解码。横向分页的预取与可见瓦片采用相同的宽度适配规划。
- JDK 17：`:app:assembleDebug :feature:reader:testDebugUnitTest :feature:reader:compileDebugAndroidTestKotlin :app:assembleRelease`（`--no-configuration-cache`）成功。阅读器 68 项单测通过。新增横拖短暂偏向纵向和迟到的页码回写两项 Android 回归，测试源码编译通过，未在设备执行。
- Release Lint Vital 和 APK 正式签名校验通过。包名 `dev.veneranative`，版本 2.13.10 / 2013010。真机帧率和手势体验待验收。发布见 [v2.13.10](https://github.com/lwtor/venera-native/releases/tag/v2.13.10)。

## U-48 阅读器双击与双指缩放连续性（DONE）

- 双击放大与还原共用补间。点击位置按漫画页内坐标跨倍率映射，动画使用列表取整、限位后的实际落点，同一次重测同时应用倍率和滚动位置。
- 固定间距只保留在页与页之间，瓦片数量变化不再改变页内间距。缩放只预解码落点视口实际可见的瓦片，命中图片缓存时可以在布局切换首帧直接绘制。
- 放大后双指向内捏合，先以当前画面为起点切到适宽布局，再缩小至手势目标倍率。裁切后的列表层全程保持至少 1 倍，避免缩小时从四周露出背景。
- JDK 17：`:app:assembleDebug :feature:reader:testDebugUnitTest --tests '*ReaderZoomStateTest' --tests '*TileItemsInOffsetWindowTest' :feature:reader:compileDebugAndroidTestKotlin :app:assembleRelease`（加 `--no-configuration-cache`）成功。25 项定向单测通过，覆盖页内坐标、列表末端限位、动画停止位置、手势切换与预取取消。Android 测试仅编译。
- Release Lint Vital 和签名校验通过。APK 包名 `dev.veneranative`，版本 2.13.9 / 2013009。真机帧率和冷缓存时的捏合切换效果待验收。
- 决策见 [ADR-0004 §11.7](adr/0004-large-image-strategy.md#117-缩放锚点与裁切视口2026-12-03u-48)。发布见 [v2.13.9](https://github.com/lwtor/venera-native/releases/tag/v2.13.9)。

## U-47 LazyList 坐标系语义修复：双击放大提交后内容向上跳 ≈8dp（DONE）

- 用户反馈（U-46 真机走查）：双击放大提交后内容向上跳一下，幅度 ≈8dp（≈22px），方向性明确；还原方向无感知。
- 根因（foundation 1.12.1 源码 + androidx 官方 LazyScrollTest 双重确认）：
  - `LazyListItemInfo.offset` 是**内容区相对坐标**：前导 contentPadding 带是负偏移区 `[−P, 0)`，`viewportStartOffset = −beforeContentPadding`；官方测试 `scrollToItem(3, -10)` 断言 item3 的 offset = +10，即 offset = −scrollOffset 的纯 placement 值。
  - `requestScrollToItem(i, o)` 的真实落点：item i 的 offset = −o；真实滚动位置（padding 不计入 scrollOffset 坐标系）= `Σbefore(i) + o`。
  - 项目此前把 offset 当屏幕相对坐标用，导致两处 +P 错误：`absoluteScrollOffsetPx = contentPaddingPx + Σbefore − offset` 多加了 P（`currentScrollY()` 恒比真实滚动大 ≈22px）；`zoomScrollTarget` 的 cursor 从 `contentPaddingPx` 起，锚点落点比目标浅 P（真实落点 = Σbefore + o）。
  - 合成效果：计划的锚点内容点深了 P，`T = 2B − tap.y` 把 +P 翻倍，落点又浅了 P → 净效果 = 理想落点 +P → 点击点落在 tap.y 上方 P → 「内容往上跳一下」；还原方向两个 P 误差恰好抵消（s_landed 精确回到放大前滚动位置）→ 位置上无感——即「还原正常、放大跳」的由来。
- 修复（全部在 feature/reader，坐标系统一为 padding-less 内容坐标）：
  - Fix A：`absoluteScrollOffsetPx`（ReaderZoomState.kt，internal 纯函数）去掉 contentPaddingPx 项，改为 `Σbefore − offset`；删除参数并同步改 `ZoomableCanvas.currentScrollY()` 调用；KDoc 写明 offset 是内容区相对坐标、padding 带是负偏移区、真实滚动 = Σbefore − offset、与 `zoomScrollTarget` 互逆。
  - Fix B：`zoomScrollTarget` 的 cursor 初始化从 `contentPaddingPx` 改为 `0f`；KDoc 写明落点语义 `落点 = Σbefore(i) + o`、padding 不计入 scrollOffset（仅参与可滚范围 clamp）。
  - Fix C：`tileItemIndexAtOffset` 的 cursor 同样从 `contentPaddingPx` 改为 `0f`（预取窗口与锚点共用同一坐标系）；`tileItemsInOffsetWindow` 逻辑不变。
  - Fix D：回退 U-45 的 `alreadyAnchored` 校验为 `abs(first.offset + offset) <= 1`（offset 为内容区相对坐标，`requestScrollToItem(i, o)` 后首项 offset = −o，无需 padding 项），删除 U-45 的错误注释。
- 测试（期望按新语义重算，非凑参）：
  - 既有期望重算：`zoomScrollTarget` 用例 150→(1,50)、500→clamp 220→(2,20)；`absoluteScrollOffsetPx` 用例 (5,−300,6×100)→800、空列表→0、负索引→0；`TileItemsInOffsetWindowTest` 5 例逐例重算后区间恰好不变（边界整体左移 P 未跨过任何断言点），仅更新边界注释。
  - 新增**往返不变量**测试（核心回归防线）：`zoomScrollTarget(T) → (i,o) → 落点 Σbefore(i)+o == clamp(T)`（T∈{0,1,50,150,219,220,500} 含首/中途/尾 clamp，及单 item 列表含 clamp），且 `absoluteScrollOffsetPx(i, −o) == 落点`（与上一条共用 (i,o)，证明两函数互逆）；**computeCommit 锚点不变量**：对 scroll∈{0,50,100,1000} × tap.y∈{0,25,50,75,100} 断言 `2(s + tap.y) − targetScrollYPx == tap.y`（newScale=2）——提交后点击点仍在 tap.y，正是用户可见的「不跳」判据。
- 验证（真实执行）：
  - `JAVA_HOME=<JDK17> ./gradlew.bat :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin` — BUILD SUCCESSFUL。
  - `:feature:reader:testDebugUnitTest :app:assembleRelease` — BUILD SUCCESSFUL。`ReaderZoomStateTest` **19/19**（17 项既有全部通过，含 2 项期望按新语义重算 + 新增 2 项不变量）；`TileItemsInOffsetWindowTest` **5/5**；全模块 5 个套件共 66 项 0 失败（ControlsTapTarget 6、ControlsTimer 3、ViewModel 33、ZoomState 19、OffsetWindow 5）。
  - `git diff --check` 无空白错误；被改文件全部 `w/lf`。
  - androidTest 编译通过，未执行（真机由用户验收）。
- 已知限制/风险：
  - 锚点落点存在 `roundToInt`（≤0.5px）取整误差，不可感知。
  - 未在真机走查放大提交后是否仍有可感知位移；待用户验收。
- 决策：LazyList 坐标系语义（offset=内容区相对、落点=Σbefore+o、padding 不计入 scrollOffset）与两处 +P 错误的合成方向分析，补记到 `docs/adr/0004-large-image-strategy.md` §11.6；版本升至 2.13.8（versionCode 2_013_008）。

## U-46 捏合松手的预取提交：消灭捏合路径的解码占位（DONE）

- 用户反馈（U-45 真机走查）：双击放大已零闪变，但捏合（pinch）手势松手提交时仍有解码占位——U-45 只给双击路径加了预取，捏合路径没有。
- 根因：`ZoomableCanvas.onGestureEnd` 同步调用 `commitTransientToLayout`（plan → preScroll → applyCommit），scale 变化即触发 tile 重规划 → `PageTile` 重启解码 → 与 U-45 相同的位图弹入/占位。
- 修复（捏合松手异步预取提交）：
  - `onGestureEnd` 改为 `zoomAnimationJob = animationScope.launch { commitTransientToLayoutAsync(gestureAnchor) }`。新增 suspend 私有函数 `commitTransientToLayoutAsync(anchor)`：`planGestureCommit` → 无 scale 变化走 `applyPanOnlyCommit` 直接返回；否则 `prefetchTiles(plan.scale, plan.targetScrollYPx).awaitAllCancellable()` → `preScrollToAnchor` → `applyCommit` → `pendingScroll`。等待窗内 transient 未提交（`isGesturing` 仍为 true → `userScrollEnabled` 为 false，滚动不会改变 scrollY，plan 读取安全），画面冻结在手势终帧（瞬态视觉 == 提交后视觉），等待量级通常 50~150ms（3~5 个 tile 区域解码），提交落地当帧已是解码位图。
  - 复用 `zoomAnimationJob` 槽位：三个打断入口（onTransformStart / onDoubleTap / onPan 横向分支）现都调 `cancelZoomAnimation()`，捏合待提交 job 自动被覆盖取消；取消后 transient 保持未提交原值，`commitTransientToLayout`（同步路径，onTransformStart/onPan 保留不动）会基于它重新 plan——语义自洽。
  - **修 U-45 引入的隐患**：`runCatching { deferreds.awaitAll() }` 会吞掉 `CancellationException`，job 在 await 期间被取消时协程会继续执行其后的非挂起提交调用，造成「已取消的动画仍然提交了布局」的脏状态。新增 internal 工具 `List<Deferred<Unit>>.awaitAllCancellable()`（ReaderZoomState.kt，纯 top-level）：非 CancellationException 失败照旧吞掉继续，CancellationException 必须重抛以维持取消语义；`animateZoomIn`（U-45 的同款 await）与新 `commitTransientToLayoutAsync` 统一改用该工具。
- 验证（真实执行）：
  - `JAVA_HOME=<JDK17> ./gradlew.bat :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin` — BUILD SUCCESSFUL。
  - `:feature:reader:testDebugUnitTest :app:assembleRelease` — BUILD SUCCESSFUL。`ReaderZoomStateTest` **17/17**（16 项既有全部保持通过；新增取消安全测试：手动帧时钟（`ManualFrameClock`，实现 `MonotonicFrameClock.withFrameNanos` 从 Channel 取帧时间）驱动 tween 越过 250ms 时长，预取挂起在永不完成的 `CompletableDeferred` 上，cancel+join 后断言 `scale==1`、`offsetX==0` 未提交、`gestureScale==2` 瞬态保持、`isGesturing==true`——若 CE 被吞，提交会执行使该断言失败）。
  - 全模块 5 个套件共 64 项 0 失败（ControlsTapTarget 6、ControlsTimer 3、ViewModel 33、ZoomState 17、OffsetWindow 5）。
  - `git diff --check` 无空白错误；被改文件全部 `w/lf`。
  - androidTest 编译通过，未执行（真机由用户验收）。
- 已知限制/风险：
  - 捏合松手的等待窗内画面冻结（瞬态视觉 == 提交后视觉，用户不可感知）；极端大图解码超过等待窗时提交顺延，画面停在终帧，无跳变。
  - 捏合预取窗口按目标 scroll ± 边距估算，覆盖提交后视口有裕量但非全部相邻内容。
  - 未在真机走查捏合松手是否仍有可感知占位；待用户验收。
- 决策：捏合松手异步预取提交（等待窗语义、取消与打断自洽性、CancellationException 重抛原因），补记到 `docs/adr/0004-large-image-strategy.md` §11.5；版本升至 2.13.7（versionCode 2_013_007）。

## U-45 双击放大提交前的预取解码：消灭提交帧位图弹入跳变（DONE）

- 用户反馈（U-44 真机走查）：双击放大动画结束后画面仍有「跳一下」——位置不再跳（U-44 原子提交已修复失效帧），但瓦片位图弹入造成解码闪变。
- 根因（均在源码核实，非位置竞态）：
  - 放大提交时 `zoomState.scale` 1→2 → item 按 scale-2 重新规划 → `PageTile` 的 `produceState`（key 含 tile）重启，第一行 `value = null` 立即丢弃旧位图 → 所有可见 tile 短暂显示 `CircularProgressIndicator`。
  - `CachingPageImageDecoder` 缓存键含 `targetWidthPx x targetHeightPx`：scale-2 的解码目标尺寸全新，必然 miss，真实解码几十~上百 ms → 位图弹入 = 跳变。
  - `predecodePage` 永远按当前 `zoomState.scale` 预解码，提交前 scale-2 从未被解码过。
  - 还原方向是 1x 热缓存命中、无真实挂起，故不闪——与用户反馈的对称性一致。
- 修复 A（放大补间期间预取目标 scale 的可见 tile，核心）：
  - `ReaderZoomState.animateToggleZoom` / `animateZoomIn` 增加 `prefetch: (ZoomCommitPlan) -> List<Deferred<Unit>> = { emptyList() }` 参数：算出 `plan` 之后、`ratio.animateTo` 之前调用一次（解码与 250ms 补间并行）；补间结束后、`preScroll(plan)` 之前 `runCatching { deferreds.awaitAll() }`，失败吞掉继续提交（解码失败走 PageTile 自身 spinner/重试路径）。还原分支不预取（1x 热缓存）。
  - `ZoomableCanvas` 新增参数 `prefetchTiles: (Float, Float) -> List<Deferred<Unit>>`，转发为 `prefetch = { plan -> prefetchTiles(plan.scale, plan.targetScrollYPx) }`；新增 `cancelZoomAnimation()`：取消动画 job 时同时取消该动画登记的预取 deferreds（四个打断入口统一走它）。
  - `ContinuousPages` / `PagedPage` 各自实现 `prefetchTiles`：对每个页面 `planContinuousTilesPerPage(page, viewport, scale, decoder)`（与布局共用同一 planner，tile 与提交后完全一致）平铺为 `(page, tile)`，用新纯函数 `tileItemsInOffsetWindow` 把绝对偏移窗口 `[absoluteOffsetPx − viewportHeight, absoluteOffsetPx + 2·viewportHeight]` 映射为 item 下标区间（首尾 clamp 到列表边界），对区间内每个 `sizeState == Ready` 的页面 tile `prefetchScope.async { decoder.decode(decodeRequestFor(page, tile)) }`（`decodeRequestFor` 已处理 crop 偏移；解码走注入的 `CachingPageImageDecoder`，结果自动入缓存）。`decoder == null` 时返回空列表。
  - 提交等待是「通常 0ms」的兜底：解码 250ms 内未完成的极端情况，画面停在补间终帧（视觉=提交后内容），无跳变、只是提交稍晚。
- 修复 B（`alreadyAnchored` 的 padding 偏移，顺带硬伤；注：该 Fix B 校验在 U-47 中被证伪并回退——`LazyListItemInfo.offset` 本就是内容区相对坐标，`requestScrollToItem(i, o)` 后首项 offset = −o，无需 padding 项）：
  - U-44 的兜底锚点校验 `abs(first.offset + offset) <= 1` 有误：`LazyListItemInfo.offset` 相对布局起点且**含前导 contentPadding**，`requestScrollToItem(index, o)` 应用后首项 offset = `contentPaddingPx − o`，原校验恒差 `contentPaddingPx`（≈22px），兜底阻塞式 `scrollToItem` 每次提交后都会误触发。改为 `abs(first.offset - (contentPaddingPx - offset)) <= 1`。
- 验证（真实执行）：
  - `JAVA_HOME=<JDK17> ./gradlew.bat :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin` — BUILD SUCCESSFUL。
  - `:feature:reader:testDebugUnitTest :app:assembleRelease` — BUILD SUCCESSFUL。`ReaderZoomStateTest` 16/16（全部保持通过）；新增 `TileItemsInOffsetWindowTest` 5/5（正常区间 `[600,900]→0..1`、首尾 clamp（负起点→0、超尾→末项）、空列表→EMPTY、窗口远超列表总长→0..3、跨尺度锚定同一 item）。
  - 全模块 5 个套件共 63 项 0 失败。
  - `git diff --check` 无空白错误；被改文件全部 `w/lf`。
  - androidTest 编译通过，未执行（真机由用户验收）。
- 已知限制/风险：
  - 捏合手势结束的提交无预取（走 `commitGesture` 原子路径），极端情况仍可能有短暂解码占位——该残余由 U-46 的捏合异步预取提交解决；极端大图解码超出等待窗时提交顺延、画面停在终帧的措辞保留。
  - 补间 250ms 内未完成的极端解码：提交稍晚（画面停在补间终帧），无跳变。
  - 被打断动画的预取随 `cancelZoomAnimation` 一并取消；未打断而新预取与在途解码目标键相同，重复解码幂等入缓存。
  - 未在真机走查放大结束是否仍有可感知闪变；待用户验收。
- 决策：缩放提交前预取目标 scale 可见 tile、提交帧命中缓存实现零闪变（含还原方向为何无需预取），补记到 `docs/adr/0004-large-image-strategy.md` §11.4；版本升至 2.13.6（versionCode 2_013_006）。

## U-44 双击缩放两个体验缺陷：放大动画结束跳一下、还原过程两侧白条且结束闪一下（DONE）

- 用户反馈（U-43 布局级缩放真机走查）：双击放大动画结束后画面「跳一下」；双击还原（2x→1x）过程中画面两侧出现空白条、还原结束闪一下。
- 根因（均在源码核实）：
  - 放大结束跳变：U-43 的双击动画在 tween 结束后才 `applyCommit`，提交引发的瓦片重规划（item 高度变化）要等下一次重组才生效，随后的 `LaunchedEffect` 兜底滚动又晚一帧——中间渲染了一帧「新 scale + 旧滚动」的失效帧，视觉上跳一下。
  - 还原白条/结束闪烁：还原 tween 把节点 `renderScale` 从 2 补到目标比率 0.5（`newScale/scale = 1/2`），低于 1 的比率下内容比视口窄，节点级缩放必然露出两侧背景（白条）；结束提交回到 r=1 时瞬态被清掉，视觉再跳一次。
- 修复 A（原子 commit，消灭失效帧；注：位置跳变的失效帧成分就此消灭——其 LazyList 坐标系残余（锚点恒偏 +P）由 U-47 修复后彻底消灭，瓦片位图弹入的解码闪变残余由 U-45 提交前预取解决）：
  - `ReaderZoomState` 把提交拆成 plan/apply：`computeCommit`/`applyCommit` 公开为 internal API（plan 纯函数返回 `ZoomCommitPlan(scale, offsetX, targetScrollYPx)`，不写任何状态）；新增 `planGestureCommit`（捏合提交计划，scale 不变返回 null）、`applyPanOnlyCommit`（仅横移提交）、`planRestoreCommit`（还原提交计划）。
  - 共享 tile 规划助手：`ReaderScreen` 新增 internal 纯函数 `planContinuousTilesPerPage(page, viewport, scale, decoder)` 与 `tileItemHeightsPxAt(pages, viewport, scale, decoder, tilePaddingPx)`；`ContinuousPages`/`PagedPage` 的布局规划与 `ZoomableCanvas` 的预测（新参数 `predictItemHeightsPx: (Float) -> List<Float>`）走同一份函数，预测高度与重组高度逐字节一致。
  - 原子锚定：`ZoomableCanvas` 新增 `preScrollToAnchor(plan)`——用 `predictItemHeightsPx(plan.scale)` 把 `plan.targetScrollYPx` 换算为 `(index, offset)` 后调用非阻塞的 `listState.requestScrollToItem`（下一次 remeasure 应用锚点），再 `applyCommit(plan)`；锚点请求与 scale 突变落在同一 dispatcher 回合/同一帧，提交后重组帧直接呈现正确位置。`LaunchedEffect` 兜底保留，但锚点已匹配（first.index 相同且 `|first.offset + offset| <= 1`）时跳过阻塞式 `scrollToItem`。
  - 双击动画 `animateToggleZoom` 增加 `preScroll: (ZoomCommitPlan) -> Unit` 参数：放大分支在 tween 结束后同一回合内 preScroll → applyCommit → onCommit；捏合路径（`onGestureEnd`）同样改为 plan → preScroll → apply 的原子提交。
  - 打断连续性：`onTransformStart` / `onPan` 横向分支 / `onGestureEnd` 取消动画后先「plan（anchor=新 centroid/已跟踪 centroid）→ preScroll → apply」原子提交当前瞬态，再 `beginGesture()` 从刚提交的状态起步——无回跳。`onDoubleTap` 重按只取消动画不中间提交（否则 `isZoomed` 会读到中间提交的 scale 导致二次双击反向翻转），新 tween 从当前瞬态续接，放大分支的锚点泛化为「从当前瞬态视觉反解被点内容点」（`zoomWindowTranslation` 纯函数：v_x = tap.x − cx − anchorRelX·r，v_y = (tap.y − cy) − anchorRelY·r；从静止时退化为 U-43 公式，起始帧与当前瞬态连续、结束帧与提交后视觉一致）。
- 修复 B（还原反向 tween，消灭白条与结束闪烁）：
  - 还原改为「先 commit 后动画」：`planRestoreCommit`（newScale=1，offsetX 必为 0）→ preScroll → `applyCommit` → 同一帧设瞬态种子 `gestureScale = 旧scale`、`gestureOffsetX = 旧offsetX`、`gestureOffsetY = (tap.y − cy)(1 − 旧scale)`——此时 `renderScale = 旧scale`，瞬态视觉与提交前逐像素一致（代数验证：被点内容点在新布局的位置经种子平移后映射回原屏幕位置）。
  - tween 从 `r′ = 旧scale` 反向降到 1，每帧 `gestureScale = r′`、瞬态位移按新纯函数 `restoreWindowTranslation(tap, viewport, 旧committedOffsetX, oldScale, r′)`：`v_x(r′) = offsetX_old·(r′−1)/(oldScale−1)`（r′=oldScale 时等于提交前平移，r′=1 时为 0=恒等态），`v_y(r′) = (tap.y − cy)(1 − r′)`（被点内容点全程锚定）。因 `|offsetX_old| ≤ w(oldScale−1)/2`，插值满足 `|v_x(r′)| ≤ w(r′−1)/2`，全程 r′≥1 无 letterbox 白条；r′=1 时瞬态恰为恒等态，清除不可见——结束不闪。水平锚点随 r′→1 漂到自然适配位置（宽度自适应页无横向自由度，属预期行为）。
- 验证（真实执行）：
  - `JAVA_HOME=<JDK17> ./gradlew.bat :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin` — BUILD SUCCESSFUL。
  - `:feature:reader:testDebugUnitTest --tests '*ReaderZoomStateTest'` — 16/16（既有 12 项全部继续通过；新增 4 项：`restoreWindowTranslation` 不变式（r′=oldScale 等于提交前平移/竖直锚定、r′=1 为恒等态、中间 r′ 满足 `|v_x| ≤ w(r′−1)/2`）、还原 plan 往返（2460→plan 1200，plan 不动状态、apply 落恒等态）、共享助手预测一致性（scale=1/2 高度逐字节等于共享规划器推导、跨尺度锚定同一 item）、plan/apply 不突变（planGestureCommit 纯净、applyCommit 落位且 renderScale=1））。
  - `:feature:reader:testDebugUnitTest` 全量 — BUILD SUCCESSFUL，4 个套件共 58 项 0 失败。
  - `:app:assembleDebug` — BUILD SUCCESSFUL。
  - `git diff --check` — 无空白错误；被改文件全部 `w/lf`。
  - androidTest 编译通过，未执行（真机由用户验收）。
- 已知限制/风险：
  - 还原动画期间瓦片按已提交的 1x 布局渲染并 GPU 放大，重解码（1x 缓存命中）在提交帧触发；清晰度与 U-43 相同。
  - 打断还原动画（如立即捏合）会原子提交中间瞬态（中间 scale）——瓦片按该中间 scale 重规划重解码，属提交式缩放的固有行为。
  - 未在真机走查两处修复的手感（放大结束无跳变、还原全程无白条）；待用户验收。
- 决策：commit 拆 plan/apply + 预测锚点原子提交、还原反向 tween 与 `restoreWindowTranslation` 公式、打断即原子 commit 规则，补记到 `docs/adr/0004-large-image-strategy.md` §11.3；版本升至 2.13.5（versionCode 2_013_005）。

## U-43 阅读器缩放三缺陷：双击跳首页、放大白边、无动画（DONE）

- 用户反馈（U-42 布局级缩放真机走查）：双击放大后视图直接跳到第一页；放大后左右两侧出现白边；双击放大/缩小无动画，生硬。
- 根因（三处，均在源码核实）：
  - 跳第一页：`ZoomableCanvas.currentScrollY()` 返回 `-(visibleItemsInfo.firstOrNull()?.offset ?: 0)`。Compose 的 `visibleItemsInfo.first().offset` 是「item 相对 LazyColumn 视口顶部的位置」（量级仅一个 item 高），不是从内容起点算的绝对滚动距离；`resolveCommit` 用它算 `baseY`，丢失 firstVisible 之前全部 item 高度 → `targetScrollYPx` 过小 → 映射到内容顶部附近 → 跳第一页。JVM 测试只喂过 `scrollYPx=0/50`，掩盖了该缺陷。
  - 左右白边：`LazyColumn` 节点级 `graphicsLayer` 带 `translationX/translationY`，但 LazyColumn 将内容裁剪到自身边界（视口宽），节点级平移只能移动已裁剪窗口，被裁掉的内容永远进不了视口 → 平移露背景；且 `ContinuousPages` 的 tile 直接作 item、横向左对齐，与 `horizontalLimit` 的「内容居中」钳制模型不符。
  - 无动画：U-42 为保证提交语义把双击做成即时落位（去掉了原 260ms 补间），缺少「临时变换补间 → 提交」的过渡。
- 修复（统一变换模型，捏合/双击动画/提交三态共用）：
  - `ReaderZoomState` 新增纯函数 `absoluteScrollOffsetPx(firstVisibleIndex, firstVisibleOffsetPx, itemHeightsPx, contentPaddingPx)`：第一个可见 item 的内容起点 = contentPadding + 它之前所有 item 高度和；视口顶的内容坐标 = 该起点 − item.offset。`currentScrollY()` 改为调用它（`visibleItemsInfo` 为空时回退 0f）。
  - LazyColumn 节点 `graphicsLayer` 只保留 `scaleX/scaleY = renderScale`（TransformOrigin.Center），删除 translation；新增 `tileTranslationX/Y = gestureOffset / renderScale`（父节点 scale 会把子平移放大 renderScale 倍，除以它后屏幕位移恰好等于 gestureOffset，窗口语义；idle 时 renderScale=1 与提交态连续）。平移 modifier 由调用方构造加在瓦片上（ContinuousPages 每瓦片、PagedPage 整 Column），`ContinuousPages` 的 item 内容改为 `Box(fillMaxWidth, TopCenter)` 包住 PageTile 使瓦片居中。graphicsLayer lambda 内读状态只更新 layer 属性、不触发重组。`updateGesture` 钳制数学不变。
  - 双击动画：新增 `suspend fun animateToggleZoom(tap, viewport, scrollYPx, contentLayoutHeightPx, onCommit)`：先经 `computeCommit`（不动状态）算提交目标，再用 `Animatable` 从当前比率补间到目标比率（tween 250ms，FastOutSlowInEasing），每帧设 `gestureScale = scale*r` 并按锚点公式 `doubleTapWindowTranslation`（纯函数：v_x = tap.x − cx − (P_x − cx)·r，v_y = (tap.y − cy)(1−r)，P = tap − committedOffset；r=1 时等于提交态、r=r0 时等于提交后视觉，动画结束提交无跳变）更新临时偏移并钳制；结束后 `applyCommit` + 回调。`ZoomableCanvas` 持有动画 Job：`onDoubleTap` 启动动画并置 `pendingScroll`；`onTransformStart`/`onPan`（横向）/`onGestureEnd`/再次 `onDoubleTap` 先取消动画；被中断的动画不回弹，由后续手势从当前临时量直接衔接。捏合路径不加动画（跟手即动画）。`toggleZoomAt` 对外语义不变（现有测试依赖）。
- 验证（真实执行）：
  - `JAVA_HOME=<JDK17> ./gradlew.bat --no-daemon --max-workers=2 :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL。
  - `JAVA_HOME=<JDK17> ./gradlew.bat --no-daemon --max-workers=2 :feature:reader:testDebugUnitTest --tests '*ReaderZoomStateTest'` — BUILD SUCCESSFUL，`ReaderZoomStateTest` 12/12（既有 8 项全部继续通过；新增 4 项：绝对滚动偏移含空列表/负索引防御、深滚动 1200f 双击锚定 2460f 并缩回 1200f 往返、tileTranslation idle=offsetX/0 与 r=2·gestureOffsetX=100 → 50 补偿、锚点公式 r∈{1,1.5,2} 映射回 tap 误差 <0.01 且 r=1 与提交态连续）。
  - `:feature:reader:testDebugUnitTest` 全量 — BUILD SUCCESSFUL，4 个套件共 54 项 0 失败。
  - `git diff --check` — 无空白错误；全部被改文件 `w/lf`。
  - androidTest `ReaderScreenTest`（含 `zoomReplansAndDecodesTilesAtTheNewScale`、`doubleTapTogglesReaderZoom`）编译通过，未执行（真机由用户验收）。
- 已知限制/风险：
  - 提交后瓦片按新尺度重解码，重解码期间可见瓦片短暂显示加载指示（U-42 已知限制，未做旧位图过渡，本次未加重试或过渡）。
  - 动画期间瓦片仍按提交尺度规划，放大动画结束提交时才重规划重解码；250ms 补间帧是 GPU 缩放。
  - 双击快速连点时动画被新动画取代（无回弹），视觉从当前临时量继续，锚定取当前视觉。
  - 未在真机走查双击动画手感、深滚动锚定、放大平移连续性；待用户验收。
- 决策：瓦片级补偿平移与居中、绝对滚动锚定、双击动画=临时变换补间后提交，补记到 `docs/adr/0004-large-image-strategy.md`；版本升至 2.13.4（versionCode 2_013_004）。

## U-42 阅读器放大改为布局级缩放，修正固定区域/白屏/不加载（DONE）

- 用户反馈：双击放大只放大固定的一块小区域；放大后平移超过边界整屏变白；放大后没有加载逻辑，只能缩小才能继续浏览。
- 根因：缩放是纯绘制期变换。`ReaderScreen` 把整个 `LazyColumn` 用一个 `graphicsLayer` 放大，但
  `LazyColumn` 只组合/解码「布局视口」内的瓦片，绘制变换不改变布局视口：
  - 放大后平移看到的区域对应瓦片根本没被组合/解码 → 白屏；放大时单指拖动被拦截成平移，列表不滚动，新瓦片永不加载。
  - 双击锚点偏移被「内容居中」钳制模型限制，而列表内容从顶部排布，页高小于屏高时锚点被钳掉，永远放大中间一块。
  - 所有瓦片按 `zoom = 1f` 规划解码，放大只是 GPU 拉伸小位图，不按新尺度重解码。
  解码层早已具备 `plan(zoom)` / `planWindow` 与预算采样（ADR-0004），UI 未接入。
- 修复（缩放提交到布局）：
  - `ReaderZoomState` 重写：`scale` 是瓦片规划/解码的尺度，`offsetX` 是横向平移；捏合期间用临时变换
    （`gestureScale/OffsetX/OffsetY`）跟手，松手/双击提交回 `scale`/`offsetX` 并算出保持锚点的滚动偏移
    （`ZoomCommit`）。新增纯函数 `zoomScrollTarget` 把绝对内容偏移映射为 `(itemIndex, offset)` 并钳制到可滚范围。
  - `ReaderScreen` 抽出共享 `ZoomableCanvas`（连续与翻页共用）：瓦片按 `zoomState.scale` 规划；纵向浏览=真实列表滚动
    （永远组合/解码可见内容，放大后也能继续翻页翻章），横向=钳制平移（瓦片按放大全宽解码，横向不平移不出白）；
    提交后按锚点 `scrollToItem` 重定位。单指拖动按主轴分流：横向意图归平移，纵向意图交还列表（保留惯性滚动）。
  - 移除放大时对章节末尾检测与长按命中测试的屏蔽（命中测试仅在捏合临时变换期间返回 null）；预解码按当前缩放尺度。
  - `PageTiling.continuousTiles` 放大时按 24 MiB 预算限制单瓦片显示高度（`budgetBytes` 可注入），避免被迫降采样导致放大不清晰。
  - 双击提交为即时落位（去掉原 260ms 绘制变换补间）；放大后按新尺度重解码，缓存键含目标尺寸，缩回 1x 命中缓存。
- 验证：
  - `sh gradlew :core:image:compileDebugKotlin :feature:reader:compileDebugKotlin :feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin :core:image:compileDebugUnitTestKotlin --console=plain` — BUILD SUCCESSFUL。
  - `sh gradlew :feature:reader:testDebugUnitTest --tests '*ReaderZoomStateTest' :core:image:testDebugUnitTest --tests '*PageTilingTest' --console=plain` — BUILD SUCCESSFUL（重写缩放状态 8 项：双击锚点/顶部锚点/捏合提交/无尺度变化仅平移/横向钳制/回到最小复位/滚动映射；新增高缩放预算高度上限 1 项）。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - `git diff --check` — PASS。
  - androidTest `zoomDoesNotStartAnotherTileDecode` 改写为 `zoomReplansAndDecodesTilesAtTheNewScale`（断言放大按 2x 重新规划并重解码），仅编译。
- 已知限制/风险：
  - 放大清晰度受源图分辨率与 ADR-0004 预算采样（最多约 1.41 倍 GPU 放大）约束；源图本身不够宽时放大不会增加细节。
  - 双击/松手提交为即时落位，重解码期间可见瓦片短暂显示加载指示；未做旧位图过渡。
  - 横向意图的单指拖动不带动纵向惯性；纵向浏览需纵向意图拖动（交还列表，含惯性）。
  - 未在真机走查双击锚点、放大平移/继续浏览、捏合手感与深色/大字体；待用户验收。
- 决策：缩放提交到布局、纵向交还列表滚动、瓦片预算高度上限补记到 `docs/adr/0004-large-image-strategy.md`；版本升至 2.13.3（versionCode 2_013_003）。

## U-41 zero搬运网重启后要求登录与阅读时自动重新登录（DONE）

- 用户反馈：zero搬运网漫画源每次重启应用后进入阅读都提示登录，在漫画源设置点「重新登录」后恢复；要求确认真实原因，并增加阅读时兜底：若返回需要登录且已有保存的登录信息，自动登录后重试。
- 根因：确认是应用处理问题，不是站点要求每次重新登录。zero 的 Discuz 登录只把会话放在 HTTP Cookie 中，脚本 `saveData` 不含 token；上游 Venera 将 Cookie 持久化到 SQLite，而本应用 `PerSourceCookieJarRegistry` 仅使用进程内 `InMemoryCookieJar`，重启即丢失会话，`loadEp` 因此按未登录处理。另发现脚本退出登录调用的 `Network.deleteCookies` 未在 Host API 白名单中，退出后 Cookie 也不会清除。
- 修复：
  - `:source:network` 新增 `SourceCookieStore` 与写穿式 `PersistentCookieJar`：首次使用时读取快照，`Set-Cookie` 后保存，过滤过期持久 Cookie，保留会话 Cookie；`clear` 同时清除快照并禁用旧 jar，避免在途响应复活已卸载来源的会话。
  - `:data:source` 的 `SourcePrivateSettingsStore` 新增独立的 `_cookies` 记录，使用既有 Android Keystore AES-GCM 与 `cookies` AAD，上限 64 KiB；卸载/停用/探测清理时一并删除。`:app` 以 `EncryptedSourceCookieStore` 适配。
  - Host API 新增 `http.setCookies`、`http.deleteCookies`（HTTPS、最多 64 个 Cookie），JS 层补 `Network.setCookies` / `Network.deleteCookies`，恢复上游退出登录契约。
  - 阅读兜底：`SourcePageProvider` 仅对 `ScriptExecution` 中的登录提示（中英文标记）触发一次 `SourceRepository.relogin` 并重试一次页面请求；无保存凭据、非登录失败或重试仍失败时保留原错误；同来源 30 秒冷却避免重复登录。
- 验证：
  - `sh gradlew :source:network:compileDebugKotlin :source:engine:compileDebugKotlin :data:source:compileDebugKotlin :data:comic:compileDebugKotlin :source:network:compileDebugUnitTestKotlin :data:comic:compileDebugUnitTestKotlin --console=plain` — BUILD SUCCESSFUL。
  - `sh gradlew :source:network:testDebugUnitTest --tests '*PerSourceCookieJarRegistryTest' --tests '*SourceNetworkHostApiTest' :data:comic:testDebugUnitTest --tests '*SourcePageProviderTest' --console=plain` — BUILD SUCCESSFUL；Cookie 10 项、Host API 6 项、阅读器 17 项，0 失败。新增覆盖重启恢复、会话 Cookie、过期过滤、清除、按 URL 删除、Host 设置/删除，以及自动登录重试、无凭据不重试、非登录失败不登录、重试不循环与冷却。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - `sh gradlew --no-configuration-cache :app:assembleRelease --console=plain` — BUILD SUCCESSFUL，含 Release Lint Vital 与 `:app:verifyReleaseApk`。
  - `apksigner verify --print-certs` 的 SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.13.2 / 2013002。
  - `git diff --check` — PASS。
- 已知限制/风险：
  - 登录提示只能按脚本抛出的文案识别；未覆盖的措辞不会自动恢复。自动登录仍受站点登录频率限制，失败时展示原始阅读错误。
  - 旧版本升级后首次阅读仍需在设置中登录一次以生成 Cookie 快照；之后重启不需要。
  - 停用来源会清除其 Cookie，重新启用需重新登录。
  - 未在真机执行「登录 → 重启 → 直接阅读」验收，待用户验证。
- 决策：记录于 `docs/adr/0024-source-cookie-persistence-and-reader-relogin.md`；版本升至 2.13.2（versionCode 2_013_002）。

## U-40 修正按漫画扫描在目录变更后失效与空目录无提示（DONE）

- 用户反馈：2.13.0 后「按漫画查找来源」不能用了。
- 根因：
  - 扫描页使用独立的 `SourcesViewModel` 且随 Activity 常驻。2.13.0 起目录列表可以为空，也可以在其他
    页面增删，但扫描路由进入时只发送 `RefreshInstalled`、不发送 `SyncCatalog`。
  - 因此该实例一旦在目录为空时创建（例如用户在新目录管理里移除了全部目录），扫描按钮会静默禁用；
    之后在发现页重新添加目录，返回扫描页仍是旧列表，必须重启应用才恢复。
- 修复：
  - 扫描路由进入时同样发送 `SyncCatalog`；`syncCatalogList` 在列表真正变化时清空旧的扫描行、标题与
    别名记忆，避免展示当前目录解释不了的结果。
  - 扫描表单在目录为空（`CatalogStatus.Idle`）时显示「还没有添加来源目录。请返回漫画源页，通过
    “添加 → 目录”添加来源目录后再扫描。」，不再静默禁用按钮。
  - 提交按钮新增测试标签 `COMIC_SCAN_SUBMIT_TAG`。
  - 版本升至 2.13.1（versionCode 2_013_001）。
- 验证：
  - `sh gradlew :feature:sources:compileDebugKotlin :feature:sources:compileDebugUnitTestKotlin :feature:sources:compileDebugAndroidTestKotlin --console=plain` — BUILD SUCCESSFUL。
  - `sh gradlew :feature:sources:testDebugUnitTest --console=plain` — BUILD SUCCESSFUL（新增「扫描页在
    其他路由添加目录后恢复」用例：空列表 → 预置查询 → `SyncCatalog` → 目录加载、`Ready`、查询清空）。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - 模拟器复现与验证：2.13.0 Release 构建在移除全部目录后重建扫描页，按钮静默禁用；重新添加目录并返回
    扫描页仍禁用。修复后的 Debug 构建在空列表时显示上述文案，重新添加目录后返回扫描页按钮恢复可用，
    无需重启。新增 `ComicSourceSearchScreenTest`（androidTest）覆盖空列表文案/禁用与目录就绪/启用（仅编译）。
  - `git diff --check` — PASS。
- 已知限制/风险：
  - 目录全部移除时，扫描仍要求先添加目录；已安装来源参与扫描的入口依赖目录可用的聚合状态，未单独放开。
  - 扫描页成功加载的条目仍无离线缓存（R16）。
- 决策：路由进入时必须同步目录列表与空列表必须给出明确文案，已补记到 `docs/adr/0023-multi-source-catalogs.md`。

## U-39 来源目录改为多目录同时加载与按来源聚合（DONE）

- 用户需求：目录功能只能使用一个目录，要看另一个还要来回切换；应同时显示多个目录，不同目录中的同一漫画源
  聚合起来，用户可以选择使用某一个目录的版本，并能查看/添加/删除/刷新目录；原界面「又丑又不好用」。
- 实现：
  - 状态模型改为 `SourcesUiState.catalogs: List<SourceCatalogUiState>`，每个目录独立
    `status`/`failure`/`entries`；`catalogListLoaded` 区分「尚未读到」与「用户移除了全部目录」；聚合
    `catalogStatus`、目录/条目/失败/读取中计数。
  - 持久化复用偏好键 `sources.catalog.history` 保存已添加目录 JSON 数组：键不存在时注入默认目录，`[]`
    表示用户主动移除了全部目录；旧的 `sources.catalog.location` 只读迁移，不再写入。
  - `SourcesViewModel` 为每个目录维护独立 Job，全局 `Semaphore(3)` 限流；新增
    `AddCatalog`/`RemoveCatalog`/`RefreshCatalogLocation`，`RefreshCatalog` 改为重载全部目录。刷新与失败
    均保留上次成功条目，失败原因留在该目录；移除目录只取消请求，不卸载来源。添加目录校验 https、去重
    （重复即刷新）并限制 10 个。
  - 更新检测遍历全部已加载目录，但只匹配来源自己的 `catalogLocation`；同一来源在其他目录的新版本作为
    「改用此目录」切换，不是更新（提前完成 R13）。
  - 聚合身份为 `key ?: scriptUrl`，保持目录顺序与目录内条目顺序；同一来源显示为一张卡片，卡片内每个目录
    一行版本与动作（安装/更新/改用此目录/已安装）。
  - 发现页重写：目录概览（目录数 · 来源数 · 读取中/失败数）、目录筛选 Chip（失败标红）、失败横幅与逐目录
    重试、来源聚合卡片、目录管理底部弹层（添加地址、单目录刷新/移除、全部刷新）、移除确认说明「不卸载来源、
    只是不再从该目录检查更新」；安装与跨目录切换确认包含目标目录、版本、脚本地址与替换说明。
  - 首页汇总文案改为「已添加目录中有 N 个来源可更新」；按作品扫描文案改为搜索已添加目录；路由
    `SourceDiscovery(catalogLocation?)` 语义改为「确保该目录在列表中」，等待目录列表恢复完成后才添加，避免
    覆盖已保存的目录。
  - 版本升至 2.13.0（versionCode 2_013_000）。
- 验证：
  - `sh gradlew :feature:sources:testDebugUnitTest --console=plain` — BUILD SUCCESSFUL。新增/更新单测覆盖
    默认目录首启、多目录恢复、旧单目录迁移、添加/移除持久化、全部移除后保持 `[]`、失败刷新保留条目、
    无效/重复目录、跨路由 `SyncCatalog`、晚到偏好不覆盖、跨目录批量更新、跨目录切换、聚合分组、扫描覆盖
    全部目录。
  - `sh gradlew :feature:sources:compileDebugAndroidTestKotlin --console=plain` — BUILD SUCCESSFUL。
    `SourceDiscoveryScreenTest` 更新为双目录聚合、失败横幅与重试、管理弹层移除确认、添加目录等场景（仅编译）。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - `git diff --check` — PASS。
  - 尚未真机走查：多目录同时加载的视觉、底部弹层交互、移除目录后的首页更新提示、深色/大字体。
- 已知限制/风险：
  - 目录条目仍无离线缓存（R16）；刷新失败只能保留本次会话中上次成功的条目。
  - 启动时最多并发读取 3 个目录；目录更多时其余显示「读取中」，没有逐目录排队文案。
  - 版本比较仍只判断版本字符串是否不同，没有新旧排序语义。
  - 来源详情、搜索页来源选择、换源页与候选详情仍为旧实现（规划中的 M3/M4）。
- 决策：多目录状态、持久化与聚合记录于 `docs/adr/0023-multi-source-catalogs.md`；ADR-0022 中
  「更新检测只按当前目录」的后果已由本轮提前完成 R13 解决。目录条目离线缓存继续留待 R16。

## U-38 漫画源管理重构 M1+M2：我的来源与发现来源（DONE）

- 用户反馈：漫画源的添加、设置与切换混在两个 Tab 和多个入口里，不知道下一步该点哪里；UI 也不好用。批准按
  `docs/reviews/source-management-redesign-2026-12-01.md` 重构，先交付 M1「我的来源」与 M2「添加与发现」。
- 首页 M1：
  - 去掉「已安装 / 发现来源」Tab，首页只回答「装了什么、是否可用」。顶栏改为文字动作「排序」「添加」，
    不再用搜索图标与加号图标承担隐藏语义。
  - 汇总条只在可更新、登录异常或全部停用时出现；可更新按当前目录统计并明确写「当前目录」；批量更新逐源
    显示进度与失败，单源更新直接点行内 Chip，不再要求进设置页。
  - 来源行 = 头像 + 名称 + 版本 + 最多两个状态 Chip（已停用 > 登录异常 > 可更新）+ 独立启停开关；点行进入
    详情，点开关只启停，点更新 Chip 只更新该源。更新失败在行下方显示原因 + 重试/忽略。
  - 首页不执行来源脚本：登录异常来自设置页的检测结果，持久化为来源 ID → invalid/failed 的本机偏好；首页
    刷新时读取，检测变为有效或退出登录时清除。这样拆分 ViewModel 后登录状态仍能跨页面保留。
  - 排序改为显式模式（隐藏开关、显示把手、拖动保存），长按拖动保留为快捷方式；沿用 U-37 的容器手势、
    浮层跟随与边缘滚动模型。
  - 空态、读取失败、全部停用、安装中/更新中均有独立文案与下一步；静默刷新失败保留现有列表，不再把可用
    页面替换成错误页。
- 添加与发现 M2：
  - 「添加」打开一个底部弹层，收敛目录浏览、按作品查找、链接安装、文件导入四条路径；链接与文件在写入
    安装存储前展示地址与第三方脚本风险，确认后才安装。
  - 新增独立「发现来源」路由：目录头显示 host 与条目数；搜索名称/ID/描述；筛选全部/可安装/可更新/已安装
    并显示数量；每行最多一个主操作（安装/更新/切换/已安装）。
  - 新安装与跨目录切换需要确认（含名称、版本、脚本地址、目录、风险与替换说明）；同目录更新直接执行。
    安装按脚本 URL 独立 busy 与独立错误，失败只影响该行。
  - 目录管理弹层支持当前目录、历史目录切换、新增地址、刷新；新增/切换失败保留原目录与上次条目并回退
    当前地址，`SourceCatalogFailure` 区分地址、网络与目录格式并映射为产品文案。
  - 新增 `AppRoute.SourceDiscovery(catalogLocation?)` 及编码/返回测试；首页、发现、扫描、来源设置使用不同的
    ViewModel key，避免隐式共享实例；首页返回时静默刷新已安装列表并重新读取已保存目录，来源设置返回时也
    刷新已安装列表，避免另一个页面的启停/移除被旧状态覆盖。
- 验证：
  - `sh gradlew :feature:sources:testDebugUnitTest :feature:sources:compileDebugAndroidTestKotlin :app:assembleDebug --console=plain`
    — BUILD SUCCESSFUL（ViewModel 单测覆盖按条目安装 busy、按行更新失败/忽略、目录切换失败保留条目、登录
    健康跨页面恢复/清除、返回首页同步其他路由切换的目录；新增 `SourceDiscoveryScreenTest` 覆盖搜索、安装
    确认、无确认更新、失败保留旧条目，androidTest 仅编译）。
  - `sh gradlew :core:navigation:testDebugUnitTest --console=plain` — BUILD SUCCESSFUL（路由编码与返回目标）。
  - `git diff --check` — PASS。
  - 尚未在真机走查安装确认、目录切换失败、排序手感与深色/大字体表现，待用户验收。
- 已知限制/风险：
  - 更新检测仍只针对「当前目录」；换过目录的旧来源不会提示更新（规划中的 M5 / R13）。
  - 来源详情、搜索页来源选择、换源页与候选详情仍为旧实现（规划中的 M3/M4），本轮未改。
  - 数据层安装/更新仍由仓库互斥锁串行；多行同时操作时其余行只是保持可用，尚未显示「排队中」。
  - 发现页筛选/搜索状态保存在 Compose 内，不跨进程恢复；目录条目仍未做离线缓存（P1）。
- 决策：M1 与 M2 的代码在同一批文件上相互依赖，合并为一次交付并统一使用 2.12.0，未拆成 2.12.0 / 2.13.0
  两个发布；规划文档中的 M3～M5 版本号仅为后续建议。路由拆分、事务式目录与登录健康持久化记录于
  `docs/adr/0022-source-management-routes-and-state.md`。

## U-37 修正源列表边缘滚动时拖拽中断并回弹（DONE）

- 用户反馈：拖拽卡片到列表底部触发自动滚动时，拖拽会突然退出，被拖卡片立即回到原来的位置。
- 根因：U-34 的模型在拖拽期间不改数据顺序，被拖卡片仍占原槽位；长按手势挂在卡片项上。边缘滚动把该槽位移出
  视口后，LazyColumn 会销毁该项，挂在项上的 `pointerInput` 随节点一起取消，触发 `onDragCancel` → `resetDrag`，
  卡片回弹、拖拽结束。
- 修法：
  - 长按拖拽手势移到列表容器（LazyColumn 外层 Box），按下坐标经 `slotAt` 对可见来源槽位做命中测试后确定
    抓取的来源。容器节点不随任何卡片滚动出视口而销毁，边缘滚动不会中断手势。
  - 拖拽期间被拖项只保留槽位占位（alpha 0），由容器内的浮层按 `grabCentre + dragDeltaY` 绘制卡片；浮层位置
    只依赖手指起抓中心与累计位移，不依赖槽位布局，槽位滚动或被销毁都不影响它。
  - 拖拽期间 `userScrollEnabled = false`，避免同一根手指同时触发列表滚动与拖拽；边缘滚动仍用
    `listState.dispatchRawDelta`，不受该开关影响。
  - 纯函数 `draggedTranslation` 由 `slotAt`（命中测试）与 `draggedTop`（浮层顶边）取代；`SourceReorderTest`
    改为覆盖命中测试与浮层定位不变量，原有落点/位移/排序测试保留。
- 验证：
  - `sh gradlew :feature:sources:compileDebugKotlin --console=plain` — BUILD SUCCESSFUL。
  - `sh gradlew :feature:sources:testDebugUnitTest --tests 'dev.veneranative.feature.sources.SourceReorderTest' --console=plain`
    — BUILD SUCCESSFUL。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - `git diff --check` — PASS。
- 说明：构建过程中曾出现一次瞬时 `No space left on device`（磁盘可用空间降为 0），空间恢复后重试通过；与代码无关。
- 真机拖拽手感、边缘滚动与长按/点击/开关的互不干扰待用户验收。

## U-36 来源页“按漫画查找来源”改为跨来源可用性扫描（DONE）

- 用户需求：把来源页的按漫画查找从简单试搜升级为跨来源“可用性”判定——“可用”必须同时满足
  ①来源搜索能搜到该漫画（含不同译名）；②详情/章节可加载并显示话数与最近更新；③章节首图能通过阅读器同一条
  图片管线真实渲染。另需处理《海贼王》/《航海王》这类译名差异、某源返回大量不相关结果，以及整体耗时可接受。
- 实现：
  - 标题相关性（`TitleRelevance`）：NFKC、小写、去符号、全半角与常用繁简映射后计算精确/包含/编辑距离/LCS/
    bigram 分数；Strong ≥0.82、Possible ≥0.50、Noise <0.30。主标题命中 Strong 后不再重试别名；否则最多
    重试 2 个别名。候选结果按 remote id 去重合并，取最高分。
  - 扫描流水线（`ComicAvailabilityScanner`）：逐源搜索（并发 3）→ 只对 Strong 候选做验证（全局 ≤12、单源 ≤2、
    并发 3）：详情 → 章节 → 前 2 页 → 首图真实尺寸；失败阶段区分详情/无章节/页面/图片/超时/来源。
  - 防误杀展示：结果很少且与关键词零重叠时保留样本并标“可能是译名版本”；大量无关结果标“未按关键词过滤”，
    不把源返回的结果伪装成无结果。
  - 作者锚点：强匹配作品章节验证通过后，用其作者在其他来源回退搜索（总 30s、≤2 锚点、≤12 目标、≤4 次验证、
    并发 2）；搜索结果按标题分排序后验证作者字段、详情、章节与首图，命中标记为作者匹配。
  - 探测生命周期：目录脚本以临时 `catalog-probe-<uuid>` 运行时 ID 安装，包内保留脚本声明 ID 以通过校验；
    搜索/详情/页面请求一律映射到探测会话 ID，扫描结束、取消或超时后卸载并清理该 ID 的网络状态；结果 key
    回映到真实来源 ID，用户安装后可原样打开。
  - UI/状态：标题 + 别名输入（`/`、`、`等分隔，最多 6 个）；别名未手动编辑时读取本地记忆（页面偏好
    `sources.comic.aliases.<归一化标题>`，JSON 数组），编辑后以输入为准并在搜索时持久化，清空即删除记忆。
    行状态流式更新（搜索→验证→作者阶段），显示可阅读/可能相关/其他来源三组，支持取消与 120s 总时限。
- 验证：
  - `sh gradlew :data:comic:testDebugUnitTest :feature:sources:testDebugUnitTest --console=plain` — BUILD SUCCESSFUL
    （新增 4 项扫描/探测回归：逐源验证章节与首图、主标题未中才重试别名、作者锚点连译名、探测卸载与清理；
    新增 2 项 ViewModel 回归：记忆别名生效直至手动编辑、取消扫描标记未完成行）。
  - `sh gradlew :app:assembleDebug --console=plain` — BUILD SUCCESSFUL。
  - `git diff --check` — PASS。
- 已知限制/风险：
  - 每个关键词只读取来源搜索首屏 8 条，更深页的命中不会补扫。
  - 作者锚点验证作者、章节与首图，但不比对章节数或封面相似度，同名作者的不同作品存在误连可能。
  - 非目录的已安装自定义来源中，停用状态不参与扫描；未安装来源的结果卡片不能点开，需先安装。
  - 目录来源探测不携带用户登录凭据，必须登录后才可搜索的来源可能显示空结果。
  - 真机联网耗时与结果观感待用户验收。

## U-35 About 页更新流程改为卡片内联状态（DONE）

- 用户需求：更新流程原来点完弹窗、发现更新再弹窗、下载与安装再各弹一个窗，太繁琐；要求检测按钮、检查 loading、
  下载进度条、安装按钮全部显示在关于页现有更新卡片内，不重复弹窗。
- 实现：
  - 删除 `UpdateDialogs` 与全部更新 `AlertDialog`；关于页只保留一个「应用更新」卡片，按状态切换内容：
    IDLE 显示「检测更新」按钮；CHECKING 显示不确定进度条；发现新版本后**自动开始下载**，显示确定进度条、百分比与
    取消；READY 显示「安装」按钮；INSTALLING 显示进度；INSTALLED 显示「重新安装」。
  - 状态机 `AboutUpdatePhase` 移除 CONFIRM，新增 READY（APK 已下载、等待安装）；动作收敛为
    `CheckForUpdate` / `StartDownload` / `InstallUpdate` / `CancelUpdate`。
  - 下载与安装拆分：检查命中后自动下载，预取缓存命中则直接 READY；安装失败回到 READY，保留文件与错误提示可重试；
    下载失败回到 IDLE，保留 release/apk，「重试下载」走 `StartDownload`；「强制重新下载」卡片复用同一动作。
  - CHECKING / INSTALLING 在点击帧同步发布，按钮点击即时反馈。
- 验证：`:feature:profile:testDebugUnitTest` 17 项全过（`AboutViewModelTest` 重写为 13 项，覆盖帧内 CHECKING、
  自动下载至 READY、安装门控、缓存直通、下载失败重试、安装失败重试、下载中取消、强制重下）；`:app:assembleDebug`
  BUILD SUCCESSFUL。无连接设备，真机页面表现待用户验收。

## U-34 重做源列表拖拽模型：拖拽期不改顺序，松手一次提交（DONE）

- 用户需求：拖拽排序时第一项会引起整页异常跳动，滑动期间页面也乱跳。
- 根因（U-30～U-33 均未触及）：拖拽期间改变数据顺序本身。LazyList 以 `lastKnownFirstItemKey` 锚定视口，
  每次 measure 都调用 `updateScrollPositionIfTheFirstItemWasMoved`：首个可见项的 key 一旦换到别的 index，
  整张列表就滚动去追它。拖第一张时首可见项正是被拖的卡，页面跳动最明显。此前的两帧 `swapPending` 解锁、
  基于旧 `layoutInfo` 的落点判定，都是在给「拖拽期改顺序」打补丁，仍会产生抖动。
- 修法：拖拽期间数据顺序完全不变，全部改为绘制位移；松手才提交一次重排，并先用
  `listState.requestScrollToItem(firstVisibleItemIndex, firstVisibleItemScrollOffset)` 清掉 key 锚点、按 index
  固定视口，卡片已在落点位置画好，提交后不再整页滚动。
  - 跟手：视觉中心 = 起拖槽位中心 + 手指累计位移（`dragDeltaY += amount.y`），与布局无关；
    `draggedTranslation` 在绘制期抵消滚动/槽位变化。
  - 其余卡片：`dragShift` 把起拖槽与目标槽之间的卡片向空位平移一个槽位高度（卡高 + `SourceCardSpacing`）。
  - 落点：`targetIndexAt` 用可见 item 的视口区间判定手指下方槽位，缝隙取最近中心，越界停在边缘槽。
  - 提交：`sourceIdsAfterDrag` 由目标 index 一次算出新顺序；原位、未知 id、无目标返回 null 不提交。
  - 边缘滚动逐帧 `dispatchRawDelta` 后立即重算落点；`swapPending`、`displaySources` 临时顺序、异步补偿全部删除。
  - `SourceReorderTest` 重写为 16 项，覆盖四个纯函数与「滚动不改变卡片视觉中心」不变量。
- 验证：`:feature:sources:testDebugUnitTest` 16 项全过；`:app:assembleDebug` 与
  `:feature:sources:compileDebugAndroidTestKotlin` BUILD SUCCESSFUL；无连接设备，真机拖拽手感待用户验收。

## U-33 修正源列表拖拽坐标污染导致的乱跳与卡顿（DONE）

- 用户需求：v2.9.3 后首卡换位仍乱跳，且拖动其他项变卡。
- 根因（U-32 未触及）：`pointerInput` 挂在 `.graphicsLayer` 内层。卡片的 `translationY` 会参与 pointer 坐标转换，
  手势读到的 `change.position` / `dragAmount` 被卡片自身位移污染，形成「位移→坐标→再位移」的反馈循环；
  换位后卡片槽位变化又叠加到 `self.offset`。两者共同导致首卡跳变、其余项拖动发抖。U-32 的公式本身没错，坏在 feeds 它的坐标源。
- 修法：
  - 手势节点与视觉变换节点**分离**：外层 `Box` 只挂 `pointerInput`（永不位移，坐标干净），内层 `Box` 挂 `graphicsLayer` 只做视觉位移。
  - 手指位置改由**累计位移增量**推导：`dragDeltaY += amount.y`（dragAmount 与布局无关），视觉中心 = `initialLayoutCentre + dragDeltaY`。
    `initialLayoutCentre` 在起拖瞬间读取一次，此后不再依赖任何变化的卡片槽位 offset。
  - `draggedTranslation(initialCentre, dragDelta, layoutCentre) = (initialCentre + dragDelta) - layoutCentre`，
    `layoutCentre` 绘制阶段读当前布局，换位/滚动自动抵消，无需补偿减法。
  - 纯函数测试随签名更新，断言「初始中心 + 手指位移」恒定，换位/滚动不改变卡片视觉中心。
- 验证：`:feature:sources:testDebugUnitTest` 9 项全过；kotlin 与 androidTest 编译通过；`:app:assembleRelease` 正式签名 APK 构建通过、签名指纹一致。

## U-32 修正源列表首卡换位时整列表上跳（DONE）

- 用户需求：拖动第一张卡片触发换位后，整个列表会突然向上跳一下。
- 根因（U-31 未触及）：拖拽位移用累积 `dragOffset` + 换位时补偿 `dragOffset -= (target.offset - self.offset)`。
  补偿是一个状态写入，立即影响当前帧的绘制；而 `dragOrder` 改变引发的 LazyColumn 重新布局要到下一帧才生效。
  两帧不同步，被拖卡片先按旧布局减掉一个槽位高度再落到新槽位，视觉上整列表上跳一格；首个卡片起始 offset 最小、
  跨越槽位差最大，最明显。边缘滚动同样靠累加 `dragOffset` 补偿，存在同类时序风险。
- 修法：
  - 位移改为**推导式**：`draggedTranslation(fingerY, grabOffset, layoutCentre) = (fingerY - grabOffset) - layoutCentre`。
    `fingerY` 是手指在列表视口的绝对位置（`self.offset + change.position`，与卡片布局槽位无关），
    `grabOffset` 保证起拖时卡片中心不对齐到手指而不跳。`layoutCentre` 在 `graphicsLayer` 绘制阶段读本次布局后的
    真实卡片中心，因此换位/滚动改变布局中心时，位移在同一帧自动跟上，无需任何补偿减法。
  - 边缘滚动保留 `dispatchRawDelta`，但不再手动补偿 `dragOffset`——滚动改变布局中心，位移跟随即可。
  - 抽出纯函数 `draggedTranslation` 并加 3 项测试，断言换位/滚动改变布局中心后卡片视觉中心恒定（不跳）。
- 验证：`:feature:sources:testDebugUnitTest` 9 项 `SourceReorderTest` 全过；编译与 androidTest 编译通过；
  `:app:assembleRelease` 正式签名 APK 构建通过。

## U-31 重做源列表拖拽：同步换位 + 边缘自动滚动（DONE）

- 用户需求：首卡仍乱跳；拖到底部不会自动滚动，无法跨出可视区调整顺序。
- 根因（U-30 未触及）：UI 发出 `ReorderSources` 后立刻补偿 `dragOffset`，但 ViewModel 的 `reorder()` 异步写盘成功后才更新 state；空窗期布局没变、补偿已生效，持续拖动又用旧顺序重复发 action、重复补偿，越叠越乱。首卡 offset 最小、补偿量最大，跳得最明显。且完全无边缘滚动。
- 修法：
  - UI 层 `dragOrder` 在拖拽期维护临时顺序并直接驱动 `displaySources`，松手才提交一次 `ReorderSources`，补偿与布局同帧，无异步空窗。`swapPending` 经两帧布局后解锁，避免旧 offset 下重复换位。
  - ViewModel `reorder()` 改乐观更新：先同步改 state（松手无旧顺序闪烁），后台写盘失败才回滚。
  - 边缘自动滚动：`LaunchedEffect` 逐帧按手指视口 Y 计算速度，`dispatchRawDelta` 推进列表并用其实际返回值补偿 `dragOffset`，卡片始终跟手；滚动中继续跑换位判定。
- 验证：`:feature:sources:testDebugUnitTest` 35 项通过（新增 VM 乐观更新/失败回滚 2 项）；androidTest 编译通过；`:app:assembleDebug` 通过。

## U-30 修正漫画源列表首张卡片拖拽乱跳（DONE）

- 用户需求：漫画源页面拖拽时第一张会乱跳。
- 根因：拖拽重排用 LazyColumn 的 `layoutInfo.index` 去操作 `state.sources`。列表有更新横幅时横幅占 index 0，
  所有来源的 layout index 比数据位置大 1 —— 拖第一张时 `removeAt(1)` 删掉第二张、`add(2, ...)` 把第一张插到错位，
  出现重复与乱跳；无横幅时这种索引空间耦合同样脆弱。
- 修法：新增纯函数 `reorderedSourceIds(current, from, to)` 按 `SourceId` 身份重排，落点 key 解析成 `SourceId`；
  横幅 key 或自身落点返回 null 不重排。跟手补偿仍用布局 offset，与身份重排解耦。
- 验证：`:feature:sources:testDebugUnitTest` 33 项通过（新增 `SourceReorderTest` 6 项覆盖首卡换位、跨位、上移、
  横幅落点、自身落点、未知 id）；`:app:assembleDebug` 通过。

## U-28 漫画源设置改为两段式（DONE）

- 用户需求：把设置参数挪到二级页面；一级页只留开关与拖拽；拖拽改成长按直接拖，去掉触发按钮。
- 路由：新增 `AppRoute.SourceSettings(sourceId)`（`source-settings:{id}`，可空以兼容源被移除后的恢复），
  `BackDestination` 回 `Sources`，`AppRoot` 装配 `SourceSettingsRoute`。点卡片 = `onOpenSettings` → 该路由。
- 一级页 `SourcesScreen`：删除卡片内设置手风琴、顶栏排序按钮、独立 reorder 模式与 `ReorderList`。
  每张卡只有头像/名称/状态行 + 启用开关；点卡片进二级页，长按卡片用
  `detectDragGesturesAfterLongPress` 原地拖拽排序——按 `layoutInfo` 实测的卡片中点判定落位，跨位后立即
  重排并补偿位移让卡片跟手，无模式切换、无把手按钮。
- 二级页 `SourceSettingsRoute`/`SourceSettingsScreen`：独立顶栏，复用 `SourceSettingsBody`（账号 + 脚本声明设置），
  更新/移除 footer 从一级页搬来；进入 `OpenConfiguration`，离开 `CloseConfiguration`。
- 修正：`CloseConfiguration` 不再取消正在进行 settings 防抖写入、不再清空待写队列——二级页返回是高频操作，
  旧逻辑会丢弃防抖窗口内刚改的设置；现在只清显示状态，保存任务在 ViewModel scope 跑完。
- 验证：`:core:navigation:test` 56 项、`:feature:sources:testDebugUnitTest` 54 项全绿；
  `:feature:sources:compileDebugAndroidTestKotlin`、`:app:assembleDebug` BUILD SUCCESSFUL。
  androidTest 更新「开关不导航、点卡片进设置」用例；导航测试覆盖新路由编解码与返回。

## U-27 修正：蒙层常驻，工具栏从蒙层上方开始（DONE）

- 反馈：v2.8.0 把「工具栏不遮挡蒙层」做成了「面板弹出时隐藏蒙层」，用户明确指出要的是蒙层一直在、
  工具栏不要盖住它。
- 实现：`ReaderStatusScrim` 在 `Ready` 状态常驻，不再因 `showControls` 或底部 notice 隐藏。
  `onSizeChanged` 量出蒙层实际高度（含手势区 inset），作为 `scrimClearance` 传给 `ReaderToolOverlay`：
  面板的 `Box` 加 `padding(bottom = scrimClearance)` 整体上移；末话 / 下一话未知 / 加载失败三个底部提示
  同步上移同量级。蒙层与面板、notice 不再共用同一块像素，蒙层全程可见。
- androidTest 改为断言「面板打开后蒙层仍显示，且面板底部不超过蒙层顶部」以及「末话提示底部不超过蒙层顶部」。

## 当前任务：U-26 阅读器底部状态蒙层；长按热区扩到页面 90%（DONE）

- 用户需求：阅读器底部加一个小蒙层展示当前时间 / 章节 / 页数；长按弹出的控制面板必须在蒙层之上、
  不受遮挡；长按弹出面板的区域改到当前页面的 90%。
- 蒙层 `ReaderStatusScrim`（`:feature:reader`）在 `BottomCenter` 渲染 `时间 · 章节 · 章节内页码`，
  深色半透明胶囊 + 白字（黑白漫画与彩色页面上都可读），章节过长省略、缺失显示「—」。
  - 时钟可注入（`ReaderScreen.clock`，默认 `LocalTime.now()` 的 HH:mm），每秒刷新、分钟跳变后 1 秒内跟上。
    时钟状态 scoped 在蒙层内部，tick 只重绘胶囊，不重组上层图片画布。
  - 层级：蒙层在根 Box 中声明于控制面板之前（z 序更低），且 `showControls` 或有底部 notice
    （到末话 / 下一话未知 / 加载失败）时直接隐藏 —— 两者不叠压、不争同一块像素，面板绝不被遮挡。
- 长按热区：`ReaderControlsTapTarget` 的面板热区从 x 0.20–0.80 / y 0.30–0.70 扩到 x/y 各 0.05–0.95
  （页面中央 90%）。分页菜单改用独立的 `containsCompact`（原 60%×40% 区域）并在拆分开启时优先判定 ——
  否则面板扩到 90% 后，菜单只剩 5% 外圈，实际按不到。
- 验证：`:feature:reader:testDebugUnitTest` 48 项通过（热区单测重写为 90% / compact 两组）；
  `:feature:reader:compileDebugAndroidTestKotlin`、`:app:assembleDebug` BUILD SUCCESSFUL。
  androidTest 新增蒙层展示 / 随面板隐藏 / 随底部 notice 隐藏 / 边缘 8% 长按开面板四个用例
  （本节点按约定只保证编译，未跑 instrumentation）。版本 2.8.0 / 2008000。

## 当前任务：U-25 顶栏在内容不足时也可用；换源提示改成一次性（DONE）

- 用户第四轮反馈：①「章节过少的话，根本出现不了顶部的标题栏，导致上面的按钮无法点击」；
  ②「换源后干嘛一直提示，觉得这个提示需要一直显示吗」；③要求把三个按钮的交互和样式一起优化。
- ① 根因：`collapseFraction = 已滚距离 / (hero 高度 - 96dp)`。章节少时列表根本没有那么多可滚距离，
  比例永远到不了 1，于是顶栏一直停在「展开态」：标题 alpha 为 0 不显示，收藏 / 换源
  `enabled = collapseFraction >= 0.98f` 恒为 false —— 控件在屏幕上却点不动。
  - 折叠进度改为按**列表真实可滚范围**计算：`已滚 + 列表剩余可滚（末项 offset+size+afterContentPadding
    - viewportEndOffset）`，分母取 `min(hero 可折叠距离, 真实范围)`。内容不足一屏时范围 ≈ 0，直接视为收起；
    恰好在列表底部也会收满，不再是「永远差一点」。
  - 没有封面可折叠的页面（加载中 / 加载失败 / 源已卸载）直接按收起态渲染，返回按钮不再在浅色背景上用白图形。
- ①③ 交互与样式：顶栏返回、收藏、换源统一为 44dp 圆形控件（`ToolbarAction`）。展开态压着封面时带
  38% 黑色底盘 + 66% 白色描边、白色图形（封面由源提供，亮色封面上裸白图形会看不见）；收起后在 surface 上
  只剩图形本身，颜色过渡到 onSurface / primary。收藏与换源**两种状态都可点**，只有「确认换源」的顶栏勾号
  仍随折叠淡入 —— 它在展开态有 hero 里那枚带文字的实心按钮作为入口，不存在无路可走的情况。
  - 删除 hero 信息区末尾那枚重复的收藏圆钮（`FavoriteAction`）与 `HeroFacts`/`HeroTagGroups` 的
    `trailingAction` 参数：收藏只在顶栏有一处，不会「展开态两个、收起态一个」。
- ② 根因有两处，都是「提示被当成状态挂在页面上」：
  - 换源成功：`switchConfirmed` 与 `switchMessage` 同一次更新里写入，`DetailsRoute` 立刻换路由，
    候选页的 snackbar 协程被销毁、`SwitchMessageConsumed` 没发出；落点页（同一 ViewModel）重新组合时
    又弹一次。现在候选页不显示这条消息，只由落点页显示一次（`SnackbarDuration.Short` + 可手动关闭）。
  - 换源失败：原先写进 `shelfMessage`，而 `shelfMessage` 会作为白字常驻在 hero 左下角，直到下次收藏动作才清。
    现在失败走独立的 `switchError` + snackbar，一次即清；`onScreenEntered()` 也会清掉它，
    刷新页面不会重放上一次点击的答案。hero 里的常驻提示文本一并删除，`shelfMessage` 只留在收藏弹窗内，
    关闭弹窗即清。
- 验证：`:feature:details:compileDebugKotlin`、`:feature:details:compileDebugUnitTestKotlin` 通过；
  `:feature:details:testDebugUnitTest` 51 项通过（新增「换源失败不随下次进入重放」）；`:app:assembleDebug`
  BUILD SUCCESSFUL；版本 2.7.2 / 2007002。

## 当前任务：U-24 换源的确认动作、三个按钮的关系、返回保留滚动位置（DONE）

- 用户第三轮反馈（2.7.0 之后）：①「无法替换，现在的替换按钮直接又跳转到换源搜索的页面」；
  ②「换源搜索列表滑动后点击进入详情后，返回又回到列表顶部了」；③要求重新规划收藏 / 进入换源 /
  确认换源三个按钮的关系，确认换源必须与另外两个互斥。
- ① 根因：候选页封面上放的是**换源图标**，点了又开一页换源搜索，等于原地打转；改绑却在点选瞬间
  就发生了，用户没有任何「确认」的落点。现在点选只负责「看」，确认才负责「换」：
  - `SourceSwitchViewModel` 不再持有改绑能力（`moveShelfEntry`/`shelfOwner`/`chosen` 全部删除），
    换源页退回成纯搜索页；点选直接 `onOpenComic`。
  - 候选页（`backTo is AppRoute.SourceSwitch`）新增**确认换源**：`DetailsAction.ConfirmSourceSwitch(from)`
    → `CollectionRepository.replaceSource(from, 本页 key)` → 成功后 `switchConfirmed`，
    `DetailsRoute` 交给装配层 `sourceSwitchCommit(current)` 把返回目标折成原详情页的 `backTo`
    （即跳出换源链，返回直接回到最初那部作品来的列表），页面原地变成「这部作品的页面」，
    收藏按钮同时点亮。失败留在本页并提示，可重试；从未收藏过的作品无需迁移，直接通过。
  - 成功后有 snackbar 明确说明结果（迁移了收藏 / 未迁移），因为「按钮消失」本身不足以证明换源成功。
- ② 根因：换源页每次返回都是从零重建的 composable，`rememberLazyListState()` 无从恢复。
  位置改由 ViewModel 持有（`ScrollSlot`，不放进 `UiState` 以免每帧重组）：分组总览、每个来源的横向
  卡片行、单源分页列表各占一个 slot；重新搜索或重新打开来源时清空对应 slot（结果变了，旧位置无意义）。
  「列表还没有 item 时测得的 0」不写回，避免恢复值被空列表抹掉。
- ③ 三个按钮的关系（同一时刻只出现一个）：
  - 普通详情页：封面角标 = **收藏**；顶栏 = **进入换源** + 收藏（互不遮挡，只在顶栏收起后出现）；
  - 候选详情页：只有 **确认换源**——封面信息区下方一枚带文字的实心按钮（不再用 44dp 圆形图标，
    那个位置此前正是「换源」图标，用户会以为要再搜一次），顶栏右侧同位置是勾号；收藏与进入换源都不出现。
- 验证：`:core:navigation` 26 项（新增候选页认源、确认后折链、非候选页无事可做）；
  `:feature:search` 29 项（改绑用例随实现删除，新增滚动位置三条：恢复、重搜清空、重开来源清空）；
  `:feature:details` 50 项（新增确认迁移收藏、未收藏直接通过、迁移失败可重试三条）；
  `:app:assembleDebug` BUILD SUCCESSFUL；版本 2.7.1 / 2007001。

## 当前任务：U-23 换源重做成独立搜索页（DONE）

- 用户判定前三版（2.6.6 / 2.6.12 / 2.6.13）都不可用：「都是类似搜索的逻辑，但是跟搜索的体验差太多了」，
  要求把换源逻辑重做。根因不是修细节，而是形态错了：换源一直是详情页里的一个 Dialog，
  自己维护查询、结果与选中态，与搜索页是两套实现，自然越改越不像。
- 形态：新增目的地 `AppRoute.SourceSwitch(comicKey, title, backTo)`，换源成为真正的页面
  （`:feature:search` 的 `SourceSwitchRoute`），返回链自然变成「详情 → 换源结果 → 新详情 → 新换源结果…」，
  每一步 back 都回到用户刚才站着的那一页，不再靠复制出来的面板状态。
- 与搜索同源：`searchEverySource()` 从 `SearchViewModel` 抽出为共享实现，聚合搜索与换源共用同一份
  并发/预览/逐源错误隔离逻辑；`AggregateSourceResults` 从 `SearchScreen` 抽出为共享组件，
  两个页面渲染的是同一个列表（来源标题 + 横向 `ComicCoverCard` 流 + 「查看全部」）。
  换源页因此天然具备搜索的：可编辑标题（种子是作品名）、逐源进度、单源失败不遮挡其他源、
  点「查看全部」进该源分页列表。
- 交互：点选作品即改绑书架条目并打开它的详情页（仍需一次点击决定，不做选中态）；改绑失败留在本页并提示；
  连续改选时从「上一次选中」的来源改绑，而不是从最初那个已不在书架上的来源。
  书架改绑通过 `onMoveShelfEntry` 回调传入，`:feature:search` 不依赖 `:data:collection`。
- 详情页瘦身：删除 `SourceSwitchPanel`、`SourceSwitchRow`、7 个换源 Action、ViewModel 里的换源搜索与改绑
  实现、`:feature:details` 的 paging 主源码依赖；详情只保留「跳转换源页」一个回调。
  换源进入的详情页仍只显示换源入口、不显示收藏（判定改为 `backTo is AppRoute.SourceSwitch`）。
- 验证：`:core:navigation:testDebugUnitTest` 23 项（新增 switch 路由往返与旧链接、返回链、判定）；
  `:feature:search:testDebugUnitTest` 29 项（新增 `SourceSwitchViewModelTest` 7 项：只在其他源搜索、
  无标题不搜、改标题重搜、改绑并回传、连续改选从上次选中改绑、改绑失败可重试、单源列表不干扰分组）；
  `:feature:details:testDebugUnitTest` 通过（换源用例随实现删除）；`:app:assembleDebug` BUILD SUCCESSFUL；
  `git diff --check` PASS。版本 2.7.0 / 2007000。

## 当前任务：U-22 换源返回落到候选结果（DONE）

- 用户第二轮反馈：2.6.12 让返回落到「上一层详情页」，但换源这一步的上一层是**换源候选列表**，
  从候选进入详情后按返回应当回到那页结果继续挑，而不是回到被结果盖住的旧详情页。
- 做法：`AppRoute.ComicDetails` 增加 `showSourceSwitch: Boolean`（随路由编码，`comic:...:backTo:1`，
  旧链接缺该段解析为 false）。`sourceSwitchDestination()` 把返回目标写成
  `current.copy(showSourceSwitch = true)`：返回的目标页会自己把候选面板重新打开。
  装配层把 `current.showSourceSwitch` 传进 `DetailsRoute`，路由变化时发 `RestoreSourceSwitch`。
- 面板重开复用内存里的行：`RestoreSourceSwitch` 只置 `sourceSwitchOpen = true`，不清空
  `sourceSwitchRows`，也不会重复搜索；只有进程重建后行已丢失（`sourceSwitchRows` 为空）才回到
  `openSourceSwitch()` 用标题重搜。新增用例断言重开不产生第二次搜索、重建后会补搜。
- 链路保持一致：A →(换源) B →(换源) C，返回依次回到 B 的候选列表、A 的候选列表、A 自己的来源；
  `openedBySourceSwitch()` 仍以 `backTo is ComicDetails` 判定，B、C 继续隐藏收藏、只留换源。
- 验证：`:core:navigation:testDebugUnitTest` 21 项通过（`AppRouteEncodingTest` 6 项含带标记往返与旧链接兼容、
  `SourceSwitchNavigationTest` 3 项断言返回目标带标记）；`:feature:details:testDebugUnitTest` 54 项通过
  （新增「返回时重开已有结果不重搜」「重建后补搜」）；`:app:assembleDebug` BUILD SUCCESSFUL；`git diff --check` PASS。
  版本 2.6.13 / 2006013。

## 当前任务：U-21 换源页面的返回目标与按钮取舍（DONE）

- 用户反馈两点：①从换源结果打开的详情页按返回落在首页，「每次做一个新页面都是返回首页」；
  ②该页面只需换源、不需要收藏，换源按钮应占据收藏的位置。
- 返回目标（`SourceSwitchNavigation.kt`）：2.6.6 把换源当「替换」，新页面继承旧页面的 `backTo`，
  于是旧页面被抹掉、返回跳到更早的列表（常见就是首页）。现改为压栈：新页面的 `backTo` 是
  当前详情页本身，层层可回退（A → B → C，返回依次 C→B→A→A 自己的列表）。
  纯函数 `sourceSwitchDestination(current, key, title)` 与 `openedBySourceSwitch()` 放在
  `:core:navigation`，装配层只做连线，语义可单测。
- 按钮取舍：`openedBySourceSwitch()` 为真（`backTo is ComicDetails`）的页面隐藏收藏——
  封面右下角的收藏圆钮换成同尺寸同位置的换源圆钮（`SwitchSourceAction`），顶栏只留一个换源按钮，
  正好落在原收藏的右端位置。非换源进入的页面不受影响，仍是「换源 + 收藏」。
  收藏状态本身没变：改绑时 `replaceSource` 已把书架条目迁到新来源，只是这一页不再提供收藏入口。
- 已知取舍：换源后旧源页面仍留在返回链上，若旧源已卸载/停用，返回时显示的是它的「源不可用 + 切换其他源」
  状态页而不是列表。这是用户明确要求的「返回上一页」，比抹掉历史更符合预期。
- 验证：`:core:navigation:testDebugUnitTest` 20 项通过（新增 `SourceSwitchNavigationTest` 3 项：
  换源页返回上一详情页、连续换源逐层回退、换源进入判定）；`:app:assembleDebug` BUILD SUCCESSFUL；
  `git diff --check` PASS。版本 2.6.12 / 2006012。
- 未加 Compose 断言：`:feature:details` 没有 androidTest 源集，为一条按钮可见性断言新建整套
  instrumentation 依赖不划算，按钮条件保持在渲染层参数 `enteredBySourceSwitch`（由装配层传入）。

## 当前任务：U-20 详情页切换其他漫画源（DONE）

- 场景：已安装源加载详情失败、或源被卸载后进入详情页时，按钮区提供「切换其他源」。点击后拿当前标题
  去其余已安装源各搜第一页，结果按来源分组；点选一部作品即把书架条目改绑到新来源并打开它的详情页。
- 列表形态（2.6.9 修正）：2.6.6 初版是自绘的 44×60 缩略图行 + 单选圆点 + 顶栏「替换」，用户反馈
  「不是我想要的效果」。现直接复用搜索页的 `ComicHorizontalCard`——封面、标题、连载状态、作者、
  更新时间、标签，整卡可点；取消选中态与顶栏替换按钮。`SearchScreen` 的标签条是私有实现，
  详情侧另写了一份 `SourceSwitchTags`，未让详情模块依赖搜索模块。
- 交互语义：一次点击即结论。应用没有详情返回栈（`AppRoute` 单状态 + `detailsOrigin`），
  预览后回不到候选列表，所以「先选后确认」既无意义也无法补确认，确认步骤整体去掉。
- 分组保留：每个来源一行小标题（搜索中 / N 个结果 / 无同名结果 / 搜索失败），单个源慢或坏
  不遮挡其他来源已经返回的结果。
- 改绑失败不导航：`replaceSource` 抛错时留在面板并提示「无法把收藏迁移到新来源，请重试。」，
  否则书架仍指向坏来源而界面上没有任何说明。未收藏的作品改绑返回 false 属正常结果，照常进入详情页。
- 数据：`CollectionRepository.replaceSource(from, to)` 只改书架条目身份与收藏夹，保留封面与加入时间、
  清空旧章节快照与更新标记；下载与阅读进度不迁移（两源章节 ID 不互通），文案如实说明。
- 路由：`AppRoute.ComicDetails` 增加可选 `title`，供失败态没有详情可取标题时发起搜索；旧格式链接仍可解析。
- 验证：`:feature:details:testDebugUnitTest` 52 项通过（新增「改绑失败保持面板打开」，原「选中再替换」
  两条用例改写为一次点击）；`:app:compileDebugKotlin` BUILD SUCCESSFUL；`git diff --check` PASS。
  版本 2.6.9 / 2006009，已按发布流程发布 Release。

## 当前任务：U-19 漫画源设置页 v2 改版（DONE）

- 按用户三轮反馈重做已安装来源列表：问题不是视觉样式，而是层级与热区——来源与设置项压在同一层看不出分区，
  头行整行可点导致「点开关/更新」与「展开设置」语义冲突，配置面板还有 520dp 嵌套滚动与重复的账号按钮堆。
- 渲染层（`SourcesScreen.kt`）：多张 Card 改为一张连续列表 + 细分割线 + 淡色分组头；每个来源头拆成两个独立热区，
  左侧（箭头 + 名称 + 版本）只管展开，右侧（登录异常文字 / 有更新角标 / 启用开关 / ⋮ 溢出菜单）永不触发展开；
  更新、调整顺序、移除收进溢出菜单；展开体缩进 16dp 并带 2dp 引导线，视觉上从属于来源头。箭头 180° 旋转 + `animateContentSize`，遵守系统减少动态效果。
- 配置面板（`SourceConfigurationDialog.kt`）：去掉内部 520dp 滚动；账号收敛为「登录状态（带检测）」「重新登录 / 更换账号」
  「注销」「注册」等统一行；四种设置类型统一为 `SettingRow(title, subtitle?, control)`，INPUT 就地展开编辑；保存按钮全页仅一处，
  移除了与页面顶部重复的消息条。
- 更新入口上提：单个来源在分组头显示「有更新」角标；≥2 个来源有更新时顶部出现「N 个来源有更新 · 全部更新」横幅，
  新增 `SourcesAction.UpdateAllOutdated` 与 ViewModel 串行批量实现（逐个走 `installFromCatalog`，单个失败不中断其余）。
- 状态层未动：展开仍是单 id 手风琴（`expandedSourceId`），配置仍按展开的来源按需加载，不增加脚本执行；未触碰数据层与配置缓存。
- 依赖：新增 `libs.compose.animation` 并在 `:feature:sources` 显式 implementation（供 `animateContentSize` 使用）。
- 验证：`:feature:sources:compileDebugKotlin :feature:sources:compileDebugUnitTestKotlin :feature:sources:compileDebugAndroidTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL。
  新增 2 条批量更新 ViewModel 用例（全成功 / 无过期源）与 2 条 Compose 用例（批量横幅动作 / 点开关不触发展开）均编译通过；
  `testDebugUnitTest --tests '...update all*'` — BUILD SUCCESSFUL。全量 `SourcesViewModelTest` 24 项中 1 项失败：
  `login validity check reports a source confirmed expired session`（期望 `checkLogin` 失效时写 message，但 HEAD 原实现只写 outcome），
  经 `git show HEAD` 核实为改动前既有失败，与本次无关，未在本任务顺带修改。
- `git diff --check` — PASS。未发布 Release（等待用户指令）；v2 真机观感与操作手感待用户验收。
- 方案与逐条依据见 `docs/reviews/sources-loading-and-update-ux-review.md`（含 v2 定稿章节）。

## 当前任务：U-18 失败页按章节内页码显示（DONE）

- 用户反馈阅读器顶部显示 16 / 22，但失败页按钮写「重试第 33 页」。根因是翻页/连续模式下
  `ComicPage.index` 是跨章节画布的全局索引：上一章 17 页时，本章第 16 页的全局索引为 32。
  顶部页码与滑杆用章节内索引计算，失败页、占位文字和无障碍描述却直接用全局 `index + 1`。
- `ReaderUiState` 新增 `chapterPageRanges` 与 `pageNumber(index)`；View Model 在初始化、追加下一章、
  前置上一章和重算拆分页时同步各章节的全局页区间。页面失败/占位/无障碍文案改用章节内页码；
  `ReaderAction.RetryPage` 仍传全局索引，重试目标不变。
- 排查「最近频繁加载失败」：索引计算不参与图片请求，加载与重试全程使用同一全局索引；失败按钮只在
  `resolvePageBounded` 三次超时/IO 失败后出现。`CoilPageImagePipeline.sizeOf` 会下载整张图片再读尺寸，
  View Model 预取半径为 3（当前页前后共 7 页），屏幕层另有同等半径的预解码；在有限流/签名过期的来源上
  容易并发触发下载失败。本次未把网络失败归因于页码计算，也未改动预取策略。
- JDK 17：`:feature:reader:compileDebugUnitTestKotlin :feature:reader:compileDebugAndroidTestKotlin :app:assembleDebug`
  — BUILD SUCCESSFUL。新增 View Model 与 Compose 回归用例；`:feature:reader:testDebugUnitTest --tests
  'dev.veneranative.feature.reader.ReaderViewModelTest'` — BUILD SUCCESSFUL。
  `git diff --check` — PASS。未发布 Release；真机观感与来源网络状况待用户验收。

## 当前任务：U-17 目录搜索复用聚合搜索结果并逐源呈现（DONE）

- 按用户反馈，目录搜索结果与搜索页聚合结果一致：按来源分组显示封面横向列表，复用相同 PagingSource、空筛选请求和首屏结果顺序；来源目录搜索全部条目，搜索页仍只覆盖已安装来源。每个有结果的来源行增加添加/更新/切换操作。
- 数据层为每个来源完成后立即回调整组搜索结果；页面先显示来源加载状态，再逐行替换为成功、空结果或错误，不等待所有来源结束。
- 移除了试搜阶段的额外详情/章节筛选，避免与搜索页采用不同结果判断规则。新增回归覆盖整组结果映射与较快来源先于慢来源呈现。
- JDK 17：`:data:comic:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL。
- JDK 17：`:data:comic:testDebugUnitTest --tests '...ComicCatalogTest.catalog search emits each source row without waiting for slower sources' --tests '...ComicCatalogTest.catalog search streams ordered source results after bootstrap and always unloads'` — BUILD SUCCESSFUL。
- JDK 17：`:app:assembleRelease` 与 `--no-configuration-cache :app:assembleRelease` — BUILD SUCCESSFUL，Release Lint Vital 与签名身份检查通过。`apksigner` 证书 SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.6.3 / 2006003。
- `git diff --check` — PASS。正式 APK：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.6.3)。用户设备交互待验收。

## 当前任务：U-16 修复漫画源目录试搜并拆分搜索页面（DONE）

- 已确认 U-15 “64 源均无结果”的根因：试搜以随机临时 `SourceId` 安装脚本，但 QuickJS 校验要求它等于脚本声明的 key；因此来源全部在安装阶段失败。`SourcePackage` 现单独保留脚本声明 ID，在保持临时运行时隔离的同时通过校验。
- 搜索入口改为独立全屏页面，恢复目录列表完整高度；结果页按运行时不可用、脚本准备/安装、搜索、详情/章节、超时分阶段显示失败数。
- 新增 QuickJS 临时来源身份回归测试和 ComicCatalog 别名传递断言；两个目标 JVM 测试通过。
- JDK 17：`:source:engine:compileDebugUnitTestKotlin :data:comic:compileDebugUnitTestKotlin :core:navigation:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL。
- JDK 17：两个定向回归用例 `:source:engine:testDebugUnitTest --tests '...QuickJsRuntimeTest.isolated runtime alias...'` 与 `:data:comic:testDebugUnitTest --tests '...ComicCatalogTest.catalog search...'` — BUILD SUCCESSFUL。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL，Release Lint Vital 与构建前签名身份检查通过。生成 APK 的 SHA-256 证书指纹与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.6.2 / 2006002。
- `git diff --check` — PASS。正式 APK：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.6.2)。搜索联网结果和页面交互等待用户验收。

## 当前任务：U-15 修复漫画源目录试搜全空与搜索页布局（DONE）

- U-14 试搜原先对脚本获取、运行时安装、搜索、详情和章节验证设置 15 秒总超时；来源核心自身的详情/章节调用最长 60 秒，导致正常来源会被提前判失败。另有原生端标题子串过滤，误删来源已返回的本地化/别名标题结果；全部失败又被折叠成空列表。
- 修正为来源搜索排序负责匹配，不再二次过滤结果标题；单来源总超时 120 秒、并发上限仍为 3，支持取消，进度显示已检查数，并区分无结果与试搜失败。布局改为清晰的搜索卡片及独立全屏结果列表。
- 新增回归覆盖 20 秒来源准备、来源返回本地化标题、临时来源隔离与清理；测试源码编译通过，测试未执行。
- JDK 17：`:data:comic:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL；Release Lint Vital 与构建前签名身份检查通过。
- `apksigner verify --print-certs` SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.6.1 / 2006001。
- `git diff --check` — PASS。正式 APK：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.6.1)。新 UI 和实际目录网络行为等待用户验收。

## 当前任务：U-14 漫画源目录按作品试搜（DONE）

- 漫画源页新增按作品标题试搜当前目录的入口；来源脚本以临时 SourceId 在共享 Runtime 中独立执行，不写入安装存储，不覆盖同 ID 的已安装来源。试搜验证标题匹配、详情与非空章节后才列为命中；用户只需安装选中的来源。
- 单次探测并发上限为 3，每个来源最多运行 15 秒；取消及失败时清理临时 Runtime 会话和来源私有临时数据。登录凭据不会被临时探测使用，因此依赖账号登录的来源可能无法命中；探测也不验证页面图片实际下载。
- `:data:comic` 回归测试源码已添加，验证临时来源 ID、结果映射和会话卸载；尚未执行测试。
- JDK 17：`:data:comic:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL；单元测试未运行。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL；Release Lint Vital 与构建前签名身份检查通过。
- `apksigner verify --print-certs` SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.6.0 / 2006000。
- `git diff --check` — PASS。正式 APK：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.6.0)。来源目录 UI 及实机目录试搜尚待用户验收。

## 当前任务：U-13 避免凭据持久化错误覆盖漫画源登录成功（DONE）

- 2.5.0 在来源 `account.login` 成功后新增 Keystore 凭据保存；原逻辑让保存异常逸出，ViewModel 因而把来源登录成功误报为失败。
- 改为独立返回“登录成功但凭据未保存”，保留来源返回的登录结果，并向用户说明下次需要手动登录；新增仓库回归测试。
- JDK 17：`:data:source:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL；测试源码编译通过，未执行测试。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL；Release Lint Vital 与正式签名验证通过。`apksigner` 指纹与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.5.1 / 2005001。
- `git diff --check` — PASS。Release：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.5.1)。当前 USB 连接设备仍报告安装版本 1.4.2，并非 2.5.0；需要用户在运行 2.5.0 的设备上用 2.5.1 验证。

## 当前任务：U-12 漫画源内联设置、登录恢复与来源排序（DONE）

- 已确认采用单列表：折叠项展示来源名称和版本，展开项内提供启停、更新、移除、账号操作及来源自定义设置。
- 展开账号来源后后台检查登录状态；每来源同一时刻最多一个检查请求，手动触发复用正在执行的请求；异常状态在来源行以红色感叹号标识。
- 成功的账号密码登录将账号信息独立写入 Android Keystore AES-GCM 加密的来源私有记录，提供自动重新登录；数据不混入脚本 settings/saveData。此前版本未保存的账号需要首次补录。
- 长按来源行进入顺序调整操作，顺序保存到来源索引；仓库列表及聚合搜索依该顺序展示。
- JDK 17：`:data:source:compileDebugUnitTestKotlin :feature:sources:compileDebugUnitTestKotlin :feature:sources:compileDebugAndroidTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL；测试源码编译通过，未执行测试。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL；Release Lint Vital、构建前签名身份与生成后 APK 签名检查均通过。
- `apksigner verify --print-certs` SHA-256 与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.5.0 / 2005000。
- `git diff --check` — PASS。正式 APK 已发布：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.5.0)。真机交互及升级前账号凭据补录留待用户验收。

## 当前任务：U-11 漫画源登录状态校验与重新登录（DONE）

- 当前配置中的“已登录”只是本地会话数据标记，不能作为服务器有效性结论。
- 2.4.0 支持来源提供的 `account.validate(): Promise<boolean>` 以及上游 `loginWithCookies.validate(values)` 协议在线检查；网络 API 只允许来源读取自身、HTTPS 地址下匹配的 Cookie。配置弹窗区分本地会话与服务端校验结果，并支持有会话时直接重新登录，不要求先退出。
- Debug、Release 编译通过，Release Lint Vital 和签名指纹检查通过；来源仓库、来源管理、元数据及来源网络测试源码编译通过，未运行单元测试。2.4.0 APK 已发布：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.4.0)；真机验收待用户完成。

## 当前任务：U-10 漫画源目录切换与更新范围（DONE）

- 来源安装记录目录地址；更新只匹配同目录下同一来源，其他目录的同一来源显示“切换”操作。
- 目录页仅显示当前目录；添加新目录和切换已有目录分别通过对话框操作。
- 来源包索引为目录地址新增可选字段；旧记录和手动安装可正常读取，手动安装不会伪造目录归属。
- 2.3.0 APK 已发布：[GitHub Release](https://github.com/lwtor/venera-native/releases/tag/v2.3.0)。页面测试源码通过编译，设备交互留待用户验收。

## 当前任务：U-08 漫画源目录历史（DONE）

- 漫画源目录设置保存最多 10 个成功加载过的地址，按最近使用排序；点击历史项会立即加载并切换目录。
- 旧版的最后成功目录会作为历史迁移来源；失败的加载不会进入历史。真机页面交互尚待用户验证。

## 当前任务：U-09 已安装漫画源更新（DONE）

- 来源目录与已安装来源按来源 ID（无 ID 时按安装地址）匹配；版本不同会在发现页和已安装列表显示更新提示，可直接覆盖更新。同版本或未声明目录版本时仍可手动重新安装。
- 更新通过现有原子替换流程，失败保留旧版本；成功更新保留启用/停用状态、来源私有设置和会话数据。更新发布来源变更版本，使搜索、探索、详情等既有缓存刷新。

## 当前任务：U-07 漫画源目录地址恢复

- 目录地址原只保存在页面状态，重建后恢复默认值。现使用 `data:settings` 保存成功加载的目录地址，重新打开或重启时自动恢复并加载。
- 失败的目录地址不会覆盖上一次成功的地址；设置存储稍后就绪时不覆盖用户正在输入的内容，并保存此前已成功应用的地址。目录与已安装漫画源彼此独立。
- 目录地址恢复有 ViewModel 回归；未在设备上单独执行重启验收，等待用户验证。

## 当前任务：U-06 GitHub 设备授权错误

- GitHub 设备授权明确请求 `offline_access`，确保支持可刷新的用户令牌；授权轮询遇到短暂连接错误或服务端暂时性错误时有限重试，不立即丢弃授权流程。非网络类错误不再直接提示网络断开。
- GitHub 官方允许不返回刷新令牌的配置，旧实现却无条件读取；它是已确认的兼容缺口，但尚不能确定就是本次设备故障的唯一原因。
- 最小回归覆盖授权 scope、临时失败恢复和客户端错误不重试。Xiaomi 25128PNA1C 原 2.0.0 与新 APK 签名一致，已用 `adb install -r` 保留数据覆盖安装 2.0.1；用户反馈 GitHub 连接已恢复。未获得原始异常，不将具体缺口认定为唯一根因。
- 本次修正已有 `AboutViewModelTest` 替身遗漏 `cachedApk` 实现导致的测试编译错误。

## 当前任务：U-05 Release 签名备份与校验

- 按用户要求生成新 Release 密钥并创建独立 GitHub 私有库 `lwtor/private-vault`；加密备份和用户要求明文保存的随机恢复密码存于该库。可读取私有库者可以解密，需限制账号权限并另行备份。
- 恢复脚本可在 Mac / Windows 通过已登录的 GitHub CLI 与 GnuPG 恢复 Git 忽略的签名文件，不覆盖不同的现有文件；原有 Release 密钥和配置未覆盖。
- 项目固定新证书公开指纹，Release 构建前和 APK 生成后均自动校验；错误指纹分别验证会拒绝。实施和风险记录见 ADR-0018，操作见 `docs/release.md`。
- 新证书与旧版不同：2.0.0 不能直接覆盖旧签名的已安装版本。用户数据迁移尚未实现或验证，不卸载设备应用。

## 当前任务：U-04A 来源管理与即时同步

- 漫画源管理默认显示已安装列表，提供发现来源、手动安装和文件导入入口；已安装条目突出启用状态和设置操作。
- 来源安装、覆盖安装、启停和移除成功后发出变更版本，搜索、探索、相关作品与详情页面刷新；同版本脚本覆盖也会使能力、详情和标签缓存失效。
- 账号有效性检测已在 U-11 完成；按漫画试搜来源目录已在 U-14 完成。详情页跳转到试搜并提供替换原来源的流程仍待处理。
- 页面交互与实时来源行为尚未在用户设备验证。

## 当前状态

- Venera Native 是兼容 Venera 漫画源生态的非官方 Android 原生阅读器。模块职责见 [架构文档](ARCHITECTURE.md)。
- 应用版本：2.14.1（versionCode 2014001），对应 U-54；2.14.0 是上一个正式发布版本。
- 上一功能交付：1.9.11 应用内更新。正式 APK 构建和签名证书核对通过；Release Lint 报告 13 项依赖有新版可用，依赖升级留待单独任务。
- 来源兼容性：支持二进制响应、图片 Hook URL 改写和有序章节结果；飞翔实时封面检测及相关 Android UI 未单独复验。
- 应用内更新的设备端完整升级、授权返回及后台下载行为仍需设备复验；不能将构建或 JVM 测试等同于真机验收。
- 再漫画多个作品详情失败的原因尚未确认；之前的 Debug 诊断与结果可在 Git 历史查阅。是否继续排查由用户指定。

## U-07 验证

- JDK 17：`.\gradlew.bat --no-daemon --no-configuration-cache --max-workers=2 :feature:sources:testDebugUnitTest --tests '*SourcesViewModelTest' :app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL；16 项 SourcesViewModel 测试通过，Release Lint Vital 与 APK 签名校验通过；包含目录恢复与失败回退专项回归。
- 未安装设备 APK，未执行设备重启验收；签名沿用 2.0.1 的正式证书。

## U-08 验证

- JDK 17：`.\gradlew.bat --no-daemon --no-configuration-cache --max-workers=2 :feature:sources:testDebugUnitTest --tests '*SourcesViewModelTest' :app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL；18 项测试通过，Release Lint Vital 与 Release APK 签名检查通过。
- `apksigner verify --print-certs` 与 `signing/release-cert.sha256` 指纹一致；`aapt dump badging` 确认 `dev.veneranative`、2.1.0 / 2001000。
- APK 已附于 GitHub Release；未安装到真机，等待用户验证历史切换体验。

## U-09 验证

- JDK 17：`:data:source:testDebugUnitTest --tests '*SourceRepositoryTest' :feature:sources:testDebugUnitTest --tests '*SourcesViewModelTest' :app:assembleDebug` — BUILD SUCCESSFUL；14 项来源仓库测试与 19 项来源管理测试通过。
- JDK 17：`:app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL，Release Lint Vital 和 APK 签名校验通过。
- `apksigner verify --print-certs` 指纹与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.2.0 / 2002000。
- APK 已附于 GitHub Release；未安装到真机，等待用户验收更新提示和更新操作。

## U-10 验证

- JDK 17：`:data:source:testDebugUnitTest --tests '*SourceCatalogParserTest' --tests '*SourcePackageStoreTest' --tests '*SourceRepositoryTest' :feature:sources:testDebugUnitTest --tests '*SourcesViewModelTest' :feature:sources:compileDebugAndroidTestKotlin :app:assembleDebug` — BUILD SUCCESSFUL；相关单测共 48 项通过，Compose 页面测试源码编译通过。
- JDK 17：`:data:source:testDebugUnitTest --tests '*SourcePackageStoreTest'` — BUILD SUCCESSFUL；新增的旧索引/目录字段兼容断言通过。
- JDK 17：`:app:assembleRelease` — BUILD SUCCESSFUL；Release Lint Vital、构建前身份检查和 APK 签名检查通过。
- `apksigner verify --print-certs` 指纹与 `signing/release-cert.sha256` 一致；`aapt dump badging` 确认 `dev.veneranative`、2.3.0 / 2003000。
- APK 已附于 GitHub Release；未安装到真机，等待用户验收目录添加、切换和同 ID 来源操作。

## U-06 验证

- JDK 17：`.\gradlew.bat --no-daemon --no-configuration-cache --max-workers=2 :data:backup:testDebugUnitTest --tests '*GitHubDeviceFlowTest' :feature:profile:testDebugUnitTest --tests '*ProfileViewModelTest' :app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL；5 项测试通过，Release Lint Vital 与最终 APK 签名检查通过。
- 真机 25128PNA1C 保留数据从 2.0.0 覆盖安装 2.0.1 成功；用户反馈 GitHub 连接已恢复。设备原始应用及数据均保留。

## U-05 验证

- JDK 17：`.\gradlew.bat --no-daemon --no-configuration-cache --max-workers=2 :app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL；包括新签名身份校验、Release Lint Vital 和最终 APK 签名校验。
- 默认启用配置缓存的 `:app:assembleRelease` 亦 BUILD SUCCESSFUL；签名验证任务主动禁用配置缓存并导致缓存条目丢弃，避免复用签名状态。
- 临时错误指纹使 `:app:verifyReleaseSigningIdentity`、`:app:verifyReleaseApk` 均按预期失败；随后恢复正确指纹。
- 从私有库在隔离目录全新解密恢复并逐文件核对一致；目标存在不同文件时拒绝覆盖。
- `apksigner verify --print-certs` 与公开指纹一致；`aapt dump badging` 确认应用 ID `dev.veneranative`、2.0.0 / 2000000；私有库可见性确认为 PRIVATE。
- Mac 尚未实际执行恢复；未安装设备 APK，也未进行旧签名数据迁移验证。

## U-04A 验证

- JDK 17：`.\gradlew.bat --no-daemon --max-workers=2 :data:source:compileDebugUnitTestKotlin :data:comic:compileDebugUnitTestKotlin :feature:search:compileDebugUnitTestKotlin :feature:explore:compileDebugUnitTestKotlin :feature:sources:compileDebugAndroidTestKotlin :app:assembleDebug :app:assembleRelease` — BUILD SUCCESSFUL，含 Release Lint Vital。
- 新增测试覆盖来源成功与失败操作的变更通知、同版本覆盖的缓存失效、搜索和探索页面的来源列表刷新；测试源码已编译，未执行。
- `apksigner verify --print-certs` 通过，证书与既有正式签名一致；`aapt dump badging` 确认包名 `dev.veneranative`、版本 1.10.0 / 1010000。
- `git diff --check` — PASS；未安装或执行真机验证，等待用户验收。
