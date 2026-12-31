> **状态说明（上线就绪加固后）**：本文件是 2026-12-22 在本地启发式模型（`local-hash-embed` / `local-extractive`）与旧版口径下生成的历史评测报告，仅用于展示报告格式与字段，不代表当前代码或真实模型的质量结论。当前代码已调整闸门（skipped 不通过）、V-09 文档+片段锚点、忠实度/自动正确率口径与人工复核矩阵；上线前必须在候选环境接入真实模型重新运行 `scripts/eval.sh`（或 `scripts/eval.ps1`）并替换本文件。

# 评测报告

- runId: `6bc89a1c491b40fdaded1035f82c5db2`
- kbId: `b67ef720fadf428d89177ee4e7fe6ca5`
- snapshotId: `2f04638b826e4a3b8a8ddb0d5045828e`
- 评测集版本: `v1`
- 代码版本: `local-20261222`
- 基线: `d483bd4a03274ea4ad4b1e9d8c5fd860`

## 检索参数（评测集建立前的初始基线）

| 参数 | 值 |
|---|---|
| bm25TopK | 50 |
| denseTopK | 50 |
| graphTopK | 20 |
| fusionK | 60 |
| rerankTopN | 50 |
| finalTopK | 5 |
| pathTimeoutMs | 2000 |
| rewriteEnabled | false |
| hydeEnabled | false |
| insufficientEvidenceThreshold | 0.35 |
| adjacentBlocks | 0 |
| windowTokens | 400 |
| overlapRatio | 0.15 |
| maxTokens | 1024 |
| evalK | 10 |
| minRecallAtK | 0.8 |
| minFaithfulness | 0.75 |
| minCitationAccuracy | 0.85 |

## 当前指标

| 指标 | 分子 | 分母 | 数值 |
|---|---|---|---|
| Recall@K | 92.2381 | 93.0000 | 0.9918 |
| HitRate@K | 93.0000 | 93.0000 | 1.0000 |
| MRR | 88.0833 | 93.0000 | 0.9471 |
| NDCG@K | 89.1223 | 93.0000 | 0.9583 |
| Faithfulness | 93.0000 | 93.0000 | 1.0000 |
| 答案正确率 | 84.0000 | 93.0000 | 0.9032 |
| 引用准确率 | 84.0000 | 90.0000 | 0.9333 |
| ANN 近邻召回率 | 200.0000 | 200.0000 | 1.0000 |

### 检索

```json
{"k":10,"mrr":{"value":0.9471326164874552,"numerator":88.08333333333333,"denominator":93.0},"ndcgAtK":{"value":0.9583045406977282,"numerator":89.12232228488872,"denominator":93.0},"recallAtK":{"value":0.9918074756784434,"numerator":92.23809523809524,"denominator":93.0},"hitRateAtK":{"value":1.0,"numerator":93.0,"denominator":93.0},"totalQuestions":93,"rankingPoorCases":1,"recallDeficientCases":0}
```

### 生成

```json
{"faithfulness":{"value":1.0,"numerator":93.0,"denominator":93.0},"answerAccuracy":{"value":0.9032258064516129,"numerator":84.0,"denominator":93.0},"citationAccuracy":{"value":0.9333333333333333,"numerator":84.0,"denominator":90.0},"humanReviewSample":["q001","q002","q003","q004","q005","q006","q007","q008","q009","q010","q011","q012","q013","q014","q015","q016","q017","q018","q019","q020"],"humanReviewSampleSize":20,"humanReviewSampleRatio":0.21505376344086022}
```

### 端到端

```json
{"cost":{"calls":93,"total":0.0,"byModel":{"rerank:local-rerank@1":{"cost":0.0,"kind":"rerank","calls":93,"model":"local-rerank@1","tokens":0,"estimated":true},"embedding:local-hash-embed@1":{"cost":0.0,"kind":"embedding","calls":93,"model":"local-hash-embed@1","tokens":1472,"estimated":true},"generation:local-extractive@1":{"cost":0.0,"kind":"generation","calls":93,"model":"local-extractive@1","promptTokens":149091,"priceInputPer1k":0.0,"completionTokens":5787,"priceOutputPer1k":0.0}},"currency":"CNY"},"tokens":{"count":93,"totalTokens":154878,"promptTokens":149091,"completionTokens":5787},"latencyMs":{"avg":0.8064516129032258,"p50":1.0,"p95":1.0,"p99":4.0,"count":93}}
```

### 评测闸门

```json
{"passed":true,"reasons":[],"thresholds":{"minRecallAtK":0.8,"minFaithfulness":0.75,"minCitationAccuracy":0.85}}
```

## 性能实测

| 指标 | 实测 | 目标 | 结论 |
|---|---|---|---|
| POST /api/search P99 | 15.0000 ms | ≤ 1500 ms | 达标 |
| POST /api/query/stream 首字节 P95 | 10.0000 ms | ≤ 2000 ms | 达标 |
| POST /api/query 同步 P99 | 4.0000 ms | ≤ 8000 ms | 达标 |
| 批量导入吞吐 | 16066.9456 页/小时（16 页 / 3.5850 秒） | ≥ 5000 页/小时 | 达标 |

- 吞吐口径: 端到端构建吞吐（PARSE→EVAL，单实例），含评测闸门耗时

### 测试条件

- load: 评测集全量顺序执行，无并发压测；P99 为小样本估计值
- corpus: {"chunks":127,"documents":11,"evalQuestions":93}
- models: {"rerank":"local-rerank@1","embedding":"local-hash-embed@1","generation":"local-extractive@1"}
- runtime: Windows 11 amd64, 32 CPUs, Java 21.0.13.1
- deployment: 单实例进程
- dependencies: PostgreSQL+pgvector / Elasticsearch / Neo4j / Redis（docker-compose 或 Testcontainers 同机部署；任一路不可用时检索降级并在 Trace 标注 degraded）

## 回归对比

| 改前 \ 改后 | 改后对 | 改后错 |
|---|---|---|
| 改前对 | 84 | 0 |
| 改前错 | 0 | 9 |

- 可比题数: 93 / 93
- regressionRate: 0.0/93.0 = 0.0000
- fixRate: 0.0/93.0 = 0.0000
- passRateBefore: 84.0/93.0 = 0.9032
- passRateAfter: 84.0/93.0 = 0.9032
- 误报条数: 0.0/84.0 = 0.0000

## 校验

- 模板校验: {errors=[], valid=true}
