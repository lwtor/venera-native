# Venera Native 架构与模块边界

## 1. 目标

本文描述代码必须遵守的架构边界。`PROJECT_PLAN.md` 描述长期愿景，本文描述“代码应放在哪里、谁可以依赖谁”。当前尚未创建的模块是目标边界，不代表可以提前创建空壳。

## 2. 总体数据流

```text
Compose Screen
    │ UiAction
    ▼
ViewModel / Reducer
    │ UseCase or Repository contract
    ▼
Repository implementation
    ├── Room / DataStore
    ├── Source Runtime
    ├── Network / Image pipeline
    └── File / Archive
    │
    ▼
immutable UiState
```

原则：

- UI 不认识具体数据源实现。
- Repository 是 Feature 获取业务数据的入口。
- Runtime 不认识 Compose 页面。
- 数据模块不触发导航。
- 持久化数据以数据库或 DataStore 为事实来源，ViewModel 不维护第二套长期状态。

S4-10B1：收藏的 lastUpdated 保存来源日期，与用于更新排序的本地 updatedAt 独立。Room 9→10 增加可空 TEXT 列；收藏快照、手动更新检查与可选备份字段共用此值，未知日期不猜测。

S4-10B2：core:designsystem 新增两种公共漫画条目，Feature 只提供显示值、事件和内容槽；core:image 独占软件解码与 32×32 主色取样，仅向 UI 返回 Color。来源名由 AppGraph 从本地来源索引装配为 StateFlow/CompositionLocal，不在 UI 访问仓库。规则及使用范围见 ADR-0014。

S4-10B3：core:model 定义分版本目录与当前阅读展示规则；data:collection 保存紧凑章节目录 JSON 并结合 core:database 的每漫画最近阅读 Flow，未新增 data:history 依赖。Room 10→11 增收藏目录与阅读版本可空字段；data:history 将 ChapterRef.Remote.group 带入历史，首页/详情恢复已知版本。详情成功加载只更新已有收藏目录，手动检查更新复用原响应；UI 只接收展示值。决定补充 ADR-0014。

S4-10A23：AppRoute.ReadingHistory 由 `:app` 根导航至 `:feature:home` 的独立记录页；`:data:history` 提供按漫画去重的完整最近阅读 Flow，ViewModel 通过同一仓库删除记录/续读入口沿用 Reader 路由。页面复用 `ComicHorizontalCard`，横向左滑揭示删除按钮。

S4-10B5：data:collection 的 ensureChapters 显式为可见缺目录收藏复用 ChapterProbe；共享 FavoriteChapterLoader 在 Feature ViewModel scope 中管理两并发、取消与领域加载状态，持久化完成由 Room Flow 刷新界面。Home/Library 只报告条目进入/离开；没有 Feature 间依赖。ComicCoverCard 改为单 Painter 的清晰封面/模糊信息背景，沿用 core:image 的加载边界，横向组件不改。成本及策略见 ADR-0014。

S4-10C1：comic_record/comic_chapter 与收藏归属独立，Room 11→12 保留旧字段及目录快照以便兼容迁移。C2/C3 的持久资源与过期协调遵循 ADR-0015；在完成接入前，不把表存在视为 UI 已切换。

S4-10C2：core:image 增 ComicResourceStore 与 PersistentComicCoverStorage，持久资源和可回收网络缓存独立。纯 ComicCoverStorage 契约在 core:model；显式 retainedCoverKey 仅供用户保留漫画封面，优先本地读取不作为任意网络请求缓存，不保存认证信息。App 复用 downloads 根装配，下载文件路径未迁移。

S4-10C3：data:collection 通过 CollectionRecordStore 读取独立漫画资料/分版本目录，旧字段作为排序与旧备份兼容投影；ComicCoverStorage 只依赖 core:model 纯契约，由 AppGraph 注入 core:image 实现，未新增 data:collection → core:image 依赖。App 转发生命周期，仓库维护前台检查循环（立即/15分钟、12h过期、二并发、15分钟失败退避）。成功详情更新资料并异步保留封面，失败保留旧内容；封面取得时间作为图片请求版本触发重载。备份传公开资料/时间，不传文件路径或二进制，恢复后重新检查资源。具体存储与兼容规则见 ADR-0015。

