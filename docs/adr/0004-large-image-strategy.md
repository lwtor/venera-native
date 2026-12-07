# ADR-0004：超长图与大图解码策略

- 状态：Accepted（2026-09-20）
- 依据：解析内存模型 + JVM 预算测试（见第 3 节）；设备实测按用户决定推迟，作为 Stage 0 退出门禁（见第 6 节）
- 日期：2026-09-20
- 相关：ADR-0001（模块边界）、`docs/STATUS.md` S0-05、S0-06

## 1. 上下文

漫画页面的图片形态与常规 App 图片完全不同：

- 单页分辨率高：常见 1000 至 2000 px 宽，高清源可达 3000 px 以上。
- 存在超长条图：宽高比可能达到 1:10 甚至 1:20，解码后单张位图可达数十 MiB。
- 阅读器需要在连续滚动、翻页、双指缩放、旋转和进程恢复中保持可用。
- 预取会在短时间内同时持有多个页面的位图，峰值内存等于“单页成本 × 同时存活页数”。

S0-05 交付的阅读器只渲染页面描述符，不解码任何像素。因此“大图能否在 Compose 中直接用”仍是无证据的假设，它同时决定：

- 是否需要子采样（region/tiling）解码；
- Coil 这类通用图片库能否直接承担漫画页解码；
- 预取窗口可以开多大。

按 ADR-0001 与 `AGENTS.md`，引入新的图片主框架必须先写 ADR，不允许先加依赖再补文档。

## 2. 决策

### 2.1 默认策略：区域/分块解码，整页采样只作对照

S0-06 在 `:feature:reader` 内引入 `PageImageDecoder` 抽象，实现两种策略，并把 `Region` 作为默认：

| 策略 | 实现 | 语义 | 定位 |
| --- | --- | --- | --- |
| `Region` | `BitmapRegionDecoder` + 瓦片/开窗 + 预算采样 | 只解码可见区域，解码字节数与屏幕成正比 | 默认 |
| `Sampled` | `BitmapFactory` + `inSampleSize` | 整页解码后降采样，等价通用图片库 fit 采样 | 对照基线，也是短页快路径 |

**在 S0-06 的实测数据补齐之前不引入 Coil。** 理由：

- 需要回答的正是“通用 fit 采样够不够”，引入 Coil 只会让基线和结论耦合到第三方实现；
- Coil 不承担超长图区域解码，无论结论如何，漫画页解码都需要自有实现；
- 提前锁定图片主框架会压缩 S1-05 的选择空间。

Coil 若按 S1-05 引入，其职责限定为：网络获取、内存/磁盘缓存、跨页面占位与变换；超长图的区域解码仍由自有解码器接管，Coil 不作为超长图的解码路径。此约束在 S1-05 生效时同步更新本 ADR。

> **S1-05 已生效（2026-09-21）：Coil 已按上述职责引入，解码代码已迁往 `:core:image`。** 当前版本 3.6.3；版本变更依据见第 7.5 节。 详见第 7 节。

### 2.2 位图不进入 UI 状态

- `ReaderUiState`、SavedStateHandle、数据库均不持有 `Bitmap`。
- 解码结果存活在**有界 LRU 字节预算缓存**中，UI 只持有组合作用域内的引用，组合销毁即释放。
- 缓存按 `Bitmap.allocationByteCount` 记账并按 LRU 驱逐；**不调用 `Bitmap.recycle()`**，避免仍在绘制的位图被回收导致崩溃。
- 解码请求必须携带目标尺寸，禁止“按原尺寸整页解码后交给 Compose 缩放”。

### 2.3 内存上界与采样规则

单次解码的硬上界：`PageTiling.DEFAULT_DECODE_BUDGET_BYTES = 24 MiB`（约 2.9 个 1080×2000 视口），由 `PageDecodeBudgetTest` 断言。

计划规则：

1. **整页优先**：若整页在“按显示尺寸采样”后仍在预算内，且所需 `inSampleSize ≤ 2`，则整页作为一个瓦片解码。切分一个本来就放得下的页面只会带来接缝和重复解码。
2. **连续阅读**：否则按宽度贴合，切成不超过 1.5 屏高的瓦片，瓦片在源图坐标下连续且无重叠。
3. **翻页阅读**：否则解码以当前平移位置为中心的窗口（视口 × 1.5 overscan），缩放提高尺度时窗口映射的源像素减少，而不是把小位图放大。
4. **采样取值**：`inSampleSize = max(不模糊的保守值, 满足预算的最小 2 的幂)`。保守值保证解码分辨率不低于显示分辨率；预算值保证内存上界。两者冲突时**预算优先**，代价是最多约 1.41 倍的 GPU 放大。

