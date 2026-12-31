# 企业知识库问答系统开发规格说明

本文件是一份可直接交给实现者的开发规格。实现者（人或 AI）应按第八节的依赖顺序推进，每个阶段结束时跑通对应验收项再进入下一阶段。

## 零、执行约定

**交付物**：一个可运行的 Java 服务、一套 docker-compose 本地依赖、一份种子语料与评测集、一份评测报告、以及覆盖核心链路的自动化测试。交付物路径与样本清单见 11.6。

**工作方式**：第四节的每条需求带唯一编号，实现时逐条落地并在提交信息中标注编号。规格与实现冲突时以规格为准；规格未覆盖的设计选择，先按第六节的硬性约束推导，仍有歧义时按最小实现原则处理并在代码注释中说明。

**硬性禁止事项**：

- 不引入第一节锁定清单以外的中间件或框架
- 不用向量检索承担精确匹配职责，错误码、编号、型号类查询必须走 BM25 路径
- 不把任何用户可控的值直接拼接进存储层查询，过滤值一律先做类型收敛
- 不在生成阶段过滤权限，权限过滤必须在召回之前完成
- 不写没有分母的效果数字，所有指标必须可由评测集复算
- 不在未建立评测集之前调优任何检索参数

## 一、技术栈与版本锁定

| 层 | 选型 | 版本 | 约束说明 |
|---|---|---|---|
| 语言 | Java | 21 | 使用 record、sealed interface 与虚拟线程 |
| 框架 | Spring Boot | 4.0.x | Spring AI 2.0.x 官方对应 Spring Boot 4.0/4.1 |
| AI 抽象 | Spring AI | 2.0.x | 重点使用 advisor 链、ChatClient、VectorStore 接口、EmbeddingModel |
| 构建 | Maven | 3.9+ | 依赖用 BOM 管理版本 |
| 主库 | PostgreSQL | 16 | 业务数据与元数据，向量扩展用 pgvector 0.8 |
| 向量索引 | pgvector | 0.8 | HNSW 索引；VectorStore 做接口抽象，便于将来换 Qdrant |
| 倒排索引 | Elasticsearch | 8.x | 中文用 IK 分词，提供 BM25 检索 |
| 图数据库 | Neo4j | 5.x | 实体与关系，关系边必须带 source_chunk_id |
| 缓存 | Redis | 7.x | 查询级与片段级缓存；不可用时降级为进程内缓存 |
| 模型 | 经 Spring AI 接入的外部 API | 由配置指定 | 生成、Embedding、精排三类模型分别配置化，换模型不改业务代码 |
| 对象存储 | 本地文件系统 | - | 原始文件与构建产物落盘，通过抽象接口便于替换 |
| 文档解析 | Apache PDFBox、Apache POI、jsoup、commonmark-java | 显式锁定 | PDF、Excel/CSV、HTML、Markdown 解析；禁止引入清单外的解析框架 |
| OCR | Tesseract + Tess4J（图像预处理可选 OpenCV 或 BoofCV 其一） | 显式锁定 | 扫描件纠偏去噪与版面 OCR（D-06） |
| 韧性 | Resilience4j | 2.x | 外部模型与外部存储调用的超时、重试、熔断（E-09） |
| 可观测 | Spring Boot Actuator、Micrometer（OpenTelemetry 桥接） | 随 Spring Boot BOM | 指标端点、Trace 导出（O-03、O-07） |
| 测试 | JUnit 5、Testcontainers | - | 依赖真实容器，不用 mock 替代存储 |
| 编排 | Docker Compose | - | 一条命令起全部依赖，含健康检查 |

## 二、工程结构

```
com.example.kb
├── KbApplication.java
├── config/          配置绑定、依赖客户端、Spring AI 客户端、advisor 装配
├── common/          统一异常、错误码、TraceId 工具、Result 包装
├── domain/          领域对象与仓储接口
├── repository/      仓储实现（主库）
├── ingest/          上传、解析、OCR 路由
│   ├── parser/      Markdown / Pdf / Html / Text / Csv / Excel 解析器
│   ├── validate/    三道校验关卡
│   └── degrade/     降级分流、缺页标记、人工复核投递
├── chunk/           切分策略实现与策略注册表
├── build/           构建编排、状态机、阶段落库、断点续跑
├── release/         发布、回滚、灰度
├── index/
│   ├── vector/      VectorStore 适配与索引别名管理
│   ├── lexical/     Elasticsearch BM25 适配
│   ├── graph/       Neo4j 适配
│   └── consistency/ outbox 事件、异步投递、幂等消费、对账与修复
├── graph/           实体归一化、关系抽取、消歧、审核队列
├── retrieval/       advisor 链：改写 → 召回 → 融合 → 精排 → 组装
├── generation/      Prompt 组装、生成、引用回链、证据不足声明
├── evaluation/      评测集管理、指标计算、回归对比
├── observability/   指标暴露、Trace、运营台接口
└── security/        ACL 解析、过滤值类型收敛、审计、Prompt 注入防护
```

## 三、领域模型与数据表

字段名可调整，但版本标记这一组必须齐全且不得省略。

| 表 | 关键字段 | 说明 |
|---|---|---|
| kb | id, name, owner_id, acl, created_at | 知识空间 |
| app_user | id, name, status, created_at | 用户，操作人标识来源 |
| user_role | user_id, role_id | 用户与角色关联；role_id 即 ACL 中的 ROLE principal |
| acl_entry | id, resource_type, resource_id, principal_type, principal_id, permission | ACL 唯一数据源；resource_type: KB / DOCUMENT；principal_type: USER / ROLE；permission: READ / WRITE / ADMIN |
| document | id, kb_id, title, source_uri, tags, acl, active_revision_id, deleted_at, updated_at | 软删；updated_at 参与新鲜度监控 |
| document_revision | id, document_id, version, status, created_by, created_at | status: DRAFT / PARSED / CHUNKED / BUILT / FAILED |
| chunk | id, revision_id, ordinal, content, embedding, embedding_model, embedding_version, strategy_version, section_path, page_no, parent_chunk_id, acl | 父子块用 parent_chunk_id 关联；定位与版本元数据齐全 |
| data_table | id, document_id, revision_id, sheet_name, columns_json, row_count | D-10 结构化表元数据 |
| data_row | id, table_id, row_no, values_json | D-10 结构化表明细行 |
| build_task | id, kb_id, snapshot_id, status, stage, checkpoint, error_code, error_message, created_at, updated_at | status: PENDING / RUNNING / SUCCEEDED / FAILED / CANCELLED；stage: PARSE / CHUNK / EMBED / INDEX / GRAPH / EVAL |
| snapshot | id, kb_id, build_task_id, status, chunk_count, doc_count, created_at | status: BUILDING / VALIDATED / REJECTED / FAILED / PUBLISHED / ROLLED_BACK；REJECTED 表示未通过评测闸门 |
| artifact | id, snapshot_id, type, uri, checksum, status | status: CREATED / VERIFIED / INVALID / PURGED |
| deployment | id, kb_id, snapshot_id, version, status, gray_ratio, operator, activated_at, rolled_back_at | status: GRAYING / ACTIVE / PAUSED / SUPERSEDED / ROLLED_BACK；回滚新建指向历史快照的 ACTIVE 记录，原记录置 ROLLED_BACK 并写 rolled_back_at |
| index_alias | alias, kind, target_index, updated_at | kind: VECTOR / LEXICAL；别名到快照索引的映射，发布与回滚只改这里 |
| entity | id, kb_id, canonical_name, aliases, type | 别名以数组或关联表存储 |
| entity_merge | id, kb_id, source_entity_id, target_entity_id, operator, status, created_at, rolled_back_at | K-02 合并记录，可追溯可回滚 |
| relation | id, kb_id, source_id, target_id, type, direction, source_chunk_id, confidence, review_status | source_chunk_id 非空；review_status: PENDING / APPROVED / REJECTED；type 取 K-09 预定义枚举 |
| outbox_event | id, aggregate_id, event_type, payload, status, retry_count, next_retry_at, created_at | status: PENDING / SENT / FAILED |
| dead_letter | id, event_id, reason, created_at, resolved_at, resolution | - |
| review_task | id, type, target_type, target_id, payload, status, decision, operator, created_at, resolved_at | type: PARSE_FAIL / ENTITY_MERGE / GRAPH_RELATION；status: PENDING / RESOLVED |
| eval_question | id, version, query, expected_chunk_ids, expected_doc_ids, expected_snippet, category, note | category: KEYWORD / SEMANTIC / RELATIONAL；跨快照评测以 expected_doc_ids + expected_snippet 为稳定锚点（V-09） |
| eval_run | id, version, snapshot_id, eval_set_version, git_commit, baseline_run_id, created_at, metrics_json | 记录被测快照、评测集版本与代码版本，便于回归对比 |
| eval_case_result | id, run_id, question_id, trace_id, hit, rank, recall_at_k, answer_correct, faithfulness, latency_ms, tokens, cost | trace_id 指向 query_log 可回放 |
| audit_log | id, doc_id, change_type, timestamp, operator, result, error_message, trace_id | change_type: CREATE / UPDATE / DELETE / ACL_UPDATE / BUILD / PUBLISH / ROLLBACK |
| query_log | trace_id, kb_id, actor_id, query, intent, stages_json, answer_json, cited_chunk_ids, model_names, prompt_tokens, completion_tokens, cost, latency_ms, first_token_ms, created_at | R-10、O-08；stages_json 含各阶段候选数、入围数、名次变化与耗时 |
| feedback | id, trace_id, actor_id, rating, comment, created_at | V-08 用户反馈 |
| conversation | id, kb_id, actor_id, created_at, updated_at | A-05 多轮会话 |
| conversation_message | id, conversation_id, role, content, citations_json, created_at | 会话消息 |
| reconcile_diff | id, run_id, document_id, revision_id, store_type, diff_type, status, repaired_at | I-08、O-06；store_type: VECTOR / LEXICAL / GRAPH；diff_type: MISSING / EXTRA / CHECKSUM / VERSION |

