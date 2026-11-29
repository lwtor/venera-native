# Venera Native 项目 AI 知识库方案调研与选型报告

- 调研日期：2026-11-29
- 调研范围：截至 2026 年 11 月主流、可用的"给代码项目做 AI 知识库"方案
- 分析对象：`venera-native`（Android Native / Kotlin / Compose / 34 个 Gradle 模块）
- 报告性质：选型分析，不含代码改动
- 配套评测：[`docs/eval/`](eval/README.md) —— 把"是否有效"变成可复算的数字，含 20 道固定题目与记分卡
- 实施说明：[`docs/ai-knowledge-base-implementation.md`](ai-knowledge-base-implementation.md) —— 每个改动点改哪里/改成什么/怎么验，照着做照着验

---

## 0. 结论先行

| 方案类别 | 对本项目判定 | 一句话理由 |
|---|---|---|
| 仓库内指令文件（AGENTS.md 等） | ✅ 立即做（已有，需瘦化+分层） | 零成本、全工具通用，是唯一"每轮都生效"的层 |
| LLM Wiki（编译式 Markdown 页面） | ✅ 核心补齐项 | 项目已有大量高质量原始素材，缺的正是"编译层" |
| 上下文工程实践（Rules/Skills/MCP 分工） | ✅ 做（方法论，配套上面两项） | 决定什么常驻、什么按需，直接解决注意力稀释 |
| 代码图谱 / Repo Map | ✅ 分阶段做（先轻量后重量） | 直接命中"全局扫描代码"痛点；重方案对本仓规模过度工程 |
| 自动生成代码 Wiki（DeepWiki 类） | ⚠️ 可试，不作主力 | 仓库是 public 可白嫖，但托管在外部、Agent 接入弱 |
| Agent 记忆层 MCP（Mem0/Cognee 等） | ❌ 暂不做 | 解决的是跨会话个性化/时序事实，与本项目需求错配，且和 Wiki 重复 |
| 通用向量 RAG 平台（Dify/RAGFlow 等） | ❌ 不建议 | 407 文件单语言单维护者，向量切块破坏代码语义，基础设施与停更风险不成比例 |

**推荐组合**：薄 `AGENTS.md` 入口 + `wiki/` 编译层 + 轻量代码索引 + 分模块 `AGENTS.md`，即"**LLM Wiki 为主、代码图谱补检索、指令文件做路由**"。不引入向量库和记忆服务。

---

## 1. 判定基准：项目实况与痛点拆解

### 1.1 项目画像（实测数据）

| 维度 | 实测值 | 选型含义 |
|---|---|---|
| 模块数 | 34 个（`app` / `core:8` / `data:9` / `feature:9` / `source:4` + build-logic） | 中等规模，模块边界是天然的知识分区 |
| Kotlin 文件 | 407 个 | **单语言、小仓库**，不是 monorepo 级别 |
| 核心文档 | `AGENTS.md` 219 行、`STATUS.md` 484 行、`ARCHITECTURE.md` 346 行（合计 1100+ 行） | 原始素材充足，甚至过载 |
| 决策记录 | 21 篇 ADR（`docs/adr/`） | 已经是 LLM Wiki 的天然种子 |
| 工作日志 | `.workbuddy/memory/` 10 份 | 现成的"变更流"，可作为 Wiki 编译输入 |
| 其他文档 | `PROJECT_PLAN.md`、4 篇 review、`release.md`、`dependency-licenses.md` | 覆盖完整，缺少的是统一索引和主题化聚合 |
| 版本节奏 | 一晚可迭代 4 个版本（2.9.1→2.9.4） | **知识腐化极快**，任何需长期索引的方案都面临同步压力 |
| 使用者 | 单人开发者 | 无需多人协同、RBAC、团队记忆共享 |

### 1.2 两类痛点必须分开治

用户在需求里描述了两类问题，它们**不是同一类**，不能用一套方案解决：

**痛点 A：无法理解需求 / 意图**
表现：AI 不知道项目约定、架构边界、历史决策，反复问同样的背景，或给出违背硬约束的改法。
根因：项目私有知识没有以"AI 能精准命中"的形态存在；`AGENTS.md` 219 行 + `STATUS.md` 484 行堆在上下文里，关键约束被淹没。
对应解法：**指令文件瘦身 + LLM Wiki 编译层**（写入时整理，查询时直接读结论）。

**痛点 B：需要全局扫描代码**
表现：AI 为了找一个符号的定义和所有引用，反复 grep、通读整个模块。
根因：没有符号索引 / 调用关系图。
对应解法：**代码图谱 / Repo Map / LSP**（结构化检索），Wiki 和向量 RAG 都治不了这个。

**关键判断**：只做 Wiki 不解决 B，只做代码索引不解决 A。必须两条线并行。

### 1.3 选型约束

