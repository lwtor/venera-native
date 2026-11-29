# AI 知识库实施方案与验收标准

- 日期：2026-11-29
- 性质：可执行说明书（照着做 + 照着验），不是原理介绍
- 前置阅读：`docs/ai-knowledge-base-analysis.md`（为什么这么选）、`docs/eval/`（怎么量化）
- 适用范围：`venera-native`，34 模块 / 407 Kotlin 文件 / 单人维护

---

## 0. 怎么读这份文档

每个改动点统一用四段式描述：

1. **改哪里** —— 具体文件路径和章节/行号
2. **改成什么** —— 可直接落笔的内容或结构
3. **为什么** —— 对应哪个痛点、哪条调研结论
4. **怎么验** —— 验收动作 + 通过标准 + 数据落在哪

四个阶段严格串行：**Phase 0 → Phase 1 → Phase 2 → Phase 3**。评测（Phase E）横跨全程。

依赖关系图：

```text
Phase 0 薄入口 ──┐
                 ├──> Phase E 总评测（Baseline 必须先跑）
Phase 1 Wiki ────┤
Phase 2 代码索引 ┘
        │
        ▼
Phase 3 维护机制（长期）
```

**最重要的一条纪律**：`Baseline` 必须在任何改动之前跑完并存档。改动一旦开始，基线就再也拿不回来了。

---

## 1. 改动点总览

| 编号 | 阶段 | 改哪里 | 动作 | 类型 | 验收方式 |
|---|---|---|---|---|---|
| C0-1 | Phase 0 | `AGENTS.md`（219 行） | 瘦到 120–150 行，长流程迁出 | 修改 | 静态行数 + 3 问测试 |
| C0-2 | Phase 0 | 新建 `skills/*.md` | 承接迁出的长流程 | 新增 | 内容不丢失核对 |
| C0-3 | Phase 0 | 新建 `skills/README.md` | 技能索引 | 新增 | 指针可达 |
| C1-1 | Phase 1 | 新建 `docs/wiki/` 骨架 | index/log/topics/raw | 新增 | 结构存在 |
| C1-2 | Phase 1 | `docs/wiki/SCHEMA.md` | ≤300 字三条规则 | 新增 | 字数校验 |
| C1-3 | Phase 1 | `docs/wiki/topics/*.md` ×5 | 编译首批主题页 | 新增 | 逐页自检 + 3 问测试 |
| C1-4 | Phase 1 | `docs/STATUS.md`（484 行） | **不动正文**，仅顶部加指针 | 修改 | diff 只 1 处 |
| C2-1 | Phase 2 | 新建 `docs/wiki/repo-map.md` | 34 模块速查表 | 新增 | B 类题命中率 |
| C2-2 | Phase 2 | MCP 配置（Serena） | 验证 Kotlin LSP | 配置 | 3 项 LSP 测试 |
| C2-3 | Phase 2 | — | 条件性引入 CodeGraph | 可选 | 触发条件判定 |
| C3-1 | Phase 3 | `skills/workflow.md` | 加"回写 Wiki"步骤 | 修改 | 任务后 diff 检查 |
| C3-2 | Phase 3 | 新建 `skills/lint-wiki.md` | Wiki 健康检查 | 新增 | 巡检报告 |
| C3-3 | Phase 3 | — | DeepWiki 对照实验 | 可选 | 一次性对比 |
| CE-1 | Phase E | `docs/eval/scorecard.md` | 填 Baseline / After | 修改 | 三条门槛判定 |

---

## 2. 实施前准备（不可跳过）

### 2.1 冻结题目集

**改哪里**：`docs/eval/questions.md`（已创建，v1 / 20 题）
**做什么**：确认这 20 题不再改动。任何改动都必须升版本并保留旧文件。
**为什么**：题目变了，前后两轮就不可比，所有数字作废。
**怎么验**：`git log -- docs/eval/questions.md` 确认已提交且之后无改动。

### 2.2 跑 Baseline 并存档

**改哪里**：`docs/eval/scorecard.md` 第 2 节"结果记录表"左列
**做什么**：

1. 用当前未改造的仓库，逐题跑 20 道题（规则见 `docs/eval/README.md`）
2. 每题开全新会话，统一前缀 prompt
3. 填 `Baseline` 列：得分、首次命中、轮次、工具调用数、读入文件
4. 记录模型版本、运行日期、题目集版本

