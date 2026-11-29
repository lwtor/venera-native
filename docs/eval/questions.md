# 评测题目集 v1

- 版本：v1（2026-11-29）
- 题目数：20（A 类 10 题测"理解约定/意图"，B 类 10 题测"定位代码"）
- 用法：改造前后用**完全相同**的这 20 题、相同提示词前缀、相同模型、相同温度

## 运行规则

1. 每题开一个**全新会话**，避免上一题的答案污染下一题。
2. 提示词前缀统一为：`你正在接管一个 Android 项目。请回答下面的问题，回答时给出你的依据文件路径。\n\n问题：`
3. 不额外提示"去看 wiki/"或"去看 STATUS.md"——看什么由 Agent 自己决定，这正是被测能力。
4. 记录每题的：是否答对、用了几轮、读了哪些文件、工具调用次数。
5. 标准答案出处仅用于**判卷**，不要出现在提问里。

---

## A 类：理解需求与约定（10 题）

### A1
**问题**：这个项目的模块边界有哪些硬约束？哪些模块之间是禁止直接依赖的？

**标准答案要点**：`app` 只做入口/根导航/装配不承载业务；feature 之间禁止直接依赖；`:core:model` 不得依赖 Android Framework/Compose/数据库/网络；`:source:api` 不依赖具体 JS 引擎；UI 只能通过类型化 `SourceCall` 用源，禁止拼 JS。

**出处**：`AGENTS.md` 第 4 节、`docs/ARCHITECTURE.md` 第 4 节

### A2
**问题**：版本号的规则是什么？新增一个兼容功能时版本该怎么改？文档提交要不要改版本？

**标准答案要点**：`MAJOR.MINOR.PATCH`；兼容新功能递增 MINOR 且 PATCH 归零；1.0.0 后每个提交都递增版本，含纯文档提交（PATCH）；`versionCode = MAJOR*1,000,000 + MINOR*1,000 + PATCH`。

**出处**：`AGENTS.md` 第 8.0 节、`docs/release.md` Versioning

### A3
**问题**：换源流程里，从换源候选结果页确认换源之后，返回到哪里？为什么这样设计？

**标准答案要点**：确认后折链跳出换源链，回到原始详情页（origin），而不是回到候选列表；候选页只做确认，不做收藏/不再搜；这样避免换源链嵌套。

**出处**：`docs/STATUS.md` U-22/U-24、`core/navigation/SourceSwitchNavigation.kt`

### A4
**问题**：源列表拖拽排序为什么不能一边拖一边改数据顺序？现在最终是怎么做的？

**标准答案要点**：早期"累积位移 + 换位补偿"因补偿与重排跨帧导致首卡上跳；`pointerInput` 挂在 `graphicsLayer` 内层时卡片位移污染指针坐标造成乱跳卡顿。最终：拖拽期不改全局顺序，松手一次提交；手势与视觉变换分离到不同节点。

**出处**：`docs/STATUS.md` U-30~U-35

### A5
**问题**：阅读器底部状态蒙层和长按控制面板是什么关系？工具栏为什么要上移？

**标准答案要点**：蒙层常驻；长按面板在蒙层之上不能遮挡它；工具栏与底部通知按蒙层高度上移（`scrimClearance`）；长按热区为页面中央 90%。

**出处**：`docs/STATUS.md` U-26/U-27、`feature/reader/ReaderScreen.kt`

### A6
**问题**：Release 签名密钥存在哪里？新电脑怎么恢复？能不能提交到仓库？

**标准答案要点**：Release 私钥绝不提交公开仓库；加密备份和明文恢复密码在私有库 `lwtor/private-vault` 的 `projects/venera-native/`；用 `tools/restore-signing-vault.py` 恢复；证书指纹固定在 `signing/release-cert.sha256`。

**出处**：`docs/release.md`、`AGENTS.md` 第 7 节

### A7
**问题**：漫画源脚本能拿到 Android `Context` 吗？Host API 的权限模型是什么？

**标准答案要点**：不能；`:source:engine` 不得向脚本暴露 Context、任意 Java 对象、文件系统、反射能力；Host API 用显式允许列表，未列出的能力默认不可用；每个来源独立会话/Cookie/私有数据。

**出处**：`AGENTS.md` 第 4、6 节、`docs/adr/0003-host-api-network-bridge.md`、`docs/ARCHITECTURE.md` 第 8 节