1. **单人、单机、无 Docker 依赖偏好** —— 排除需要常驻数据库服务的重方案。
2. **知识更新极快** —— 排除"索引一次用很久"但重建成本高、且无法感知变更的方案。
3. **代码是关系密集型数据** —— 函数调用、继承、模块依赖，纯向量相似度天然错配。
4. **工具链现状**：WorkBuddy 为工作平台，AGENTS.md 已被读取；不假设接入 Claude Code / Cursor 之外的生态。
5. **许可证**：MIT / Apache-2.0 友好；AGPL / GPL 引入需谨慎。

---

## 2. 方案全景：逐方案详细分析

### 2.1 仓库内指令文件（AGENTS.md / CLAUDE.md / Cursor Rules）

**原理**
在仓库根目录放一个 Markdown 文件，Agent 每次会话开始自动加载为常驻指令。这是"每个 token 都付费"的层，只放稳定、全局、硬约束。

**2026 年生态现状**
- `AGENTS.md` 已成为事实标准：Codex、Cursor、Windsurf、GitHub Copilot CLI、Amp 等均读取；Claude Code 从 v2.1.277 起，在没有 `CLAUDE.md` 时也会读 `AGENTS.md`。
- Claude Code 主文件仍是 `CLAUDE.md`；共享单一事实源的做法是：`AGENTS.md` 写规则，`CLAUDE.md` 里放一行 `@AGENTS.md` 导入。
- Cursor 用 `.cursor/rules/*.mdc`（frontmatter 支持 `description` / `alwaysApply` / `globs`），旧的单文件 `.cursorrules` 已废弃。
- Windsurf 用 `.windsurf/rules/*.md`。
- 分层加载：Codex 从根到当前目录拼接所有 `AGENTS.md`，默认上限 32 KiB；Claude Code 建议单文件 **200 行以内**。

**优点**
- 零基础设施、零维护成本、随 Git 走。
- 所有工具通用，一份文件喂多个 Agent。
- 支持子目录作用域（monorepo 里给某个模块单独写规则）。

**局限**
- 容量硬约束：每行都在每次请求里付费。超过 2000 token 后 Agent 成功率下降，注意力被稀释。
- 只能放"恒定为真"的内容：构建命令、目录边界、命名、禁止事项。多步骤流程（如 release）放这里会长期占用上下文。
- 静态文件，腐化风险和代码变更同步；只有"上次提交时的新鲜度"。

**对本项目判定：✅ 立即做，但要"瘦化 + 分层"**

现状 `AGENTS.md` 219 行，已经略超建议上限，且包含 release 流程、定义完成标准等长程序。具体建议：

| 内容类型 | 现在位置 | 建议去处 |
|---|---|---|
| 架构硬约束、依赖方向、安全约定 | AGENTS.md | **保留**（这是 AI 猜不到的项目私有知识） |
| 构建与验证命令 | AGENTS.md | 保留，但压成一张表 |
| 多步骤 release 流程 | AGENTS.md 第 7 节 | 迁到 `skills/` 按需加载 |
| 完成任务后的文档协议 | AGENTS.md 第 8 节 | 迁到 `skills/`，入口留一行指针 |
| 历史进度、任务状态 | STATUS.md | 不在 AGENTS.md 复述，只留指针 |
| 模块专属约束 | 无 | 新增 `feature/*/AGENTS.md` 等子目录文件，按需加载 |

**验收标准**：根 `AGENTS.md` 压到 120–150 行；一个 Agent 只读它能正确回答"模块依赖规则是什么""能不能新增 Java 代码""改完怎么验证"三类问题。

---

### 2.2 LLM Wiki（编译式知识页）

**原理**
三层结构：
- `raw/` —— 不可变的原始资料（文章、论文、日志、规格），LLM 只读不改，作为事实来源；
- `wiki/` —— LLM 生成并持续维护的互相链接的 Markdown 页面（摘要页、实体页、概念页、比较与综合结论）；
- `schema` —— 目录、命名、引用和工作流约定，告诉 Agent 新资料进来后该更新哪些页面。

三种操作：
- **ingest**：读新来源 → 合并要点到已有页 → 补交叉链接 → 记一条变更日志；
- **query**：先从索引/搜索找到相关页 → 读页回答 → 有价值的问答确认后写回；
- **lint**：定期找矛盾、过期说法、孤立页、缺失链接（这是启发式提示，不是确定性校验）。

Karpathy 的比喻：Obsidian 是 IDE，LLM 是程序员，Wiki 是代码库。

**2026 年实现成熟度**：**仍处早期，多为开源原型**。DataCamp 明确指出与 RAG 的成熟度差距很大。代表实现：