**为什么**：这是唯一一次能拿到"改造前"数据的机会。
**怎么验**：记分卡左列无空值；20 题全有记录。
**数据落点**：`docs/eval/scorecard.md` 第 2 节表格左列

### 2.3 静态基线存档

**改哪里**：`docs/eval/scorecard.md` 第 1 节（已完成）
**做什么**：复算并确认以下基线值

```bash
cd /Users/lwtor/android/mine/venera-native
wc -c AGENTS.md docs/STATUS.md docs/ARCHITECTURE.md
wc -l AGENTS.md docs/STATUS.md docs/ARCHITECTURE.md
grep -c "^## " docs/STATUS.md
ls docs/adr/*.md | wc -l
```

**通过标准**：与记分卡记录一致（95,406 B / 1,049 行 / 39 块 / 20 ADR）。

---

## 3. Phase 0 — 薄入口（预计半天）

### C0-1 `AGENTS.md` 瘦身

**改哪里**：`/AGENTS.md`，219 行

**改成什么**：逐节处理如下

| 原章节 | 行号 | 处理 | 目标行数 |
|---|---|---|---|
| 1 接管顺序 | 5–25 | 保留，但把"必读 4 份文档"改成"必读 AGENTS.md + wiki/index.md" | ~12 |
| 2 项目身份 | 27–37 | 原样保留 | 11 |
| 3 开始任务前 | 39–48 | 原样保留 | 10 |
| 4 架构硬约束 | 50–62 | **原样保留**（最高价值，AI 猜不到） | 13 |
| 5 Kotlin/MVI 约定 | 64–74 | 原样保留 | 11 |
| 6 漫画源安全 | 76–84 | 原样保留 | 9 |
| 7 构建与验证 | 86–131 | **压缩**：只留命令表 + "默认只编译、关键节点才全测"两句；Debug 签名细节、真机保留流程迁到 `skills/build-and-verify.md` | ~12 |
| 8.0 版本协议 | 135–140 | 压缩成 2 行 | 2 |
| 8.1 文档协议 | 142–153 | 迁出到 `skills/workflow.md`，留 1 行指针 | 1 |
| 8.2 提交协议 | 155–188 | 迁出到 `skills/workflow.md`，留 1 行指针 | 1 |
| 9 DoD | 199–209 | 压缩成 4 行清单 | 4 |
| 10 禁止事项 | 211–219 | 原样保留 | 9 |
| **合计** | | | **~120** |

**为什么**：调研结论——上下文超过 2000 token 后 Agent 成功率下降；每行都在每轮付费。第 7、8 节共 112 行是低频流程，不该常驻。

**怎么验**：
- `wc -l AGENTS.md` 落在 120–150 ✅
- 三个问题测试（只读 AGENTS.md）：模块依赖规则？能否新增 Java？改完如何验证？全部答对 ✅
- `git diff AGENTS.md` 确认第 4/5/6/10 节**一字未改** ✅

### C0-2 新建 `skills/` 承接长流程

**改哪里**：新建 `/skills/`（若用 WorkBuddy，改为 `.workbuddy/skills/`；二选一，全项目统一）

**改成什么**：

`skills/build-and-verify.md` —— 从 AGENTS.md 第 7 节原样迁入：
- JDK 17 要求
- 默认编译命令（Win/Unix）
- Debug 签名密钥约定（4 条）
- 关键节点完整验证的 5 个触发条件
- 用户真机安装保留全流程（那段 131 行的长段落原样保留）
- 提交前最低检查

`skills/workflow.md` —— 从 AGENTS.md 第 8.1/8.2 节原样迁入：
- 文档协议 4 条
- 提交协议 7 条（含 Conventional Commits、剔除清单、推送规则）
- 状态标记 TODO/IN_PROGRESS/BLOCKED/DONE

**为什么**：这些内容正确且必要，只是不需要每轮都看见。"迁出"不等于"删除"，一字不能丢。

**怎么验**：
- 内容不丢失核对：`git show HEAD:AGENTS.md | sed -n '86,188p'` 与迁入文件逐段对照，无遗漏 ✅
- AGENTS.md 第 7/8 节有明确指针指向这两个文件 ✅

### C0-3 建立技能索引

**改哪里**：新建 `skills/README.md`
**改成什么**：一行一个技能，格式 `- [技能名](file.md) — 什么时候用`
**验收**：从 AGENTS.md 的指针出发，两步内能到达任一技能文件 ✅

