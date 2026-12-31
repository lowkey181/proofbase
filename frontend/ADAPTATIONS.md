# 前端与后端实际接口的适配清单

本文件记录《前端开发规格说明》与后端实际接口不一致之处，以及前端采用的处理方式（以后端为准）。
所有归一化逻辑集中在 `src/api/`（`client.ts`、`streams.ts`、`endpoints/*`），页面组件不直接感知差异。

## 一、全局约定

| 项 | 前端规格 | 后端实际 | 前端适配 |
|---|---|---|---|
| 认证 | `Authorization: Bearer <token>`，GAP-01 `/api/auth/login|logout|me` | `POST /api/auth/login` 校验用户名/密码并签发不透明会话令牌（DB 存摘要）；`GET /api/auth/me` 返回用户/角色/能力点；`POST /api/auth/logout` 吊销令牌；未识别返回 401 | 登录页收集用户名/密码调用 `/api/auth/login`，令牌与身份保存在内存 + `sessionStorage`；请求层与 SSE 统一注入 `Authorization: Bearer`；401 清会话并跳 `/login?redirect=...`；登出调用服务端吊销后清会话 |
| 响应结构 | `{ code, message, traceId, details }` | `{ code, message, data, traceId }` | 以 `code === 'OK'` 取 `data`，失败抛 `ApiError(code, message, status, traceId)`；不解析后端文案，统一走本地字典 |
| 分页 | `page` 从 1 开始 | `page` 从 0 开始，`size` 默认 20、上限 100 | 请求层直接传 0 基页码；界面分页控件做 ±1 转换 |
| 时间 | ISO-8601 带时区 | `timestamptz` 序列化为 UTC ISO-8601 | dayjs 统一格式化为本地时区显示 |
| 追踪 / 幂等 | 请求头回传 `traceId`、写操作带 `Idempotency-Key` | 后端支持 `X-Trace-Id` 透传与响应头回显，忽略 `Idempotency-Key` | 请求层仍生成并发送 `X-Trace-Id` 与 `Idempotency-Key`（幂等键仅前端约定，不影响后端） |
| 错误码字典 | GAP-10 `GET /api/dictionaries` | 无该接口 | 使用本地字典 `src/api/dictionaries.ts`（与后端 `ErrorCode` 枚举逐项对齐，缺失时回退后端 message 或 UNKNOWN） |
| 长任务轮询 | 2 秒轮询，页面隐藏暂停 | 构建 / 评测均为异步，需 `GET /api/builds/{id}`、`GET /api/eval/runs/{id}` 轮询 | TanStack Query `refetchInterval` 2 秒，终态自动停止，`refetchIntervalInBackground` 默认 false 实现页面隐藏暂停 |

## 二、SSE 流式问答（3.2 节）

| 项 | 前端规格 | 后端实际 | 前端适配 |
|---|---|---|---|
| 事件类型 | `meta / delta / citation / stage / usage / done / error` | 仅发送 `meta / delta / citation / done / error` | 解析器兼容两种命名；`stage`、`usage` 不存在于线协议：`usage` 由 `done.tokens` 合成，`stage` 在流结束后由 `GET /api/traces/{traceId}` 补齐；Prompt、prompt/completion token 拆分与成本同样在流结束后从 trace 补齐 |
| `meta` | `{ traceId, requestId, intent, retrievedCount }` | `{ traceId, intent, exactMatch, degraded, failedPaths, sessionId, cached }` | 记录 traceId / 意图 / 降级信息；`sessionId` 用于把本地临时会话迁移为后端会话 ID |
| `delta` | `{ text }` | `{ delta }` | 归一化为 `text`（同时兼容 `text`） |
| `citation` | `{ index, chunkId, title, sectionPath, score }` | `Citation{ index, chunkId, docId, title, pageNo, sectionPath, quote }`，无 score | 归一化为含 `docId` / `pageNo` / `quote` 的引用；证据面板展示 quote，得分可在 Trace/调试台查看 |
| `done` | `{ messageId, latencyMs, ttftMs }` | `{ traceId, answer, citations:[index], insufficientEvidence, tokens, latencyMs, firstByteMs, firstDeltaMs }` | 以 `answer` 校正最终文本；`ttftMs = firstDeltaMs ?? firstByteMs`；`tokens` 作为总 token 用量 |
| 断连 | 抛出可识别错误 | 无终止帧即断连 | 抛出 `STREAM_INTERRUPTED`，消息保留已生成内容并显示错误块与“重新生成” |