第 4 条是本次新增的关键规则。中等缩放区间（显示尺度 ∈ (0.5, 1)）下，保守采样需要 `1/scale²` 倍于视口的像素，2 的幂粒度无法收敛：例如 3000×4000 页面在 1080×2000 视口下缩放到 2 倍时，1.5 overscan 窗口需要 2250×4000 源像素，保守采样要分配 34.3 MiB，超过预算。预算采样把它压到 1125×2000（8.6 MiB），代价是 1.44 倍放大。

### 2.4 可执行阈值

| 指标 | 阈值 | 触发动作 | 验证方式 |
| --- | --- | --- | --- |
| 单次解码字节数 | > 24 MiB | 禁止；由采样/切分规则保证不越界 | `PageDecodeBudgetTest` |
| 整页 `inSampleSize` | > 2 | 放弃整页，改走瓦片/窗口 | `RegionPageImageDecoder.canDecodeWholePage` |
| 连续阅读单瓦片高度 | > 1.5 屏 | 继续切分 | `PageTilingTest` |
| 解码字节数与页面长度 | 必须无关 | 超长图不得整页解码 | `PageDecodeBudgetTest` |
| 单指滚动被消费为拖拽 | 出现即缺陷 | 缩放用 `panZoomLock = true`，缩放激活时才关闭列表滚动 | 人工验证（第 6 节） |
| 单页解码耗时 | > 100 ms | 限制预取并发 | 设备实测（第 6 节） |

### 2.5 测试图片必须可生成、可复现

- 只允许仓库内生成的确定性图片，禁止提交任何受版权保护的漫画页。
- 生成器输出尺寸与格式固定，重复执行结果一致。
- 生成的图片不入库；从干净克隆构建时不存在，因此不会进入 Release 包。

## 3. 依据

解码内存是算术，不是观测：

```text
decodedBytes = width * height * 4           （ARGB_8888）
```

因此“这份计划放不放得下”由计划本身决定，可以在 JVM 上断言。`PageTiling` 提供纯函数记账，`PageDecodeBudgetTest` 把上面所有阈值变成可执行断言；`SampledPageImageDecoder`、`RegionPageImageDecoder` 与测试共用同一套计算，避免实现与结论漂移。

1080×2000 视口、24 MiB 预算下的解析结果：

| 页面 | 整页 ARGB_8888 | 整页 fit 采样后 | 实际解码（Region 规则） |
| --- | --- | --- | --- |
| 1080×1440 常见页 | 5.9 MiB | 5.9 MiB | 5.9 MiB，整页不切分 |
| 1920×1080 横向页 | 7.9 MiB | 7.9 MiB | 7.9 MiB，整页不切分 |
| 1080×6000 长条 | 24.7 MiB | 24.7 MiB（超预算） | 12.4 MiB × 2 瓦片 |
| 1080×16000 超长条 | 65.9 MiB | 65.9 MiB（超预算 2.7 倍） | 12.4 MiB × 6 瓦片 |
| 3000×4000 高清 | 45.8 MiB | 11.4 MiB（sample 2） | 11.4 MiB，整页不切分 |
| 1080×64000 合成极端页 | 263.7 MiB | 263.7 MiB | 12.4 MiB × 22 瓦片，与 16000 高时相同 |

由此得到的结论：

- 整页解码的成本随页面长度线性增长，超长条图必然越界；区域解码的成本与页面长度**无关**，这是选择 `Region` 作为默认的根本原因。
- 常见页与高清页在预算内可以整页解码，因此不需要为所有页面引入切分代价。
- 只有“窄而极长”的页面会真正触发切分，切分路径是少数派路径，但必须存在。

## 4. 后果

正面：

- 阅读器原型具备真实解码能力，结论由可执行断言支撑，而不是“在某台设备上看起来还行”。
- 内存上界与设备无关，换机型不需要重新论证策略。
- 解码策略是可替换实现，S1-05 引入 `:core:image` 时只需迁移代码，不需要改 UI 契约。
- 有界缓存让预取窗口可以量化调优。

负面与代价：

- 原型阶段解码代码位于 `:feature:reader`，与 ADR-0001 的“图片管线属于 core”不一致；S1-05 建立 `:core:image` 时必须迁移，本 ADR 记录该债务。**该债务已在 S1-05 解除（第 7 节）。**
- 中等缩放区间会放弃部分清晰度（最多约 1.41 倍放大），这是内存上界的代价；若设备实测显示该区间观感不可接受，需要在本 ADR 中改规则而不是改实现。
- 翻页缩放时窗口随平移变化，首次实现没有瓦片缓存与超扫描复用，可能出现重复解码；解码耗时数据仍待设备验证。
- 不引入 Coil 意味着原型阶段没有磁盘缓存，重复打开同一页会重复解码文件。**已在 S1-05 解除。**
- 解析记账用的是 ARGB_8888 上界；若后续启用硬件位图或 RGB_565，实际占用更低，但本 ADR 的阈值不做下调。

