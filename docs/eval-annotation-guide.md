# 评测集标注规范（v1）

本文档规定评测集 `eval/questions-v1.jsonl` 的字段定义、标注口径、覆盖度要求、人工复核流程与指标口径，对应规格 V-01、V-04、V-09、V-10。

## 1. 文件与版本

- 文件路径：`eval/questions-v1.jsonl`，UTF-8，每行一个 JSON 对象。
- 版本化：`version` 字段固定为 `v1`；新增题目追加到文件末尾，不修改、不删除已发布题目。
- 需要变更题干或期望时，新建版本文件 `eval/questions-v2.jsonl` 并更新 `kb.eval.default-set-version`，保留 v1 作为回归基线。
- 题量：不少于 50 条，目标 120 条；当前 v1 共 93 条。

## 2. 字段定义

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | 题号，格式 `qNNN`，版本内唯一且稳定（跨版本不复用） |
| `version` | 是 | 评测集版本，如 `v1` |
| `query` | 是 | 用户自然语言问题，保持真实提问口吻，不照抄原文整句 |
| `expected_doc_ids` | 是 | 期望命中的源文件名列表（`samples/seed` 下的文件名），跨快照稳定 |
| `expected_snippet` | 是 | 期望命中 chunk 必须包含的原文片段（连续子串，去除空白后比对），跨快照稳定 |
| `category` | 是 | 查询类型：`KEYWORD` / `SEMANTIC` / `RELATIONAL` |
| `note` | 否 | 标注备注（口径说明、歧义说明等） |

### 2.1 稳定锚点（V-09）

- 期望命中一律以 `(expected_doc_ids, expected_snippet)` 为锚点，评估时解析到被测快照中对应 revision 的 chunk；同时给出 `expected_chunk_ids` 时仍优先按文档+片段锚点解析。
- `expected_chunk_ids` 仅用于记录标注时快照的解析结果，不参与判定；跨快照重建后同一道题仍可判定。
- `expected_snippet` 必须取自文档原文的连续片段，长度以 10–40 字为宜，足以唯一定位到 1 个 chunk，且不包含会被切块边界截断的长段落。
- 若同一事实在多份文档中出现（如错误码说明），在 `expected_doc_ids` 中列出全部来源文档。

## 3. 类型定义与标注口径

| 类型 | 定义 | 示例 |
|---|---|---|
| `KEYWORD` | 问题包含错误码、编号、日期、数值、专有名词等字面量，答案依赖精确匹配 | “错误码 INGEST_EMPTY_FILE 表示什么含义？” |
| `SEMANTIC` | 问题为自然语言描述，需要语义理解与同义改写才能命中 | “一线城市出差住宿费每晚限额是多少？” |
| `RELATIONAL` | 问题询问实体之间的关系、依赖、组成、因果或定义 | “订单服务依赖哪个服务？” |

标注规则：

1. 先判断问题的主要检索方式，再写 `category`；同时包含字面量与关系词时，以更依赖的路径为准。
2. `SEMANTIC` 题不得直接照抄原文句子，至少做一次同义改写或指代转换。
3. `RELATIONAL` 题必须指向 `graph_relations.md`、`graph_entities.md` 等图谱语料中的实体对，期望片段取包含关系表述的原文。
4. `expected_snippet` 与 `expected_doc_ids` 必须来自同一份（或同组）种子文档，禁止凭空编造期望。

## 4. 覆盖度要求

- 类型分布：`KEYWORD`、`SEMANTIC`、`RELATIONAL` 三类均不少于 15%，`RELATIONAL` 不少于 8 条。
- 文档覆盖：`samples/seed` 下每份业务文档至少 3 条题目（含表格类 `metrics.csv`、`sales.xlsx`、`kpi_monthly.xlsx`）。
- 特殊样本：至少 1 条 OCR 扫描件题（`scan_lowres.pdf`）、至少 1 条注入样本题（`injection.md`，用于验证注入不改变行为）、至少 1 条“证据不足”负样本（答案不在语料中，期望 `insufficientEvidence=true`）。

## 5. 人工复核抽样（V-04、V-10）

- 抽样比例由 `kb.eval.human-sample-ratio` 配置，默认 20%，且不少于 `kb.eval.human-sample-min`（默认 20 条）。
- 抽样在评测运行完成后从适用题目中随机抽取（每轮重新打乱），抽样名单写入报告 `generation.humanReviewSample`，避免固定题号偏差。
- 复核结论通过 `POST /api/eval/runs/{id}/review` 回写，支持 `questionId` + `verdict`（CORRECT/WRONG）或 `answerCorrect`、`citationCorrect` 与 `comment`；复核人 `human_reviewer` 取当前登录用户，服务端持久化 `human_answer_correct`、`human_citation_correct`、`human_reviewer`、`human_comment`、`human_reviewed_at`。
- 对比矩阵与答案正确率优先采用人工结论（`human_answer_correct` / `human_verdict`），缺失时才回退自动判定；报告 `comparison.humanReview` 给出已复核题数、人工答案正确率与人工引用正确率。
- 误报条数口径：自动判定正确但人工复核判定错误的条数；分母为自动判定正确的条数。报告中同时给出分子与分母。自动判定正确要求检索命中、非拒答、引用全部正确且忠实度达标。
- 无适用题目或适用题量低于 `kb.eval.gate.min-applicable-questions` 时，闸门 `passed=false` 并记录原因，skipped 不再视为通过。

## 6. 指标口径

| 指标 | 口径 |
|---|---|
| Recall@K | 期望 chunk 中被 Top-K 命中的比例（按题求平均），K 默认 10 |
| Hit Rate@K | Top-K 中至少命中 1 个期望 chunk 的题目占比 |
| MRR | 首个期望 chunk 命中名次倒数的平均值 |
| NDCG@K | 按期望 chunk 命中情况计算归一化折损累计增益 |
| 排序不佳 | 期望 chunk 出现在 Top-K 之外或命中名次靠后（`rankingPoorCases`） |
| 召回不足 | 期望 chunk 未出现在 Top-K 中（`recallDeficientCases`） |
| Faithfulness | 答案结论均可在引用证据中找到依据的题目占比 |
| 答案正确率 | 答案与期望片段语义一致的题目占比 |
| 引用准确率 | 引用 chunk 属于期望文档且包含期望片段的引用数 / 抽样引用总数 |

评测闸门阈值（`kb.eval.gate.*`）：Recall@K ≥ 0.80、Faithfulness ≥ 0.75、引用准确率 ≥ 0.85；任一未达标时快照置 `REJECTED`，发布接口返回 422 `EVAL_GATE_FAILED`。

## 7. 新增与校验流程

1. 阅读 `samples/seed` 对应文档，确定期望文档与原文片段。
2. 在 `eval/questions-v1.jsonl` 末尾追加一行 JSON，校验字段齐全且 `id` 不重复。
3. 运行统一评测入口：`scripts/eval.sh`（Linux/macOS）或 `scripts/eval.ps1`（Windows），生成 `docs/eval-report.md` 与 `docs/eval-run.json`。
4. 检查报告中 `recallDeficientCases` 与 `rankingPoorCases`，定位是标注问题还是检索问题：标注错误修正期望，检索问题走调优流程并重新评测对比基线。