`acl` 字段统一为 JSON 数组，元素为 `{"principalType":"USER|ROLE","principalId":"...","permission":"READ|WRITE|ADMIN"}`；唯一数据源是 acl_entry，kb.acl、document.acl、chunk.acl 为物化副本。chunk.acl 在构建时继承文档或空间的有效 ACL，ACL 变更按 D-14 同步。

## 四、功能规格

### 4.1 基础设施

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| E-01 | 工程骨架 | 单模块 Maven 工程，Spring Boot 4.x 启动类，包结构见第二节 | mvn package 通过；GET /actuator/health 返回 UP |
| E-02 | 配置外置化 | 生成模型、Embedding 模型、精排模型及各自版本、pgvector/ES/Neo4j/Redis 地址、切分与检索参数全部走 application.yml 并支持环境变量覆盖 | 全仓库检索无硬编码的模型名、密钥与地址 |
| E-03 | 本地依赖编排 | docker-compose 起 PostgreSQL+pgvector、Elasticsearch+IK、Neo4j、Redis，各带健康检查与数据卷 | 一条命令起全栈，脚本等待全部健康后返回成功 |
| E-04 | 数据迁移 | Flyway 管理 Schema，初始迁移包含第三节全部表与索引 | 迁移可在空库重复执行 |
| E-05 | 统一异常与错误码 | 错误码按域划分：INGEST / CHUNK / BUILD / INDEX / GRAPH / RETRIEVAL / GENERATION / EVAL / AUTH / STORAGE；每个错误码有固定 HTTP 状态映射与用户可见消息 | 单测断言至少 10 个错误码的映射 |
| E-06 | 日志与追踪 | 所有请求生成 traceId，贯穿日志、指标标签、检索 Trace 与审计记录 | 一次问答可用 traceId 检索出全部关联日志 |
| E-07 | 集成测试基座 | Testcontainers 启动真实依赖，测试类提供容器复用与数据清理 | 集成测试可离线重复运行 |
| E-08 | 统一响应与分页约定 | JSON 响应统一为 `{code, message, data, traceId}`（成功 code 为 `OK`，失败为错误码）；分页参数统一 `page`（从 0 起）、`size`（默认 20、上限 100），分页响应统一 `{items, page, size, total}` | 单测断言成功、失败与分页响应结构 |
| E-09 | 外部模型调用治理 | 生成、Embedding、精排三类客户端统一支持超时、指数退避重试与熔断（失败率阈值、冷却时间可配）；每次调用记录模型名与版本、耗时、token 数、成败；Embedding 批量调用，单批失败可重试 | 注入超时样本可观察重试与熔断，指标可见 |
| E-10 | 身份与操作人解析 | 通过 `IdentityProvider` 接口解析请求身份，默认实现读取 `X-User-Id` 与 `X-Roles` 请求头；操作人字段一律取自解析结果，不信任请求体中的操作人 | 无身份请求返回 401；审计中的 operator 与请求头一致 |
| E-11 | 镜像与启动脚本锁定 | docker-compose 镜像固定版本：`pgvector/pgvector:pg16`、自定义 Elasticsearch 镜像（`docker/es/Dockerfile` 固定 ES 8.x 与 IK 分词插件版本）、`neo4j:5`、`redis:7`；端口可用环境变量覆盖；提供 `scripts/up.sh` 与 `scripts/up.ps1` 等待全部健康检查通过后返回 0 | 冷启动脚本成功退出；镜像版本不在文件中浮动 |

### 4.2 文档接入与解析

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| D-01 | 知识空间 | 提供 KB 增删改查与成员可见范围配置；同一 owner 下名称唯一 | 单测覆盖重名返回 409 |
| D-02 | 文档管理 | 文档含标题、来源、标签、归属空间、ACL、当前活动版本；删除为软删并记录操作人与时间 | 删除后默认查询不可见，审计可查到记录 |
| D-03 | 上传格式识别 | 不信任扩展名与客户端 MIME，按文件魔数判定真实类型；压缩包伪装成 PDF 必须被拒 | 内置伪装样本测试被拒 |
| D-04 | 解析器实现 | 实现 Markdown、PDF、HTML、纯文本、CSV、Excel 六类解析器，统一输出带 section_path 与 page_no 的块序列 | 每类一份种子文件，解析结果可断言 |
| D-05 | Excel 语义保留 | 识别多级表头、合并单元格与 Sheet 名，明细表每行输出为含完整表头键值对的记录，并附 Sheet 名与单位 | 单测断言多级表头字段名不丢失 |
| D-06 | OCR 管线 | 扫描件先做纠偏去噪再走版面分析 OCR；产物记录字符混淆率 | 内置低分辨率样本，混淆率有数值输出 |
| D-07 | 三道校验关卡 | 上传关检查空文件、超限、真实类型；解析关统计每页有效字符数、空白页数、U+FFFD 占比；切分关检查空块、超长块、能否独立理解 | 三关各有独立失败码、独立告警指标、独立单测 |
| D-08 | 降级分流 | 校验失败按类型分流：空文件与伪造格式拒绝入库；纯图片 PDF 转 OCR；解析器失败切备用解析器重试；结构化切分异常合并碎片或回退带章节前缀的递归字符切分；部分页面失败记录缺页页码 | 五条分支各有单测 |
| D-09 | 元数据模型 | chunk 必须携带标题层级路径、页码、来源、ACL、文档版本、Embedding 模型名与版本、切分策略版本 | 断言任一 chunk 可反查原文档与原位置 |
| D-10 | 结构化表入库 | 数值型大表同步写入主库关系表，并提供 Text2SQL 或工具查询入口 | 求和与同比查询走关系库而不走向量检索 |
| D-11 | 变更检测 | 事件驱动为主、轮询为兜底；维护源系统 updated_at 与索引时间的差值 | 差值超阈值触发 stale_docs_count 告警 |
| D-12 | 三端删除 | 删除必须同时处理向量索引、元数据库、倒排索引；采用 outbox 事件加幂等消费者 | 删除后三条检索路径均查不到 |
| D-13 | 文档版本更新 | 对已有文档上传新版本生成新的 revision（DRAFT 起步），构建成功后切换 active_revision_id；历史 revision 仍可查询 | 上传新版本后 active 指向新版本，旧版本可查 |
| D-14 | ACL 变更同步 | 修改 KB 或文档 ACL 在同一事务写 outbox 事件，异步更新受影响 chunk 的 acl 字段与向量、倒排索引元数据；同步漂移量计入 acl_mismatch_count | 修改 ACL 后按新 ACL 过滤，旧权限不再召回 |
| D-15 | Text2SQL 安全约束 | 工具查询入口只接受结构化查询请求（指标、维度、过滤条件），由服务端生成参数化只读 SQL，仅允许查询 data_table/data_row 白名单视图；不接受原始 SQL，查询有超时与行数上限 | 原始 SQL 与越权表名被拒 |
| D-16 | OCR 混淆率口径 | 混淆率 = 1 − 正确识别字符数 / 标注样本应有字符数，标注文本随种子语料提供，结果写入解析产物 | 样本输出与标注复算一致 |
| D-17 | 上传与解析阈值 | 文件大小上限、每页最少有效字符数、空白页占比上限、U+FFFD 占比上限、单文件页数上限均可配置并给出初始默认值（见 11.4），三道校验关卡共享同一套配置 | 超限样本触发对应失败码 |