来源管理：`data:source` 在安装、覆盖、启停、移除及排序成功后发布单调递增的变更版本；覆盖保留来源启停状态，来源索引记录目录地址和用户顺序（旧记录按索引现有次序兼容），`feature:sources` 仅对同目录同一来源检测版本更新。目录历史在对话框中添加或切换，页面只展示当前目录。已安装来源列表只呈现启停开关与顺序，长按卡片原地拖拽排序；账号与脚本设置、更新、移除位于独立的 `SourceSettings` 二级路由页。按漫画查找来源改为跨来源可用性扫描，位于独立全屏路由：标题相关性过滤（归一化 + 精确/包含/编辑距离/LCS/bigram）决定各源候选是否值得验证，“可用”需通过详情、章节与首图三重验证，不以搜索命中代替可用性；主标题未命中时最多重试两个本地记忆别名，强匹配后可用作者名在其他源反查译名作品。扫描逐源流式报告搜索/验证/作者阶段与失败环节，支持取消和总时限。探测包保留脚本声明 key，同时使用随机临时运行时 ID 隔离会话、Cookie 和私有状态，结束、取消或超时后卸载并清理；未安装来源的结果仍可一键添加/更新/切换。在线登录检测由 ViewModel 按 sourceId 去重，展开后台触发；密码登录凭据作为独立的来源私有记录，通过 Android Keystore AES-GCM 加密，不传入脚本设置或 saveData，卸载时清除。每来源 Cookie 由 `:app` 适配同一加密存储，进程重启后恢复；退出登录、停用或卸载时清除。阅读器在页面请求返回脚本声明的「需要登录」且已有保存凭据时，自动重新登录并仅重试一次该请求。`data:comic` 保持仓库顺序，搜索聚合页据此排列来源结果。

## 3. 当前模块

