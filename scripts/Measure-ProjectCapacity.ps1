#requires -Version 7.4
<#
.SYNOPSIS
在获准的环境分档持续读取项目监控。HUB_OPERATIONS_SESSION 由调用者提供，不写入结果。
.DESCRIPTION
每档预检并独立预热，随后并发闭环请求。仅同时设置 MaxP95Ms、MinSuccessRps 时评估容量。
报告中成功吞吐包含有效业务告警。采集错误超过容忍度或触发保护即停止升档。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][uri]$Gateway,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_-]{1,128}$')][string]$ProjectId,
    [ValidatePattern('^[1-8](,[1-8]){0,7}$')][string]$Stages = '1,2,4',
    [ValidateRange(1,300)][int]$DurationSeconds = 30,
    [ValidateRange(0,30)][int]$WarmupSeconds = 3,
    [ValidateRange(1,60000)][int]$MaxP95Ms,
    [ValidateRange(0.001,100000)][decimal]$MinSuccessRps,
    [ValidateRange(0,100)][decimal]$MaxErrorPercent = 0
)

$ErrorActionPreference = 'Stop'
$library = Join-Path $PSScriptRoot 'ProjectOperations.ps1'
$probe = Join-Path $PSScriptRoot 'Test-ProjectOperations.ps1'
$levels = [int[]]($Stages.Split(','))
for ($i = 1; $i -lt $levels.Count; $i++) {
    if ($levels[$i] -le $levels[$i-1]) { throw '并发档位必须严格递增' }
}
$evaluate = $PSBoundParameters.ContainsKey('MaxP95Ms')
if ($evaluate -ne $PSBoundParameters.ContainsKey('MinSuccessRps')) {
    throw '容量验收需同时提供 MaxP95Ms 和 MinSuccessRps'
}

# 每个线程只返回汇总值和毫秒直方图，长时间运行也不保留响应正文或逐条样本。
function Invoke-CapacityStage {
    param([int]$Concurrency)
    $barrier = [Threading.Barrier]::new($Concurrency)
    $stop = [Threading.CancellationTokenSource]::new()
    try {
        1..$Concurrency | ForEach-Object -ThrottleLimit $Concurrency -Parallel {
            $ErrorActionPreference = 'Stop'
            . $using:library
            $sync = $using:barrier
            $cancel = $using:stop
            $reader = $null
            $histogram = [Collections.Generic.Dictionary[int,int]]::new()
            $attempts = $failed = $alerts = $warm = $streak = 0
            $pending = $queued = 0L
            $start = $end = 0L
            $reason = $null
            try {
                $reader = New-ProjectOperationsReader -Gateway $using:Gateway -ProjectId $using:ProjectId
                # 先等全部线程就绪，再分别开始预热和计时，排除创建运行空间及预热慢请求的影响。
                foreach ($phase in 'warmup','measure') {
                    if (!$sync.SignalAndWait(30000, $cancel.Token)) { throw '并发线程未全部就绪' }
                    $measuring = $phase -eq 'measure'
                    $seconds = if ($measuring) { $using:DurationSeconds } else { $using:WarmupSeconds }
                    # 循环与验收共用同一时间戳，避免最后一次请求恰好到达边界时被判定为未跑满。
                    $phaseStart = [Diagnostics.Stopwatch]::GetTimestamp()
                    if ($measuring) { $start = $phaseStart }
                    while (!$cancel.IsCancellationRequested -and
                        [Diagnostics.Stopwatch]::GetElapsedTime($phaseStart).TotalSeconds -lt $seconds) {
                        $request = [Diagnostics.Stopwatch]::StartNew()
                        try {
                            $snapshot = Read-ProjectOperationsSnapshot -Reader $reader
                            $valid = $snapshot.Status -in 'OK','ALERT'
                        } catch {
                            $valid = $false
                            # 认证、授权和服务端限流拒绝不允许靠后续成功样本稀释。
                            if ($_.Exception.Response.StatusCode -in 401,403,429) {
                                $reason = 'HTTP_REJECTED'
                            }
                        }
                        $request.Stop()
                        if (!$measuring) {
                            if (!$valid) {
                                $reason = 'WARMUP_FAILED'
                                $cancel.Cancel()
                            } else {
                                $warm++
                            }
                            continue
                        }
                        $attempts++
                        if (!$valid) {
                            $failed++
                            $streak++
                            if (!$reason -and $streak -ge 3) { $reason = 'CONSECUTIVE_FAILURES' }
                            if ($reason) { $cancel.Cancel() }
                            continue
                        }
                        $streak = 0
                        if ($snapshot.Status -eq 'ALERT') { $alerts++ }
                        $pending = [math]::Max($pending, [long]$snapshot.PendingAnalytics)
                        $queued = [math]::Max($queued, [long]$snapshot.Tasks.queued)
                        $ms = [int][math]::Ceiling($request.Elapsed.TotalMilliseconds)
                        $histogram[$ms]++
                    }
                    if ($measuring) { $end = [Diagnostics.Stopwatch]::GetTimestamp() }
                    if ($cancel.IsCancellationRequested) { break }
                }
            } catch {
                if (!$cancel.IsCancellationRequested) {
                    $reason = 'WORKER_FAILED'
                    $cancel.Cancel()
                }
            } finally {
                if ($reader.Session -is [IDisposable]) { $reader.Session.Dispose() }
            }
            [pscustomobject]@{
                Start = $start; End = $end; Reason = $reason; Warmup = $warm
                Requests = $attempts; Failed = $failed; Alerts = $alerts
                Pending = $pending; Queued = $queued; Histogram = $histogram
            }
        }
    } finally {
        $barrier.Dispose()
        $stop.Dispose()
    }
}

