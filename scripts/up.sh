#!/usr/bin/env bash
# E-03 / E-11：启动本地环境，等所有已启动的服务都健康后返回。
# 默认只启动依赖（PostgreSQL / Elasticsearch / Neo4j / Redis），配合本机跑后端和前端开发。
# 全栈：./scripts/up.sh --full（或 KB_UP_FULL=true）会同时启动 kb-backend 和 kb-frontend。
# 端口可用 KB_PG_PORT / KB_ES_PORT / KB_NEO4J_HTTP_PORT / KB_NEO4J_BOLT_PORT / KB_REDIS_PORT /
# KB_BACKEND_PORT / KB_FRONTEND_PORT 覆盖。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

FULL=0
if [[ "${KB_UP_FULL:-}" == "true" ]]; then
  FULL=1
fi
for arg in "$@"; do
  case "$arg" in
    --full) FULL=1 ;;
    --deps-only) FULL=0 ;;
  esac
done

TIMEOUT="${KB_UP_TIMEOUT:-300}"

if ! command -v docker >/dev/null 2>&1; then
  echo "[up] docker is not installed or not on PATH" >&2
  exit 1
fi

if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  COMPOSE=(docker-compose)
else
  echo "[up] neither 'docker compose' nor 'docker-compose' is available" >&2
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "[up] docker daemon is not reachable; start Docker first" >&2
  exit 1
fi

if [[ $FULL -eq 1 ]]; then
  PROFILE=(--profile app)
  services=(postgres elasticsearch neo4j redis kb-backend kb-frontend)
  echo "[up] starting full stack: ${COMPOSE[*]} --profile app up -d --build"
  "${COMPOSE[@]}" --profile app up -d --build
else
  PROFILE=()
  services=(postgres elasticsearch neo4j redis)
  echo "[up] starting dependency stack: ${COMPOSE[*]} up -d --build"
  "${COMPOSE[@]}" up -d --build
fi

deadline=$((SECONDS + TIMEOUT))

while true; do
  all_healthy=1
  summary=""
  for svc in "${services[@]}"; do
    cid="$("${COMPOSE[@]}" "${PROFILE[@]}" ps -q "$svc" 2>/dev/null | head -n 1 || true)"
    if [[ -z "$cid" ]]; then
      all_healthy=0
      summary+="$svc=missing "
      continue
    fi
    status="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cid" 2>/dev/null || echo unknown)"
    summary+="$svc=$status "
    if [[ "$status" != "healthy" ]]; then
      all_healthy=0
    fi
  done

  if [[ $all_healthy -eq 1 ]]; then
    echo "[up] all services healthy: $summary"
    exit 0
  fi

  if (( SECONDS >= deadline )); then
    echo "[up] timed out after ${TIMEOUT}s waiting for health checks: $summary" >&2
    "${COMPOSE[@]}" "${PROFILE[@]}" ps >&2 || true
    exit 1
  fi

  sleep 3
done