### 4.3 切块

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| C-01 | 策略接口 | 定义 ChunkStrategy 接口与注册表，内置固定窗口、语义切分、结构条款切分、父子块四种实现 | 新增策略不改任何调用方代码 |
| C-02 | 策略版本化 | 每个 chunk 写入 strategy_version；策略参数变更即产生新版本号 | 单测断言 chunk 的策略版本与构建时配置一致 |
| C-03 | 重叠参数 | 重叠比例可配置，仅作用于新构建，不影响历史快照 | 同一文档两个快照的重叠比例可不同 |
| C-04 | 父子块 | 小块用于索引，命中后按 parent_chunk_id 回溯返回完整条款；例外条件与适用范围必须同块 | 内置条款样本，断言例外条款未被切开 |
| C-05 | 相邻块补召回 | 可配置为命中后附带前后相邻块 | 断言返回内容包含相邻块 |
| C-06 | 切分后校验 | 检查空块、超长块、语义不完整；失败块进入人工复核队列 | 三类问题各有单测 |
| C-07 | 元数据继承 | 子块继承父文档的 section_path、页码与 ACL，并可拼接完整标题层级 | 断言子块展示完整层级 |
| C-08 | 策略默认映射与参数 | 按文档类型给出默认策略映射：条款/标题结构文档走结构条款切分，Excel/CSV 按行记录切分，PDF/HTML/文本以带章节前缀的递归字符切分兜底；KB 可配置覆盖；窗口大小、重叠比例、最大 token 数等参数纳入 strategy_version 计算 | 切换策略或参数后 strategy_version 变化 |

### 4.4 版本流水线与构建发布

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| B-01 | 状态机 | Revision、Snapshot、Artifact、Deployment 四类实体各有显式状态机，非法流转抛状态错误 | 状态机单元测试覆盖全部非法迁移 |
| B-02 | 构建编排 | 一次构建依次执行 PARSE、CHUNK、EMBED、INDEX、GRAPH、EVAL 六个阶段，阶段可单独重跑 | 指定阶段重跑不影响其他阶段产物 |
| B-03 | 断点续跑 | 每阶段完成即落库 checkpoint；失败后从最后完成阶段继续，不重复消耗 Embedding 与模型调用 | 中断注入测试，重跑后 Embedding 调用次数不增加 |
| B-04 | 并发互斥 | 活动版本号用 CAS 推进，构建加互斥锁；同时发起两个构建时后者被拒或排队 | 并发发起测试不产生互相覆盖 |
| B-05 | 评测闸门 | 构建结束后跑评测，指标低于配置阈值则快照不进入可发布状态 | 降低评测分可复现发布被拦 |
| B-06 | 发布与回滚 | 发布只切换 deployment 指针并使旧缓存失效；回滚创建新 deployment 记录指向历史快照 | 发布后回滚，检索结果回到旧版本 |
| B-07 | 灰度 | 支持按比例灰度，或新旧索引双跑但只返回旧结果 | 双跑对比时断言两套索引覆盖的文档范围一致 |
| B-08 | 灰度指标 | 灰度期观察 retrieval_hit_rate@k、平均回答延迟、引用准确率、用户负反馈率，阈值可配置 | 触发阈值自动暂停灰度 |
| B-09 | 单文档重建与增量构建 | 单文档重建生成新 revision 并触发 KB 级增量构建：未变更文档复用既有 chunk 与向量，新快照只重算变更文档；构建请求可指定增量（默认）或全量 | 重建单文档后未变更文档 chunk id 不变，快照计数正确 |
| B-10 | 阶段重跑语义 | 重跑某阶段时，下游阶段 checkpoint 作废并按顺序重跑，上游产物不再执行；重跑只作用于该构建任务自身快照 | 重跑 CHUNK 后 PARSE 不重跑、EMBED/INDEX 重新执行 |

### 4.5 索引与写入一致性

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| I-01 | 向量索引 | 基于 Spring AI VectorStore 接入 pgvector，建 HNSW 索引；索引按快照命名，支持别名指向当前生效快照 | 发布与回滚只改别名指向 |
| I-02 | 倒排索引 | Elasticsearch 索引与向量索引共享元数据字段，支持写入、删除、按关键词检索 | 错误码类查询可仅靠 BM25 命中 |
| I-03 | 图索引 | Neo4j 存储实体与关系，支持邻居、N 跳扩展、路径查找；跳数上限可配，默认 3 | 超过上限的扩展被拒绝并返回明确原因 |
| I-04 | 元数据过滤 | 支持按 ACL、文档版本、空间、时间范围过滤，参数化下发到存储层 | 单测断言过滤在召回阶段生效 |
| I-05 | 过滤值类型收敛 | 所有过滤器参数必须先经过类型收敛器，只接受 String、Number、Boolean，拒绝 List、Map、数组与任何嵌套结构，并拒绝含操作符字符的字符串 | 内置注入用例测试，含嵌套 JSON 绕过用例 |
| I-06 | 版本一致性 | Embedding 模型名与版本写入 chunk 与索引元数据，查询前校验；不匹配时拒绝服务或降级到关键词检索 | 换模型不重建索引时，查询行为符合预期且有告警 |
| I-07 | outbox 与幂等 | 业务写操作与 outbox 事件在同一事务提交；投递器异步消费，失败按指数退避重试，超过上限进死信 | 重复投递不产生重复数据 |
| I-08 | 对账与修复 | 定时任务按 (document_id, revision) 比对三套存储的条目数与内容摘要，差异写入修复队列并自动重放 | 人工制造差异后对账能发现并修复 |
| I-09 | 索引健康检查 | 提供接口列出缺失、陈旧、版本不匹配的条目，并可按条目触发重建 | 接口返回预期条目 |
| I-10 | 索引命名与别名约定 | 快照索引统一命名 `{kb_id}_{snapshot_id}`（向量表与 ES 索引同一命名约定），别名统一 `kb_{kb_id}_active`；pgvector 侧用 index_alias 表映射别名到快照表，ES 用原生别名；查询只读别名 | 发布与回滚只改别名映射 |
| I-11 | outbox 重试与死信参数 | 最大重试次数、初始退避、最大退避、投递轮询间隔可配置并给出默认值（见 11.4）；超限事件进 dead_letter 并记录原因；重投重置重试计数 | 达到上限进入死信，redrive 后消费成功 |

