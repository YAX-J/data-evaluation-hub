#requires -Version 7.1
<#
.SYNOPSIS
有界并发读取项目监控。需要 HUB_OPERATIONS_SESSION，使用与值班探针相同的会话与响应校验。
.DESCRIPTION
预检不计入统计。正常业务告警属于有效响应，采集失败和缺失响应单独计数。
未设置 MaxP95Ms 时仅采样，设置后还要核对耗时。仅在获准的测试环境运行。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][uri]$Gateway,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_-]{1,128}$')][string]$ProjectId,
    [ValidateRange(1,8)][int]$Concurrency = 4,
    [ValidateRange(1,512)][int]$Requests = 64,
    [ValidateRange(1,60000)][int]$MaxP95Ms
)
$ErrorActionPreference = 'Stop'
$probe = Join-Path $PSScriptRoot 'Test-ProjectOperations.ps1'
if ($Requests -lt $Concurrency) { throw '请求数应至少等于并发数' }

# 预检失败立即结束，避免在会话失效或下游不可用时放大请求。
$null = & $probe -Gateway $Gateway -ProjectId $ProjectId
if ($LASTEXITCODE -notin 0,2) {
    [ordered]@{ Project = $ProjectId; Status = 'PREFLIGHT_FAILED'; Completed = 0 } | ConvertTo-Json -Compress
    exit 3
}

$started = [datetime]::UtcNow
$watch = [Diagnostics.Stopwatch]::StartNew()
$samples = @(1..$Requests | ForEach-Object -ThrottleLimit $Concurrency -Parallel {
    $ErrorActionPreference = 'Stop'
    $timer = [Diagnostics.Stopwatch]::StartNew()
    try {
        $null = & $using:probe -Gateway $using:Gateway -ProjectId $using:ProjectId
        $code = $LASTEXITCODE
    } catch {
        $code = 3
    }
    [pscustomobject]@{ Code = $code; Millis = $timer.Elapsed.TotalMilliseconds }
})
$watch.Stop()

# 最近秩法只统计可用的响应，任何缺失、异常或不完整采集均使本轮失败。
$times = @($samples | Where-Object { $_.Code -in 0,2 } | Select-Object -ExpandProperty Millis | Sort-Object)
$threshold = $PSBoundParameters.ContainsKey('MaxP95Ms')
$result = [ordered]@{
    Project = $ProjectId
    StartedUtc = $started.ToString('o')
    Requests = $Requests
    ConcurrencyLimit = $Concurrency
    Completed = $times.Count
    Failed = $Requests - $times.Count
    AlertSamples = @($samples | Where-Object Code -eq 2).Count
    ElapsedMs = $watch.ElapsedMilliseconds
    MaxP95Ms = if ($threshold) { $MaxP95Ms } else { $null }
    Status = if ($threshold) { 'PASS' } else { 'SAMPLED' }
}
foreach ($percent in 50,95,99) {
    $result["P$($percent)Ms"] = if ($times.Count) {
        [math]::Ceiling($times[[int][math]::Ceiling($percent * $times.Count / 100) - 1])
    } else { $null }
}
if ($result.Failed -ne 0 -or ($threshold -and $result.P95Ms -gt $MaxP95Ms)) {
    $result.Status = 'FAIL'
}
$result | ConvertTo-Json -Compress
if ($result.Status -eq 'FAIL') { exit 1 }
exit 0