---

## 4. Phase 1 — Wiki 编译层（预计 1 天）

### C1-1 目录骨架

**改哪里**：新建 `docs/wiki/`

```text
docs/wiki/
├── SCHEMA.md
├── index.md
├── log.md
├── topics/
│   ├── source-switch.md
│   ├── source-reorder.md
│   ├── reader-overlay.md
│   ├── release-process.md
│   └── mvi-pattern.md
└── raw/            # 可选：不可变原始资料快照
```

### C1-2 SCHEMA（关键，必须极简）

**改哪里**：`docs/wiki/SCHEMA.md`
**改成什么**（≤300 字，只三条规则）：

```markdown
# Wiki 规则
1. 命名：topics/<主题>.md，主题名用小写连字符。
2. 每页顶部写：最后更新 YYYY-MM-DD、状态（已验证/待确认）、来源（指向 STATUS/ADR/源码）。
3. 发现矛盾时标注"待确认：X 与 Y 冲突"，不要静默覆盖旧结论。
```

**为什么**：调研中的真实踩坑——2000 字 schema 让 Agent 跑 40 分钟卡死，300 字三条规则才跑通。Schema 是方向不是枷锁。
**怎么验**：`wc -m docs/wiki/SCHEMA.md` ≤ 300 ✅

### C1-3首批 5 个主题页

**改哪里**：`docs/wiki/topics/` 下 5 个文件

每页统一模板：

```markdown
# <主题名>

- 最后更新：2026-11-29
- 状态：已验证
- 来源：docs/STATUS.md U-xx；<源码路径>

## 现状（现在是什么设计）
<3–8 行，写结论不写过程>

## 为什么这样设计
<踩过的坑、被否掉的方案，这是 Wiki 最值钱的部分>

## 关键位置
| 关心什么 | 去哪个文件 |
|---|---|
| <问题> | `<路径>` |

## 待确认
<矛盾或过期点，没有就写"无">
```

五页各自的内容来源：

| 页面 | 素材来源 | 必须写进去的结论 |
|---|---|---|
| `source-switch.md` | STATUS U-20~U-25、`SourceSwitchNavigation.kt` | 确认后折链回原始详情；候选页只确认不收藏；滚动位置保留 |
| `source-reorder.md` | STATUS U-30~U-35 | 累积位移+补偿跨帧→上跳；pointerInput 在 graphicsLayer 内层→坐标污染；最终松手一次提交 |
| `reader-overlay.md` | STATUS U-26/U-27、`ReaderScreen.kt` | 蒙层常驻；工具栏上移 scrimClearance；热区 90% |
| `release-process.md` | `docs/release.md` + AGENTS 8.0 | 版本公式；Release 签名在私有库；指纹固定；不发布需授权 |
| `mvi-pattern.md` | AGENTS 第 5 节 + ARCHITECTURE 第 7 节 | UiState/UiAction/VM；StateFlow；一次性事件可消费状态 |

**为什么**：这 5 个主题是近期反复返工、AI 反复答错的地方，价值密度最高。先做 5 页验证模式，不要一次铺 20 页。

**怎么验**：
- 每页 ≤ 80 行（`wc -l`）✅
- 每页三项元数据齐全 ✅
- 3 问测试：只读 `index.md` + 对应一页能答对（换源返回哪、拖拽为何不用累积位移、发布跑哪些验证）✅

### C1-4 STATUS.md 加指针（正文不动）

**改哪里**：`docs/STATUS.md` 第 1 行之前
**改成什么**：

```markdown
> 本文是按时间排列的执行流水账。查"某主题现在的设计与决策"请先看 [docs/wiki/index.md](wiki/index.md)；查"某任务当时的执行记录"继续往下读。
```

**为什么**：`STATUS.md` 是进度唯一事实源，不能删改；但必须让 Agent 先看到主题索引，否则还会从 39 个任务块里翻。

**怎么验**：`git diff docs/STATUS.md` 只显示新增 1 行，正文零改动 ✅

### C1-5 index.md 与 log.md

**改哪里**：`docs/wiki/index.md` / `log.md`

`index.md` 格式：

```markdown
# Wiki 索引
| 主题 | 一页结论 | 最后更新 | 状态 |
|---|---|---|---|
| [换源流程](topics/source-switch.md) | 确认后折链回原始详情 | 2026-11-29 | 已验证 |
| ... | | | |
```