## 三、各页面接口差异

| 编号 | 前端规格 | 后端实际 | 前端适配 |
|---|---|---|---|
| F-AUTH-04 | 登录后拉取能力点集合 | `GET /api/auth/me`、`POST /api/auth/login` 返回服务端能力点；`GET /api/capabilities` 亦可查询 | 以服务端能力点为准（`capabilitiesFromBackend` 映射），本地角色映射仅作回退；能力点仅用于隐藏/禁用控件，后端仍是最终裁决，403 照常展示 403 页 |
| F-KB-01/02/03/04 | 描述、文档数、成员列表接口 | `Kb` 无 description 字段；列表无名称筛选参数；成员即 ACL 数组（`PUT /api/kbs/{id}/acl`）；删除为软删且需 `cascade=true` 才能删含文档的空间 | 卡片展示名称、所有者、我的角色（由 `ownerId + acl` 推导）、文档数（逐卡 `GET /api/kbs/{id}/documents?size=1` 取 total）、更新时间；名称搜索为当前页客户端过滤；成员管理直接编辑 ACL；归档弹窗收集原因（仅本地记录，后端接口不接收原因字段） |
| F-DOC-01 | 列表含状态/页数/切片数，筛选排序参数传后端 | 列表仅返回 `DocumentRecord`（无解析状态/页数/切片数），且不接受筛选/排序参数 | 当前页每行并行请求 `GET /api/documents/{id}` 与 `/chunks` 补齐状态、页数、切片数；状态/标签筛选与更新时间排序在已取回数据上完成并在界面标注 |
| F-DOC-02/03 | 上传前魔数校验、进度条 | 同步解析接口，无上传进度事件 | 客户端读取前 8 字节做魔数预检（ZIP 伪装 PDF 给出提示但仍上传，由后端拒绝）；上传用 XHR 获取真实进度，最多 3 并发，失败可单条重试 |
| F-DOC-05 | 解析报告三关结论 | 解析关指标在 `revision.parseMeta`；上传关与切分关无独立接口 | 上传关由入库类型/来源推导；解析关读取 `parseMeta`（页数、空白页占比、替换字符占比、缺页页码、OCR、降级动作）；切分关由切片列表统计（数量、Token 范围、策略/Embedding 版本、超长块） |
| F-DOC-07 | 万行列表虚拟滚动 | 服务端分页可用 | 通用 `DataTable` 在无分页且行数 > 200 时启用 AntD 虚拟滚动；文档页保持服务端分页 |
| GAP-09 / F-CHK-02/03 | `GET /api/chunks/{id}/raw`、切片命中统计 | 无按 chunk 查询接口；`GET /api/documents/{id}/chunks` 仅返回活动/最新版本切片 | 切片查看器、元数据抽屉、原文高亮（相邻切片拼接 + 纯文本 `<mark>` 切片）均基于文档切片列表实现；命中统计为浏览器会话内计数并在界面标注 |
| F-CHK-06 | 跨版本切片差异 | 无法按历史 revision 读取切片 | 跨版本对照展示两个 revision 的状态/页数/解析元数据差异；切片级指标仅在所选版本为活动版本时可用，并在弹窗说明 |
| GAP-03 / F-BLD-05/06 | `GET /api/snapshots`、构建列表、`GET /api/snapshots/{id}/eval-result`、产物列表 | 无快照列表/构建列表/评测结果/产物查询接口 | 快照列表由 `GET /api/kbs/{id}/deployments` 与本会话构建任务（内存 store）合并推导；快照计数与评测闸门结果取自构建任务 `checkpoint.stageData.eval`；产物与版本差异给出说明并引导至索引健康接口 |
| F-BLD-01 | 选择文档范围与切分策略版本 | `POST /api/builds` 仅接受 `{ kbId, mode }` | 仅提供 `INCREMENTAL / FULL` 选择并说明构建范围为空间内全部文档 |
| F-DEP-02 | 发布前前端校验评测闸门 | 无快照评测结果接口；发布时后端对 `REJECTED` 返回 422 `EVAL_GATE_FAILED` | 若所选快照来自本会话构建任务且已知闸门未通过，则禁用发布按钮并展示原因；否则由后端 422 裁决并提示 |
| F-DEP-05/06 | 灰度指标与阈值 | `grayMetrics` 字段为 `{ windowSeconds, queryCount, retrievalHitRate{value,numerator,denominator}, avgLatencyMs, citationAccuracy, negativeFeedbackRate, evaluatedAt, triggered, reasons }`；阈值在 `kb.deploy.*` 配置中 | 解析上述结构展示四项指标与达标状态；阈值使用与 `application.yml` 默认值一致的展示常量（0.80 / 8000ms / 0.85 / 0.10） |
| F-SRC-01 | 每路召回数、RRF k、改写、精排、跳数均可调 | `POST /api/search` 仅接受 `{ kbId, query, filters, topK }` | 仅 `topK` 可调且变更即重检；其余参数以只读标签展示并注明由后端配置决定 |
| F-SRC-02/03/04 | 三路原始候选、融合名次、精排前后 | `SearchOutcome.candidates` 仅返回融合池候选（含 `path/pathRank/pathScore/fusedScore/rerankScore/finalRank`），无三路原始列表；精排名次变化在 `stages[rerank].rankChanges` | 按 `path` 分组展示候选并附 Trace 中每路候选数；融合表展示路内名次→最终名次跃升/下降；精排对比使用 `rankChanges` |
| F-SRC-07 | 固定查询集对比 Recall@K / Hit Rate@K | 无检索参数对比接口；评测指标只在评测运行中计算 | 对比运行对同一查询用两组 Top-K 各跑一次，比较候选数、耗时、Top-1 与重叠数，并引导至评测中心查看带分子分母的 Recall@K/Hit Rate@K 对比 |
| GAP-01 / F-CHAT-01 | 会话列表、重命名、删除、重新生成 | 提供 `GET /api/conversations`、`PATCH/DELETE /api/conversations/{id}`、`DELETE /api/conversations/{id}/messages/last` 与流式问答 | 会话列表来自服务端并合并本地未落库会话；重命名/删除调用服务端；重新生成仅对最后一条助手消息开放，先调用 `DELETE /api/conversations/{id}/messages/last` 删除服务端最后一轮再重发，避免刷新后旧消息复活 |
| F-CHAT-08 | 上下文压缩提示 | 压缩摘要存于会话 `summary`（`text/citations/insufficientFlags/compressedMessages`） | 打开会话时若 `summary.compressedMessages > 0` 或存在摘要文本，顶部展示压缩提示与摘要 |
| GAP-02 / F-EVAL-01/02 | 评测题增删改查 | 提供 `GET/POST /api/eval/questions`、`PUT/DELETE /api/eval/questions/{id}`，按知识空间隔离并校验归属 | 支持新增、批量 JSONL 导入、编辑、删除与从切片选择期望 chunk 的标注辅助 |
| F-EVAL-03 | 运行列表与基线选择 | `GET /api/eval/runs?kbId&page&size`、`GET /api/eval/runs/{id}` 与报告接口；基线校验 KB 归属 | 评测中心展示服务端运行记录并轮询进行中任务；基线从同知识空间成功运行中选择，后端再次校验归属 |
| F-EVAL-06 | 失败样本单条转评测题 | `GET /api/eval/failed-samples?kbId=` 与 `POST /api/eval/failed-samples/promote`（支持 `{ids}` 选择转换或批量全部） | 支持勾选未转正样本定向转题或一键批量转题，保留原样本 `kb_id` 并展示是否已转题 |
| GAP-06 / F-OPS-01..03 | `GET /api/metrics/summary`、`GET /api/metrics/timeseries` | 仅 `/actuator/prometheus` 文本与 `/api/observability/alerts/prometheus` 规则文本 | 接口层解析 Prometheus 文本得到 9 项索引 + 4 项问答指标及直方图 P99/P95，阈值解析自告警规则；趋势图为会话内每 15 秒采样并在浏览器内聚合（不伪造后端历史时序）；首次越限时间标注为“本会话首次观测” |
| GAP-04 | `GET/POST /api/deployments/{id}/rollout` | `PUT /api/deployments/{id}/gray`、`POST pause/resume/promote`、`GET /api/deployments/dual-run-coverage`（无灰度双跑时返回 409 `BUILD_STATE_INVALID`「当前没有双跑中的灰度发布」） | 灰度调整、暂停、恢复、转全量分别调用上述接口；双跑覆盖率仅在存在 `dualRun=true` 的 GRAYING/PAUSED 发布时请求，否则展示说明文案而不触发 409 |
| GAP-05 / F-GRAPH | `POST /api/graph/traverse`、全量关系 | 提供 `entities`、`entities/{id}/neighbors`、`entities/{id}/expand?hops=`、`path`、`quality`；无全量关系列表接口 | 初始图仅实体节点，选中节点后按跳数调用 `expand` 合并节点与边；超过上限（默认 3）由后端返回 `GRAPH_HOPS_EXCEEDED` 并提示；超过 400 个实体按类型聚合折叠；来源 chunk 仅能展示/复制 `sourceChunkId`（无按 chunkId 查原文接口） |
| GAP-07 / GAP-12 / F-REV-05 | 逐条修复、对账状态 | 仅有 `POST /api/reconcile`（全量对账修复，202）、`GET /api/reconcile/diffs|history|runs/{id}/diffs`、`POST /api/index/rebuild` | 单条“修复”对带 `document_id` 的差异调用按文档重建，否则触发全量对账；批量修复触发全量对账；不展示实时进度接口 |
| F-REV-01 | 死信批量重投、按原因筛选 | 仅 `POST /api/dead-letters/{id}/redrive` 单条重投；列表无原因过滤参数 | 批量重投为逐条循环调用；原因筛选为当前页客户端过滤 |
| F-REV-02/03/04 | 实体合并三动作、关系纠正方向 | `POST /api/review-tasks/{id}` 仅接受 `APPROVE / REJECT`；无方向纠正参数 | 合并=通过、拒绝=拒绝、稍后处理=关闭弹窗不提交；关系审核仅支持确认/拒绝（说明纠正方向需改原文后重建）；解析失败支持“重新解析”（触发重建并置通过）或“标记忽略” |
| GAP-08 / F-AUDIT | 审计查询 | `GET /api/audit-logs?docId&changeType&operator&from&to&traceId&page&size`（from/to 必须为 ISO-8601 Instant） | 页面按字段组合检索，时间范围由 DatePicker 转 ISO 字符串传入 |
| 结构化查询 | 未在前端规格列出 | `POST /api/structured-query`（白名单字段） | 封装了 `structuredApi.query` 供后续页面使用，当前未单独建页面 |
| F-APP-05 | 全局搜索 | 无全局搜索接口 | 错误码形态的关键词直达检索调试台；文档标题匹配当前知识空间文档列表（客户端过滤），回车跳转文档详情或检索调试台 |