### 4.6 知识图谱构建

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| K-01 | 实体归一化 | 维护实体别名表，同一实体的多种写法归到同一 ID | 别名归一单测 |
| K-02 | 实体合并审核 | 疑似同一实体的候选进入人工审核队列，审核通过后写合并记录 | 合并可追溯可回滚 |
| K-03 | 消歧 | 同名不同义不合并，靠类型与上下文区分 | 同名异义样本不合并 |
| K-04 | 关系抽取 | 规则与模型双通道抽取，关系带方向与置信度，方向错误可被校验规则发现 | 方向错误样本能被检出 |
| K-05 | 关系溯源 | 每条关系必须带 source_chunk_id，可反查原文 | 关系缺失可被反向检出 |
| K-06 | 图查询 | 邻居、N 跳扩展、路径查找三类接口，跳数上限可配 | N 跳接口在超限时返回明确错误 |
| K-07 | 三路融合 | 图谱召回结果与 BM25、向量结果进入同一个融合器 | 一次查询可观察到三路候选数 |
| K-08 | 图谱质量评估 | 抽样标注统计实体准确率、关系准确率、方向错误率；抽样数可配（默认 100），各率分母均为抽样条数 | 评估脚本输出三个数字及其分母 |
| K-09 | 关系类型与双通道冲突 | 关系类型使用预定义枚举（PART_OF、DEPENDS_ON、CAUSES、DEFINED_AS、BELONGS_TO），方向由枚举语义固定；规则与模型双通道结果按 (source, target, type) 去重取高置信度，置信度低或方向不一致的候选进入复核队列，不写入生效关系 | 冲突样本进入审核且不生效 |

### 4.7 检索编排

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| R-01 | 查询预处理 | 归一化并做意图分类：KEYWORD / SEMANTIC / RELATIONAL，分类结果写入 Trace | 单测断言三类样本分类正确 |
| R-02 | 查询改写 | 查询改写与 HyDE 做成开关，关闭时行为完全回到基线 | 开关前后对比可复现 |
| R-03 | 多路召回 | BM25、Dense、图谱三路并行，各有独立超时与独立降级；一路失败不影响整体 | 断掉一路后仍能返回结果并标注降级 |
| R-04 | RRF 融合 | 只用名次不用分数，每路贡献 1/(k+rank)，k 可配默认 60；代码注释说明为何不加权求和 | 单测用构造列表断言融合顺序 |
| R-05 | 精排 | Cross-encoder 对 Top-N 重排收敛到 Top-K，精排前后名次变化写入 Trace | Trace 中可见名次变化 |
| R-06 | 上下文组装 | 选取、去重、压缩、截断并分配引用编号；组装结果可完整查看，包括被截断掉的条目 | 提供组装结果查看接口 |
| R-07 | 流式输出 | 流式接口首字节延迟可测；客户端断开后后台任务按策略继续或取消 | 断连不泄漏线程 |
| R-08 | 降级话术 | 召回为空或置信度低于阈值时，明确说明证据不足而非强行作答 | 低质量样本输出降级话术 |
| R-09 | 缓存 | 查询级与片段级缓存，发布新版本后相关缓存全部失效 | 发布后不返回旧版本内容 |
| R-10 | 检索 Trace | 记录每一步的候选数、入围数、名次变化、耗时、命中的 chunk | Trace 接口可完整回放一次查询 |
| R-11 | 意图路由与精确匹配保送 | KEYWORD 意图强制启用 BM25 路；查询原串（错误码、编号、型号）完整出现在 chunk 原文时记为 exact_match 并保送进入融合候选前列，不因 RRF 名次被挤出 Top-K；存在 exact_match 时最终 Top1 必须为精确命中项，精排不得将其降出 Top1 | 错误码样本最终 Top1 为精确命中块 |
| R-12 | 检索参数初始值 | 每路召回上限、精排 Top-N、最终 Top-K、RRF k、各路超时、相邻块补召回数量均配置化并给出初始默认值（见 11.4）；评测集建立前不得调优，评测报告须注明所用参数 | 配置项齐全，报告含参数表 |
| R-13 | 缓存键与失效策略 | 缓存键必须包含 kb_id、生效部署版本与过滤条件摘要；发布或回滚切换部署版本即切换键空间，同时显式删除受影响 kb 的查询级与片段级缓存；Redis 不可用时降级为进程内有界缓存（容量与 TTL 可配） | 发布后旧版本缓存不命中；停 Redis 后查询可用 |

### 4.8 答案生成与引用

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| A-01 | Prompt 组装 | 组装内容包含问题、编号化证据块、禁止超出证据的指令、证据边界标记 | Prompt 可通过接口查看 |
| A-02 | 引用回链 | 答案中的引用编号映射回 chunk 与原文位置，可跳转到原文 | 引用编号全部可解析 |
| A-03 | 结构化输出 | 答案以固定结构返回并做格式校验，不合规则自动重试，重试次数计入指标 | 注入非法格式样本可观察重试 |
| A-04 | 证据不足声明 | 证据不足时答案显式标注，且与有依据的部分区分 | 低质样本输出符合预期 |
| A-05 | 会话与压缩 | 多轮会话在上下文超窗时按策略压缩，保留关键信息与引用 | 长会话不溢出且引用不丢 |
| A-06 | 问答请求与响应契约 | /api/query 与 /api/query/stream 请求含 kbId、query、sessionId（可选）、topK（可选）、filters（可选，经类型收敛）；响应含 answer、citations（编号、chunkId、docId、title、pageNo、sectionPath、quote）、insufficientEvidence、traceId | 响应字段校验通过，sessionId 可续接上下文 |
| A-07 | 流式事件协议 | /api/query/stream 使用 SSE（text/event-stream），事件依次为 meta（traceId）、delta（文本增量）、citation、done（token 与耗时）、error；首字节延迟以首字节到达计；客户端断开后取消下游模型调用并释放线程 | 事件序列可断言，断连后线程数回落 |
| A-08 | 会话压缩策略 | 会话超过上下文 token 阈值时，保留最近 N 轮原文与全部引用，较早轮次压缩为摘要并保留引用映射与证据不足标记；会话与消息落库（conversation / conversation_message） | 长会话不超窗且旧引用可解析 |

