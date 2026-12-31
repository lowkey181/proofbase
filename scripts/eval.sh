#!/usr/bin/env bash
# V-11：本地和 CI 共用的评测入口。
#
# 先跑单元测试，再跑基于 Testcontainers 的评测流水线（mvn -P eval verify）。
# 流水线会拉起 PostgreSQL+pgvector / Elasticsearch / Neo4j / Redis 容器，上传种子语料，
# 构建并发布快照，然后执行评测集，输出：
#   docs/eval-report.md  （对比报告，默认路径，可用 KB_EVAL_REPORT 覆盖）
#   docs/eval-run.json   （运行记录，默认路径，可用 KB_EVAL_RUN_JSON 覆盖）
#
# 退出码：
#   0  评测完成且通过门禁
#   1  构建 / 测试 / 评测失败（包括被门禁拒绝）
#   78 Docker 守护进程不可用，跳过集成评测
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "[eval] skipped: docker daemon unavailable, integration evaluation needs Docker (exit 78)" >&2
  exit 78
fi

MVN_BIN="${MVN:-mvn}"
if ! command -v "$MVN_BIN" >/dev/null 2>&1; then
  echo "[eval] maven executable not found: $MVN_BIN" >&2
  exit 1
fi

export GIT_COMMIT="${GIT_COMMIT:-$(git rev-parse --short HEAD 2>/dev/null || echo unknown)}"
export KB_EVAL_REPORT="${KB_EVAL_REPORT:-docs/eval-report.md}"
export KB_EVAL_RUN_JSON="${KB_EVAL_RUN_JSON:-docs/eval-run.json}"

mkdir -p "$(dirname "$KB_EVAL_REPORT")" "$(dirname "$KB_EVAL_RUN_JSON")"

echo "[eval] GIT_COMMIT=$GIT_COMMIT report=$KB_EVAL_REPORT run=$KB_EVAL_RUN_JSON"
status=0
"$MVN_BIN" -B -P eval verify "$@" || status=$?
if [[ $status -ne 0 ]]; then
  echo "[eval] evaluation failed (mvn exit $status)" >&2
fi
exit $status
