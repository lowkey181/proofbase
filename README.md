# 企业知识库问答系统（KB QA）

Java 21 / Spring Boot 4 + React 19 / Vite / Ant Design 的企业知识库问答平台：文档上传与解析（PDF/Office/OCR）、切分与向量/倒排索引构建、评测闸门、发布与灰度、流式问答与引用溯源、知识图谱、运营看板与审计。

## 目录结构

| 路径 | 说明 |
|---|---|
| `src/main/java/com/example/kb` | 后端源码（api / security / ingest / build / retrieval / generation / evaluation / graph / release / observability） |
| `src/main/resources/db/migration` | Flyway 迁移（V1–V5、V7–V8；V6 为已回滚历史版本，当前无 V6 文件） |
| `src/main/resources/eval/questions-v1.jsonl` | 打包进 jar 的评测题集（classpath 种子） |
| `frontend/` | React 前端（Vite、TanStack Query、Zustand、MSW mock） |
| `docker/` | 带 IK 中文分词的 Elasticsearch 镜像 |
| `scripts/` | 依赖栈/全栈启动与统一评测脚本 |
| `docs/` | 部署、评测口径与项目文档 |

## 快速开始（本机原生，推荐开发）

1. 启动依赖（PostgreSQL+pgvector、Elasticsearch 8.17+IK、Neo4j 5、Redis 7）：

   ```bash
   ./scripts/up.sh          # Windows: ./scripts/up.ps1
   ```

2. 配置环境变量：

   ```bash
   cp .env.example .env
   ```

   至少设置一个登录凭据（系统不内置默认密码）：

   ```bash
   KB_ADMIN_USER=admin
   KB_ADMIN_PASSWORD=<强密码>
   # 仅本地演示：同时为 alice/bob/carol 设置密码
   # KB_DEMO_PASSWORD=<演示密码>
   ```

3. 启动后端（Java 21，默认端口 8080）：

   ```bash
   mvn spring-boot:run
   ```

4. 启动前端（Node 22，默认端口 5173，/api 代理到 8080）：

   ```bash
   cd frontend
   npm ci
   npm run dev
   ```

打开 http://localhost:5173 ，使用 `KB_ADMIN_USER` / `KB_ADMIN_PASSWORD` 登录。需要无后端演示时可在 `frontend/.env.local` 设置 `VITE_ENABLE_MOCK=true`。

## Docker 全栈

```bash
cp .env.example .env    # 设置 KB_ADMIN_USER / KB_ADMIN_PASSWORD，生产环境务必修改数据库密码
./scripts/up.sh --full  # 等价于 docker compose --profile app up -d --build
```

- 前端入口：http://localhost:8081 （`KB_FRONTEND_PORT` 可改），Nginx 托管静态资源并反向代理 `/api/`、`/actuator/` 到 `kb-backend:8080`。
- 后端：http://localhost:8080 （`KB_BACKEND_PORT` 可改），健康探针 `/actuator/health/liveness`。
- 默认 `docker compose up -d` 只启动四个依赖服务；`--profile app` 才启动后端与前端。
- 后端镜像包含 Tesseract OCR 及 `chi_sim`/`eng` 语言包，上传文件持久化在 `kb_storage` 卷。

生产部署（TLS、密钥管理、备份恢复、网关模式、扩容）见 [docs/deployment.md](docs/deployment.md)。

## 认证与权限