### 4.9 评测

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| V-01 | 评测集 | 提供标注规范文档；内置不少于 50 条、目标 120 条的问答题，覆盖三类查询；可版本化 | 评测集文件与规范文档入库 |
| V-02 | 检索指标 | 计算 Recall@K、Hit Rate@K、MRR、NDCG，能区分召回不足与排序不佳 | 构造样本可区分两种情况 |
| V-03 | 索引指标 | 用精确检索作为对照，计算 ANN 近邻召回率 | 输出近邻召回率数值 |
| V-04 | 生成指标 | Faithfulness、答案正确性、引用准确率，带人工复核抽样流程 | 抽样流程可执行 |
| V-05 | 端到端指标 | P50、P95、P99、首字节延迟、单次问答 token 成本；成本按模型与条数拆分 | 报告含延迟与成本两项 |
| V-06 | 回归流水线 | 构建完成后与 CI 内自动执行评测，结果与基线 run 对比，超阈值失败 | CI 产出对比报告 |
| V-07 | 对比报告 | 报告必须包含改前对几条、共几条、改后对几条，以及误报条数 | 报告模板缺分母即校验失败 |
| V-08 | 失败样本回流 | 用户负反馈自动写入失败集，失败集可一键转成评测题 | 回流路径可演示 |
| V-09 | 评测集稳定锚点 | 评测题期望命中以 (expected_doc_ids, expected_snippet) 为稳定锚点，评估时解析到被测快照的 chunk；expected_chunk_ids 仅记录标注时快照的解析结果 | 跨快照重建后同一评测题仍可判定 |
| V-10 | 报告矩阵与误报口径 | 对比矩阵固定为改前对/改后对、改前对/改后错（回归条数）、改前错/改后对（修复条数）、改前错/改后错四格；误报条数 = 自动判定正确且人工复核错误的条数，分母为自动判定正确的条数；所有百分比附分子与分母；无基线时报告标注“无基线”并单独输出当前指标 | 报告缺任一分子或分母时模板校验失败 |
| V-11 | 评测执行入口 | 提供可被任意 CI 调用的统一命令（如 scripts/eval.sh 及 scripts/eval.ps1，或 mvn -P eval verify），输出 run 记录与对比报告；无 Docker 时跳过集成评测并返回明确退出码 | 本地与 CI 输出同一报告结构 |

### 4.10 可观测性与运营

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| O-01 | 索引链路指标 | 暴露 index_lag_seconds、failed_updates_total、dlq_size、stale_docs_count、index_success_rate、partial_index_count、acl_mismatch_count、source_to_queue_lag_seconds、queue_to_index_lag_seconds，全部带告警阈值 | 指标端点可抓取 |
| O-02 | 问答链路指标 | 暴露 retrieval_hit_rate@k、平均回答延迟、引用准确率、用户负反馈率 | 指标端点可抓取 |
| O-03 | 链路追踪 | 使用 Micrometer 与 OpenTelemetry 兼容指标，Trace 中包含检索各阶段 | 一次问答可在追踪视图展开 |
| O-04 | 死信处理台 | 提供死信列表、原因归类、重投接口，并支持定期巡检 | 死信不积压，巡检有记录 |
| O-05 | 人工复核队列 | 解析失败、实体合并、图谱关系三类复核任务，结论回写系统 | 复核结论影响后续行为 |
| O-06 | 对账与修复可视化 | 对账差异列表与修复过程可查 | 接口可返回修复历史 |
| O-07 | 指标口径与告警阈值配置 | 指标类型、单位、标签与口径按 11.5 指标表实现；告警阈值走配置（kb.observability.alerts.*）并可导出 Prometheus 规则；延迟类指标用 histogram 暴露以支持 P50/P95/P99 | 端点含全部定义指标，阈值可覆盖 |
| O-08 | 查询日志与成本统计 | 每次检索与问答落一条 query_log（traceId、各阶段候选数与耗时、模型名与版本、token、成本）；成本按模型单价配置计算，可按模型与条数拆分 | 可按 traceId 查回记录与成本 |

### 4.11 权限与审计

| 编号 | 需求 | 行为规格 | 验收 |
|---|---|---|---|
| S-01 | 权限模型 | 用户、角色、知识空间三级 ACL，支持空间级与文档级两种粒度 | 权限判定有单测 |
| S-02 | 召回前过滤 | 权限与版本过滤在候选召回阶段完成，无权限片段不进入候选集也不进入 Prompt | 单测断言无权限内容不出现在候选集 |
| S-03 | 审计日志 | 写操作记录 doc_id、change_type、timestamp、operator、result、error_message、trace_id | 可按任一字段检索 |
| S-04 | 上传安全 | 类型嗅探、大小限制、内容扫描、路径穿越防护 | 恶意样本入库被拦 |
| S-05 | 密钥与脱敏 | 密钥走环境变量或密钥服务；日志、Trace、审计中不出现密钥与敏感原文 | 扫描日志无密钥字符串 |
| S-06 | Prompt 注入防护 | 检索到的文档按不可信输入处理，文档内容不能改变系统行为 | 文档中植入指令的样本不影响输出行为 |
| S-07 | ACL 结构与判定规则 | 默认拒绝；principalType 支持 USER 与 ROLE，permission 为 READ / WRITE / ADMIN；有效权限由 KB 级与文档级 ACL 合并判定，无任何条目的资源仅 owner 与 ADMIN 可见；请求身份来自 E-10 | 单测覆盖 owner、成员、角色、无权四种判定 |
| S-08 | 审计检索接口 | 审计日志支持按文档、操作类型、操作人、时间范围、traceId 组合检索并分页；写操作失败也记录 result=FAILED 与 error_message | 各字段检索有测试 |

## 五、HTTP 接口清单

| 方法与路径 | 说明 | 关键返回 |
|---|---|---|
| POST /api/kbs | 创建知识空间 | kb 对象 |
| GET /api/kbs/{id}/documents | 文档列表 | 分页结果 |
| POST /api/documents | 上传文档并触发解析 | parse_status、失败原因、revision_id |
| GET /api/documents/{id}/chunks | 查看切片与元数据 | chunk 列表，含策略与版本字段 |
| POST /api/documents/{id}/rebuild | 重建指定文档的切片 | build_task_id |
| POST /api/builds | 发起构建 | build_task_id |
| GET /api/builds/{id} | 查询构建阶段与断点 | stage、checkpoint、error |
| POST /api/deployments | 发布快照 | deployment 对象，含是否过评测闸门 |
| POST /api/deployments/{id}/rollback | 回滚 | 新 deployment 对象 |
| POST /api/search | 仅检索不生成 | 候选列表、融合与精排过程、Trace |
| POST /api/query | 同步问答 | 答案、引用、检索链路 |
| POST /api/query/stream | 流式问答 | 事件流，含首字节时间 |
| GET /api/traces/{traceId} | 检索链路回放 | 各阶段候选数与耗时 |
| POST /api/eval/runs | 发起评测 | run 对象与指标 |
| GET /api/eval/runs/{id}/report | 对比报告 | 分子分母与误报条数 |
| POST /api/reconcile | 手动触发对账 | 差异条目数 |
| GET /api/dead-letters | 死信列表 | 分页结果 |
| POST /api/dead-letters/{id}/redrive | 重投 | 处理结果 |
| GET /api/review-tasks | 人工复核队列 | 分页结果 |
| POST /api/review-tasks/{id} | 复核回写 | 处理结果 |
| GET /api/kbs | 知识空间列表 | 分页结果 |
| GET /api/kbs/{id} | 空间详情 | kb 对象 |
| PUT /api/kbs/{id} | 更新空间 | kb 对象 |
| DELETE /api/kbs/{id} | 删除空间（有文档时默认拒绝，可配级联软删） | 处理结果 |
| PUT /api/kbs/{id}/acl | 设置空间 ACL 与成员 | kb 对象 |
| GET /api/documents/{id} | 文档详情（含当前 revision） | 文档对象 |
| PUT /api/documents/{id} | 更新元数据与 ACL | 文档对象 |
| DELETE /api/documents/{id} | 软删文档并触发三端删除 | 处理结果 |
| POST /api/documents/{id}/revisions | 上传新版本 | revision_id、parse_status |
| GET /api/documents/{id}/revisions | 版本历史 | 分页结果 |
| GET /api/kbs/{id}/deployments | 发布历史与当前生效 | 分页结果 |
| PUT /api/deployments/{id}/gray | 设置灰度比例或进入双跑 | deployment 对象 |
| POST /api/deployments/{id}/pause | 暂停灰度 | deployment 对象 |
| POST /api/deployments/{id}/resume | 恢复灰度 | deployment 对象 |
| POST /api/builds/{id}/stages/{stage}/rerun | 重跑指定阶段 | build_task_id |
| GET /api/traces/{traceId}/context | 查看上下文组装结果（含被截断条目） | 组装结果 |
| GET /api/traces/{traceId}/prompt | 查看最终 Prompt | Prompt 文本 |
| POST /api/feedback | 提交用户反馈 | 处理结果 |
| GET /api/eval/questions | 评测题列表 | 分页结果 |
| POST /api/eval/questions | 新增或导入评测题 | 评测题对象 |
| GET /api/eval/failed-samples | 失败样本列表 | 分页结果 |
| POST /api/eval/failed-samples/promote | 失败样本一键转评测题 | 生成的评测题 |
| GET /api/audit-logs | 审计检索 | 分页结果 |
| GET /api/reconcile/diffs | 对账差异列表 | 分页结果 |
| GET /api/reconcile/history | 修复历史 | 分页结果 |
| GET /api/index/health | 索引健康检查 | 缺失、陈旧、版本不匹配条目 |
| POST /api/index/rebuild | 按条目触发重建 | build_task_id |
| GET /api/graph/entities/{id}/neighbors | 邻居查询 | 邻居列表 |
| GET /api/graph/entities/{id}/expand | N 跳扩展（hops 受上限约束） | 子图结果 |
| GET /api/graph/path | 路径查找 | 路径 |
| POST /api/structured-query | 结构化表查询（Text2SQL 入口，D-15） | 查询结果 |
| GET /api/conversations/{id} | 会话消息与引用 | 消息列表 |

