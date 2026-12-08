<#
.SYNOPSIS
停止由 Start-LocalServices.ps1 启动的四个后端服务。
.DESCRIPTION
优先读取 logs/local-services.json 中的 PID；PID 文件缺失时按 8080~8083 的监听端口定位进程。
只结束能确认属于本仓库构建目录的 java 进程，避免误杀其他 Java 程序。
.PARAMETER LogDirectory
包含 local-services.json 的目录；默认取 target/local-services 下最新的时间戳目录。
.EXAMPLE
pwsh -NoProfile -File scripts/Stop-LocalServices.ps1
#>
[CmdletBinding()]
param(
    [string]$LogDirectory
)

$ErrorActionPreference = 'Stop'
$repositoryRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path

if (-not $LogDirectory) {
    $candidates = Get-ChildItem -LiteralPath (Join-Path $repositoryRoot 'target/local-services') -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'logs/local-services.json') } |
        Sort-Object LastWriteTime -Descending
    if (-not $candidates) {
        Write-Warning '未找到启动状态文件，将按端口 8080~8083 定位进程。'
    }
    else {
        $LogDirectory = Join-Path $candidates[0].FullName 'logs'
    }
}

$targets = @()
if ($LogDirectory -and (Test-Path -LiteralPath (Join-Path $LogDirectory 'local-services.json'))) {
    $stateFile = Join-Path $LogDirectory 'local-services.json'
    $targets = @(Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json)
}
else {
    foreach ($port in 8080, 8081, 8082, 8083) {
        $listening = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($listening) {
            $targets += [pscustomobject]@{ Name = "port-$port"; Port = $port; ProcessId = $listening.OwningProcess }
        }
    }
}

if (-not $targets) {
    Write-Host '没有需要停止的进程。'

    exit 0
}

foreach ($target in $targets) {
    $process = Get-CimInstance Win32_Process -Filter ("ProcessId=" + $target.ProcessId) -ErrorAction SilentlyContinue
    if (-not $process) {
        Write-Host ("{0} (pid {1}) 已退出" -f $target.Name, $target.ProcessId)

        continue
    }
    $commandLine = [string]$process.CommandLine
    if ($commandLine -notmatch 'local-services') {
        Write-Warning ("跳过 {0} (pid {1})：命令行不属于本仓库构建目录。" -f $target.Name, $target.ProcessId)

        continue
    }
    Stop-Process -Id $target.ProcessId -Force
    Write-Host ("已停止 {0} (pid {1})" -f $target.Name, $target.ProcessId)
}