| 模块 | 当前职责 | 可依赖 |
| --- | --- | --- |
| `:app` | MainActivity 生命周期入口、应用 Theme、AppRoot 根装配与首页/书架/我的三个根级 Tab 导航壳；搜索、探索由页面入口进入；来源管理从“我的-设置”进入 | Feature、Core、实现模块 |
| `:core:model` | 稳定领域 ID 与跨层模型（包括远端/本地 `ChapterRef`） | 尽量只依赖 Kotlin |
| `:core:archive` | ZIP/CBZ、7z/CB7 只读访问接口与 Commons Compress 适配 | Commons Compress、XZ、Android Framework |
| `:core:backup` | 与存储无关、带格式版本的选择性数据快照 DTO；压缩并使用用户密码加密/解密备份包 | kotlinx.serialization JSON、Java Cryptography |
| `:data:source` | 上游来源目录的获取与解析、来源包远程/本地安装与安全覆盖更新、启停与卸载；来源私有设置、`saveData`、登录凭据与 Cookie 快照的 Keystore 加密持久化；协调磁盘存储与运行时加载 | `:core:model`、`:core:network`、`:source:api` |
| `:core:network` | OkHttp 客户端基线、Dispatcher 与通用网络错误 | OkHttp |
| `:core:image` | 漫画图片管线：`ComicImageRequest` 与稳定缓存键、自建 Fetcher（走 `:core:network` 的共享 OkHttp）、Coil 磁盘缓存、图片头部尺寸解析、封面渲染的 `ComicImage`，以及从 `:feature:reader` 迁来的页面解码与分块 | `:core:model`、`:core:network`、Coil 3.6.3、Compose |
| `:core:navigation` | 路由契约：`AppRoute` 与它的字符串编码（供 `rememberSaveable` 使用），不含导航库 | `:core:model` |
| `:data:comic` | 漫画数据访问：可用来源的判定（已安装 + 已启用 + 声明能力）、详情与章节的读取，以及来源分页到 Paging 3 的适配 | `:core:model`、`:data:source`、`:source:api`、Paging |
| `:core:database` | Room 持久化：阅读历史/进度、独立漫画资料/分版本章节、收藏、下载、本地库索引、搜索历史和轻量页面偏好实体与 DAO，以及 `schemas/<version>.json` 基线。**不依赖 `:core:model`**，主键一律用字符串列 | Room 2.8.5 |
| `:data:history` | 阅读历史与恢复：保存每漫画/章节进度、最近阅读按漫画返回最新章节、实体↔领域映射、节流保存与 `flush()` | `:core:model`、`:core:database` |
| `:data:backup` | 按用户选择从 Room 创建快照与事务化恢复；GitHub Device Flow、私有仓库传输、共享账号资料与成功同步回执；不包含漫画文件 | `:core:backup`、`:core:database`、Room、OkHttp、Android Keystore/AtomicFile |
| `:data:search` | 最近搜索词仓库：规范化查询词、去重置顶、有界保留及单项删除/清空；数据保存在 Room | `:core:database`、Coroutines |
| `:data:settings` | 轻量页面选择偏好的类型无关持久化仓库；为 S4-01 设置模块前的页面状态切片提供 Room 存储 | `:core:database` |
| `:data:collection` | 书架收藏：隐式“全部”视图、用户收藏夹及多对多归属、排序查询、独立漫画资料/目录、持久封面协调、前台过期刷新及更新标记（`CollectionRepository` / `UpdateMarker`）。Room 是唯一事实来源，UI 只订阅 Flow | `:core:model`、`:core:database`、`:data:comic`（仅 `RemoteChapterProbe` 的实现）、kotlinx.serialization JSON（章节目录持久化） |
| `:data:local` | SAF 目录/归档授权、扫描、自然排序、本地索引及有界页面缓存物化；按需复用图片头尺寸解析 | `:core:model`、`:core:database`、`:core:archive`、`:core:image`、DocumentFile |
| `:data:download` | 下载队列与离线阅读：页级任务与状态机、并发限额（全局 4 / 单源 2）、原子写与图片头部校验、崩溃恢复扫描；`OfflineFirstPageProvider` 在章节下载完整时从文件系统提供页面，否则委托来源提供器。`worker/` 使用 WorkManager、前台通知与操作 Receiver；业务队列仍以 Room 为唯一事实来源，章节状态由页状态派生 | `:core:model`、`:core:database`、`:core:image`；Worker 子包另依赖 WorkManager 与 AndroidX Core |
| `:data:update` | GitHub Release 自升级：`releases/latest` 匿名轮询、按资产名/versionCode 判新、流式下载（原子写 + 长度与 ZIP 头校验）与 FileProvider + `ACTION_VIEW` 交给系统安装器；`SelfUpdateGateway` 契约不含 Android 类型（ADR-0017） | OkHttp、Coroutines、AndroidX Core（FileProvider） |
| `:core:designsystem` | Theme、设计 Token、共享漫画竖向卡片/横向列表与角标 | Compose、`:core:image`（封面渲染及取色；传递纯模型契约） |
| `:feature:home` | Compose 首页与完整阅读记录页：订阅最近阅读、收藏和本地漫画，提供搜索、续读、逐漫画删除和书架入口，并把导航意图交给根导航 | Design System、`:core:model`、`:core:image`、`:data:history`、`:data:collection`、`:data:local` |
| `:feature:library` | 书架页：收藏常驻主视图，下载队列与本地漫画从菜单进入；收藏支持用户收藏夹筛选、多选归属、四种排序、更新标记，本地页接入 SAF 导入、逐章阅读和移除；保存用户最后选择的收藏夹和排序 | Design System、`:core:model`、`:core:image`、`:data:collection`、`:data:download`、`:data:local`、`:data:settings` |
| `:feature:details` | 漫画详情：元数据、封面槽位、简介与章节列表（分组、显示顺序、刷新）、收藏和批量下载；按作品保存章节排序与版本选择，从阅读历史恢复最近章节 | Design System、`:core:model`、`:core:image`、`:data:comic`、`:data:collection`、`:data:download`、`:data:history`、`:data:settings`、`:source:api` |
| `:feature:backup` | GitHub 数据备份页面：选择快照类别、密码输入、手动备份与确认后合并恢复；账号授权移到我的页，Compose 仅发出 MVI Action，不直接访问网络/Room | Design System、`:core:backup`、`:data:backup`、Lifecycle |
| `:feature:profile` | 我的根页、GitHub 账号授权与资料、最近成功同步时间、漫画源管理与关于页设置入口；通过导航回调进入来源管理、备份和关于页，不依赖其他 Feature；关于页含检查更新入口（ADR-0017） | Design System、`:core:image`、`:data:backup`、`:data:update`、Lifecycle |
| `:feature:explore` | 单源探索：来源与探索页选择、该页的分页内容（列表 / 分区 / 混合三种形状） | Design System、`:data:comic`、`:core:image` |
| `:feature:search` | 单源搜索和聚合搜索：来源选择、来源能力声明的动态筛选、分页结果、按来源分组预览和隔离错误状态；带可恢复的搜索历史并保存最近来源/聚合/筛选选择。换源搜索复用同一套聚合逻辑与结果列表，区别只是关键词由作品标题种子化、点选结果即打开它自己的详情页，改绑由那一页的「确认换源」完成 | Design System、`:data:comic`、`:data:search`、`:data:settings`、`:core:image` |
| `:feature:reader` | 阅读器：使用统一 `ChapterRef` 载入页、方向切换、页码、预取及渲染进度；Compose 内管理每页缩放/平移手势状态 | Design System、`:core:model`、`:core:image` |
| `:feature:sources` | 来源管理：可同时添加多个目录，按来源标识聚合展示同一来源的多个目录版本；也可在不安装来源的情况下扫描漫画可用性——逐源搜索、标题相关性/别名/作者锚点匹配，并验证详情、章节与首图，只安装或切换到确认可读的来源 | Design System、`:core:model`、`:core:image`（来源搜索封面与首图尺寸）、`:data:source`、`:data:comic`、`:data:settings` |
| `:source:api` | Runtime、包、调用和结果契约，Feature/Data 使用的 `SourceCore` 五个能力契约，以及上游协议的编解码（`protocol` 包） | `:core:model`、kotlinx.serialization JSON（仅树 API，不用编译器插件） |
| `:source:core` | `SourceCore` 的引擎实现：读取源声明的能力，把类型化操作映射成上游调用并解析响应。它只依赖 Runtime 契约，因此换引擎不影响它 | `:source:api`、kotlinx.serialization JSON |
| `:source:engine` | QuickJS 主运行时、受控 Host binding，以及待移除的 AndroidX JavaScriptEngine 兼容实现 | `:source:api`、受控 Host API |
| `:source:network` | 动态来源 HTTP、每来源 Cookie（可由注入的存储加密持久化）与并发策略；仅爱看漫站点使用 Google DNS-over-HTTPS 回退 | `:source:api`、`:core:network`、`:core:model`、OkHttp DNS-over-HTTPS |