## 四、依赖版本调整

| 规格 | 实际安装 | 说明 |
|---|---|---|
| Ant Design Charts 6.x | `@ant-design/charts 2.6.7` | npm 上 `@ant-design/charts` 最新主版本线为 2.x（2.6.7），不存在 6.x 版本，按其最新稳定版安装 |
| 其他 | 按规格锁定 | React 19.3.1、TypeScript 5.9.3、Vite 7.3.8、Ant Design 5.29.3、TanStack Query 5.108.9、React Router 7.18.8、Zustand 5.1.1、AntV G6 5.1.1、Vitest 4.1.12、MSW 2.15.0、Playwright 1.66.1 |

## 五、Mock 层说明

`src/mocks/` 提供与后端契约同构的 MSW 处理器（信封、0 基分页、登录令牌、SSE 事件帧、错误码），
在 `VITE_ENABLE_MOCK=true` 时由浏览器 Service Worker 接管全部 `/api` 与 `/actuator/prometheus` 请求，
用于开发态演示、契约测试（`src/api/contract.test.ts`，Node 侧 `msw/node`）与 Playwright 端到端测试。
后端可用时设 `VITE_ENABLE_MOCK=false`（默认）即直连真实接口，无需改动任何页面代码。


## 六、联调中发现并修复的后端问题

