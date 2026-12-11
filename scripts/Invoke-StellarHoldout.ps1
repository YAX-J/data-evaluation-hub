#Requires -Version 7.4
[CmdletBinding()]
param(
    [ValidateSet('Initialize','Run','Export')][string]$Action = 'Run',
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime'),
    [string]$RunDirectory,
    [string]$MiddlewareEnv = (Join-Path $PSScriptRoot '../config/middleware.env.local'),
    [string]$HubOrigin = 'http://127.0.0.1:8080',
    [string]$ProjectId,
    [string]$CredentialId
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$runtime = (Resolve-Path -LiteralPath $RuntimeDirectory).Path
$connection = Join-Path $runtime 'hub-connection.json'
$stellar = Get-Content -LiteralPath (Join-Path $runtime 'stellar-services.json') -Raw | ConvertFrom-Json
$hub = [uri]$HubOrigin
if (-not $hub.IsLoopback -or $hub.AbsolutePath -ne '/' -or $hub.UserInfo -or $hub.Query -or $hub.Fragment) {
    throw 'HubOrigin 必须是本机网关原点。'
}
if ($Action -eq 'Export' -and -not $RunDirectory) { throw '导出报告需要 -RunDirectory。' }
if ($Action -eq 'Initialize' -and $CredentialId) { throw '初始化会创建项目凭证，复用凭证时请选择 Run。' }
if ($Action -eq 'Initialize' -and (Test-Path -LiteralPath $connection)) {
    throw "已有连接配置：$connection。请直接 Run，或指定独立运行目录。"
}
if (-not $RunDirectory) {
    $suffix = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $RunDirectory = Join-Path $runtime "runs/$suffix"
}
if ($Action -eq 'Run' -and (Test-Path -LiteralPath (Join-Path $RunDirectory 'run.json'))) {
    throw '已存在运行记录。请用 Export 重导结果，或更换 RunDirectory 发起全新的评测。'
}
$run = (New-Item -ItemType Directory -Path $RunDirectory -Force).FullName
$fixture = Join-Path $stellar.StellarRoot 'stellar-ink-ai/tests/fixtures/eval/holdout_v3.json'
$hubEnv = Read-StellarEnv $MiddlewareEnv '^HUB_(BOOTSTRAP|CLICKHOUSE)_'
foreach ($key in 'HUB_BOOTSTRAP_USERNAME','HUB_BOOTSTRAP_PASSWORD') {
    if (-not $hubEnv[$key] -or $hubEnv[$key] -eq 'REPLACE_ME') { throw "Hub 中间件配置缺少 $key" }
}
$auth = @{ HUB_BOOTSTRAP_USERNAME=$hubEnv.HUB_BOOTSTRAP_USERNAME; HUB_BOOTSTRAP_PASSWORD=$hubEnv.HUB_BOOTSTRAP_PASSWORD }
if ($Action -ne 'Initialize') {
    foreach ($key in 'HUB_CLICKHOUSE_ENDPOINT','HUB_CLICKHOUSE_DATABASE','HUB_CLICKHOUSE_USERNAME','HUB_CLICKHOUSE_PASSWORD') {
        if (-not $hubEnv[$key] -or $hubEnv[$key] -eq 'REPLACE_ME') { throw "读取本机评测结果需要 $key" }
        $auth[$key] = $hubEnv[$key]
    }
}

# 仅给子进程提供所属步骤使用的凭证；系统变量照常继承。
function Invoke-StellarChild([string]$Executable, [string[]]$Arguments, [hashtable]$Environment) {
    $start = [Diagnostics.ProcessStartInfo]::new($Executable)
    $start.UseShellExecute = $false
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    foreach ($key in @($start.Environment.Keys)) {
        if ($key -match '^(HUB|NACOS|MYSQL)_|^AI_') { $null = $start.Environment.Remove($key) }
    }
    foreach ($key in $Environment.Keys) {
        $start.Environment[$key] = $Environment[$key]
    }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) { throw "命令失败：$([IO.Path]::GetFileName($Executable))，退出码 $($process.ExitCode)" }
    } finally {
        $process.Dispose()
    }
}

if ($Action -eq 'Run') {
    if (-not $ProjectId -and -not $CredentialId -and (Test-Path -LiteralPath $connection)) {
        $saved = Get-Content -LiteralPath $connection -Raw | ConvertFrom-Json
        if ($saved.origin -ne $stellar.Origin -or $saved.hubOrigin -ne $hub.GetLeftPart('Authority')) {
            throw '现有项目凭证与当前本机源站不符。'
        }
        $ProjectId = $saved.projectId
        $CredentialId = $saved.credentialId
    }
    if (-not ($ProjectId -and $CredentialId)) { throw '请先 Initialize，或同时指定 -ProjectId 和 -CredentialId。' }
    $pythonRoot = Join-Path $stellar.StellarRoot 'stellar-ink-ai'
    $sourceEnv = Read-StellarEnv $stellar.EnvironmentFile '^(MYSQL_[A-Z_]+|AI_INTERNAL_SECRET)$'
    if ($sourceEnv.MYSQL_HOST -notin '127.0.0.1','localhost') { throw '原文核验只连接本机星笺测试 MySQL。' }
    $sourceEnv.PYTHONPATH = $pythonRoot
    $sourceEnv.PYTHONDONTWRITEBYTECODE = '1'
    $sourceEnv.AI_APP_ENV = 'test'
    $sourceEnv.AI_CORPUS_SOURCE = 'online'
    $sourceEnv.AI_DENSE_STORE_ENABLED = 'false'
    $sourceEnv.CONTENT_SERVICE_URL = $stellar.ContentUrl
    $python = Join-Path $pythonRoot '.venv/Scripts/python.exe'
    Invoke-StellarChild $python @('-B',(Join-Path $PSScriptRoot 'stellar-holdout/verify_sources.py'),$fixture,(Join-Path $run 'sources.json')) $sourceEnv
}
$auth.NODE_EXTRA_CA_CERTS = $stellar.Certificate
$nodeArgs = @((Join-Path $PSScriptRoot 'stellar-holdout/run.mjs'),$Action,$run,$runtime,$hub.GetLeftPart('Authority'),$fixture)
if ($ProjectId) { $nodeArgs += $ProjectId } else { $nodeArgs += '-' }
if ($CredentialId) { $nodeArgs += $CredentialId }
Invoke-StellarChild (Get-Command node.exe -ErrorAction Stop).Source $nodeArgs $auth