所有接口的身份解析见 E-10；列表接口统一使用 E-08 的分页参数与响应结构；异步任务类接口（构建、评测、对账）返回 202 与任务 ID。

## 六、硬性设计约束

以下每条都对应一类真实故障，实现时必须逐条满足并有对应测试。

| 编号 | 约束 | 原因 |
|---|---|---|
| H-01 | 切分策略版本必须写入每个 chunk 的元数据 | 否则策略变更后历史数据无法归因，召回指标全部失真 |
| H-02 | Embedding 模型名与版本必须入库，查询前校验 | 模型更换后不重建索引会表现为检索结果莫名变差，排查成本极高 |
| H-03 | 权限过滤必须在召回阶段完成 | 先召回再让模型忽略等于把无权数据送进模型与日志 |
| H-04 | 过滤值必须经类型收敛器处理，拒绝嵌套结构 | 这是向量库过滤器注入漏洞的利用面，会导致跨租户数据泄露 |
| H-05 | 版本更新顺序为写入并校验新版本、再切换活动版本、最后按文档与版本清理旧数据 | 先删再写在写入失败时会导致新旧两个版本都查不到 |
| H-06 | 文档删除必须三端一致：向量索引、元数据库、倒排索引 | 漏掉任一端都会出现已删除内容仍被召回 |
| H-07 | 索引发布采用新建索引加别名切换，禁止原地覆盖线上索引 | 原地重建中断会导致线上不可用且无回退路径 |
| H-08 | 上下文组装后必须可查看最终进入请求的内容 | 大量召回正常但答案错误的问题出在组装环节的截断与去重 |
| H-09 | 精排不得用于弥补召回不足 | 候选集中没有正确片段时重排无能为力，评测须分两段统计 |
| H-10 | 所有效果结论必须来自固定评测集并给出分母 | 无分母的百分比无法复算，等于没有结论 |
| H-11 | 三套存储的写入必须经 outbox，禁止在业务事务内直连外部存储 | 直连会把外部存储的失败传导成业务失败，且无法重放 |
| H-12 | 检索到的文档内容一律按不可信输入处理 | 文档内嵌指令可能改变系统行为 |
| H-13 | Text2SQL 只读白名单，禁止接收原始 SQL | 原始 SQL 入口等于暴露存储层，且绕过过滤值收敛 |
| H-14 | ACL 变更必须走 outbox 同步到三端元数据 | chunk.acl 是召回前过滤的依据，物化副本滞后会继续召回旧权限数据 |

## 七、非功能需求

**性能**：为检索链路设定 P99 延迟目标与首字节延迟目标并在压测中验证；批量导入给出吞吐指标（每小时处理页数）。两者都要在评测报告中给出实测值与测试条件。初始目标基线：POST /api/search P99 ≤ 1.5s；POST /api/query/stream 首字节 ≤ 2s；POST /api/query 同步 P99 ≤ 8s；批量导入 ≥ 5000 页/小时。测试条件统一为单实例 8C16G、依赖同机 docker-compose、模型为配置的测试模型、数据取种子语料及其放大集；实际条件须随实测值一并写入评测报告。

**容量**：单知识空间上限按 10,000 文档、2,000,000 chunk 设计；超出后调整 HNSW 参数（m、ef_construction）、top-k 上限、缓存容量与图跳数上限，调整须以评测数据为依据并记录在报告中。

**可靠性**：构建可中断续跑；发布可回滚；单路召回失败可降级不整体失败；外部模型超时有重试与熔断；消息消费幂等。

**安全**：权限过滤在召回前生效；过滤值类型收敛；上传做类型嗅探与内容扫描；密钥不落代码不落日志；检索内容按不可信输入处理。

**成本**：单次问答的 token 成本可按模型与条数拆分统计；Embedding 调用量与索引重建成本单独统计。

**可移植**：生成、Embedding、精排三类模型配置化，换模型不改业务代码；向量库通过 VectorStore 抽象隔离，pgvector 为当前唯一实现。

## 八、实施顺序与完成定义

以下顺序按依赖关系排列，不是时间安排。前一阶段未达成完成定义，不得进入下一阶段。

**阶段一　数据与索引地基**：完成 4.1 全部、4.2 的 D-01 至 D-09 与 D-13、D-16、D-17、4.3 全部、4.5 的 I-01、I-02、I-04、I-05、I-06、I-10，以及第三节全部表结构。完成定义：能用固定种子文件跑通上传、解析、切块、写入向量与倒排索引，并能从数据库查出带完整元数据的 chunk。

**阶段二　检索闭环**：完成 4.4 的 B-01 至 B-03、B-06 与 B-09、B-10，4.5 的 I-07、I-08、I-11，4.7 的 R-01、R-03、R-04、R-06、R-08、R-09、R-10、R-11、R-12、R-13，4.8 全部，4.11 全部，以及 4.2 的 D-14。完成定义：能用 /api/search 返回带引用的检索结果，能用 /api/query 返回带引用回链的答案，发布与回滚可演示且检索 Trace 可回放。

**阶段三　评测与可观测**：完成 4.9 全部、4.10 的 O-01 至 O-03 与 O-07、O-08、4.4 的 B-04、B-05。完成定义：存在一份不少于 50 条的评测集与一份评测报告，报告含分子分母与误报条数，CI 内跑评测并能对基线对比。

**阶段四　图谱与灰度**：完成 4.6 全部、4.7 的 R-02、R-05、R-07，4.4 的 B-07、B-08，4.10 的 O-04 至 O-06，4.2 的 D-10 至 D-12 与 D-15，4.5 的 I-03、I-09。完成定义：图谱召回能进入三路融合并产出可对比的评测报告，灰度可暂停与回滚。

## 九、最终验收清单

