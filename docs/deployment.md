# 生产部署与运维手册

本文档面向生产/准生产部署，覆盖拓扑、密钥、TLS、持久化与备份恢复、健康检查、扩容与上线验收。仓库默认的单测与 MSW 契约测试不能替代真实环境验收。

## 1. 拓扑与镜像

```mermaid
flowchart LR
  U[浏览器] -->|HTTPS 443| N[Nginx / Ingress<br/>kb-frontend]
  N -->|/api /actuator HTTP 8080| B[kb-backend<br/>Spring Boot]
  B --> P[(PostgreSQL 16 + pgvector)]
  B --> E[(Elasticsearch 8.17 + IK)]
  B --> G[(Neo4j 5)]
  B --> R[(Redis 7)]
  B --> V[(kb_storage 卷)]
```

- 后端镜像：根目录 `Dockerfile`（Maven + JDK 21 构建，JRE 21 运行，内置 Tesseract `chi_sim`/`eng`，非 root 用户运行，健康探针 `/actuator/health/liveness`）。
- 前端镜像：`frontend/Dockerfile`（Node 22 构建静态资源，Nginx 1.27 托管并反向代理 `/api/` 与 `/actuator/` 到 `kb-backend:8080`，上传体积上限 60m，SSE 关闭缓冲）。
- `docker compose --profile app up -d --build` 启动完整栈；默认 `docker compose up -d` 只启动依赖。

## 2. 密钥与环境变量

生产环境不要使用仓库中的示例默认值，也不要提交 `.env`：

| 变量 | 说明 |
|---|---|
| `KB_PG_USER` / `KB_PG_PASSWORD` / `KB_PG_DB` | PostgreSQL 账号；生产必须替换默认 `kb/kb` |
| `KB_NEO4J_PASSWORD` | Neo4j 密码；生产必须替换默认 `kbneo4j` |
| `KB_ADMIN_USER` / `KB_ADMIN_PASSWORD` | 启动时创建/更新管理员凭据（至少 8 位），不提供默认密码 |
| `KB_DEMO_PASSWORD` | 仅为演示账号 alice/bob/carol 设置密码；生产不要设置 |
| `KB_SESSION_TTL` | 会话有效期，默认 `8h` |
| `KB_GATEWAY_SECRET` | 可选可信网关模式；仅在网关直接位于后端之前时设置，禁止暴露给浏览器 |
| `KB_METRICS_TOKEN` | 可选 `/actuator/prometheus` 等非健康端点访问令牌（`X-Metrics-Token`） |
| `KB_GEN_*` / `KB_EMB_*` / `KB_RERANK_*` | 模型提供方、模型名、Base URL、API Key、向量维度；密钥只通过 Secret 注入 |

- 密钥管理：生产建议使用 Docker secrets、Kubernetes Secret 或云 Secret Manager 注入环境变量，避免明文落盘；不要将任何密钥放入 `VITE_*`（会打包进浏览器）。
- 轮换：若 `.env` 或历史提交中出现过真实模型 API Key，立即在提供方控制台吊销并重新签发；同步更新数据库与演示账号密码。
- 认证：用户通过 `POST /api/auth/login` 获取不透明令牌；服务端仅保存令牌 SHA-256 摘要。新增账号可通过初始化 SQL/管理接口创建 `user_credential` 与 `user_role`（或使用 `KB_ADMIN_USER` 引导管理员后扩展管理流程）。
- 网关模式：外部可信网关直接代理到 `kb-backend:8080`，注入 `X-User-Id` / `X-Roles` 并附带 `X-Gateway-Secret`；前端 Nginx 默认剥离这些头，不能同时作为网关模式入口。

## 3. TLS 与反向代理

默认前端 Nginx 监听 80。生产应在入口层终止 TLS（云负载均衡/Ingress 或在本机 Nginx 增加 443 server 块）。本机 Nginx 示例（证书通过只读卷挂载）：

```nginx
# 在 default.conf 的 server 块基础上：listen 改为 443 ssl，并补充证书与 HSTS；location 保持不变
# （必须保留 /api/ 与 /actuator/ 中的身份头剥离、client_max_body_size 60m 与 SSE proxy_buffering off）。
server {
    listen 443 ssl;
    http2 on;
    server_name kb.example.com;
    ssl_certificate     /etc/nginx/certs/fullchain.pem;
    ssl_certificate_key /etc/nginx/certs/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;

    # ... 复制前端 nginx.conf 中的 root/index/client_max_body_size/add_header/healthz 与 location 块 ...
}

server {
    listen 80;
    server_name kb.example.com;
    return 301 https://$host$request_uri;
}
```