| 实现 | 形态 | 许可/成本 | 关键特征 |
|---|---|---|---|
| Karpathy 原始 gist | 模式说明 + 提示词 | 免费 | 所有实践的起点，交 Agent 自行搭 |
| `karpathy-llm-wiki` | Agent Skill（MIT） | 免费 | Ingest/Query/Lint 三件套；作者自述生产库 94 篇 wiki / 99 份来源 / 7 天 87 条日志 |
| LLMWiki (llmwiki.app) | 完整产品 | 开源 | Next.js + FastAPI + Supabase(PGroonga) + S3；MCP Server 暴露 `guide`/`search`/`read`/`write`/`delete` 五工具 |
| 本地优先 + Obsidian | 纯文件 | 免费 | 来源不出本机，每页可 diff，最大控制权 |

**优点**
- **知识有复利**：综合结论只算一次，之后反复复用；RAG 每次查询都要重新推导跨文档关系。
- 可审计：页面可读、可改、可 git diff，错误能被发现；向量切块是黑盒。
- 无基础设施：文件系统 + Git 足够。
- 解决"跨十份资料比较出结论"这类 RAG 弱项。

**局限（必须正视）**
- **Schema 过复杂会卡死**：有实践者第一版写了 2000 字规则，Agent 处理第一个来源就跑了 40 分钟没完；精简到 300 字、三条核心规则才跑通。Schema 是方向，不是枷锁。
- **错误会被固化**：写入时合成一旦写错，后续所有查询都读到错的知识。需要 lint 和人工复核机制。
- **"存链接"≠"编译"**：未经推理的只是文本，必须用自然语言写清"这是什么、解决什么、和我什么工作相关"。
- 规模上限：维护良好的索引在约 100 来源 / 数百页面时仍有效；再增长需要引入真搜索（BM25 / qmd）。
- 整个领域截至 2026-07 未臻完善，多数项目是原型。

**对本项目判定：✅ 核心补齐项，但必须是"极简 schema + 渐进填充"**

适配理由非常强：
- 本项目**不缺原始素材**：21 篇 ADR、`STATUS.md` 484 行、10 份工作日志、4 篇 review，全是高质量编译输入。
- 缺的正是**主题化聚合**：现在知识按"时间/任务"组织（U-01…U-35），AI 问"换源流程现在是什么设计"要翻十几个任务条目。Wiki 按"主题"组织（换源/拖拽/阅读器/发布），一页给全。
- 项目规模（407 文件、21 ADR）正好落在 Wiki 的甜点区，远低于需要真检索的阈值。
- 已有 `.workbuddy/memory/` 是天然变更流，可作为 ingest 输入。

**建议结构**（放在 `docs/wiki/`，与现有 docs 并存不冲突）：

```
docs/wiki/
├── index.md          # 主题索引，每条一行：主题 → 页面 → 最后更新
├── log.md            # 追加式变更日志：日期 / 操作 / 影响页
├── topics/
│   ├── source-switch.md      # 换源流程：路由、返回链、按钮语义
│   ├── source-reorder.md     # 拖拽排序：三次踩坑与最终模型
│   ├── reader-overlay.md     # 阅读器蒙层与热区
│   ├── release-process.md    # 签名、版本、tag、Release
│   └── mvi-pattern.md        # UiState/UiAction/ViewModel 模板
└── raw/              # 可选：不可变原始资料快照
```

**验收标准**：问"换源确认后返回哪里""拖拽为什么不能用累积位移""发布要跑哪些验证"三个问题，Agent 只读 `index.md` + 对应一页就能答对，无需通读 `STATUS.md`。

---

### 2.3 通用向量 RAG 平台（Dify / RAGFlow / MaxKB / AnythingLLM 等）

**原理**
文档切片 → embedding → 向量库 → 查询时相似度召回 → 拼进 prompt。知识以原始切片形态存在，合成发生在查询时。

**2026 年生态现状（实测横评数据）**

| 平台 | Star | 许可 | 默认容器 | 默认向量库 | 维护状态 |
|---|---|---|---|---|---|
| Dify | 156k | 改版 Apache-2.0 | 16 | Weaviate | 极活跃 |
| RAGFlow | 91k | Apache-2.0 | 5 | ES | 极活跃（3000+ open issues） |
| AnythingLLM | 66k | MIT | 1 | LanceDB | 活跃 |
| LightRAG | 40k | MIT | — | — | 高度活跃 |
| Onyx | 32k | MIT + ee | 4 | OpenSearch | 高度活跃 |
| FastGPT | 30k | 改版 Apache-2.0 | 多 | PgVector | 活跃 |
| WeKnora | 27k | MIT | 5 | ParadeDB | 活跃 |
| MaxKB | 23k | GPL-3.0 | 1 | pgvector | 活跃 |
| Open WebUI | 152k | BSD-3 + 50 人品牌条款 | 1–2 | ChromaDB | 高度活跃 |
| Langchain-Chatchat | 39k | Apache-2.0 | — | — | **停更 + 漏洞无补丁** |
| QAnything | 14k | AGPL-3.0 | — | — | **停更** |
| R2R | 8k | MIT | — | — | **实质停更，安全 issue 未修** |
| Khoj | 37k | AGPL-3.0 | — | — | 降速，云版关停 |

