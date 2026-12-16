#Requires -Version 7.4
<#
.SYNOPSIS
在回环地址以前台方式运行星笺稀疏及混合检索，复用本机星笺服务清单和 Python 环境。
#>
[CmdletBinding()]
param(
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime')
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$stellar = Get-Content (Join-Path $RuntimeDirectory 'stellar-services.json') -Raw | ConvertFrom-Json
$ai = Join-Path $stellar.StellarRoot 'stellar-ink-ai'
$values = Read-StellarEnv $stellar.EnvironmentFile '^(MYSQL_[A-Z_]+|AI_INTERNAL_SECRET)$'
if ($values.MYSQL_HOST -notin 'localhost','127.0.0.1' -or
    $stellar.ContentUrl -ne 'http://127.0.0.1:8102' -or $stellar.OllamaOrigin -ne 'http://127.0.0.1:18201') {
    throw '此验收入口仅支持本机 MySQL、8102 内容服务和 18201 Ollama。'
}
$values.PYTHONPATH = $ai
$values.PYTHONUTF8 = '1'
$values.AI_APP_ENV = 'test'
$values.AI_CORPUS_SOURCE = 'online'
$values.AI_DENSE_STORE_ENABLED = 'false'
$values.CONTENT_SERVICE_URL = $stellar.ContentUrl
$values.NO_PROXY = '127.0.0.1,localhost'

# 登录凭证不传给检索进程。使用当前虚拟环境，禁止向星笺源码目录写入字节码。
$start = [Diagnostics.ProcessStartInfo]::new((Join-Path $ai '.venv/Scripts/python.exe'))
$start.UseShellExecute = $false
$start.WorkingDirectory = (Resolve-Path -LiteralPath $RuntimeDirectory).Path
$start.ArgumentList.Add('-B')
$start.ArgumentList.Add((Join-Path $PSScriptRoot 'regression/stellar_live.py'))
foreach ($key in @($start.Environment.Keys)) {
    if ($key -match '^(HUB|NACOS|MYSQL|AI)_') {
        $null = $start.Environment.Remove($key)
    }
}
foreach ($key in $values.Keys) {
    $start.Environment[$key] = $values[$key]
}
$process = [Diagnostics.Process]::Start($start)
try {
    $process.WaitForExit()
    if ($process.ExitCode -ne 0) {
        throw "星笺检索进程异常退出，退出码 $($process.ExitCode)"
    }
} finally {
    if (-not $process.HasExited) {
        $process.Kill($true)
    }
    $process.Dispose()
}