## 5. 替代方案

| 方案 | 结论 |
| --- | --- |
| 直接用 Coil `AsyncImage`，交给它处理一切 | 已否决作为**唯一**路径：fit 采样会把超长条图降采样到不可读（1080×16000 在手机视口下会被压到约 135 px 宽），且不做区域解码。仍可能作为网络与缓存层引入。 |
| 按测量结果决定，不先定规则 | 已否决：内存上界是算术结论，不需要设备才能成立；把可推导的结论交给测量只会推迟决策。 |
| 引入现成子采样库（如 subsampling-scale-image-view） | 已否决：它是 View 体系组件，与 Compose 阅读器和 MVI 状态模型冲突，且引入新的维护面。 |
| WebView 渲染页面 | 已否决：失去手势控制、内存控制和与源运行时的二进制通道一致性。 |
| 服务端切图 | 不适用：图片来自第三方漫画源，无法要求对方预处理。 |

## 6. 尚缺的证据（Stage 0 退出门禁）

用户已决定“非必要不做实机测试”，因此以下项目不在 S0-06 执行，改为 **Stage 0 退出（S0-07）前必须完成的门禁**。
在补齐之前，本 ADR 的第 2.4 节中标注为“设备实测”的行视为未验证，不得写成已验证。

- 测试设备与系统版本、视口尺寸。
- 各 fixture × 策略 × 模式（连续 / 翻页 × zoom 1 与 3）的解码耗时、位图字节数与 PSS 增量，用于校验解析上界与实际分配的偏差。
- 预取窗口 1/2/3 的峰值内存与掉帧。
- 快速滚动、连续翻页、旋转、后台恢复的人工验证。
- 双指缩放与滚动手势冲突的人工验证（阈值已定，行为待确认）。

采集入口已就绪：`LargeImageProbeTest` + `tools/test-images`，命令见 `docs/STATUS.md`。
若实测与第 2.3 / 2.4 节冲突，先更新本 ADR 再改代码。

## 7. S1-05 修订：引入 Coil 3.4.0，建立 `:core:image`

- 状态：Accepted（2026-09-21）
- 范围：本节只收紧第 2.1 节的“暂不引入 Coil”，其余阈值（24 MiB 预算、整页 `inSampleSize ≤ 2`、瓦片高度 ≤ 1.5 屏）与第 2.2 节的“位图不进入 UI 状态”**全部不变**。

### 7.1 决策

1. **引入 Coil 3.4.0**，只引入 `coil-core`、`coil-compose`、`coil-test` 三个产物。
2. **Coil 的职责严格限定为网络获取、磁盘缓存与常规图（封面、缩略图）解码。** 漫画页的区域/分块解码仍由第 2.1 节的自有 `RegionPageImageDecoder` 承担，Coil 不作为超长图的解码路径。第 5 节“直接用 Coil `AsyncImage` 处理一切”的否决结论不变。
3. **不引入 `coil-network-okhttp`。** 网络走 `:core:image` 自建的 `ComicImageFetcher` + `:core:network` 的共享 OkHttp，这样连接池、Dispatcher 与超时策略与全应用一致，也不必把 Header / Referer / Cookie / POST 语义塞进 Coil 的网络层。
4. **解码代码从 `:feature:reader` 迁到 `:core:image`**，包名 `dev.veneranative.feature.reader.image` → `dev.veneranative.core.image`，类型名与公开签名不变，因此阅读器 UI 契约不受影响。第 4 节记录的架构债务就此解除。

### 7.2 版本证据（2026-09-21 决策基线）

| 依赖 | 选择 | 依据 |
| --- | --- | --- |
| Coil | **3.4.0**，不是最新的 3.6.3 | Maven Central 上 `coil-compose` 的最新 release 是 3.6.3，但自 3.5.0 起 Coil 改用 **Kotlin 2.4.x** 编译（`coil-compose-3.5.0.pom` → `kotlin-stdlib 2.4.0`，3.6.3 → 2.4.10）。本项目 AGP 9.2.1 内置 Kotlin / KGP 为 **2.2.10**，读不了 2.4 的元数据。3.4.0 → `kotlin-stdlib 2.3.10`，落在已验证可读区间内（同一结论已在仓库内被 `quickjs-kt` 1.0.5 可用 / 1.0.6 不可用所印证）。 |
| KSP | **2.3.10**，只在 `build-logic` 声明 | KSP 必须与 KGP 对齐，本项目 KGP 为 AGP 9.2.1 内置的 2.2.10。最初按该对齐关系选的 `2.2.10-2.0.2` 在本仓库**实测失败**：它通过 `kotlin.sourceSets` 注册生成目录，而 AGP 9 内置 Kotlin 只接受 `android.sourceSets`（google/ksp#2729）。2.3.10 在支持的 KGP 范围内（2.2.10–2.3.x）且已含该修复，冒烟编译通过；**KGP 不动，也未加任何 gradle.properties 开关**。 |