框架层：LangChain（100k+，生态最大）、LlamaIndex（38k，数据为中心）、Haystack（18k，生产级）、LightRAG（39k，图结构）、RAGAS（评估）。

**优点**
- 生态成熟、部署方案多、文档丰富。
- 适合大规模、低价值密度语料的宽泛召回。
- 部分平台带 OCR、表格解析、RBAC、MCP 支持。

**局限（对代码场景尤其致命）**
- **按 token 切块会把函数切成语法残骸**，向量检索看不到调用关系。符号溯源准确率实测：向量 RAG 约 42%，AST 图约 98.5%；调用方覆盖率 35% vs 100%。
- 检索有延迟，且无法区分"当前有效"和"已过期"的知识。
- 基础设施重：Dify 默认 16 容器，最低 2C/4GiB；RAGFlow 5 容器 4C/8GB。
- **停更与许可证陷阱**：多个明星项目已停更；MaxKB 是 GPL-3.0，Khoj/QAnything 是 AGPL-3.0，Dify/FastGPT 是改版 Apache，Open WebUI 有 50 人品牌条款。
- 对单人 407 文件的仓库，投入产出比极差。

**对本项目判定：❌ 不建议引入**

理由链：
1. 语料规模太小（407 Kotlin 文件），向量索引的优势发挥不出来；
2. 知识密度极高（ADR、架构文档都是高价值结论），Wiki 的可审计性远比向量召回重要；
3. 代码语义检索有更精准的替代品（LSP / 代码图谱），向量在这里是错配；
4. 引入 Docker + 向量库 + embedding 管线，与"单机单人快速迭代"的工作方式冲突；
5. 版本一晚四更，索引重建与腐化治理会成为持续负担。

**例外**：如果未来要把整个项目（含历史版本、issue、外部文档）做成团队级检索服务，再重新评估 RAGFlow 或 WeKnora。当前不进入。

---

### 2.4 代码图谱 / 符号索引 / Repo Map

**原理**
树形解析（tree-sitter AST）或 LSP 提取符号与引用关系 → 建索引/图 → Agent 通过工具查询"定义在哪、谁调用、改这里影响谁"。这是解决痛点 B 的唯一正解。

**四层互补架构（业界共识）**

```
Layer 4  Agentic Orchestration   Agent 自主决定检索策略
Layer 3a Text Search             GREP 精确匹配
Layer 3b Semantic Search         RAG / BM25 语义召回
Layer 2  Knowledge Graph         代码图：关系与影响范围
Layer 1  Structural Parsing      tree-sitter / LSP / LSIF
```

**代表方案详细对比**

| 方案 | 底层 | 查询方式 | 基础设施 | 最适合 | 对本仓判定 |
|---|---|---|---|---|---|
| **Aider Repo Map** | tree-sitter + PageRank | 直接塞进 prompt | 零，随请求重建 | "仓库有哪些关键结构" | ✅ 可立刻手工模拟 |
| **LSP** | 语言服务器 | definition/references/symbols | 需语言服务器 | "这个符号在哪、谁引用" | ✅ 编辑器已有 |
| **Serena** | LSP/IDE 语义 + MCP | Agent 工具调用 | 无图数据库，40+ 语言，v1.7.0 | 围绕符号读改重构 | ⭐ 首选深入方案 |
| **CodeGraph** | tree-sitter + SQLite FTS5 | MCP search/context/callers/callees/impact | 轻量本地 | "改这里影响谁" | ⭐ 轻量图首选 |
| **Code-Graph-RAG** | tree-sitter + Memgraph + Qdrant + UniXcoder | Cypher 图查询 + 语义检索 | Docker 双库，重 | 多语言 monorepo 深度结构查询 | ❌ 本仓过度工程 |
| **GitNexus** | 代码图谱 + Graph RAG | MCP + Web UI | 中 | 人与 Agent 共享理解 | ⚠️ 观察 |
| **Sourcegraph / Cursor** | Merkle 树 + embedding / 专用索引 | 平台内召回 | 企业平台 | 大规模跨仓库 | ❌ 单人不适用 |
| **Claude Code 纯 GREP** | ripgrep + glob + Agent Search | 无索引，自主搜索 | 零 | 中小项目、偏好简洁 | ✅ 现状可用 |

**关键洞察**：这些不是替代关系而是分层关系。Repo Map 给全局轮廓，语义搜索找模糊区域，LSP/Serena 精确跳符号，CodeGraph 追关系和影响。

**对本项目判定：✅ 分阶段做，先轻后重**