表中“职责”是边界，不表示所有规划能力均已完成；当前状态见 `docs/STATUS.md`。

S0-07 按本文件第 5 节的模块创建准则删除了两个零引用模块：`:core:common`（`AppResult`/`AppError`
没有任何生产或测试引用）与 `:core:navigation`（`AppRoute` 唯一声明，`Navigation 3` 只被它使用，
app 声明的依赖也没有被代码使用）。它们不属于废弃设计，而是“先建壳后接业务”的产物：
`:core:common` 会在出现第一个真实的 Result/错误聚合需求时重建，`:core:navigation`
会在 S1-03 首次需要类型安全 Route 时重建。

S1-05 已建立 `:core:image`，S0-06 的解码代码随之从 `:feature:reader` 的 `image` 包迁入
（`dev.veneranative.feature.reader.image` → `dev.veneranative.core.image` 的 `tiling` / `decode`
子包），**类型名与公开签名不变**，因此阅读器 UI 契约不受影响。ADR-0004 记录的这项架构债务已解除。

`:feature:sources` 依赖 `:data:source` 管理安装并依赖 `:data:comic` 扫描来源目录可用性；`:feature:reader` 直接依赖
`:data:history` 的 `HistoryRepository`。这是有意的取舍：在只有一个实现、且没有依赖注入框架的情况下，
再把契约拆成一个只有接口的模块只是形式主义。出现第二个数据实现或引入 DI 时，把契约拆出去并让 Feature
只依赖契约。

