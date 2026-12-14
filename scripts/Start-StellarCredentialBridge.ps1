<#
.SYNOPSIS
为本机评测引擎启动专用 HTTPS 凭证通道，复用 Hub 控制面的数据库与 Vault 配置。
#>
#Requires -Version 7.4
[CmdletBinding()]
param(
    [string]$ControlPlaneJar,
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime'),
    [string]$MiddlewareEnv = (Join-Path $PSScriptRoot '../config/middleware.env.local'),
    [string]$VaultEnv,
    [ValidateRange(1, 65535)][int]$Port = 58443,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$runtime = (Resolve-Path -LiteralPath $RuntimeDirectory).Path
$stateFile = Join-Path $runtime 'vault-service.json'
if (Test-Path -LiteralPath $stateFile) {
    $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
    if (-not $Stop) { throw "已有 HTTPS 凭证通道记录：$stateFile" }
    $process = Get-Process -Id $state.ProcessId -ErrorAction SilentlyContinue
    if ($process) {
        if ($process.StartTime.ToUniversalTime().Ticks -ne $state.StartTicks) { throw '凭证通道的记录 PID 已被重用。' }
        $process | Stop-Process
    }
    Remove-Item -LiteralPath $stateFile
    return
}
if ($Stop) { return }
if (-not $ControlPlaneJar) { throw '请指定 Hub 控制面的可执行 ControlPlaneJar。' }
if (Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue) { throw "端口 $Port 已占用。" }
$jar = (Resolve-Path -LiteralPath $ControlPlaneJar).Path
$stellar = Get-Content -LiteralPath (Join-Path $runtime 'stellar-services.json') -Raw | ConvertFrom-Json
$tls = Read-StellarEnv (Join-Path $runtime 'tls.env.local') '^TLS_PASSWORD$'
$store = (Resolve-Path -LiteralPath (Join-Path $runtime 'service.p12')).Path
$values = Read-StellarEnv $MiddlewareEnv '^HUB_'
# 复用当前控制面部署已加载的密钥，避免将测试密钥复制到中间件配置。
if ($VaultEnv) {
    $vault = Read-StellarEnv $VaultEnv '^HUB_(VAULT_KEY_V1|INFERENCE_SIGNING_KEY)$'
    foreach ($key in 'HUB_VAULT_KEY_V1','HUB_INFERENCE_SIGNING_KEY') {
        if ($values[$key] -and $values[$key] -cne $vault[$key]) { throw "凭证通道配置冲突：$key" }
        $values[$key] = $vault[$key]
    }
    if (-not $values.HUB_VAULT_ENABLED) { $values.HUB_VAULT_ENABLED = 'true' }
}
foreach ($key in 'HUB_VAULT_ENABLED','HUB_VAULT_KEY_V1','HUB_INFERENCE_SIGNING_KEY') {
    if (-not $values[$key] -or $values[$key] -eq 'REPLACE_ME') { throw "HTTPS 凭证通道缺少 $key" }
}
if ($values.HUB_VAULT_ENABLED -ne 'true') { throw '测试控制面需要启用项目 Vault。' }
$environment = @{}
Get-ChildItem Env: | Where-Object Name -match '^(HUB|NACOS)_' | ForEach-Object { $environment[$_.Name] = $null }
foreach ($key in $values.Keys) {
    if ($key -match '^HUB_(CONTROL_DB|VAULT|REDIS|KAFKA|S3)_|^HUB_INTERNAL_(PIPELINE|EVAL)_TOKENS$|^HUB_INFERENCE_SIGNING_KEY$') {
        $environment[$key] = $values[$key]
    }
}
$environment.SERVER_ADDRESS = '127.0.0.1'
$environment.SERVER_PORT = [string]$Port
$environment.SERVER_SSL_ENABLED = 'true'
$environment.SERVER_SSL_KEY_STORE_TYPE = 'PKCS12'
$environment.SERVER_SSL_KEY_STORE = ([uri]$store).AbsoluteUri
$environment.SERVER_SSL_KEY_STORE_PASSWORD = $tls.TLS_PASSWORD
$logs = (New-Item -ItemType Directory -Path (Join-Path $runtime 'logs') -Force).FullName
$start = @{
    FilePath = (Get-StellarJava); Environment = $environment; WindowStyle = 'Hidden'; PassThru = $true
    ArgumentList = @('-Xmx512m','-Dfile.encoding=UTF-8','-jar',('"{0}"' -f $jar),
        '--spring.profiles.active=local,middleware','--hub.tasks.worker-enabled=false','--hub.governance.bootstrap-enabled=false')
    RedirectStandardOutput = "$logs/hub-vault-$Port.out.log"; RedirectStandardError = "$logs/hub-vault-$Port.err.log"
}
$process = Start-Process @start
$origin = "https://127.0.0.1:$Port"
[pscustomobject]@{
    ProcessId = $process.Id; StartTicks = $process.StartTime.ToUniversalTime().Ticks; Origin = $origin
} | ConvertTo-Json | Set-Content -LiteralPath $stateFile
Wait-StellarEndpoint "$origin/actuator/health/readiness" 90 $stellar.Certificate
Write-Host "Hub 本机 HTTPS 凭证通道已就绪：$origin"