| 问题 | 现象 | 修复 |
|---|---|---|
| 查询缓存命中时 trace 丢失 | `RetrievalService.search` 命中 `QueryCache` 时直接返回缓存对象（携带产生缓存那次请求的旧 traceId），没有为当前请求写入 `query_log`；流式问答随后 `saveAnswer(traceId)` 更新 0 行，`GET /api/traces/{traceId}` 返回 404，违背 E-06 / O-08 | 后端 `SearchOutcome` 增加 `withTraceId`，缓存命中分支以当前请求 traceId 重新落盘一条检索 trace 后再返回（`RetrievalService.java`）；前端在流式 `done` 后按 traceId 补齐 prompt/completion token、成本与阶段时间线，现可正常取回 |
| 双跑覆盖率 409 | 未开启双跑灰度时 `GET /api/deployments/dual-run-coverage` 返回 409，发布页无条件请求会在控制台产生错误 | 前端仅在存在 `dualRun=true` 的 GRAYING/PAUSED 发布时请求该接口（`DeploymentsPage`） |

## 七、后端补齐接口后的前端接入（本轮更新）

后端补齐缺失接口后，前端已接入以下能力（上文对应 GAP 说明以本节为准）：

| 模块 | 后端接口 | 前端接入位置与行为 |
|---|---|---|
| 身份与能力 | `POST /api/auth/login`、`GET /api/auth/me`、`GET /api/capabilities`、`GET /api/dictionaries` | 登录页调用 `POST /api/auth/login`（用户名/密码）获取服务端会话令牌与能力列表；`AppLayout` 在会话期间用 `GET /api/auth/me` 刷新能力；`capabilitiesFromBackend` 将 `document:write` 等后端能力映射为前端能力点。字典接口封装在 `metadataApi`，中文文案/标签仍以本地字典为准（后端仅返回枚举值列表） |
| 知识空间成员 | `GET/POST /api/kbs/{id}/members`、`DELETE /api/kbs/{id}/members/{principalType}/{principalId}` | 「成员与权限」弹窗改为两个页签：成员列表（增删成员、所有者标识、权限标签）与批量编辑 ACL（保留 `PUT /api/kbs/{id}/acl`） |
| 构建任务 | `GET /api/builds?kbId&status&page&size`、`POST /api/builds/{id}/cancel` | 构建与快照页新增服务端构建任务列表（状态筛选、分页、自动轮询进行中任务）与「取消构建」；会话内 `recentBuilds` 仅作为跨页快捷引用保留 |
| 快照 | `GET /api/kbs/{kbId}/snapshots`、`GET /api/snapshots/{id}/eval`、`POST /api/snapshots/{id}/purge` | 快照列表改为服务端分页数据（状态、文档/切片数、生效/灰度/已清理、评测闸门）；详情抽屉加载评测结果与最近运行，支持清理快照（受保护状态禁用）与按存储定向重建（`POST /api/index/rebuild` 传 `snapshotId`+`store`）；发布页与评测页的快照候选也改为来自快照列表 |
| 评测 | `GET /api/eval/runs?kbId&page&size`、`PUT /api/eval/questions/{id}`、`DELETE /api/eval/questions/{id}` | 评测中心展示服务端运行记录表（分页、进行中自动轮询、`?run=` 直达）；评测题支持编辑（复用标注弹窗）与删除；报告新增回归闸门（`regressionGate`）展示 |
| 指标看板 | `GET /api/metrics/summary`、`GET /api/metrics/timeseries` | 运营看板新增后端聚合摘要（问答 5 项 + 索引 6 项）与历史趋势图（queries/latencyMs/hitRate/feedback/negativeFeedback，可选时间范围与桶大小）；Prometheus 指标卡与告警面板保留；索引健康补充图谱三端健康信息 |
| 会话 | `GET /api/conversations?kbId&page&size`、`PATCH /api/conversations/{id}`、`DELETE /api/conversations/{id}` | 问答页会话列表改为服务端列表并合并本地未落库会话；重命名/删除调用服务端接口（新会话在流式 `meta` 返回 `sessionId` 后自动刷新列表） |
| 图谱 | `GET /api/graph/relations?kbId&page&size`、`GET /api/graph/relations/{id}`、`GET /api/graph/quality/samples`、`POST /api/graph/quality/annotations` | 知识图谱页拆分为「关系图与实体」「关系列表」「质量评估与标注」三个页签：关系分页列表与详情抽屉（含来源 chunk 原文）、人工标注抽样表（实体/关系 verdict 与方向正确性）与人工优先口径的质量评估 |
| 复核与对账 | `POST /api/reconcile/diffs/{id}/repair`、`GET /api/dead-letters/stats`、`POST /api/dead-letters/redrive-batch`、复核接口扩展字段 | 死信页新增统计卡片（总数/未解决、按事件类型、按原因分类），批量重投改为单次批量接口；对账差异改为逐条定向修复（批量逐条汇总、单条失败不中断）；关系复核弹窗支持 `relationType` / `reverseDirection` / `confidence` 纠偏；解析失败复核通过时由后端自动重解析，`CHUNK_VALIDATION` 通过时重置为 PARSED |
| 文档与切片 | `POST /api/documents/{id}/revisions/{revisionId}/reparse`、`POST /api/documents/{id}/source-sync`、`GET /api/chunks/{id}`、`GET /api/chunks/{id}/stats` | 文档详情版本历史新增「重新解析」，页头新增「同步来源」并展示 `metadata.sourceUpdatedAt`；切片元数据抽屉读取切片详情与 query_log 历史引用统计（会话内命中计数作为补充） |