将证书目录挂载到容器（例如 compose 增加 `./certs:/etc/nginx/certs:ro`）并发布 443 端口；若 TLS 在外部 Ingress/LB 终止，则保持前端 80 仅在内网可达，并在 Ingress 上配置 HSTS 与安全响应头。前端 CSP 为 `connect-src 'self'`，因此 API 应与页面同源；如拆分域名需同步调整 CSP 与 `VITE_API_BASE`。

## 4. 持久化与备份恢复

| 卷/目录 | 内容 | 备份建议 |
|---|---|---|
| `pgdata` | 知识空间、文档元数据、切片、评测、审计、用户与会话、outbox | `pg_dump` 逻辑备份 + WAL/PITR（如启用） |
| `esdata` | 倒排索引 | Elasticsearch snapshot repository 或停机快照 |
| `neo4jdata` | 图谱 | `neo4j-admin database dump` / 定期备份 |
| `redisdata` | 查询缓存（可重建） | 可不必备份，故障后自动回源 |
| `kb_storage` | 上传的原始文件与解析产物 | 与 PostgreSQL 同步备份，否则无法重新解析/重建索引 |

示例（按实际容器名/环境调整，需先验证恢复流程）：

```bash
# PostgreSQL 逻辑备份与恢复
docker compose exec -T postgres pg_dump -U "${KB_PG_USER:-kb}" -d "${KB_PG_DB:-kb}" -Fc > backup/kb-$(date +%F).dump
docker compose exec -T postgres pg_restore -U "${KB_PG_USER:-kb}" -d "${KB_PG_DB:-kb}" --clean --if-exists < backup/kb-YYYY-MM-DD.dump

# 原始文件卷备份（在宿主机执行）
docker run --rm -v kb-qa-system_kb_storage:/data -v "$PWD/backup:/backup" alpine tar czf /backup/kb-storage-$(date +%F).tgz -C /data .
```

恢复顺序建议：停止 `kb-backend`/`kb-frontend` → 恢复 PostgreSQL → 恢复 `kb_storage` → 启动依赖与后端 → 在运营看板执行索引对账/按快照重建，必要时恢复 Elasticsearch 与 Neo4j。恢复后运行一次发布/检索冒烟验证。

## 5. 健康检查、可观测性与日志

- 后端：`GET /actuator/health/liveness`（容器健康探针）、`GET /actuator/health/readiness`；Prometheus 抓取 `/actuator/prometheus`（配置 `KB_METRICS_TOKEN` 时需带 `X-Metrics-Token`）。
- 前端：`GET /healthz` 返回 200。
- 告警规则导出：`GET /api/observability/alerts/prometheus`（需要运营权限）；运营看板展示 9 项索引指标与 4 项问答指标。
- 日志：`logback-spring.xml` 输出结构化日志并携带服务端生成的 traceId；可选开启 OTLP：`KB_OTLP_ENABLED=true` 与 `OTEL_EXPORTER_OTLP_ENDPOINT`。
- 数据库迁移：Flyway 启动时自动执行 `db/migration`（V1–V5、V7–V8），升级前先备份数据库。
- 若历史环境曾应用 2026-12-25 已回滚的 `V6__hardening_consistency`，Flyway 会因缺少 V6 文件报校验失败；请先执行一次 Flyway `repair`（将 V6 标记为 `DELETED`）再启动，新迁移 V7/V8 会继续应用。本地开发库已按此方式修复并验证 V7/V8 在 PostgreSQL 上成功执行。

## 6. 多实例与容量注意事项

- 构建锁使用 PostgreSQL 连接级锁（`PgBuildLockManager`），限制并发锁连接数；outbox 使用 `FOR UPDATE SKIP LOCKED` 租约，可多实例竞争消费；构建启动时恢复 RUNNING 任务，取消不再提前释放锁。
- 仍建议单实例或受控并发上线后压测：重点观察 Hikari 连接池（默认 20）、Elasticsearch 堆内存、Neo4j 内存、`kb_storage` 容量与构建队列。
- 评测与检索指标依赖真实模型与真实语料规模；上线前在候选环境执行 `mvn -P eval verify`（Testcontainers）与真实后端 Playwright E2E，并完成一轮真实模型评测、容量压测和故障恢复演练。

## 7. OCR 与模型依赖

- 后端镜像已安装 `tesseract-ocr`、`tesseract-ocr-chi-sim`、`tesseract-ocr-eng`，默认 `KB_TESSDATA_PATH=/usr/share/tesseract-ocr/4.00/tessdata`；如更换基础镜像或语言包路径，请同步调整该变量。
- 生产模型必须显式配置 `KB_GEN_PROVIDER=http`、`KB_EMB_PROVIDER=http`、`KB_RERANK_PROVIDER=http` 及对应模型/地址/密钥/维度；修改向量维度后需重建所有知识空间索引并重新评测；Embedding 批量默认 20（`KB_EMB_BATCH_SIZE`），DashScope 兼容接口超过 20 会返回 HTTP 400 batch size invalid。
