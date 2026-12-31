# E-03 / E-11：启动本地环境，等所有已启动的服务都健康后返回。
# 默认只启动依赖（PostgreSQL / Elasticsearch / Neo4j / Redis），配合本机跑后端和前端开发。
# 全栈：./scripts/up.ps1 -Full（或 KB_UP_FULL=true）会同时启动 kb-backend 和 kb-frontend。
param([switch]$Full)
$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
Set-Location $RootDir

$TimeoutSec = if ($env:KB_UP_TIMEOUT) { [int]$env:KB_UP_TIMEOUT } else { 300 }
$FullStack = $Full.IsPresent -or ($env:KB_UP_FULL -eq "true")

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Error "[up] docker is not installed or not on PATH"
    exit 1
}

$compose = $null
try {
    docker compose version *> $null
    if ($LASTEXITCODE -eq 0) { $compose = @("docker", "compose") }
} catch { }
if (-not $compose) {
    if (Get-Command docker-compose -ErrorAction SilentlyContinue) { $compose = @("docker-compose") }
    else {
        Write-Error "[up] neither 'docker compose' nor 'docker-compose' is available"
        exit 1
    }
}

docker info *> $null
if ($LASTEXITCODE -ne 0) {
    Write-Error "[up] docker daemon is not reachable; start Docker first"
    exit 1
}

$profileArgs = @()
if ($FullStack) {
    $profileArgs = @("--profile", "app")
    $services = @("postgres", "elasticsearch", "neo4j", "redis", "kb-backend", "kb-frontend")
    Write-Host "[up] starting full stack: $($compose -join ' ') --profile app up -d --build"
} else {
    $services = @("postgres", "elasticsearch", "neo4j", "redis")
    Write-Host "[up] starting dependency stack: $($compose -join ' ') up -d --build"
}

& $compose[0] $compose[1..($compose.Length - 1)] @profileArgs up -d --build
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$deadline = (Get-Date).AddSeconds($TimeoutSec)

while ($true) {
    $allHealthy = $true
    $summary = @()
    foreach ($svc in $services) {
        $cid = (& $compose[0] $compose[1..($compose.Length - 1)] @profileArgs ps -q $svc 2>$null | Select-Object -First 1)
        if (-not $cid) {
            $allHealthy = $false
            $summary += "$svc=missing"
            continue
        }
        $status = (docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' $cid 2>$null)
        $summary += "$svc=$status"
        if ($status -ne "healthy") { $allHealthy = $false }
    }

    if ($allHealthy) {
        Write-Host "[up] all services healthy: $($summary -join ' ')"
        exit 0
    }

    if ((Get-Date) -ge $deadline) {
        Write-Error "[up] timed out after ${TimeoutSec}s waiting for health checks: $($summary -join ' ')"
        exit 1
    }

    Start-Sleep -Seconds 3
}