- **阶段 1（零成本）**：手工维护一份 `docs/wiki/repo-map.md` —— 34 个模块逐行写"职责 / 关键类 / 对外契约 / 依赖谁"。这正是 Aider repo map 的手工版，对 34 模块完全够用。
- **阶段 2（低成本）**：接入 Serena MCP（LSP 语义），让 Agent 能精确 `find_symbol` / `find_references`。**需先验证 Kotlin 语言服务器支持质量**——Serena 官方声明 40+ 语言，但 Kotlin 的具体表现必须实测，不能凭声明下结论。
- **阶段 3（仅在必要时）**：若跨模块影响分析频繁成为瓶颈，再试 CodeGraph（SQLite，轻量）。**明确不引入 Code-Graph-RAG**（Docker + Memgraph + Qdrant，单语言小仓库投入产出比很差）。

**验收标准**：问"改 `SourceSwitchNavigation.kt` 的 `sourceSwitchCommit` 会影响哪些页面"时，Agent 能通过索引直接列出调用方，而不是 grep 整个 `feature/` 目录。

---

### 2.5 自动生成代码 Wiki（DeepWiki / Google Code Wiki / CodeWiki 等）

**原理**
用 LLM 递归读仓库，自动生成架构文档、图表、问答入口。核心假设："唯一 100% 可信的文档是代码本身"，文档从代码生成并自动更新，从根上消灭文档过期。

**2026 年代表方案**

| 工具 | 背后 | 状态 | 关键特征 | 局限 |
|---|---|---|---|---|
| **DeepWiki** | Cognition (Devin) | 产品化 | 5 万+公开仓库预索引；架构图 + 源码链接；MCP 三工具 `read_wiki_structure`/`read_wiki_contents`/`ask_question`；`.devin/wiki.json` 配页面结构 | 闭源；私有仓库需 Devin 计费；免费 MCP 仅公开仓库；大仓有页数上限 |
| **Google Code Wiki** | Google | 公开预览 | Gemini 驱动，**代码变更自动重建**；架构图/类图/时序图 + 视频介绍 | 仅公开仓库；私有 CLI 扩展在 waitlist |
| **CodeWiki**（学术） | FSoft AI + 墨尔本大学 | ACL 2026 | 递归多 Agent + 分层分解 + Mermaid 图；CodeWikiBench 均分 68.79% vs DeepWiki 64.06% | 研究成果，Kotlin/C++ 类语言优势不明显 |
| **OpenDeepWiki / deepwiki-open** | 开源社区 | 活跃 | MCP Server + 管理台 + 定时增量更新 | 需自建 |
| **repowise** | 开源 | 活跃 | 本地建 wiki + 依赖图 + git 历史 + 10 个 MCP 工具；27 语言全 AST | AGPL-3.0；自己维护 |
| **CodeScene** | 商业 | 成熟 | git 历史行为分析、hotspot、知识分布；CodeHealth MCP | EUR 18/活跃作者/月 |
| **Swimm** | 商业 | 成熟 | 遗留系统（COBOL/mainframe）文档 | 按代码行数计价，场景错配 |

**优点**
- 零维护：代码变了文档自动重建（Google Code Wiki）。
- 新人 onboarding 极快，源码链接可回溯。
- 对公开仓库免费。

**局限**
- **产出是"给人读的概览"，不是"给 Agent 的精确知识"**： volum 可能压倒新人，大仓有截断。
- 自动生成的是**描述性知识**（"这个类做什么"），不是**决策性知识**（"为什么选这个方案、踩过什么坑"）——后者才是本项目 AI 反复出错的地方。
- 托管在外部，与本地工作流割裂；私有支持受限或收费。
- 语言偏差：CodeWiki 在 Python/TS 优势大，Kotlin/系统语言优势不明确。

**对本项目判定：⚠️ 可作为外部补充，不作主力**

`venera-native` 是公开仓库，可以**零成本试用 DeepWiki**做一次性 onboarding 和架构概览，验证它生成的页面是否比现有 `ARCHITECTURE.md` 更有价值。但：
- 它无法覆盖 ADR 里的决策理由、拖拽三次踩坑这类**隐性知识**——这正是用户痛点所在；
- 不进本地仓库、不随 Git 走、Agent 接入弱（仅公开仓库免费 MCP）。

**建议**：作为一次性对照实验，不纳入正式方案。

---

### 2.6 Agent 记忆层 MCP（Mem0 / Cognee / Basic Memory / Zep 等）

**原理**
通过 MCP 服务器暴露"记住/召回"工具，让 Agent 跨会话保存上下文。分为自动观察型（claude-mem、Cognee 插件）、Agent 主动型（Mem0、Basic Memory）、时序图型（Zep/Graphiti）、运行时内嵌型（Letta）。

**2026 年代表方案**

