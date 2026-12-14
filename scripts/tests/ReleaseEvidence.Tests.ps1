# 独立可执行的 PowerShell 回归，无需连接中间件或安装测试框架。
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '../ReleaseEvidence.ps1')

function Assert-VerificationRejection {
    param([scriptblock]$Action, [string]$Reason)
    try {
        & $Action
    } catch {
        if ($_.Exception.Message -notlike "*$Reason*") { throw }
        return
    }
    throw "没有按预期拒绝 $Reason"
}

$pass = [pscustomobject]@{ Result = 'PASS' }
$skip = [pscustomobject]@{ Result = 'SKIP' }
$fail = [pscustomobject]@{ Result = 'FAIL' }
if ((Get-VerificationExitCode @($pass) -Strict) -ne 0) { throw '完整通过应返回 0' }
if ((Get-VerificationExitCode @($pass, $skip)) -ne 0) { throw '普通模式允许缺少外部环境' }
if ((Get-VerificationExitCode @($pass, $skip) -Strict) -ne 2) { throw '严格模式不能忽略跳过项' }
if ((Get-VerificationExitCode @($skip, $fail) -Strict) -ne 1) { throw '失败优先于跳过' }
if ((Get-VerificationExitCode @()) -ne 2) { throw '空清单不能通过' }
Assert-VerificationRejection { Get-VerificationExitCode @([pscustomobject]@{ Result = 'OTHER' }) } '未知'

$root = Join-Path $PSScriptRoot ("../../target/verification-tests/" + [guid]::NewGuid().ToString('N'))
$folder = Join-Path $root 'module/surefire-reports'
New-Item -ItemType Directory -Path $folder -Force | Out-Null
$report = Join-Path $folder 'TEST-case.xml'
$start = Get-Date
Set-Content -LiteralPath $report -Value '<testsuite tests="3" skipped="1" errors="0" failures="0" />'
$counts = Read-VerificationReports $root 'surefire-reports' $start
if ($counts.Tests -ne 3 -or $counts.Skipped -ne 1) { throw '报告计数不符' }
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start.AddDays(1) } '没有产生'
Assert-VerificationRejection { Read-VerificationReports $root 'failsafe-reports' $start } '没有产生'
Set-Content -LiteralPath $report -Value '<testsuite tests="1" skipped="0" errors="0" failures="1" />'
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start } '包含失败'
Write-Host '验收退出码、时间边界、报告隔离与失败检查通过。'

# 只有本轮完整基准证明的行数、存储路径和两项测量值可进入汇总。
$sample = @'
<testsuite name="com.hub.eval.analytics.ReportQueriesBenchmarkIT" tests="1" skipped="0" failures="0" errors="0">
  <testcase name="aggregatesMillionRowsWithinOneSecond">
    <system-out><![CDATA[ClickHouse benchmark storage=wsl-tmp rows=1000000 metrics=72ms engineering=57ms
]]></system-out>
  </testcase>
</testsuite>
'@
Set-Content -LiteralPath $report -Value $sample
$observed = (Read-VerificationReports $root 'surefire-reports' $start -Benchmark).Benchmark
if ($observed.Storage -ne 'wsl-tmp' -or $observed.Rows -ne 1000000 -or
    $observed.MetricsMs -ne 72 -or $observed.EngineeringMs -ne 57) { throw '真实基准读取不符' }
Set-Content -LiteralPath $report -Value $sample.Replace('1000000', '100')
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start -Benchmark } '行数'
Set-Content -LiteralPath $report -Value $sample.Replace('57ms', '1000ms')
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start -Benchmark } '耗时'
Set-Content -LiteralPath $report -Value $sample.Replace('ClickHouse benchmark', 'no measurement')
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start -Benchmark } '缺失'
Set-Content -LiteralPath $report -Value $sample.Replace('ReportQueriesBenchmarkIT', 'OtherIT')
Assert-VerificationRejection { Read-VerificationReports $root 'surefire-reports' $start -Benchmark } '没有产生'
Write-Host '基准结果、行数、阈值和报告来源检查通过。'