`:core:database` 刻意不依赖 `:core:model`：Room 实体若反向依赖领域模型，换一层值对象就要改数据库。
代价是 `:data:history` 承担了全部实体↔领域转换，收益是持久化层保持纯 Schema。
同理，`:core:image` 不依赖 `:source:network`，因此 per-source Cookie 由 `:app` 的 `SourceCookieImageAuth`
适配成 `ComicImageAuthProvider` —— `:app` 是唯一允许同时看到两边的地方。

## 4. 目标依赖方向

S4-10A6 在既有模块内增加作者作品闭环：纯 `TagNavigation` 模型承载源回调的 Search / Category 目标；SourceCore 负责原始 namespace/tag 调用与 categoryComics 协议，ComicCatalog 转发并提供分类 PagingSource。Details 只发 Action 并产生可消费导航状态，Search 承载作者作品结果，App 装配 `AuthorWorks` 路由与原详情返回来源。没有 Feature 之间的依赖，也没有 UI 拼接脚本；分类首页、标签通用跳转与分类筛选编辑不属于本次交付。

S4-10A6K 为缺少 onClickTag 的 Komiic 增加 source/core 专用作者适配，复用源 queryJson 获取精确作者 ID 与作品；Search 目标和请求保存 authorId，既有 PagingSource 继续承担结果和重试。该例外不扩散为所有源的关键词 fallback，源显式回调优先；模型、导航和 UI 不依赖 Komiic 的 GraphQL 实现，决定记录于 ADR-0007 §4.9。

S4-10A6T 将详情标签点击状态和动作泛化，所有来源标签组均按原始 namespace/tag 交由 SourceCore 判定目标；复用 AuthorWorks 路由及结果页。Komiic 的“标签”适配从源 category.parts 的静态分类声明解析名称/ID，分类加载仍使用既有类型化契约。该任务交付标签跳转，分类首页与筛选编辑继续延期，边界见 ADR-0007 §4.10。

S4-10A6I2 在相关作品 ViewModel 内补全缺失的列表标签：UI 仅报告结果行进入/离开，ViewModel 通过 ComicCatalog.detail 读取缓存或详情，以最多两条并发和离开取消控制补读成本；独立 StateFlow 保存题材/标签结果，不阻塞 PagingData，既有列表标签优先。未新增跨模块依赖或 UI 网络调用，普通搜索不启用此补读。

S4-10A6I3 将补读入口改为类型化 ComicCatalog/SourceCore.comicTags，并在 data/comic 按作品与源版本缓存五分钟。CopyManga 的固定兼容操作定义于 source/api/protocol，engine 仅附着到源实例，source/core 按 sourceId 选择；该操作只接受作品 ID，只读固定 comic2 基础资料端点，沿用源 apiUrl/headers/getReqID 和既有带调用 ID、超时、取消的 Network Host 桥，不接受调用者指定 URL、路径或认证头。其他源保留详情标签回退；标签分组筛选位于纯模型层。见 ADR-0007 §4.11。