| 方案 | 存储 | 许可 | 部署 | 核心能力 |
|---|---|---|---|---|
| Basic Memory | 本地 Markdown + 语义链接 | AGPL-3.0 | 本地 stdio | 可 git 版本控制，Obsidian 兼容 |
| Mem0 | 托管/自托管 | Apache-2.0 | HTTP，OAuth 2.1 | 自动摘要去重、按用户/会话隔离、低价值记忆衰减；$19/月起 |
| Cognee | 知识图谱 + 向量 | Apache-2.0 | 本地/托管 | 本体感知实体关系，本地 GLiNER + embedding 免 API key |
| Zep / Graphiti | 双时序知识图 | Zep 专有 / Graphiti Apache-2.0 | 托管/自托管 | **事实会过期失效但保留历史**，适合"事实随时间变化" |
| claude-mem | 本地 worker + 观察模型 | — | Hooks | 自动旁听工具调用，会话末生成摘要 |
| Letta / LangMem / Supermemory / Hindsight / Membase | 各异 | 多为 Apache/MIT | 各异 | 长跑 Agent、LangGraph 库、托管 API 等细分 |

**优点**
- 解决"Agent 忘了上次被纠正过什么"。
- 时序图（Graphiti）能处理"事实变了"的场景。
- MCP 即插即用，多工具共享。

**局限**
- **问题域错配**：这些工具解决的是"跨会话个性化记忆 / 时序事实 / 用户画像"，不是"项目结构知识"。给代码项目用，等于拿用户画像系统当架构文档库。
- 与 LLM Wiki 功能重叠：Basic Memory 本身就是"Markdown 记忆"，和 Wiki 是同一件事的不同包装。
- 托管方案有成本、账号、数据外流问题；本地方案又回到文件系统。
- MCP 协议不定义"什么该记、谁是权威、何时过期"，这些仍需自己设计——即仍需 Wiki 的 schema。

**对本项目判定：❌ 暂不做**

- 项目已有 `.workbuddy/memory/`（10 份日志）承担"跨会话记忆"职能，且是 Git 可追踪的人类可读文件；
- 单人开发不需要多用户记忆隔离、个性化、RBAC；
- "某次会话的纠正"更有价值的归宿是写回 Wiki 对应主题页（如拖拽模型踩坑），而不是塞进一个黑盒记忆库；
- 引入 Mem0/Cognee 会形成"Wiki 一份、记忆库一份"的双源，反而制造不一致。

**例外**：如果未来做长期自主运行的 Agent（多日任务），Letta / Graphiti 这类时序记忆才值得评估。

---

### 2.7 上下文工程实践（Rules / Skills / MCP 分工）

**原理**
不是具体工具，而是决定"什么知识放在哪一层"的方法论。2026 年共识：

| 层 | 加载时机 | 放什么 | 成本 |
|---|---|---|---|
| Rules / AGENTS.md | 每会话常驻 | 硬约束、命令、边界、地图 | 每行每轮付费 |
| Skills / 子目录指令 | 按需加载 | 多步骤流程（release、review、lint） | 用时才付费 |
| MCP | 工具调用 | 活数据（代码符号、工单、文档） | 调用时付费 |
| 引用资料 | 显式读取 | 罕见但必要的细节 | 读取时付费 |

**关键原则**
- "超过 2000 token 反而降低 Agent 成功率"——注意力被淹没，关键约束被忽略。
- 通用规范（怎么写 Kotlin）别写，模型本来就会；只写它猜不到的。
- 长流程变成 Skill，不要塞进 Rules。
- 工具访问变成 MCP，不要写成文字说明。

**对本项目判定：✅ 做，作为 2.1 + 2.2 的配套方法论**

这是让前两项真正生效的关键：把 `AGENTS.md` 里 219 行按上表重新分层，就能在不丢失任何信息的前提下显著降低每轮 token 成本、提升关键约束命中率。

---

## 3. 逐方案适配性判定矩阵

| # | 方案 | 命中痛点 | 成熟度 | 基础设施 | 单人适配 | 更新成本 | 判定 |
|---|---|---|---|---|---|---|---|
| 1 | AGENTS.md 指令文件 | A | 高（事实标准） | 无 | ✅ | 低 | ✅ 立即做（瘦化+分层） |
| 2 | LLM Wiki | A | 早期（原型多） | 无 | ✅ | 中 | ✅ 核心补齐 |
| 3 | 上下文工程分层 | A | 高（共识） | 无 | ✅ | 低 | ✅ 配套做 |
| 4 | Aider Repo Map / 手工 repo-map | B | 高 | 无 | ✅ | 低 | ✅ 阶段 1 |
| 5 | Serena (LSP MCP) | B | 高（v1.7.0） | 语言服务器 | ✅ | 低 | ⭐ 阶段 2（需验证 Kotlin） |
| 6 | CodeGraph (SQLite) | B | 中 | 轻量本地 | ✅ | 中 | ⭐ 阶段 3 备选 |
| 7 | DeepWiki / Code Wiki | A(概览) | 产品化 | 托管 | ✅ | 自动 | ⚠️ 一次性试用 |
| 8 | Code-Graph-RAG | B | 中 | Docker 双库 | ❌ | 高 | ❌ 过度工程 |
| 9 | Sourcegraph / Cursor 平台 | B | 高 | 企业平台 | ❌ | — | ❌ 不适用 |
| 10 | Mem0 / Cognee / Zep | 跨会话记忆 | 高 | 托管/本地 | ❌ | 中高 | ❌ 错配+重复 |
| 11 | Dify / RAGFlow / MaxKB 等 | A(宽泛召回) | 高（部分停更） | 5–16 容器 | ❌ | 高 | ❌ 不建议 |
| 12 | LangChain / LlamaIndex 框架 | 自建 RAG | 高 | 代码集成 | ⚠️ | 高 | ❌ 当前不需要 |