# 同目录中其他测试成功不能替代实际的权限验收用例。
$accessFolder = Join-Path $root 'hub-control-plane/failsafe-reports'
New-Item -ItemType Directory -Path $accessFolder -Force | Out-Null
$class = 'com.hub.controlplane.database.DatasetApiDatasetIT'
$accessReport = Join-Path $accessFolder "TEST-$class.xml"
$case = "<testcase classname='$class' name='sharesOnlyApprovedSnapshotAndRevokesExistingReadonlyReference'/>"
$fixture = "<testsuite name='$class' tests='1' errors='0' failures='0'>$case<system-out>private</system-out></testsuite>"
Set-Content -LiteralPath $accessReport -Value $fixture
$verified = Read-AccessEvidence $root $start DatasetApiDatasetIT
if ($verified.Cases.Count -ne 1 -or $verified.ReportSha256 -ne (Get-FileHash $accessReport).Hash -or
    ($verified | ConvertTo-Json) -match 'private') { throw '权限证据不完整或包含原始正文' }
Assert-VerificationRejection { Read-AccessEvidence $root $start GovernanceHttpIT } '缺少'
Assert-VerificationRejection { Read-AccessEvidence $root $start.AddMinutes(5) DatasetApiDatasetIT } '缺少'
foreach ($invalid in @('', "$case$case", $case.Replace('/>', '><skipped/></testcase>'),
        $case.Replace('/>', '><flakyFailure/></testcase>'), $case.Replace($class, 'Other'))) {
    Set-Content -LiteralPath $accessReport -Value $fixture.Replace($case, $invalid)
    Assert-VerificationRejection { Read-AccessEvidence $root $start DatasetApiDatasetIT } '权限验收用例'
}
Write-Host '权限验收具名证据、来源、时效和跳过检查通过。'

# 人为阻塞与自然流量的记录必须分别来自各自的用例，且不允许将额外字段透传到摘要。
$control = 'com.hub.controlplane.database.GovernanceHttpIT'
$controlReport = Join-Path $accessFolder "TEST-$control.xml"
$probe = [ordered]@{
    samples = 3; poolCapacity = 5; activePeak = 5; pendingPeak = 1; pendingSamples = 1
    acquisitions = 20; meanAcquireMs = 0.5; acquireTimeouts = 0; lockWaitersPeak = 3
    oldestObservedWaitMs = 4.5; blockedSamples = 1; projectLockSamples = 1; sessionLockSamples = 0
    monthlyLockSamples = 0; reservationLockSamples = 0
    ignored = 'private'
}
$phase = $probe + @{
    readers = 4; writers = 4; distinctUsers = 8; elapsedMs = 2001; reads = 12; settlements = 4
    httpRequests = 20; readP95Ms = 5; reserveAndSettleP95Ms = 12
}
$single = ($phase + @{projects = 1; settledPerProject = @(4)}) | ConvertTo-Json -Compress
$separate = ($phase + @{projects = 4; settledPerProject = @(1,1,1,1)}) | ConvertTo-Json -Compress
$data = @"
<testsuite name="$control" tests="4" failures="0" errors="0">
<testcase classname="$control" name="serializesReservationsButAllowsTokenSettlement"/>
<testcase classname="$control" name="recoversQuotaAfterDatabaseDisconnect"/>
<testcase classname="$control" name="distinguishesProjectLockFromPoolQueue">
<system-out>CONTROL_BLOCKED $($probe | ConvertTo-Json -Compress)</system-out></testcase>
<testcase classname="$control" name="measuresMixedQuotaTraffic">
<system-out>CONTROL_MIXED $single
CONTROL_MIXED $separate</system-out></testcase>
</testsuite>
"@
Set-Content -LiteralPath $controlReport -Value $data
$contention = Read-ControlContentionEvidence $root $start 2
if ($contention.Mixed.Count -ne 2 -or $contention.Mixed[1].settlements -ne 4 -or
    $contention.Checks.recoversQuotaAfterDatabaseDisconnect -ne 'PASS' -or
    ($contention | ConvertTo-Json -Depth 6) -match 'private') { throw '压测摘要异常' }