S4-10A6I4 在 data/comic 分页发布前有界准备 CopyManga 前六条标签；source/api 的受限批量基础资料函数由 engine 附着，source/core 经统一执行器调用，最多三条网络并发和一次 request ID。最多等待 1500ms 后仍发布列表，已有/缓存标签优先，不改变 Feature 依赖。

S4-10A6I5 根据用户更慢反馈撤销 I4 的前置网络调用与等待，分页只 tryLock 合并已完成的有效标签缓存，未准备标签仍按相关作品可见行补读。纯 Comic 增加可空 lastUpdated，source/api 从可靠列表字段解析、Search 只渲染，无额外请求或数据库变更；时序决定见 ADR-0007 §4.15。

S4-10A6I6 的多作者/状态兼容定义于 source/api/protocol；engine 通用 Network 解码与结果序列化只接线该兼容，限定 CopyManga/Komiic，按请求调用 ID 捕获现有响应中的公开作者/状态/时间，调用结束清空，不增加 Host 能力/请求/日志。Comic.authors/publicationStatus 是纯模型，Search 以封面同高固定行和单行标签渲染；具体限额及来源边界见 ADR-0007 §4.16。

```text
                         ┌──────────────────┐
                         │       :app       │
                         └────────┬─────────┘
                                  │ assemble
              ┌───────────────────┼───────────────────┐
              ▼                   ▼                   ▼
         :feature:*            :data:*            platform impl
              │                   │
              │ contracts/models  │ implements
              └──────────┬────────┘
                         ▼
                 :core:* / domain API

:feature:* ──> :source:api <── :source:engine
                              ├──> :source:network
                              ├──> :source:parser
                              └──> :source:webview
```

禁止方向：

```text
:core:*       -X-> :feature:*
:data:*       -X-> :feature:*
:source:api   -X-> :source:engine
:feature:a    -X-> :feature:b
:source:*     -X-> :app
```

Feature 间跳转通过类型安全 Route 或 Feature Entry 契约完成，不通过直接依赖。承载 Route 的模块
`:core:navigation` 已在 S1-03 创建，用于承载当前的 `AppRoute` 契约。

## 5. 模块创建准则

创建新模块前必须同时满足：

1. 有当前任务中的实际交付物，不是预留空壳。
2. 职责可以用一句话说明。
3. 有明确调用方和依赖方向。
4. 能独立测试或显著隔离平台/第三方实现。
5. 不会只包含一个无复用价值的简单类。

推荐模块前缀：

- `core`：跨功能稳定基础能力。
- `feature`：用户可见的页面或完整交互入口。
- `data`：领域数据聚合与 Repository 实现。
- `source`：脚本来源协议、运行时和 Host 能力。
- `benchmark`：性能与 Baseline Profile。

## 6. API 与 implementation 边界

使用 `api` 的条件：

- 依赖类型有意出现在当前模块公开签名中；
- 调用方必须在编译期感知该类型；
- 该契约具有稳定性承诺。

其他情况使用 `implementation`。不要为了“少写一行依赖”传播传递依赖。

公开契约要求：

- 不泄漏 OkHttp、Room、Coil、JavaScriptEngine 等具体实现类型。
- 不泄漏 Android `Context`、`Activity` 或可变集合。
- 错误使用稳定领域类型。
- 长时间操作必须可取消。
- 二进制对象必须有所有权、大小限制和关闭规则。

## 7. MVI/UDF 页面模板

复杂 Feature 推荐结构：

```text
feature/<name>/
└── src/main/kotlin/.../
    ├── <Name>Route.kt
    ├── <Name>Screen.kt
    ├── <Name>ViewModel.kt
    ├── <Name>UiState.kt
    ├── <Name>Action.kt
    └── component/
```

职责：

- `Route`：获取 ViewModel、收集状态、连接导航回调。
- `Screen`：无状态渲染，支持 Preview 和 Compose Test。
- `ViewModel`：编排操作、Reducer 和状态恢复。
- `UiState`：页面完整可渲染状态。
- `Action`：用户意图，不直接表达实现细节。