---

## 4. 推荐组合架构

```
┌─────────────────────────────────────────────────┐
│ 根 AGENTS.md（120–150 行，薄入口）              │
│ 硬约束 + 命令表 + 指向 wiki/ 和 skills/ 的指针   │  ← 每轮常驻
└──────────────────┬──────────────────────────────┘
                   │ 按需
       ┌───────────┴───────────┐
       ▼                       ▼
┌─────────────────┐   ┌──────────────────────────┐
│ docs/wiki/      │   │ skills/                  │
│ index.md        │   │ release.md               │
│ topics/*.md     │   │ lint-wiki.md             │
│ log.md          │   │ review-checklist.md      │
│ repo-map.md     │   │                          │
│ （写入时编译）   │   │ （多步骤流程，用时加载） │
└─────────────────┘   └──────────────────────────┘
       │
       ▼ 工具调用
┌─────────────────────────────────────────────────┐
│ 代码索引层                                       │
│ 阶段1: repo-map.md（手工）                       │
│ 阶段2: Serena MCP（LSP 符号/引用）               │
│ 阶段3: CodeGraph（仅当影响分析成为瓶颈）         │
└─────────────────────────────────────────────────┘
```

**信息流**：`STATUS.md` / ADR / `.workbuddy/memory/` / 源码 →（ingest 编译）→ `wiki/topics/*.md` → Agent 按主题读取。原始素材保持不变，Wiki 是派生层。

---

## 5. 分阶段落地路线

### Phase 0：薄入口（半天，零风险）

1. 根 `AGENTS.md` 瘦到 120–150 行：保留架构硬约束、安全约定、命令表、指针；把第 7/8 节长流程迁到 `skills/`。
2. 建 `skills/` 目录，放 `release.md`（签名/tag/Release 流程）、`lint-wiki.md`（待建）。
3. **验收**：Agent 只读根 `AGENTS.md` 能正确回答三类硬约束问题。

### Phase 1：Wiki 骨架 + 首批主题页（1 天）

1. 建 `docs/wiki/` 结构：`index.md`、`log.md`、`topics/`。
2. **Schema 控制在 300 字以内**，只写三条规则：页面命名、必须带日期与状态、矛盾要标注不覆盖。
3. 从现有素材编译首批 5 页：换源流程、拖拽模型、阅读器蒙层、发布流程、MVI 模板。每页标注 `最后更新` 与 `置信度`（已验证 / 待确认）。
4. **验收**：三个高频问题（换源返回、拖拽踩坑、发布验证）只读 index + 一页即可答对。

### Phase 2：代码索引（1–2 天）

1. 手工生成 `docs/wiki/repo-map.md`：34 模块 × （职责 / 关键类 / 契约 / 依赖）。
2. 验证 Serena 对本仓 Kotlin 的 LSP 支持（定义跳转、引用查找、符号编辑）；通过则接入 MCP。
3. **验收**：跨模块影响分析问题能直接列调用方，不再全仓 grep。

### Phase 3：维护机制（持续）

1. 每次大任务完成后，把决策和踩坑回写对应 Wiki 页 + `log.md` 记一条（可做成 `skills/lint-wiki.md` 触发）。
2. 定期 lint：查矛盾、过期、孤立页、缺失交叉引用。
3. **可选对照实验**：用 DeepWiki 免费版生成一份公开仓库 wiki，与手工 `repo-map.md` 比较，决定是否值得纳入。

### 明确不做

- 不搭向量库、不引入 Dify/RAGFlow。
- 不引入 Mem0/Cognee 等记忆 MCP。
- 不上 Code-Graph-RAG 这类需要 Docker 双库的方案。

---

## 6. 风险与维护机制