以上是 S1-05 时的有效决策，后由第 7.5 节的工具链复验取代。

### 7.3 缓存键与鉴权隔离

自建 `ComicImageKeyer`：缓存键 = URL + Method + Body 摘要 + **响应相关 Header 的规范化集合** + 来源分区。`User-Agent`、`Accept-Language` 这类不影响响应的头不进键，否则缓存碎片化。Cookie **不存进请求模型**，而由 `ComicImageAuthProvider` 在“算键”与“取图”两个时刻同源解析，从根上杜绝跨鉴权复用缓存条目。

已知限制：本设计只覆盖请求侧的允许列表，**不解析响应的 `Vary`**。真实源若大量依赖 `Vary`，可能出现缓存复用错误。该限制登记在 `docs/STATUS.md`；若后续命中，回来改 `ComicImageCacheKey` 而不是改调用方。

### 7.4 后果

正面：

- 重复打开同一页不再重复下载，原型阶段“没有磁盘缓存”的代价解除。
- 封面等常规图有了一条统一的、带缓存的渲染路径，feature 层不需要 import Coil。
- 图片管线回到 `:core:*`，与 ADR-0001 一致。

代价与新增风险：

- 多一个第三方依赖，版本被工具链锁在 3.4.0（第 7.2 节）。
- Coil 不承担超长图解码，因此 `PageImageDecoder` 家族仍需自行维护，两条路径并存。
- 不解析 `Vary` 是明确接受的已知限制。
- 页面尺寸解析依赖图片头部：JPEG / PNG / WebP / GIF 走纯 Kotlin 解析（JVM 可测），未知格式退回 `BitmapFactory.inJustDecodeBounds`。单页解析失败时**跳过该页**而不是让整章失败。

## 8. 质量整改：图片文件所有权（2026-09-22）

网络缓存返回 Closeable 文件租约，尺寸探测与正文解码在租约内完成，Coil Fetcher 将租约交给 ImageSource。下载使用同一份鉴权快照生成缓存键和请求，网络取消下传 Call.cancel，未知长度也按实际字节限制，POST 表单用 FormBody 编码。App 的 pipeline 与 ImageLoader 共享同一个 DiskCache。当前关闭 Coil 解码内存缓存，避免可变鉴权在 Keyer 与 Fetcher 之间变动造成错配；鉴权隔离磁盘缓存继续生效。恢复内存缓存须先建立不可变鉴权请求身份并补回归。

## 9. 按需页面解析（2026-09-22）

章节先返回完整稳定页号与估计尺寸，PageProvider.resolve 只解析可见页邻域。失败页保留位置并显示独立重试，不再丢弃或伪装成空章节。ComicPage 携带 sourceId 与尺寸状态；图片层的 PipelinePageImageDecoder 将网络引用解析成租约内本地路径，再调用现有解码器，Feature 不实现网络。此节替代第 7.4 节“跳过坏页”的规则。


## 7.5 工具链升级复验（2026-09-25）

S2-07C12 将 AGP 升至 9.3.1（要求 Gradle 9.5.0），采用 AGP 内置 KGP 2.4.20 与 Compose Compiler 插件 2.4.20，并将 KSP 升至 2.3.12。KGP 官方兼容表涵盖 Gradle 9.5 与 AGP 9.3.1；升级后实测 Compose、Room/KSP 生成及 Android 模块编译均通过。