仍保留的适配/限制：快照 artifact 列表与快照内容差异接口未提供；构建仍不支持只选部分文档；全局搜索已接入 `GET /api/search/global`（标题 + 正文片段）并保留错误码直达检索调试台；能力点仅用于前端隐藏/禁用控件，后端仍是最终裁决。

## 八、审计问题修复后的接口变化（本轮）

- 知识空间：`kb.description`（V4 迁移）、`GET /api/kbs?q=`、`GET /api/kbs/document-counts`、`GET /api/kbs/deleted`、`POST /api/kbs/{id}/restore`、`DELETE /api/kbs/{id}?reason=`。
- 文档：`GET /api/kbs/{id}/documents` 支持 `q/tag/status/sort/order`；新增 `GET /api/kbs/{id}/documents/summaries`（一次返回状态/页数/切片数）；`GET /api/documents/{id}/revisions/{revisionId}/chunks` 与 `GET /api/documents/{id}/raw`。
- 检索与图谱：新增 `GET /api/search/global`（跨知识空间标题+正文搜索）；`GET /api/structured-query/tables`；`GET /api/graph/overview`（实体+已通过关系，带数量上限）；`GET /api/graph/relations` 支持 `q/type/reviewStatus` SQL 分页；`GET /api/graph/merges`。
- 评测/发布：`GET /api/eval/failed-samples?kbId=`、`POST /api/eval/failed-samples/promote` 接受 `{ids}`；`GET /api/deployments/gray-thresholds`。
- 安全：`kb.security.gateway-secret`（`KB_GATEWAY_SECRET`）仅在可信网关直接位于后端之前时启用 `X-Gateway-Secret` 校验；前端不携带网关密钥，登录使用服务端会话令牌。