| 风险 | 表现 | 缓解措施 |
|---|---|---|
| **知识腐化** | 版本一晚四更，Wiki 页面两周后过期 | 每页强制 `最后更新` 日期；任务完成时同步回写；lint 报过期 |
| **错误固化** | 编译写错，后续所有查询都读错 | 每页标 `置信度`；关键结论附原始 ADR 链接；lint 查矛盾；人工复核 |
| **Schema 过度设计** | 规则太多，Agent 卡死（实践中有 2000 字 schema 跑 40 分钟） | 300 字上限，三条核心规则；宁可少写不可写死 |
| **索引与代码漂移** | repo-map 与实际模块不符 | repo-map 纳入代码审查；模块增删时必须同步更新 |
| **双源不一致** | Wiki 和 STATUS.md / 记忆库各说各话 | 明确 `STATUS.md` 是进度唯一事实源，Wiki 是主题知识唯一事实源；互不重复，只互链 |
| **工具停更** | 依赖的 RAG/记忆项目停更（已有多例） | 优先选无基础设施的纯文件方案；外部工具只作可选增强，不作唯一入口 |
| **许可证风险** | AGPL/GPL 引入 | 首选 MIT/Apache-2.0；外部工具只在本地使用不分发 |

---

## 7. 调研来源与可信度说明

本报告基于 2026-11-29 的多轮公开检索，来源类型：

- **一手文档/规范**：Claude Code 记忆文档、Codex AGENTS.md 指南、各项目 README / LICENSE（经二手横评转述，落地前建议复核原文）。
- **实测横评**：14 个 RAG 平台实测（2026-09-19，GitHub API + compose 解析）、7 款记忆工具对比（2026-11-22）、17 款代码文档工具对比（2026-10-01）。
- **学术研究**：CodeWikiBench（ACL 2026，21 仓库 / 86K–1.4M LOC / 8 语言）。
- **实践博客**：Karpathy LLM Wiki 落地踩坑（schema 精简、编译≠存储）、Karpathy 原 gist 解读。

**可信度边界**：
- 部分来源为厂商自建对比（如Mem0 对比 Cognee、repowise 对比同类），其中对自家产品的评价需打折。
- Star 数、版本、许可条款变化快，选型落地前请核对各项目官方仓库与 LICENSE 原文。
- 本报告的"判定"部分是基于项目实测数据（34 模块 / 407 文件 / 单人 / 无 Docker）的推理，不是他人 benchmarks 的直接结论。

---

## 8. 能到什么效果、和现状的区别、怎么量化

### 8.1 效果：分三层看，别混为一谈

| 层 | 效果 | 可信度 |
|---|---|---|
| 静态层 | `AGENTS.md` 从 219 行降到 120–150 行；回答一个主题只读 1 页而非翻 8–10 个任务块 | 可直接测量，已存基线 |
| 行为层 | 目标：首次命中率、工具调用数、对话轮次有可复算的改善 | 需跑 A/B 才有数字 |
| 能力层 | "AI 更懂意图、少扫代码"的最终感受 | 是前两层的合成结果，不能单独当证据 |

### 8.2 和现有方式的区别

| 维度 | 现状 | 改造后 |
|---|---|---|
| 知识组织 | 按时间/任务流水账（`STATUS.md` U-01…U-35，39 个块） | 按主题聚合（`wiki/topics/*.md`），一页给全 |
| 每次读入 | 三份核心文档 95KB / 1049 行常驻或全文搜索 | 薄入口 + 按需读单页 |
| 长流程 | `AGENTS.md` 里常驻占 token | 迁到 `skills/` 用时加载 |
| 找符号 | grep 全仓 407 文件 | repo-map 定位 + LSP 精确跳 |
| 知识更新 | 改完代码，散落文档未必同步 | 任务完成时回写 Wiki 页 + log，强制同步 |

### 8.3 数据在哪里——三层来源

**第一层（现在就有）**：本仓库可直接 `wc -c` / `wc -l` 复算，基线已记录在 [`docs/eval/scorecard.md`](eval/scorecard.md) 第 1 节。

**第二层（要你跑出来）**：[`docs/eval/questions.md`](eval/questions.md) 的 20 道固定题 + 记分卡。改造前后各跑一次、填同一张表，提升百分比用公式算出来。这是**唯一能证明本项目有效的数据**，没有捷径。

**第三层（只能参考）**：业界基准（符号溯源 42%→98.5% 等）在记分卡第 3 节，用于设定合理预期区间，**不能当你的结果**。

**最硬的一句话**：如果做完不跑评测集，就没有"提升数据"——只有感觉。感觉不算数。

### 8.4 判定有效的三条门槛（同时满足才算）

1. 平均得分率提升 ≥ 15 个百分点；
2. 平均工具调用数下降 ≥ 30%；
3. 逐题无"读入变少但得分下降"的回退。

详见 [`docs/eval/scorecard.md`](eval/scorecard.md)。

---

## 9. 一句话总结

**LLM Wiki 管"记住结论"，代码图谱管"找得到代码"，指令文件管"每轮不忘规矩"。对 34 模块、单人、快速迭代的 `venera-native`，向量库和记忆 MCP 都是过度工程——先把 `AGENTS.md` 瘦身、把散落素材编译成主题 Wiki、再补一份模块速查表，就能解决大部分"AI 看不懂项目、找不到代码"的问题。效果不能靠感觉，用 `docs/eval/` 的 20 道题和记分卡跑出前后数字才算数。**