因此，§7.2 中 Coil 3.4.0 / KSP 2.3.10 的版本选择及其“当前工具链无法读取 Kotlin 2.4 metadata”结论是历史记录，不再代表当前状态。Coil 更新为 3.6.3，`quickjs-kt` 更新为 1.0.15；图像模块和来源引擎 JVM 测试均通过，来源引擎 instrumentation 源码编译及 Debug/Release 构建通过。QuickJS 1.0.15 提供正在运行的求值中断 API；S2-07C13 已将 timeout/cancel 传递到独立 evaluation job，并通过死循环回归确认停止和引擎重建。版本兼容判断参考 [Kotlin Gradle 配置兼容表](https://kotlinlang.org/docs/gradle-configure-project.html)、[Kotlin 2.4.20 发布说明](https://kotlinlang.org/docs/whatsnew2420.html)、[AGP 9.3 发布说明](https://developer.android.com/build/releases/agp-9-3-0-release-notes) 与 [KSP releases](https://github.com/google/ksp/releases)。

WorkManager 2.12.0 的 `work-testing` 工件在当前镜像缺失，与工具链升级无关，仍保留 runtime/testing 2.11.2；这是 Stage 2 Lint 门禁的未解项，记录在 `docs/STATUS.md`。

## 10. 阅读器缩放提交到布局（2026-11-27）

- 状态：Accepted（U-42）
- 范围：本节规定缩放如何与第 2.3 节的切分/预算规则衔接，阈值（24 MiB 预算、整页 `inSampleSize ≤ 2`、瓦片高度 ≤ 1.5 屏）不变。

### 10.1 背景

此前阅读器把整个 `LazyColumn` 用一个绘制期 `graphicsLayer` 放大。`LazyColumn` 只组合/解码布局视口内的瓦片，
绘制变换不改变布局视口，导致：放大后平移到的区域没有瓦片被组合/解码（白屏）；放大时单指拖动被拦截成平移、
列表不滚动，新瓦片永不加载；瓦片恒按 `zoom = 1f` 解码，放大只是 GPU 拉伸。双击锚点又被「内容居中」钳制模型
钳掉，表现为只放大固定中间区域。

### 10.2 决策

1. **缩放提交到布局**：瓦片按当前缩放尺度 `plan(zoom = scale)` 规划与解码；`scale` 是布局尺度而非绘制变换。
2. **纵向浏览=真实列表滚动**：放大后纵向拖动交还 `LazyColumn`，可见内容永远被组合/解码，放大后也能继续翻页翻章；
   横向平移是对放大全宽瓦片的钳制 `translationX`，横向不出白。
3. **捏合临时变换**：捏合期间用 `graphicsLayer` 临时缩放跟手，松手/双击提交回布局尺度，并按锚点重定位滚动
   （`zoomScrollTarget` 把绝对内容偏移映射为 item + offset，钳制到可滚范围）。
4. **瓦片预算高度上限**：`continuousTiles` 在高缩放时单瓦片显示高度同时受 1.5 屏与 `budget / (displayWidth × 4)` 约束，
   使按显示分辨率的解码仍落在预算内，而不是被迫降采样把放大页糊掉（与第 2.3 节第 4 条「预算优先」一致）。

### 10.3 后果

- 放大后平移不再白屏、可持续浏览、按新尺度重解码；缓存键含目标尺寸，缩回 1x 命中缓存。
- 放大清晰度仍受源图分辨率与第 2.3 节预算采样（最多约 1.41 倍 GPU 放大）约束。
- 提交为即时落位，重解码期间可见瓦片短暂显示加载指示；未做旧位图过渡，列为已知限制。

## 11. 缩放锚定、平移与双击动画修正（2026-12-03，U-43）

- 状态：Accepted；修正第 10 节落地后的三个真机缺陷，第 10 节的提交式缩放模型不变。

### 11.1 修正内容

1. **绝对滚动锚定**：提交缩放时的滚动偏移必须用绝对内容坐标——`contentPadding + 第一个可见 item 之前所有 item 高度和 − 该 item 的 offset`（纯函数 `absoluteScrollOffsetPx`）。`visibleItemsInfo.first().offset` 只是相对视口顶的位置，直接取负会丢掉上方全部 item 高度，深滚动处双击放大被锚到内容顶部（表现为「跳回第一页」）。
2. **瓦片级补偿平移与居中**：`LazyColumn` 自身把内容裁剪到视口宽，节点级 `translationX/Y` 只能移动已裁剪窗口，被裁掉的内容进不了视口（平移露背景）。平移因此施加在瓦片上（连续模式每瓦片、翻页模式整 Column），并除以节点 `renderScale` 补偿（父 scale 会放大子平移；补偿后屏幕位移恰好等于临时偏移，idle 时与提交态连续）。连续模式的瓦片在 `fillMaxWidth` 的 Box 内水平居中，与钳制模型的居中假设一致。
3. **双击动画**：双击走「临时变换补间 → 提交」：先按提交式模型算出目标（不动状态），再用 `Animatable` 从当前比率补间到目标比率（250ms，FastOutSlowIn），每帧按「令被点内容点始终映射回点击位置」的窗口公式更新临时偏移（r=1 与提交态连续，r=目标 与提交后视觉一致，结束提交无跳变）；动画结束执行提交并重锚滚动。动画可被任意新手势（捏合/横向平移/再次双击）中断，中断不回弹，后续手势从当前临时量直接衔接。捏合路径不加动画（跟手即动画）。

### 11.2 与第 10 节的关系

- 提交式缩放、纵向真实滚动、瓦片预算高度上限（第 10.2 节）全部不变；本次只修正锚定坐标系、平移施加位置与双击过渡。
- 已知限制不变：提交后重解码期间可见瓦片短暂显示加载指示；双击补间帧为 GPU 缩放，结束时才按新尺度重规划重解码。

### 11.3 双击缩放的原子提交与还原反向补间（2026-12-03，U-44）

- 状态：Accepted；修正第 11.1 节第 3 条落地后的两个真机缺陷，第 10/11 节的提交式缩放与锚定模型不变。
- 缺陷与根因：
  1. **放大动画结束跳一下**：tween 结束后才 `applyCommit`，提交引发的瓦片重规划（item 高度变化）在下一帧重组才生效，`LaunchedEffect` 兜底滚动再晚一帧——中间渲染了一帧「新 scale + 旧滚动」的失效帧。
  2. **还原过程两侧白条、结束闪一下**：还原 tween 把节点比率补到 0.5（`newScale/scale = 1/2`），r<1 时内容比视口窄，节点级缩放必然露出两侧背景；结束提交回 r=1 时瞬态清除，视觉再跳一次。
- 修正内容：
  1. **commit 拆 plan/apply（原子提交）**：`ReaderZoomState` 把提交解析拆为纯函数 plan（`computeCommit`/`planGestureCommit`/`planRestoreCommit`，返回 `ZoomCommitPlan(scale, offsetX, targetScrollYPx)`，不写状态）与 apply（`applyCommit`）。调用方先用**新 scale 预测** item 高度（布局与预测共用同一份 tile 规划纯函数 `planContinuousTilesPerPage`/`tileItemHeightsPxAt`，保证逐字节一致），把 `targetScrollYPx` 换算为 `(itemIndex, offsetInItem)` 后调用非阻塞的 `LazyListState.requestScrollToItem`（锚点在下一次 remeasure 应用），再 `applyCommit`——锚点请求与 scale 突变落在同一 dispatcher 回合，提交后的重组帧直接呈现正确位置，失效帧不再存在。`LaunchedEffect` 兜底保留作防御，锚点已匹配时跳过阻塞式 `scrollToItem`。捏合提交（`onGestureEnd`）与双击放大提交同规则。
  2. **打断即原子 commit**：任何取消补间的手势入口（`onTransformStart`、横向 `onPan`、`onGestureEnd`）取消动画后先「plan（anchor = 新 centroid / 已跟踪 centroid）→ preScroll → apply」提交当前瞬态，再 `beginGesture()` 从刚提交的状态起步，无回跳。再次双击是例外：只取消动画、不中间提交（中间提交会让 `isZoomed` 读到中间 scale，二次双击反向翻转），新 tween 从当前瞬态续接；放大分支的锚点泛化为「从当前瞬态视觉反解被点内容点」（纯函数 `zoomWindowTranslation`：`v_x = tap.x − cx − anchorRelX·r`，`v_y = (tap.y − cy) − anchorRelY·r`；从静止起步时退化为 11.1 第 3 条的公式，起始帧与当前瞬态连续、结束帧与提交后视觉一致）。
  3. **还原反向 tween**：还原改为「先 commit 后动画」——`planRestoreCommit`（newScale=1，offsetX 必为 0）→ preScroll → apply，同一帧设瞬态种子 `gestureScale = 旧scale`、`gestureOffsetX = 旧offsetX`、`gestureOffsetY = (tap.y − cy)(1 − 旧scale)`（此时 `renderScale = 旧scale`，瞬态视觉与提交前逐像素一致），tween 从 `r′ = 旧scale` 反向降到 1，每帧瞬态位移按纯函数 `restoreWindowTranslation`：`v_x(r′) = offsetX_old·(r′−1)/(oldScale−1)`，`v_y(r′) = (tap.y − cy)(1 − r′)`。种子帧与提交前逐像素一致；因 `|offsetX_old| ≤ w(oldScale−1)/2`，插值满足 `|v_x(r′)| ≤ w(r′−1)/2`，全程 r′≥1 无 letterbox；r′=1 时瞬态恰为恒等态，清除不可见。水平锚点随 r′→1 漂到自然适配位置（宽度自适应页无横向自由度，属预期）。
- 与第 10/11 节的关系及已知限制：提交式缩放、绝对滚动锚定、瓦片级补偿平移全部不变；还原动画期间瓦片按已提交的 1x 布局渲染并 GPU 放大（1x 缓存命中，重解码在提交帧触发）；打断还原会原子提交中间 scale 并按其重规划重解码，属提交式缩放固有行为。

### 11.4 缩放提交前预取目标 scale 可见 tile（2026-12-03，U-45）

- 状态：Accepted；消除第 11.3 节原子提交之后仍残留的放大结束「位图弹入」跳变，提交式缩放与原子锚定模型不变。
- 根因：放大提交使瓦片按新 scale 重规划，`PageTile` 的 `produceState` 因 key 变化重启立即丢弃旧位图；解码缓存键含目标尺寸，新 scale 的目标尺寸从未被解码过（预取只按当前 scale 进行），必然 cache miss → 可见瓦片短暂显示加载指示后位图弹入，视觉即「跳一下」。还原方向落回 1x 为热缓存命中，无挂起，故不闪——与缺陷只在放大方向出现的事实一致。
- 决策：双击放大在**补间开始时**就并行解码**目标 scale** 的提交后可见瓦片，提交帧命中缓存实现零闪变。
  1. **预取时机与范围**：`animateToggleZoom` 算出提交计划 `ZoomCommitPlan` 后、补间开始前调用注入的 `prefetch(plan)`，范围由纯函数 `tileItemsInOffsetWindow`（绝对偏移窗口 `[targetScroll − viewportHeight, targetScroll + 2·viewportHeight]`，首尾 clamp）映射为 item 下标区间——与布局共用同一 tile 规划纯函数（第 11.3 节），tile 与提交后完全一致。解码走注入的 `CachingPageImageDecoder`，结果自动入缓存。
  2. **提交等待为兜底而非依赖**：补间结束后 `runCatching { awaitAll() }` 再原子提交；解码通常 250ms 内完成（等待 ≈0ms），极端未完成时画面停在补间终帧（视觉=提交后内容），只是提交稍晚，无跳变。解码失败吞掉，走瓦片自身 spinner/重试路径。
  3. **取消语义**：动画被手势打断时，`ZoomableCanvas.cancelZoomAnimation()` 同时取消该动画登记的预取 deferreds，不打断则与在途解码同键幂等入缓存。
  4. **还原方向无需预取**：还原提交回 1x，1x 瓦片自进入页面起就在缓存中（当前可见即 1x 解码或其缓存），提交帧无真实挂起；预取旧 scale 反而与缓存键设计（目标尺寸入键）不符、徒增解码。
- 已知限制：捏合手势结束的提交无预取（走原子提交路径），极端情况仍可能有短暂解码占位；预取窗口按 viewport ± 边距估算，覆盖提交后视口有裕量但非全部相邻内容。

### 11.5 捏合松手的异步预取提交（2026-12-03，U-46）

- 状态：Accepted；把第 11.4 节的预取推广到捏合路径，消除捏合松手提交的解码占位，原子提交与预取模型不变。
- 根因：`onGestureEnd` 同步走 plan → preScroll → apply，scale 变化即触发瓦片重规划，新 scale 的目标尺寸未预取过（11.4 只覆盖双击路径），提交帧必然 cache miss → 位图弹入。
- 决策：捏合松手改为**异步预取提交**——`onGestureEnd` 在动画槽位上启动 `commitTransientToLayoutAsync`：plan（无 scale 变化则仅应用横移并返回）→ 预取目标 scale 的提交后可见瓦片（复用 11.4 的窗口与规划器）→ `awaitAllCancellable` → preScroll → apply。等待窗语义与自洽性：
  1. **等待窗不可见**：等待期间瞬态未提交（`isGesturing` 为 true，用户滚动被禁用，滚动坐标不会漂移，plan 读取安全），画面冻结在手势终帧——瞬态视觉与提交后视觉一致，用户无感；等待量级通常为几个 tile 的区域解码（50~150ms）。
  2. **取消与打断自洽**：异步提交复用动画 job 槽位，三个打断入口（`onTransformStart` / 再次双击 / 横向 `onPan`）经 `cancelZoomAnimation()` 覆盖取消；取消后瞬态保持未提交原值，`onTransformStart` 的同步 `commitTransientToLayout` 基于它重新 plan——被打断的提交不会落地。
  3. **CancellationException 必须重抛**：预取等待若用 `runCatching { awaitAll() }`，job 被取消时 CE 被吞，协程会继续执行其后的**非挂起**提交调用（取消不阻止非挂起代码），造成「已取消的动画仍然提交了布局」的脏状态。工具 `awaitAllCancellable` 只吞非 CE 失败、CE 一律重抛，双击与捏合两条预取路径统一使用。
- 与第 10/11 节的关系及已知限制：提交式缩放、原子锚定、瓦片级补偿平移不变；等待窗内极端大图解码超时时提交顺延（画面停在终帧，无跳变）；捏合预取窗口同 11.4 的边距估算。

### 11.6 LazyList 坐标系语义：offset 是内容区相对坐标（2026-12-03，U-47）

- 状态：Accepted；修正第 11.1 节第 1 条以来对 `LazyListItemInfo.offset` 的错误理解，提交式缩放与原子锚定模型不变。
- 语义（foundation 1.12.1 源码 + androidx 官方 LazyScrollTest 双重确认）：
  1. `LazyListItemInfo.offset` 是**内容区相对坐标**，不是屏幕相对坐标：前导 contentPadding 带是负偏移区 `[−P, 0)`，`viewportStartOffset = −beforeContentPadding` 无条件成立；官方测试 `scrollToItem(3, −10)` 断言 item3 的 offset = +10，即 offset = −scrollOffset 的纯 placement 值。
  2. `requestScrollToItem(i, o)` 的真实落点：item i 的 offset = −o；真实滚动位置（padding 不计入 scrollOffset 坐标系）= `Σbefore(i) + o`。屏幕位置 = offset + P（rest 时 item0 offset=0、屏幕 y=+P，padding 可见）。
  3. 由此，绝对滚动读取的正确公式是 `scroll = Σbefore − offset`（与 `zoomScrollTarget` 互逆），锚点落点的正确映射是 cursor 从 0 起。
- 两处 +P 错误的合成方向分析（解释「放大跳、还原不跳」）：
  - 读取侧 `absoluteScrollOffsetPx = P + Σbefore − offset` 多加 P → `currentScrollY()` 恒比真实滚动大 P → 计划的锚点内容点深 P。
  - 提交式锚定 `T = 2B − tap.y` 对 B（含 +P 的基点）线性，故 +P 翻倍为 +2P；落点侧 `zoomScrollTarget` cursor 从 P 起又浅 P → 净效果 = 理想落点 +P → 点击点落在 tap.y 上方 P（≈8dp）→ 放大方向可感知上跳。
  - 还原方向 `T = B·(1/oldScale) − tap.y` 与落点的两个 P 误差恰好抵消（s_landed 精确回到放大前滚动位置）→ 位置上无感。
- 修正内容：`absoluteScrollOffsetPx = Σbefore − offset`（删除 padding 参数）；`zoomScrollTarget` cursor 从 0 起（落点 = Σbefore(i) + o，padding 仅参与可滚范围 clamp）；`tileItemIndexAtOffset` cursor 同步从 0 起（预取窗口与锚点共用坐标系）；U-45 的 `alreadyAnchored` padding 项回退为 `|offset + o| ≤ 1`（U-45 误判 offset 含 padding）。
- 回归防线：往返不变量测试——`zoomScrollTarget(T) → (i,o) → 落点 Σbefore(i)+o == clamp(T)` 且 `absoluteScrollOffsetPx(i, −o) == 落点`（互逆）；computeCommit 锚点不变量 `2(s + tap.y) − target == tap.y`（newScale=2，对 scroll×tap.y 多组取值）。
- 已知限制：锚点落点存在 `roundToInt` 取整误差（≤0.5px），不可感知。


### 11.7 缩放锚点与裁切视口（2026-12-03，U-48）

- 状态：Accepted。滚动坐标沿用 §11.6。手势的屏幕坐标先还原成列表中的页面坐标，保留前导 padding 和页间间距，再按页内图像高度映射到目标倍率。瓦片间距只放在页面首尾，避免倍率变化导致页内新开空隙。
- 双击补间以目标列表取整和限位后的实际落点为终点。还原先应用低倍率布局并由实际落点反算动画起点。缩放提交由一次 `requestScrollToItem` 和倍率变更完成，去掉第二次滚动校正。
- 捏合首次缩到低于已提交倍率时，以适宽布局为底层，按锚点重建当前视觉倍率和平移，再处理手势。横向平移仍在列表内部，纵向变换跟随列表层并由固定视口裁切。正常触控下列表层倍率始终至少为 1。
- 目标视口瓦片共享布置与预取计划。预取由当前缩放协程管理，缓存命中可同步交给首帧渲染，解码失败仍按瓦片的重试路径处理。

### 11.8 放大后的手势归属与滚动反馈（2026-12-03，U-49）

- 超过触摸阈值后，放大时的横拖保持指针归属直至松手或转为双指手势。纵滑保持原生惯性滚动。缩放动画或手势提交等待解码时，新的拖动可取消等待并接续当前画面。
- 可见页回报供进度和章节状态使用；画布由带序号的显式页跳转请求驱动。两条路径分开后，列表在惯性滚动中可以越过过时的进度回报。
- 横向分页中的长图按瓦片惰性布置，与连续阅读共用布局与解码位置。连续阅读只在滚动停稳后串行预解码视口紧邻的前后瓦片。


### 11.9 放大后的双轴拖动（2026-12-03，U-50）

- 更新 §11.8 的方向判定。放大画布在触摸越过阈值后接管整次单指拖动，在同一滚动事务里应用横向平移和纵向滚动，无需选定一个轴。
- 纵向松手速度交给列表的惯性行为。新触摸、捏合或离开当前页面时取消滚动。适宽状态保持列表和分页器原有手势。

### 11.10 双击缩放期间页面布局更新（2026-12-07，U-52）

- 双击的滚动落点和瓦片预取由布局版本及当前实际滚动坐标共同决定。动画等待期间，下方缺图补齐或章节追加会更新布局版本。提交前若版本或滚动坐标变化，按当前画面的锚点和新布局重新规划，预解码最新视口。
- 预解码期间的再次更新走同样路径。若新列表边界限制落点，先以短补间对齐可达的位置，再进行同帧缩放和列表滚动提交。