简单静态页面不必机械拆成全部文件；当状态和动作增长时再拆分。

## 8. Source Runtime 边界

### 8.1 调用路径

```text
Feature / Repository
       │ typed SourceCall
       ▼
:source:api
       │
       ▼
:source:engine
       │ allow-listed Host request
       ├──────────────> :source:network
       ├──────────────> :source:parser
       └──────────────> :source:webview
```

### 8.2 生命周期

Runtime 最终需要明确以下层级：

- App Runtime：管理全局资源与关闭。
- Source Session：单来源隔离环境。
- Invocation：单次调用 ID、超时、取消和结果。
- Host Request：Invocation 内部派生的受控异步操作。

取消父级必须向下传播；子调用完成后不得持有 Activity 或 Feature 引用。

### 8.3 安全边界

脚本仅能调用显式注册的 Host API。禁止暴露：

- Android `Context` 或任意 Framework 对象；
- Java/Kotlin 反射；
- 任意路径文件读写；
- 任意 Intent；
- 未限制大小的二进制传输；
- 未脱敏的应用日志；
- 绕过证书校验的网络客户端。

当前允许列表包含文本 HTTP 请求 `http.request` 与受限计时器 `timer.sleep` / `timer.cancel`。
计时器仅用于兼容真实来源 `setTimeout` 等待限流恢复；每来源调用最多 8 个活动计时器，单次等待不超过 120 秒，取消必须释放宿主等待任务。

## 9. 网络与图片边界

目标客户端：

- `AppHttpClient`：源仓库、版本检查及 GitHub 备份 API。
- `SourceHttpClient`：来源动态请求和每源 Cookie。
- `ImageHttpClient`：与 Coil 共享连接池的图片请求。

`ComicImageRequest` 必须包含影响响应内容的来源、Method、Header、Body 和 transform 标识；Cache Key 必须覆盖这些鉴权差异。

Retrofit 可以用于固定的应用服务，但不得成为动态漫画源请求的核心抽象。

命名对应关系：上表是目标形态，当前实现为 `SourceNetworkExecutor`（每来源客户端、Cookie、并发上限、
响应大小限制）与 `SourceNetworkHostApi`（Host API 允许列表与错误映射）；`ImageHttpClient`
随 `:core:image` 与 Coil 在 S1-05 引入，`AppHttpClient` 随 `:core:network` 在需要固定服务时扩展。

## 10. 存储边界

- Room：收藏、历史、进度、下载、已安装来源等结构化持久状态。
- Proto DataStore：全局设置和阅读器偏好。
- Android Keystore：需要保护的密钥材料。
- App 私有文件：下载页、缓存和来源包。
- GitHub 公开账号资料与此设备最近成功备份/恢复回执使用 App 私有 AtomicFile 持久化；由 `:data:backup` 的共享账号 StateFlow 向个人页和备份页发布。该文件不包含 token、不纳入备份，断开连接清除；token 继续使用已有 Keystore 加密存储。
- SAF：用户选择的本地漫画目录或压缩包。

SharedPreferences 不用于新功能。数据库实体不得直接传到 UI；通过领域模型或 Projection 转换。

## 11. 导航边界

S4-10A6I7 的 ComicImageWithContent 由 core/image 保持 Coil、认证及重试边界，在加载成功时提供稳定 Painter 供 Feature 绘制清晰封面和装饰背景；共享一次加载，不让 Feature 引入 Coil 或持有 Bitmap。Search 只负责渐变遮罩、API 31+ 的模糊修饰及固定布局，旧系统使用极淡背景降级。

