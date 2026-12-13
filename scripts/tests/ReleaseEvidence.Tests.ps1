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