Assert-VerificationRejection { Read-ControlContentionEvidence $root $start 3 } '时长'
Assert-VerificationRejection { Read-ControlContentionEvidence $root $start.AddMinutes(5) 2 } '缺少'
foreach ($change in @(
        @('CONTROL_BLOCKED', 'OTHER', '阶段记录'),
        @('recoversQuotaAfterDatabaseDisconnect', 'Other', '断连恢复'),
        @('serializesReservationsButAllowsTokenSettlement"/>', 'serializesReservationsButAllowsTokenSettlement"><skipped/></testcase>', '跳过'),
        @('"distinctUsers":8', '"distinctUsers":1', '独立用户'),
        @('<system-out>', '<skipped/><system-out>', '跳过'),
        @('"acquireTimeouts":0', '"acquireTimeouts":1', '超时'),
        @('"settledPerProject":[4]', '"settledPerProject":[3]', '结算'),
        @('"pendingPeak":1', '"pendingPeak":0', '锁竞争'),
        @('"readP95Ms":5', '"readP95Ms":null', '数值'))) {
    Set-Content -LiteralPath $controlReport -Value $data.Replace($change[0], $change[1])
    Assert-VerificationRejection { Read-ControlContentionEvidence $root $start 2 } $change[2]
}
Write-Host '控制面压测证据、账目、时长和超时检查通过。'

# 阶梯演练独立核验池大小、负载顺序、尾延迟与逐项目账目，不能当作常规验收证据。
$levels = foreach ($users in 8,16,24,32) {
    $sample = $phase + @{
        meanPending = 0.25; projects = 1; settledPerProject = @(4)
        reservationConcurrency = 2; meanAdmissionMs = 0.4
        readP99Ms = 6; reserveAndSettleP99Ms = 13
    }
    $sample.poolCapacity = 10
    $sample.distinctUsers = $users
    $sample.readers = [int]($users / 2)
    $sample.writers = $sample.readers
    "CONTROL_STEP $($sample | ConvertTo-Json -Compress)"
}
$stairs = @"
<testsuite name="$control" tests="1" failures="0" errors="0">
<testcase classname="$control" name="measuresMixedQuotaTraffic">
<system-out>$($levels -join [Environment]::NewLine)</system-out></testcase>
</testsuite>
"@
Set-Content -LiteralPath $controlReport -Value $stairs
$result = Read-ControlContentionEvidence $root $start 2 10
if ($result.Steps.Count -ne 4 -or $result.Steps[3].distinctUsers -ne 32 -or
    ($result | ConvertTo-Json -Depth 5) -match 'private') { throw '阶梯报告异常' }
Assert-VerificationRejection { Read-ControlContentionEvidence $root $start 2 } '断连恢复'
Assert-VerificationRejection { Read-ControlContentionEvidence $root $start 2 5 } '连接池'
foreach ($change in @(
        @($levels[2], '', '阶段记录'),
        @('"distinctUsers":32', '"distinctUsers":24', '独立用户'),
        @('"meanPending":0.25', '"meanPending":2', '排队'),
        @('"reservationConcurrency":2', '"reservationConcurrency":0', '预占并发'),
        @('"meanAdmissionMs":0.4', '"meanAdmissionMs":-1', '数值'),
        @('"reserveAndSettleP99Ms":13', '"reserveAndSettleP99Ms":8', '分位数'),
        @('"writers":16', '"writers":15', '结算'))) {
    Set-Content -LiteralPath $controlReport -Value $stairs.Replace($change[0], $change[1])
    Assert-VerificationRejection { Read-ControlContentionEvidence $root $start 2 10 } $change[2]
}
Write-Host '阶梯压测池大小、负载顺序与尾延迟检查通过。'