`log.md` 格式（追加式）：

```markdown
## 2026-11-29
- ingest: STATUS U-20~25 → source-switch.md（新建）
- ingest: STATUS U-30~35 → source-reorder.md（新建）
```

**为什么**：index 是查询入口（Agent 只读它就知道去哪页），log 是变更追溯（回答"这个结论什么时候加的"）。
**怎么验**：index 中每个链接可达 ✅

---

## 5. Phase 2 — 代码索引（预计 1–2 天）

### C2-1 手工 repo-map

**改哪里**：新建 `docs/wiki/repo-map.md`
**改成什么**：34 个模块，每模块一行表格，从 `docs/ARCHITECTURE.md` 第 3 节（52–89 行）派生：

```markdown
| 模块 | 职责（一句话） | 关键类/入口 | 可依赖 | 别依赖谁 |
|---|---|---|---|---|
| :feature:sources | 来源管理、目录试搜、拖拽排序 | SourcesScreen / SourcesViewModel | core:model, data:source | 其他 feature |
| ... | | | | |
```

**为什么**：这是 Aider repo map 的手工版，零基础设施。34 模块规模下，一张表就能让 Agent 知道去哪个模块找，避免全仓 grep。
**怎么验**：
- 34 行齐全（对照 `settings.gradle.kts` 的 include 列表）✅
- B 类 10 题中至少 7 题能靠这张表定位到正确模块 ✅
**数据落点**：记分卡 B 类命中率

### C2-2 Serena MCP 验证（Kotlin 是未知数）

**改哪里**：MCP 客户端配置（当前会话环境），不改仓库文件
**做什么**：三项实测，全部通过才接入

| 测试 | 期望 | 不通过的处理 |
|---|---|---|
| `find_symbol("sourceSwitchCommit")` | 返回 `SourceSwitchNavigation.kt:38` | 降级为 repo-map + grep |
| `find_references("ReaderStatusScrim")` | 返回定义 + 调用点两处 | 同上 |
| 跨模块引用 `ChapterRef` | 列出 feature/core 的引用 | 同上 |

**为什么**：Serena 官方声明支持 40+ 语言，但 Kotlin 的实际表现必须实测，不能凭声明下结论。
**怎么验**：三项全绿才写进配置；任一项失败就记录到 `STATUS.md` 风险项，不强行接入 ✅

### C2-3 条件性引入 CodeGraph

**触发条件**（全部满足才做）：
- B 类题里"改这里影响谁"类问题仍频繁答不出；
- 已确认需要跨模块影响分析；
- 愿意接受 SQLite 本地索引的维护成本。

**明确不做**：Code-Graph-RAG（Docker + Memgraph + Qdrant）——单语言 407 文件投入产出比很差。
**验收**：若未触发，此阶段标记为"已评估、不实施"，并在 STATUS.md 记录理由 ✅

---

## 6. Phase 3 — 维护机制（长期）

### C3-1 任务完成时回写 Wiki

**改哪里**：`skills/workflow.md`，在"文档协议"里加一条：

```markdown
5. 若本次任务改变了某主题的设计/决策，更新 docs/wiki/topics/<主题>.md 的
   "现状/为什么"，改"最后更新"日期，并在 wiki/log.md 追加一行。
```

**为什么**：知识腐化是本项目的最大风险（一晚四版本）。不把回写写进流程，Wiki 两周就过期。
**怎么验**：抽样检查最近 3 个任务，看对应主题页的"最后更新"是否跟进 ✅

### C3-2 lint-wiki skill

**改哪里**：新建 `skills/lint-wiki.md`
**做什么**：定义巡检四项——矛盾、过期（>14 天未更新）、孤立页（无 index 链接）、缺失交叉引用。
**为什么**：Karpathy 模式的 lint 是启发式提示，不是确定性校验——skill 里要写明"只能提出问题，不能自动判定正确"。
**怎么验**：跑一次生成巡检报告，报告存 `docs/wiki/health/` ✅

### C3-3 DeepWiki 对照实验（可选）

**做什么**：用免费版生成公开仓库 wiki，与手工 `repo-map.md` 比较。
**判定**：只有当它给出手工版没有的、且正确的架构结论时才纳入；否则仅作一次性参考。
**验收**：对比结论写进 `STATUS.md`，无论采纳与否都留痕 ✅

---