## 九、全面排查修复后的前端变化（本轮）

- 评测题按知识空间隔离：`GET /api/eval/questions?kbId=` 仅返回本空间题目，系统示例题库只读且不参与闸门；新增/导入题目携带 `kbId`，保存前后端校验期望切片可解析（叶子切片 ≤50 个）。评测页、构建页、发布页区分“闸门通过 / 未通过 / 跳过（未评测）”。
- 度量卡片：`formatMetricDisplay` 统一输出文本与单位，秒值超过 60s 人性化为 `Xh Ym / Xm Ys`，消除 `s s` 重复单位。
- 复核中心死信统计按事件类型改为“未解决”口径；图谱质量接口新增 `entityCoverage/relationCoverage` 并修正人工准确率分母。

## 十、商用就绪加固（本轮）

- 权限补齐：后端 Ops 端点按 `ops:read/ops:write/audit:read` 校验；评测运行/报告/复核/题目/失败样本接口补齐知识空间读/写 ACL；构建任务查询按 KB ACL；Trace 回放与 Prompt 查看仅提问者、管理员或该 KB 可读用户；Feedback 仅本人或管理员；Graph 标注与合并回滚需要写权限；Actuator 非健康端点需 `ops:read` 或 `X-Metrics-Token`（`KB_METRICS_TOKEN`）。
- 前端能力点补齐 `graph:read/graph:write/audit:read`；复核中心、图谱标注/回滚、运营看板“触发对账”对只读角色隐藏或禁用。
- 输入与安全：知识空间 `defaultStrategy/chunkConfig/name/description` 服务端校验；来源轮询阻止 localhost/私网/链路本地/多播/未解析主机等 SSRF 目标；`source-sync` 需要文档写权限。

