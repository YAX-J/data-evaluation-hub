#Requires -Version 7.4
[CmdletBinding()]
param(
    [ValidateSet('Initialize','Prepare','Run','Export')][string]$Action = 'Run',
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime'),
    [string]$RunDirectory,
    [string]$MiddlewareEnv,
    [string]$HubOrigin = 'http://127.0.0.1:8080',
    [string]$ProjectId,
    [string]$CredentialId,
    [string]$StellarBuild,
    [string]$BaselineDirectory,
    [switch]$PerformanceMode
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$runtime = (Resolve-Path -LiteralPath $RuntimeDirectory).Path
$connection = Join-Path $runtime 'hub-connection.json'
if ($Action -ne 'Run' -and ($BaselineDirectory -or $StellarBuild -or $PerformanceMode)) {
    throw '只有 Run 支持基线目录、构建或性能模式。'
}
if ($BaselineDirectory) {
    $BaselineDirectory = (Resolve-Path -LiteralPath $BaselineDirectory).Path
} else {
    $BaselineDirectory = '-'
}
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
if ($Action -in 'Run','Prepare' -and (Test-Path -LiteralPath (Join-Path $RunDirectory 'run.json'))) {
    throw '已存在运行记录。请用 Export 重导结果，或更换 RunDirectory 发起全新的评测。'
}
if ($Action -eq 'Export') {
    $run = (Resolve-Path -LiteralPath $RunDirectory).Path
} else {
    $run = (New-Item -ItemType Directory -Path $RunDirectory -Force).FullName
}
# 新归档自带题集，重导不需要星笺进程、证书或数据库。旧归档允许回读原检出并核对摘要。
$fixture = '-'
if ($Action -ne 'Export' -or -not ((Test-Path "$run/fixture.json") -and (Test-Path "$run/source-manifest.json"))) {
    $stellar = Get-Content -LiteralPath (Join-Path $runtime 'stellar-services.json') -Raw | ConvertFrom-Json
    $fixture = Join-Path $stellar.StellarRoot 'stellar-ink-ai/tests/fixtures/eval/holdout_v3.json'
}
if ($Action -eq 'Run') {
    if (-not $StellarBuild) { $StellarBuild = $stellar.BuildId }
    if (-not $StellarBuild) { throw '旧启动记录缺少构建标识，请传 -StellarBuild 或重新启动星笺。' }
}
# 同一台机器可有多套部署。显式参数优先，否则仅复用当前 Hub 原点绑定的本机配置路径。
$saved = if (Test-Path -LiteralPath $connection) { Get-Content -LiteralPath $connection -Raw | ConvertFrom-Json }
if (-not $MiddlewareEnv -and $saved.middlewareEnv) {
    if ($saved.hubOrigin -ne $hub.GetLeftPart('Authority')) { throw 'Hub 原点不同，请显式指定 -MiddlewareEnv。' }
    if ($saved.middlewareEnv -notmatch '^(?:[a-zA-Z]:[\\/]|/(?!/))') { throw 'Hub 登录配置须为本机绝对路径。' }
    $MiddlewareEnv = $saved.middlewareEnv
}
if (-not $MiddlewareEnv) { $MiddlewareEnv = Join-Path $PSScriptRoot '../config/middleware.env.local' }
# 日常运行优先使用项目账号。仅兼容原有本机配置，禁止混用两套凭证。
$hubEnv = Read-StellarEnv $MiddlewareEnv '^HUB_(BOOTSTRAP_)?(USERNAME|PASSWORD)$'
$prefix = if ($hubEnv.ContainsKey('HUB_USERNAME') -or $hubEnv.ContainsKey('HUB_PASSWORD')) { 'HUB_' } else { 'HUB_BOOTSTRAP_' }
$auth = @{}
foreach ($field in 'USERNAME','PASSWORD') {
    $key = $prefix + $field
    if (-not $hubEnv[$key] -or $hubEnv[$key] -eq 'REPLACE_ME') { throw "Hub 配置缺少 $key" }
    $auth["HUB_$field"] = $hubEnv[$key]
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

if ($Action -in 'Prepare','Run') {
    if (-not $ProjectId -and -not $CredentialId -and $saved) {
        if ($saved.origin -ne $stellar.Origin -or $saved.hubOrigin -ne $hub.GetLeftPart('Authority')) {
            throw '现有项目凭证与当前本机源站不符。'
        }
        $ProjectId = $saved.projectId
        $CredentialId = $saved.credentialId
    }
    if (-not $ProjectId -or ($Action -eq 'Run' -and -not $CredentialId)) { throw '请指定项目，Run 还需要匹配的凭证引用。' }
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
if ($Action -eq 'Initialize') {
    $auth.NODE_EXTRA_CA_CERTS = $stellar.Certificate
    if ($PSBoundParameters.ContainsKey('MiddlewareEnv')) {
        $auth.HUB_STELLAR_LOGIN_FILE = (Resolve-Path -LiteralPath $MiddlewareEnv).Path
    }
}
if (-not $ProjectId) { $ProjectId = '-' }
if (-not $CredentialId) { $CredentialId = '-' }
if (-not $StellarBuild) { $StellarBuild = '-' }
$mode = if ($PerformanceMode) { 'fresh' } else { 'normal' }
$nodeArgs = @((Join-Path $PSScriptRoot 'stellar-holdout/run.mjs'), $Action, $run, $runtime,
    $hub.GetLeftPart('Authority'), $fixture, $ProjectId, $CredentialId, $StellarBuild, $BaselineDirectory, $mode)
Invoke-StellarChild (Get-Command node.exe -ErrorAction Stop).Source $nodeArgs $auth
