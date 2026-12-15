#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Prepare','Report')][string]$Action,
    [string]$Directory = (Join-Path $PSScriptRoot '../target/stellar-dev-v1'),
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime'),
    [string]$Manifest = (Join-Path $PSScriptRoot 'stellar-dev/run-20261215.json'),
    [string]$HubOrigin = 'http://127.0.0.1:8080',
    [string]$MiddlewareEnv = (Join-Path $PSScriptRoot '../config/middleware.env.local')
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$source = Join-Path $PSScriptRoot 'stellar-dev'
if ($Action -eq 'Prepare') {
    $stellar = Get-Content (Join-Path $RuntimeDirectory 'stellar-services.json') -Raw | ConvertFrom-Json
    $ai = Join-Path $stellar.StellarRoot 'stellar-ink-ai'
    $values = Read-StellarEnv $stellar.EnvironmentFile '^(MYSQL_[A-Z_]+|AI_INTERNAL_SECRET)$'
    if ($values.MYSQL_HOST -notin 'localhost','127.0.0.1' -or
        $stellar.ContentUrl -notmatch '^http://(localhost|127\.0\.0\.1):\d+$') { throw '只支持本机星笺测试服务' }
    $values.PYTHONPATH = $ai
    $values.PYTHONUTF8 = '1'
    $values.AI_APP_ENV = 'test'
    $values.AI_CORPUS_SOURCE = 'online'
    $values.AI_DENSE_STORE_ENABLED = 'false'
    $values.CONTENT_SERVICE_URL = $stellar.ContentUrl
    $start = [Diagnostics.ProcessStartInfo]::new((Join-Path $ai '.venv/Scripts/python.exe'))
    $arguments = @('-B', (Join-Path $source 'prepare.py'), $Directory)
} else {
    $login = Read-StellarEnv $MiddlewareEnv '^HUB_(BOOTSTRAP_)?(USERNAME|PASSWORD)$'
    $prefix = if ($login.ContainsKey('HUB_USERNAME') -or $login.ContainsKey('HUB_PASSWORD')) { 'HUB_' } else { 'HUB_BOOTSTRAP_' }
    $values = @{}
    foreach ($key in 'USERNAME','PASSWORD') {
        if (-not $login[$prefix + $key]) { throw "缺少 Hub 登录配置 $key" }
        $values['HUB_' + $key] = $login[$prefix + $key]
    }
    $start = [Diagnostics.ProcessStartInfo]::new((Get-Command node -CommandType Application | Select-Object -First 1).Source)
    $arguments = @((Join-Path $source 'report.mjs'), $Directory, $Manifest, $HubOrigin)
}

# 两步分开运行，避免向语料校验器传 Hub 凭证或向报告脚本传星笺配置。
$start.UseShellExecute = $false
foreach ($key in @($start.Environment.Keys)) {
    if ($key -match '^(HUB|NACOS|MYSQL|AI)_') { $null = $start.Environment.Remove($key) }
}
foreach ($key in $values.Keys) { $start.Environment[$key] = $values[$key] }
foreach ($item in $arguments) { $start.ArgumentList.Add($item) }
$process = [Diagnostics.Process]::Start($start)
try {
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw "星笺开发回归 $Action 失败" }
} finally {
    $process.Dispose()
}