# 跨线程合并分布再取最近秩，避免对各线程的 P95 求平均。最后一批在途请求算入耗时。
function Get-CapacitySummary {
    param([int]$Concurrency, [array]$Workers)
    $bins = [Collections.Generic.SortedDictionary[int,int]]::new()
    $reasons = [Collections.Generic.HashSet[string]]::new()
    $start = [long]::MaxValue
    $end = 0L
    $requests = $completed = $failed = $alerts = $warm = 0
    $pending = $queued = 0L
    foreach ($worker in $Workers) {
        if ($worker.Reason) { [void]$reasons.Add($worker.Reason) }
        if ($worker.Start -gt 0) { $start = [math]::Min($start, $worker.Start) }
        $end = [math]::Max($end, $worker.End)
        $requests += $worker.Requests
        $failed += $worker.Failed
        $alerts += $worker.Alerts
        $warm += $worker.Warmup
        $pending = [math]::Max($pending, $worker.Pending)
        $queued = [math]::Max($queued, $worker.Queued)
        foreach ($bin in $worker.Histogram.GetEnumerator()) {
            $bins[$bin.Key] += $bin.Value
            $completed += $bin.Value
        }
    }
    $seconds = if ($end -gt $start) { ($end - $start) / [Diagnostics.Stopwatch]::Frequency } else { 0 }
    $rps = if ($seconds) { $completed / $seconds } else { 0 }
    if ($Workers.Count -ne $Concurrency -or $requests -ne $completed + $failed -or !$completed -or
        $seconds -lt $DurationSeconds -or @($Workers | Where-Object Requests -eq 0).Count) {
        [void]$reasons.Add('INCOMPLETE')
    }
    $summary = [ordered]@{
        Concurrency = $Concurrency
        WarmupRequests = $warm
        Requests = $requests
        Completed = $completed
        Failed = $failed
        AlertSamples = $alerts
        MaxPendingAnalytics = if ($completed) { $pending } else { $null }
        MaxQueued = if ($completed) { $queued } else { $null }
        ElapsedMs = [math]::Ceiling($seconds * 1000)
        SuccessRps = [math]::Round($rps, 3)
        ErrorPercent = if ($requests) { [math]::Round(100.0 * $failed / $requests, 5) } else { $null }
    }
    foreach ($percent in 50,95,99) {
        $rank = [math]::Ceiling($percent * $completed / 100)
        $seen = 0
        $summary["P$($percent)Ms"] = $null
        foreach ($bin in $bins.GetEnumerator()) {
            $seen += $bin.Value
            if ($seen -ge $rank) {
                $summary["P$($percent)Ms"] = $bin.Key
                break
            }
        }
    }
    # 使用真实计数和未舍入吞吐作决定，展示值不参与验收。
    if ($failed * 100L -gt $MaxErrorPercent * $requests) { [void]$reasons.Add('ERROR_RATE') }
    if ($evaluate -and $summary.P95Ms -gt $MaxP95Ms) { [void]$reasons.Add('P95') }
    if ($evaluate -and $rps -lt $MinSuccessRps) { [void]$reasons.Add('THROUGHPUT') }
    $summary.Reasons = @($reasons)
    $summary.Status = if ($reasons.Count) { 'FAIL' } elseif ($evaluate) { 'PASS' } else { 'SAMPLED' }
    return $summary
}

$report = [ordered]@{
    Project = $ProjectId
    StartedUtc = [datetime]::UtcNow.ToString('o')
    PlannedConcurrency = $levels
    DurationSeconds = $DurationSeconds
    WarmupSeconds = $WarmupSeconds
    MaxP95Ms = if ($evaluate) { $MaxP95Ms } else { $null }
    MinSuccessRps = if ($evaluate) { $MinSuccessRps } else { $null }
    MaxErrorPercent = $MaxErrorPercent
    Stages = @()
    HighestPassedConcurrency = $null
    Status = if ($evaluate) { 'PASS' } else { 'SAMPLED' }
}
$code = 0
foreach ($level in $levels) {
    $null = & $probe -Gateway $Gateway -ProjectId $ProjectId
    if ($LASTEXITCODE -notin 0,2) {
        $report.Status = 'PREFLIGHT_FAILED'
        $report.StoppedAtConcurrency = $level
        $code = 3
        break
    }
    $workers = @(Invoke-CapacityStage -Concurrency $level)
    $stage = Get-CapacitySummary -Concurrency $level -Workers $workers
    $report.Stages += $stage
    if ($stage.Status -eq 'FAIL') {
        $report.Status = 'FAIL'
        $report.StoppedAtConcurrency = $level
        $code = 1
        break
    }
    if ($stage.Status -eq 'PASS') { $report.HighestPassedConcurrency = $level }
}
$report | ConvertTo-Json -Depth 5 -Compress
exit $code