## 十一、上线就绪加固后的最终口径（以本节为准）

- 认证：`POST /api/auth/login` 用户名/密码（PBKDF2）签发不透明会话令牌，`Authorization: Bearer` 访问；`POST /api/auth/logout` 吊销；前端不再发送 `X-User-Id` / `X-Roles`，也不再使用 `VITE_GATEWAY_SECRET`。
- 权限：能力点以 `GET /api/auth/me` 返回为准；`viewer` 无运营/审计，`editor` 无运营/审计，`ops` 拥有运营与审计，`admin` 全部；审计页按 `audit:read` 路由门禁。
- 会话重新生成：`DELETE /api/conversations/{id}/messages/last` 删除服务端最后一轮后重发，仅允许对最后一条助手消息操作。
- 来源同步：`POST /api/documents/{id}/source-sync` 在检测到外部来源更新时下载内容、创建新 revision 并触发增量构建；无外部来源或时间戳不可用时返回明确原因。
- 评测人工复核：支持答案正确性、引用正确性、备注与复核人持久化，并展示 `comparison.humanReview`；无适用题目/题量不足时闸门为未通过。
- 评测题与失败样本：支持按知识空间隔离、编辑/删除、定向或批量转题；期望锚点优先使用文档+片段。
- 前端能力点仅用于隐藏/禁用控件，所有接口仍由后端强制校验能力点与知识空间 ACL；`nginx.conf` 剥离客户端身份头并代理到 `kb-backend:8080`。