## 7. Phase E — 总验收流程

### 7.1 运行前提（任一项不满足则结果无效）

- 同一题目集版本（v1）
- 同一模型、同一温度
- 同一提示词前缀
- 每题全新会话
- 独立判卷（不能让被评测模型自己判自己）

### 7.2 执行顺序

```text
1. 改动前：跑 Baseline → 填记分卡左列        ← 已完成准备，待执行
2. Phase 0 + 1 + 2 实施
3. 改动后：跑 After → 填记分卡右列
4. 复算静态指标 → 填记分卡第 1 节
5. 按三条门槛判定
6. 所有数字 + 日期 + 模型版本提交进 Git
```

### 7.3 三条判定门槛（同时满足才算有效）

| # | 门槛 | 公式 | 不满足的含义 |
|---|---|---|---|
| 1 | 平均得分率提升 ≥15pp | After% − Baseline% | 知识没变得更容易命中 |
| 2 | 平均工具调用下降 ≥30% | (Base−After)/Base | 没真正减少全局扫描 |
| 3 | 无"读入变少但得分下降"的题 | 逐题比较 | Wiki 漏了知识点，需补页 |

### 7.4 数据归档

**改哪里**：`docs/eval/scorecard.md`
**做什么**：填完的表 + 运行环境 + 日期一起 commit
**为什么**：数字不进 Git 就等于没产生——下次改造会失去对比基准。

---

## 8. 总验收矩阵

| 验收项 | 方法 | 通过标准 | 数据落点 |
|---|---|---|---|
| AGENTS.md 瘦身 | `wc -l` | 120–150 行 | scorecard §1 |
| 硬约束未丢失 | `git diff` 对照 | 第 4/5/6/10 节零改动 | commit diff |
| 长流程可查 | 从指针走查 | 2 步内到达 | — |
| Wiki schema 极简 | `wc -m SCHEMA.md` | ≤300 字 | — |
| 主题页体积 | `wc -l topics/*.md` | 每页 ≤80 行 | — |
| 主题问答 | 3 问测试 | 只读 index+1 页答对 | 记分卡 A 类 |
| repo-map 覆盖 | 对照 settings.gradle.kts | 34 模块齐全 | — |
| 代码定位 | B 类 10 题 | ≥7 题命中 | 记分卡 B 类 |
| Serena Kotlin | 3 项 LSP 测试 | 全绿才接入 | STATUS 风险项 |
| 首次命中率 | A/B 评测 | After−Base ≥15pp | scorecard §2 |
| 工具调用数 | A/B 评测 | 降幅 ≥30% | scorecard §2 |
| 无回退题 | 逐题比较 | 0 题回退 | scorecard §2 |
| 维护闭环 | 抽样 3 个任务 | Wiki 日期跟进 | STATUS |

---

## 9. 风险与回滚

| 步骤 | 风险 | 回滚方式 |
|---|---|---|
| C0-1 瘦身 | 误删硬约束 | `git checkout HEAD -- AGENTS.md`（已 commit） |
| C0-2 迁移 | 内容丢失 | 迁移前后逐段 diff，不丢就不回滚 |
| C1 Wiki | 编译写错被固化 | 每页标"状态/来源"，错页直接改；log 留痕 |
| C2 索引 | repo-map 与代码漂移 | 纳入代码审查；模块增删时同步 |
| C2 Serena | Kotlin 支持不佳 | 不接入，回退 repo-map + grep |
| Phase E | Baseline 没跑就改了 | **不可回滚**——所以 2.2 必须在最前面 |

---

## 10. 执行顺序速查

```text
[0] 冻结题目集 v1，不再改
[1] 跑 Baseline，填记分卡左列        ← 不可逆点，先做
[2] Phase 0：AGENTS.md 瘦身 + skills/ 承接
[3] Phase 1：wiki 骨架 + schema + 5 页 + STATUS 加指针
[4] Phase 2：repo-map + Serena 验证
[5] 跑 After，填记分卡右列
[6] 按三条门槛判定，不达标就补 Wiki 页
[7] 数字提交进 Git
[8] Phase 3：回写流程 + lint skill（长期）
```

**一句话**：先跑基线，再按 0→1→2 改，最后用同一份 20 题跑 After，三条门槛全过才算有效——所有步骤的判定标准都在 `docs/eval/scorecard.md`，所有改动点都在本文第 1 节总览表里。