- 单 Activity。
- Route 使用可序列化、类型安全的小型参数。
- 大对象、Bitmap、脚本文本不得作为导航参数。
- 详情通过 `ComicKey` 定位；章节通过稳定 `ChapterKey` 定位。
- Feature 暴露导航意图或 Entry，不直接依赖目标 Feature。
- 阅读器通过可选 onOpenComicDetails 回调发送详情意图；core/navigation 的 readerDetailsDestination 决定复用同漫画详情并保留列表来源，或用新详情替换 Reader、返回原阅读入口。App 仅装配回调、刷新既有进度并更新路由；不增加 Feature 依赖或结束 MainActivity。本地导入漫画无详情路由时不提供该入口（S3-00S1）。
- Reader 全屏状态由根布局响应，不让 Reader 操纵 MainActivity 内部实现。

## 12. 测试归属

S4-10A6I8 的 comicListInfo 是 SourceCore/ComicCatalog 类型化读取；CopyManga 固定基础资料适配可返回同请求的标签、作者、状态与时间，data/comic 统一缓存并以纯模型 withListMetadata 合并，保持列表标题/封面。Search 与相关作品 ViewModel 共用控制器只补可见缺失条目、StateFlow 渲染，不在 UI 调用网络或扩大基础资料访问范围；见 ADR-0007 §4.17。

S3-00Y1 的源重试在 Y2 收拢到 source/core 的 SourceCallExecutor；EngineSourceCore 全部协议通过这一入口，复用 Runtime 排队及废弃/重建引擎。SourceProtocolCall 强制 READ/WRITE，读最多三次、每次新 ID、总截止 120 秒，写只执行一次。Feature/Provider 不再叠加来源重试，继续负责页面失败状态及等待截止；图片预热不持有章节锁。未新增模块依赖或 Host 能力，见 ADR-0007 §4.12/4.13。

| 测试 | 位置 |
| --- | --- |
| 纯模型、Reducer、Mapper | 对应模块 `src/test` |
| Room、文件、Android Framework | 对应模块 `src/androidTest` 或 Robolectric（有明确理由时） |
| Source 协议 fixture | `:source:testing` 或 Runtime 测试资源 |
| Compose 状态与交互 | Feature 的 Compose Test |
| 跨模块用户链路 | `:app` integration/androidTest |
| 启动、滚动、Reader 性能 | `:benchmark` |

测试不得依赖真实漫画站点、真实用户账号或不可重复的公网状态。

## 13. 需要 ADR 的变化

以下变化必须先写或同步 ADR：

- 更换 JavaScript 引擎或增加 fallback。
- 改变 Feature/Data/Core 依赖方向。
- 引入新的数据库、网络或图片主框架。
- 改变下载执行模型。
- 改变超长图解码策略。
- 复用 GPL-3.0 上游实现或资源。
- 修改备份格式的兼容承诺。

### 应用级共享网络与下载执行

`VeneraApplication` 持有进程级 OkHttp、来源 Cookie 仓库、Coil 缓存与图片管线；阅读器和下载 Worker 使用同一组实例，
避免来源图片因 Cookie/Referer 不一致而无法保存。Application 同时安装 `DownloadEnvironment`，所以 WorkManager
在没有 Activity 的冷启动进程里也能创建 Repository 和下载器。`AppGraph` 只关闭本图拥有的 Runtime 与内存缓存，
不关闭仍可能被后台 Worker 使用的网络和图片资源。WorkManager 前台服务类型在 App Manifest 与 API 34+ 权限中声明。

爱看漫来源的 `www.ikmmh.com` 和 `ikmmh.com` 使用 Google DNS-over-HTTPS 结果优先、系统 DNS 结果兜底，以处理设备 DNS 返回不可达地址的问题。该查询只包含主机名，不包含来源请求路径、搜索词、Cookie 或其他用户输入；DoH 沿用应用代理并正常验证 HTTPS 证书，其他来源继续使用系统 DNS。

### 依赖生命周期

根依赖由 `AppGraph` AndroidViewModel 装配并跨配置变更保留；销毁时关闭 runtime、图片缓存与网络调用。来源仓库串行修改，冷启动按启用状态恢复脚本。禁用和卸载清理来源网络会话；Core 从当前实例探测能力，避免升级后的旧声明缓存。
