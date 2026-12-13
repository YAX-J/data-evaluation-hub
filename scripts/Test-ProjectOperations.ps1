<#
.SYNOPSIS
使用短期项目管理员会话读取一次项目监控。标准输出仅返回结构化指标和状态，不含会话或 HTTP 正文。
.DESCRIPTION
由监控执行器通过 HUB_OPERATIONS_SESSION 提供 HUB_SESSION 的值。退出 0 表示正常，2 表示业务告警，
3 表示采集不完整或不可用。使用 PowerShell 7，禁止重定向及向非本机 HTTP 发送会话。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][uri]$Gateway,
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9_-]{1,128}$')][string]$ProjectId
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'ProjectOperations.ps1')
$reader = $null
try {
    $reader = New-ProjectOperationsReader -Gateway $Gateway -ProjectId $ProjectId
    $result = Read-ProjectOperationsSnapshot -Reader $reader
} catch {
    # 只区分采集失败，避免将后端响应体或会话写入监控日志。
    $result = [ordered]@{
        Project = $ProjectId
        CheckedUtc = [datetime]::UtcNow.ToString('o')
        Status = 'UNKNOWN'
    }
} finally {
    if ($reader.Session -is [IDisposable]) { $reader.Session.Dispose() }
}
$result | ConvertTo-Json -Compress -Depth 4
if ($result.Status -eq 'OK') { exit 0 }
if ($result.Status -eq 'ALERT') { exit 2 }
exit 3