- [ ] docker-compose 一条命令起全部依赖并通过健康检查
- [ ] 上传六类格式文件均能解析并落出带完整元数据的 chunk
- [ ] 伪装格式的文件被拒绝且有审计记录
- [ ] 索引可重建、可回滚，重建期间线上查询不中断
- [ ] 过滤值注入用例被类型收敛器拒绝
- [ ] 无权限内容不出现在候选集与 Prompt 中
- [ ] 一次问答的完整检索链路可通过 traceId 回放
- [ ] 评测报告含改前改后分子分母与误报条数
- [ ] 索引链路与问答链路的指标均已暴露并可告警
- [ ] 所有核心链路具备自动化测试
- [ ] Excel 多级表头字段不丢失，OCR 混淆率有数值输出且可复算
- [ ] 断点续跑重跑后 Embedding 调用次数不增加
- [ ] 发布、回滚、灰度非法状态迁移返回 409，发布与回滚只改别名映射
- [ ] 评测闸门拦截可复现，报告字段含全部分子分母与误报口径
- [ ] 死信可重投，人为制造的存储差异可被对账发现并修复
- [ ] 文档注入指令的样本不改变输出行为；无身份、无权限请求返回 401、403
- [ ] 会话超窗压缩后旧引用仍可解析

## 十、技术依据与查阅链接

- Spring AI 2.0.0 GA 官方说明（advisor 链、ChatClient、MCP、可观测性）：https://spring.io/blog/2026/06/12/spring-ai-2-0-0-GA-available-now
- Spring AI 官方仓库与版本兼容表：https://github.com/spring-projects/spring-ai
- Spring AI 文档（VectorStore 接口与各实现）：https://docs.spring.io/spring-ai/reference/api/vectorstore/vector-store.html
- 向量库过滤器注入漏洞 CVE-2026-145153 与修复版本：https://github.com/langchain4j/langchain4j/security/advisories/GHSA-6wgf-c23j-fj2v
- pgvector 官方文档（HNSW、索引参数）：https://github.com/pgvector/pgvector
- Elasticsearch 官方文档：https://www.elastic.co/docs/
- Neo4j Java Driver 与 Cypher 查询：https://neo4j.com/docs/java-manual/current/
- 检索质量指标口径与排查链路参考：https://javaguide.cn/ai/interview-questions/rag-interview-questions.html
- 知识库更新与一致性策略参考：https://javaguide.cn/ai/rag/rag-knowledge-update.html
- 文档处理与切分策略参考：https://javaguide.cn/ai/rag/rag-document-processing.html

## 十一、补充约定与口径

本节补充前述规格未明确、实现时必然遇到的口径与默认值，与第四节同级。

### 11.1 通用约定

- 主键使用 UUID 字符串；时间一律 UTC、ISO-8601 带 `Z`，数据库用 `timestamptz`。
- 响应包装、分页、异步返回码按 E-08：`POST /api/builds`、`POST /api/eval/runs`、`POST /api/reconcile` 返回 202 与任务 ID。
- HTTP 状态约定：400 参数或类型收敛失败，401 无身份，403 无权限，404 不存在，409 状态冲突或构建互斥，413 超限，415 类型不符，422 校验关卡或评测闸门拦截，503 依赖或模型不可用。
- 写接口（上传、更新、删除、发布、回滚、ACL 变更、复核回写）都必须写 audit_log，凡涉及索引变更的同时写 outbox。
- traceId 由入口过滤器生成（请求头 `X-Trace-Id` 可透传），贯穿响应包装、query_log、audit_log 与日志 MDC。
- 模型版本标识统一为 `{model}@{version}`，Embedding 写入 chunk.embedding_version 与索引元数据，查询前逐项比对（I-06）。

### 11.2 错误码基线

| 错误码 | HTTP | 用户可见消息 |
|---|---|---|
| INGEST_EMPTY_FILE | 400 | 文件为空 |
| INGEST_TOO_LARGE | 413 | 文件超过大小或页数限制 |
| INGEST_UNSUPPORTED_TYPE | 415 | 不支持的文件类型 |
| INGEST_TYPE_MISMATCH | 415 | 文件真实内容与声明格式不符 |
| CHUNK_VALIDATION_FAILED | 422 | 切分结果未通过校验，已转人工复核 |
| BUILD_STATE_INVALID | 409 | 当前状态不允许该操作 |
| BUILD_LOCKED | 409 | 该知识空间已有构建进行中 |
| BUILD_STAGE_FAILED | 500 | 构建阶段失败，可从断点重试 |
| INDEX_MODEL_MISMATCH | 409 | 索引 Embedding 版本与当前配置不匹配 |
| GRAPH_HOPS_EXCEEDED | 400 | 跳数超过上限 |
| RETRIEVAL_FILTER_INVALID | 400 | 过滤条件不合法 |
| GENERATION_FORMAT_INVALID | 502 | 生成结果格式不合规（重试耗尽后返回） |
| EVAL_GATE_FAILED | 422 | 评测指标未达阈值，快照不可发布 |
| AUTH_UNAUTHENTICATED | 401 | 未识别请求身份 |
| AUTH_FORBIDDEN | 403 | 无权访问该资源 |
| STORAGE_UNAVAILABLE | 503 | 存储服务暂不可用 |

消息为默认文案，可按错误码配置本地化；E-05 的至少 10 个映射单测覆盖本表前 10 个即可。

### 11.3 状态机补充

B-01 要求的四类实体状态与迁移如下，未列出的迁移一律抛 BUILD_STATE_INVALID。

| 实体 | 状态与迁移 |
|---|---|
| document_revision | DRAFT → PARSED → CHUNKED → BUILT；任一跳失败 → FAILED，重试从最后完成阶段继续；新上传产生新的 DRAFT 记录，不重置旧记录 |
| build_task | PENDING → RUNNING → SUCCEEDED；RUNNING → FAILED →（断点续跑）RUNNING；PENDING 或 RUNNING → CANCELLED |
| snapshot | BUILDING → VALIDATED（评测闸门通过）或 REJECTED（闸门未通过）或 FAILED（构建失败）；VALIDATED → PUBLISHED → ROLLED_BACK；ROLLED_BACK → PUBLISHED（重新发布同一历史快照） |
| artifact | CREATED → VERIFIED；VERIFIED → PURGED（旧快照清理）；校验不通过 → INVALID |
| deployment | 直接全量：新建 ACTIVE（原 ACTIVE 置 SUPERSEDED）；灰度：新建 GRAYING（原 ACTIVE 保持）→ ACTIVE（原 ACTIVE 置 SUPERSEDED）或 PAUSED → GRAYING 或 ROLLED_BACK；ACTIVE → SUPERSEDED 或 ROLLED_BACK（回滚时新建一条 ACTIVE 记录指向历史快照） |

补充约束：

- 每个 kb 任何时刻至多一条 ACTIVE deployment；灰度期允许一条 ACTIVE（旧）加一条 GRAYING（新）。
- 发布只能指向 VALIDATED 或 ROLLED_BACK 的 snapshot；指向 REJECTED 时抛 EVAL_GATE_FAILED。
- 回滚不删除历史记录：新建 deployment（ACTIVE、指向历史 snapshot），被回滚记录置 ROLLED_BACK 并写 rolled_back_at，其余字段不改。

### 11.4 默认值与配置键

所有键绑定到 `kb.*` 前缀，可由环境变量覆盖（E-02）。以下为初始基线，建立评测集并完成基线评测前不得调优。