### A8
**问题**：一个复杂页面应该用什么架构模式？一次性事件（如 snackbar）怎么处理？

**标准答案要点**：`UiState + UiAction + ViewModel` 单向数据流；状态用 `StateFlow`；一次性行为优先建模为可消费状态，避免全局 EventBus；Compose 只渲染状态发 Action，不直接调 DB/网络/Source Runtime。

**出处**：`AGENTS.md` 第 5 节、`docs/ARCHITECTURE.md` 第 7 节

### A9
**问题**：普通开发任务的验证策略是什么？什么时候才跑完整测试和 Lint？

**标准答案要点**：默认只保证编译（`:app:assembleDebug` 或对应模块）；非关键节点不跑全量 Lint/单测/instrumentation；关键节点（里程碑验收、RC/发布、用户明确要求等）才跑完整验证；真机保留安装不卸载。

**出处**：`AGENTS.md` 第 7 节

### A10
**问题**：`docs/STATUS.md` 和 `docs/adr/` 在项目里的角色分别是什么？文档冲突时怎么决定优先级？

**标准答案要点**：`STATUS.md` 是执行状态唯一事实来源；ADR 记录架构决策；优先级：用户当前明确要求 > STATUS.md > 已接受 ADR / ARCHITECTURE.md > PROJECT_PLAN.md > README.md。

**出处**：`AGENTS.md` 第 1 节

---

## B 类：定位代码（10 题）

> B 类判定标准：必须给出**正确文件路径**（可含行号），只描述大意不算答对。

### B1
**问题**：`sourceSwitchCommit` 这个函数在哪里定义？它做什么？

**标准答案**：`core/navigation/src/main/kotlin/dev/veneranative/core/navigation/SourceSwitchNavigation.kt:38`

### B2
**问题**：换源候选页的 ViewModel 是哪个文件？

**标准答案**：`feature/search/src/main/kotlin/dev/veneranative/feature/search/SourceSwitchViewModel.kt:34`

### B3
**问题**：聚合搜索（搜每个源）的入口函数是哪个？在哪个文件？

**标准答案**：`feature/search/src/main/kotlin/dev/veneranative/feature/search/AggregateSearch.kt:31` 的 `searchEverySource`

### B4
**问题**：阅读器底部状态蒙层的 composable 在哪定义？在哪个调用点使用？

**标准答案**：`feature/reader/src/main/kotlin/dev/veneranative/feature/reader/ReaderScreen.kt:596` 定义 `ReaderStatusScrim`，`:469` 调用

### B5
**问题**：源列表的拖拽重排纯函数 `reorderedSourceIds` 在哪个文件？测试在哪？

**标准答案**：`feature/sources/src/main/kotlin/dev/veneranative/feature/sources/SourcesScreen.kt`；测试 `feature/sources/src/test/kotlin/dev/veneranative/feature/sources/SourceReorderTest.kt`

### B6
**问题**：应用版本号（versionCode/versionName）在哪个文件配置？

**标准答案**：`build-logic/src/main/kotlin/AndroidConfiguration.kt`

### B7
**问题**：Release 构建的证书指纹固定值在哪个文件？

**标准答案**：`signing/release-cert.sha256`

### B8
**问题**：源列表"重排"的 ViewModel 乐观更新逻辑在哪个文件？

**标准答案**：`feature/sources/src/main/kotlin/dev/veneranative/feature/sources/SourcesViewModel.kt`

### B9
**问题**：章节引用身份（chapter reference identity）的决策记录在哪个 ADR？

**标准答案**：`docs/adr/0011-chapter-reference-identity.md`

### B10
**问题**：从发布流程看，正式 Release APK 用什么命令构建？恢复签名密钥的脚本在哪个文件？

**标准答案**：`./gradlew --no-configuration-cache :app:assembleRelease`；脚本 `tools/restore-signing-vault.py`

---

## 题目设计说明

- A 类考"AI 能否不翻遍文档就说出项目约定"——这是构建 Wiki 要改善的。
- B 类考"AI 能否快速定位符号"——这是代码图谱/repo-map 要改善的。
- 每题的标准答案都来自仓库真实内容，可用 grep 验证，避免主观判卷。
- 若改造后某题答案发生变化，需同步更新本题集并**标注版本升级**，旧版本数据保留，不覆盖。