- 登录：`POST /api/auth/login` 校验用户名/密码（PBKDF2），签发不透明随机会话令牌（数据库仅存 SHA-256 摘要，默认 TTL 8h，可配 `KB_SESSION_TTL`）；`GET /api/auth/me` 返回用户、角色与服务端能力点；`POST /api/auth/logout` 吊销令牌。
- 前端仅以 `Authorization: Bearer <token>` 访问接口，令牌存于内存 + `sessionStorage`；不再使用客户端身份头，也不打包任何网关密钥。
- 角色来自数据库 `user_role`（`admin` / `editor` / `ops` / `viewer`）。最小权限：`viewer` 仅知识空间/评测/图谱只读；`editor` 可写知识空间内容但无运营/审计；`ops` 拥有运营与审计；`admin` 全部能力。
- 运维/复核/索引重建/对账/评测/题目/失败样本接口在服务端校验能力点与目标知识空间 ACL。
- 可信网关模式（可选）：仅当配置 `KB_GATEWAY_SECRET` 且可信网关**直接**位于后端之前时，后端才接受带密钥的 `X-User-Id` / `X-Roles`；前端 Nginx 会剥离客户端传入的 `X-User-Id` / `X-Roles` / `X-Gateway-Secret` / `X-Session-Token`。

## 模型配置

默认全部为离线本地实现（`local` 生成/哈希向量/词面精排），适合开发与评测基线，不等同于生产质量。接入真实模型时：

- 生成：`KB_GEN_PROVIDER=http`、`KB_GEN_MODEL`、`KB_GEN_BASE_URL`、`KB_GEN_API_KEY`、可选价格 `KB_GEN_PRICE_IN/OUT`。
- 向量：`KB_EMB_PROVIDER=http`、`KB_EMB_MODEL`、`KB_EMB_BASE_URL`、`KB_EMB_API_KEY`、`KB_EMB_DIMENSIONS`。`KB_EMB_PROVIDER` 必须与模型一致；修改维度后需重建全部索引；DashScope 等兼容接口单批上限 20，可用 `KB_EMB_BATCH_SIZE` 调整（默认 20）。
- 精排：`KB_RERANK_PROVIDER=http` 等。
- 密钥只通过受控 Secret/环境变量注入，禁止提交到仓库或写入 `VITE_*` 前端变量。若曾泄露请立即轮换。

## 评测与发布闸门

- 评测题集打包在 classpath `eval/questions-v1.jsonl`（同时保留 `eval/questions-v1.jsonl` 便于编辑），任意工作目录启动均可加载。
- 期望锚点以 `(expected_doc_ids, expected_snippet)` 为准，`expected_chunk_ids` 仅记录标注时快照；V-09 优先按文档+片段解析。
- 无适用题目或题量不足时闸门为 `passed=false` 且给出原因，不再把 skipped 当作通过；发布/转正/回滚校验评测闸门、快照状态与索引存在性。
- 人工复核通过 `POST /api/eval/runs/{id}/review` 写入 `answerCorrect`、`citationCorrect`、`comment`（复核人取当前登录用户），并进入对比矩阵与误报口径。
- 统一评测入口：`./scripts/eval.sh`（Windows: `./scripts/eval.ps1`），需要 Docker 运行 Testcontainers 集成评测；报告写入 `docs/eval-report.md` 与 `docs/eval-run.json`。
- 当前 `docs/eval-report.md` 是历史本地模型结果（2026-12-22），仅作格式示例，不代表生产模型验收结论。

## 验证命令

```bash
# 后端单测（37 个测试类）
mvn -B test

# 前端类型检查、单测与构建
cd frontend && npm run typecheck && npm test && npm run build

# Compose 配置校验（需要 Docker CLI）
docker compose config -q && docker compose --profile app config -q
```

CI 工作流见 `.github/workflows/ci.yml`（后端单测与 jar 资源校验、前端类型检查/单测/构建、Compose 与 Nginx 配置校验）。

## 已知限制与上线前验收

- 真实 PostgreSQL/Elasticsearch/Neo4j/Redis 集成测试（`mvn -P eval verify`）、Playwright 真实后端 E2E、真实模型评测与容量/故障演练需要在候选环境执行；本仓库默认单测与 MSW 契约测试不能替代这些验收。
- 本地启发式模型只适合离线演示与基线对比；生产需接入真实生成/向量/精排模型并完成评测与压测。
- 多实例部署依赖 PostgreSQL 构建锁与 outbox `SKIP LOCKED` 租约；仍需在目标规模下验证连接池、索引重建与故障恢复。