| 配置键 | 说明 | 初始默认 |
|---|---|---|
| kb.ingest.max-file-size | 单文件大小上限 | 50MB |
| kb.ingest.max-pages | 单文件页数上限 | 500 |
| kb.ingest.min-chars-per-page | 每页最少有效字符数 | 20 |
| kb.ingest.max-blank-page-ratio | 空白页占比上限 | 0.30 |
| kb.ingest.max-replacement-char-ratio | U+FFFD 占比上限 | 0.05 |
| kb.ingest.stale-threshold | 文档陈旧判定阈值 | 24h |
| kb.chunk.window-tokens | 固定窗口大小 | 400 |
| kb.chunk.overlap-ratio | 重叠比例 | 0.15 |
| kb.chunk.max-tokens | 超长块阈值 | 1024 |
| kb.chunk.adjacent-blocks | 相邻块补召回数量 | 0 |
| kb.build.on-concurrency | 并发构建策略（reject / queue） | reject |
| kb.outbox.max-retry | 最大重试次数 | 5 |
| kb.outbox.base-delay / max-delay / poll-interval | 退避与轮询 | 1s / 5m / 1s |
| kb.retrieval.bm25-top-k / dense-top-k / graph-top-k | 每路召回上限 | 50 / 50 / 20 |
| kb.retrieval.fusion-k | RRF k | 60 |
| kb.retrieval.rerank-top-n | 精排输入数 | 50 |
| kb.retrieval.final-top-k | 最终返回条数 | 5 |
| kb.retrieval.path-timeout-ms | 单路召回超时 | 2000 |
| kb.retrieval.rewrite-enabled / hyde-enabled | 改写与 HyDE 开关（R-02） | false / false |
| kb.retrieval.insufficient-evidence-threshold | 降级话术阈值 | 0.35（待评测集校准） |
| kb.cache.query-ttl / chunk-ttl / local-max-entries | 缓存 TTL 与进程内降级容量 | 300s / 3600s / 10000 |
| kb.session.max-context-tokens / retain-turns | 会话压缩 | 8000 / 3 |
| kb.graph.max-hops / eval-sample-size | 图跳数上限与图谱评估抽样数 | 3 / 100 |
| kb.model.<kind>.timeout / retries / cb-failure-rate / cb-open-seconds | 外部模型调用治理（kind: generation、embedding、rerank） | 30s / 2 / 0.5 / 30 |
| kb.model.<kind>.price-input-per-1k / price-output-per-1k | 成本单价（金额统一为元） | 无默认，由部署方配置 |
| kb.eval.k | 检索指标 K | 10 |
| kb.eval.gate.min-recall-at-k / min-faithfulness / min-citation-accuracy | 评测闸门阈值（B-05） | 0.80 / 0.75 / 0.85 |
| kb.eval.human-sample-ratio | 生成指标人工复核抽样比例 | 20%（不少于 20 条） |
| kb.deploy.gray-evaluate-window | 灰度指标评估窗口（B-08） | 15m |
| kb.reconcile.interval | 定时对账周期（I-08） | 1h |
| kb.observability.alerts.* | 各指标告警阈值，见 11.5 | 见 11.5 表 |

### 11.5 指标口径

指标名中的 @k 在 Prometheus 端点转写为 `_at_k`（并带 k 标签值）。所有指标在不适用时不计算分母为零的比率。

| 指标 | 类型 | 口径 | 默认告警 |
|---|---|---|---|
| index_lag_seconds | gauge | now − 最近一次成功索引写入时间（秒） | > 300s |
| source_to_queue_lag_seconds | gauge | 最老 PENDING outbox 事件的 created_at 距 now（无 PENDING 为 0） | > 60s |
| queue_to_index_lag_seconds | gauge | 最老 PENDING 事件从 created_at 起已等待时间（无 PENDING 为 0） | > 300s |
| failed_updates_total | counter | 索引写入与投递失败次数累计（含重试） | 5 分钟增量 > 10 |
| dlq_size | gauge | 未解决 dead_letter 条数 | > 0 |
| stale_docs_count | gauge | now − document.updated_at > 阈值且索引完成时间早于 updated_at 的文档数 | > 0 |
| index_success_rate | gauge | 5 分钟窗口内成功写入次数 / 写入尝试次数（分母含失败） | < 0.99 |
| partial_index_count | gauge | 三端条目数或摘要不一致的 (document_id, revision) 数 | > 0 |
| acl_mismatch_count | gauge | chunk.acl 与所属文档当前 ACL 摘要不一致的文档数 | > 0 |
| retrieval_hit_rate@k | gauge | 5 分钟窗口内 top-k 非空查询数 / 总查询数（分母含空结果） | < 0.80 |
| answer_latency_seconds | histogram | 问答端到端耗时，P50/P95/P99 由 histogram 计算 | P99 > 8s |
| first_token_seconds | histogram | 流式首字节耗时 | P95 > 2s |
| citation_accuracy | gauge | 抽样复核为正确的引用数 / 抽样复核引用总数（分母为抽样数） | < 0.85 |
| negative_feedback_rate | gauge | 窗口内负反馈数 / 反馈总数（无反馈时不计算） | > 0.10 |
| retrieval_stage_duration_seconds{stage} | histogram | 各阶段耗时：rewrite、bm25、dense、graph、fusion、rerank、assemble | — |

### 11.6 交付物路径、种子语料与夹具清单

| 路径 | 内容 | 用途 |
|---|---|---|
| docker-compose.yml | 本地依赖编排（E-03、E-11） | 一条命令起全栈 |
| docker/es/Dockerfile | Elasticsearch 8.x + IK 分词插件镜像构建 | E-03、E-11 |
| scripts/up.sh / up.ps1 | 启动并等待全部健康检查通过 | E-03、E-11 |
| scripts/eval.sh / eval.ps1 | 统一评测入口（V-11） | CI 调用 |
| samples/seed/policy.md | 含多级标题与例外条款的条款型文档 | D-04、C-04 |
| samples/seed/manual.pdf | 文本型 PDF | D-04 |
| samples/seed/scan_lowres.pdf + scan_lowres.gt.txt | 低分辨率扫描件及标注文本 | D-06、D-16 |
| samples/seed/guide.html | HTML 文档 | D-04 |
| samples/seed/faq.txt | 纯文本文档 | D-04 |
| samples/seed/metrics.csv | CSV 文档 | D-04 |
| samples/seed/sales.xlsx | 多级表头、合并单元格、多 Sheet、带单位 | D-05 |
| samples/seed/kpi_monthly.xlsx | 数值型大表 | D-10、D-15 |
| samples/seed/fake.pdf | ZIP 伪装成 PDF 的样本 | D-03、D-07、D-08 |
| samples/seed/injection.md | 文档内嵌指令的注入样本 | S-06 |
| samples/seed/graph_entities.md | 实体别名、同名异义样本 | K-01、K-03 |
| samples/seed/graph_relations.md | 关系方向错误样本 | K-04、K-05 |
| eval/questions-v1.jsonl | ≥50 条、目标 120 条评测题，含 expected_doc_ids、expected_snippet、category | V-01、V-09 |
| docs/eval-annotation-guide.md | 标注规范文档 | V-01 |
| docs/eval-report.md | 评测报告（由 V-11 命令生成） | V-05、V-07 |

### 11.7 其他口径补充

- 灰度路由：按 `hash(actor_id + kb_id) % 100 < gray_ratio` 命中灰度；双跑模式新索引只写影子结果并记录对比指标，响应仍来自旧索引；触发 B-08 阈值时 deployment 自动转 PAUSED 并记录触发指标与时间。
- 构建互斥：用 PostgreSQL 行锁或 advisory lock 实现（不依赖 Redis），被拒返回 409 BUILD_LOCKED；CAS 推进活动指针失败同样返回 409。
- 评测闸门联动：构建结束的 EVAL 阶段低于阈值时 snapshot 置 REJECTED，发布接口对该快照返回 422 EVAL_GATE_FAILED。
- 查询范围：/api/query 与 /api/search 未指定 kbId 时限定当前用户有权限的全部空间；指定 kbId 时先校验 READ 权限，403 不返回任何候选。
- 检索降级标注：任一路召回失败时，响应与 Trace 标注 `degraded=true` 与失败路径名；全部路径失败时走 R-08 降级话术。
- Prompt 注入防护手段：证据块用固定边界标记包裹、系统指令声明内容不可信、清理控制字符、禁止把文档内容解释为工具调用或系统指令；注入样本断言输出与无注入控制组一致。
- 脱敏：日志、Trace、审计对密钥形态（如 `sk-` 前缀、`Authorization` 头）与配置的敏感字段做掩码。
