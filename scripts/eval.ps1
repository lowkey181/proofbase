# V-11：本地和 CI 共用的评测入口。
#
# 先跑单元测试，再跑基于 Testcontainers 的评测流水线（mvn -P eval verify）。
# 输出：
#   docs/eval-report.md  （对比报告，可用 KB_EVAL_REPORT 覆盖）
#   docs/eval-run.json   （运行记录，可用 KB_EVAL_RUN_JSON 覆盖）
#
# 退出码：
#   0  评测完成且通过门禁
#   1  构建 / 测试 / 评测失败（包括被门禁拒绝）
#   78 Docker 守护进程不可用，跳过集成评测
$ErrorActionPreference = "Continue"

$RootDir = Split-Path -Parent $PSScriptRoot
Set-Location $RootDir

$dockerOk = $false
if (Get-Command docker -ErrorAction SilentlyContinue) {
    docker info *> $null
    if ($LASTEXITCODE -eq 0) { $dockerOk = $true }
}
if (-not $dockerOk) {
    Write-Host "[eval] skipped: docker daemon unavailable, integration evaluation needs Docker (exit 78)"
    exit 78
}

$mvnBin = if ($env:MVN) { $env:MVN } else { "mvn" }
if (-not (Get-Command $mvnBin -ErrorAction SilentlyContinue)) {
    Write-Error "[eval] maven executable not found: $mvnBin"
    exit 1
}

if (-not $env:GIT_COMMIT) {
    $commit = (git rev-parse --short HEAD 2>$null)
    if ($LASTEXITCODE -ne 0 -or -not $commit) { $commit = "unknown" }
    $env:GIT_COMMIT = $commit
}
if (-not $env:KB_EVAL_REPORT) { $env:KB_EVAL_REPORT = "docs/eval-report.md" }
if (-not $env:KB_EVAL_RUN_JSON) { $env:KB_EVAL_RUN_JSON = "docs/eval-run.json" }

New-Item -ItemType Directory -Force -Path (Split-Path -Parent $env:KB_EVAL_REPORT) | Out-Null
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $env:KB_EVAL_RUN_JSON) | Out-Null

Write-Host "[eval] GIT_COMMIT=$($env:GIT_COMMIT) report=$($env:KB_EVAL_REPORT) run=$($env:KB_EVAL_RUN_JSON)"
& $mvnBin -B -P eval verify @args
$status = $LASTEXITCODE
if ($status -ne 0) {
    Write-Error "[eval] evaluation failed (mvn exit $status)"
}
exit $status
