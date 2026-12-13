# 单次值班探针和持续压测共用同一套地址、会话和响应校验，禁止在日志中输出读取器。

# 并发冷启动时不能依赖其他命令先触发模块自动加载，创建会话前显式载入其类型。
Import-Module Microsoft.PowerShell.Utility -ErrorAction Stop

# 每个并发工作线程独占一个会话，跨请求复用连接；调用者负责释放。
function New-ProjectOperationsReader {
    param(
        [Parameter(Mandatory)][uri]$Gateway,
        [Parameter(Mandatory)][ValidatePattern('^[A-Za-z0-9_-]{1,128}$')][string]$ProjectId
    )
    if (!$Gateway.IsAbsoluteUri -or $Gateway.UserInfo -or $Gateway.Query -or $Gateway.Fragment -or
        $Gateway.AbsolutePath -ne '/' -or ($Gateway.Scheme -ne 'https' -and
        !($Gateway.Scheme -eq 'http' -and $Gateway.Host -in 'localhost','127.0.0.1','[::1]'))) {
        throw '网关地址无效'
    }
    if ([string]::IsNullOrWhiteSpace($env:HUB_OPERATIONS_SESSION)) { throw '缺少会话' }
    $cookie = [Net.Cookie]::new('HUB_SESSION', $env:HUB_OPERATIONS_SESSION, '/')
    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    $session.Cookies.Add($Gateway, $cookie)
    return @{
        Session = $session
        Uri = [uri]::new($Gateway, "/api/v1/projects/$ProjectId/operations")
        Project = $ProjectId
    }
}

# 只返回允许落盘的指标，无法观测分析积压时保留 UNKNOWN。
function Read-ProjectOperationsSnapshot {
    param([Parameter(Mandatory)][hashtable]$Reader)
    $result = [ordered]@{
        Project = $Reader.Project
        CheckedUtc = [datetime]::UtcNow.ToString('o')
        Status = 'UNKNOWN'
    }
    $sample = Invoke-RestMethod -Uri $Reader.Uri -WebSession $Reader.Session -TimeoutSec 15 -MaximumRedirection 0 -ErrorAction Stop
    if ($sample.alerts -isnot [array] -or !$sample.tasks -or
        @($sample.alerts | Where-Object { $_ -isnot [string] -or $_ -cnotmatch '^[A-Z_]{1,64}$' }).Count) {
        throw '监控响应无效'
    }
    $metrics = [ordered]@{}
    foreach ($key in 'queued','oldestWaitSeconds','expiredLeases','finished','failed','overageTokens','feedbackFailures') {
        $number = $sample.tasks.$key
        if (($number -isnot [long] -and $number -isnot [int]) -or $number -lt 0) { throw '任务计数无效' }
        $metrics[$key] = $number
    }
    $pending = $sample.pendingAnalytics
    if ($null -ne $pending -and (($pending -isnot [long] -and $pending -isnot [int]) -or $pending -lt 0)) {
        throw '积压数无效'
    }
    # 空窗口保留空值，非空窗口必须同时具有有效时长和失败率。
    $duration = $sample.tasks.p95DurationSeconds
    $rate = $sample.failureRate
    if ($metrics.failed -gt $metrics.finished -or ($metrics.finished -gt 0 -and
        (($duration -isnot [long] -and $duration -isnot [int]) -or $duration -lt 0 -or
        ($rate -isnot [double] -and $rate -isnot [long] -and $rate -isnot [int]) -or
        $rate -lt 0 -or $rate -gt 1))) { throw '终态统计无效' }
    if (!$metrics.finished -and ($null -ne $duration -or $null -ne $rate)) { throw '空窗口统计无效' }
    $metrics.p95DurationSeconds = $duration
    $result.FailureRate = $rate
    $result.Tasks = $metrics
    $result.PendingAnalytics = $pending
    $result.Alerts = $sample.alerts
    if ($null -ne $pending -and $sample.alerts -notcontains 'ANALYTICS_UNAVAILABLE') {
        $result.Status = if ($sample.alerts.Count) { 'ALERT' } else { 'OK' }
    }
    return $result
}
