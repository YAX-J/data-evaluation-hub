# 失败优先于缺少环境。严格模式下没有证据或存在跳过的验收项不能放行。
function Get-VerificationExitCode {
    param([System.Collections.IEnumerable]$Results, [switch]$Strict)

    $observed = $false
    $incomplete = $false
    foreach ($step in $Results) {
        $observed = $true
        switch ($step.Result) {
            'FAIL' { return 1 }
            'SKIP' { $incomplete = $true }
            'PASS' { }
            default { throw '未知的验收状态' }
        }
    }
    if (!$observed -or ($Strict -and $incomplete)) { return 2 }
    return 0
}

# 只保存具名用例的结果，不打包可能包含会话、密钥或测试样本的 XML 正文。
function Read-AccessEvidence {
    param([string]$Root, [datetime]$Since, [ValidateSet('GovernanceHttpIT','DatasetApiDatasetIT')][string]$Suite)

    $required = if ($Suite -eq 'GovernanceHttpIT') {
        'realSessionRequiresCsrfAndInvalidatesOldCookies'
        'exchangesSdkTokenForRealBoundAccount'
        'projectsAreIsolatedAndRolesApplyToExistingSessions'
        'revokesOperationsOnExistingSession'
        'credentialPermissionsApplyToRealSessions'
        'credentialReplacementIsOptimisticAndAudited'
        'credentialsNeverExposeSecretsAndRotateAuthenticatedCiphertext'
    } else {
        'sharesOnlyApprovedSnapshotAndRevokesExistingReadonlyReference'
    }
    $class = "com.hub.controlplane.database.$Suite"
    $file = Join-Path $Root "hub-control-plane/failsafe-reports/TEST-$class.xml"
    if (!(Test-Path -LiteralPath $file -PathType Leaf) -or
        (Get-Item -LiteralPath $file).LastWriteTimeUtc -lt $Since.ToUniversalTime()) {
        throw "缺少当轮权限验收报告 $Suite"
    }
    $report = ([xml](Get-Content -LiteralPath $file -Raw)).testsuite
    if ($report.name -cne $class -or [int]$report.errors -ne 0 -or [int]$report.failures -ne 0) {
        throw "权限验收报告来源或结果无效 $Suite"
    }
    $cases = [ordered]@{}
    foreach ($name in $required) {
        $nodes = $report.SelectNodes("testcase[@name='$name' and @classname='$class']")
        if ($nodes.Count -ne 1 -or $nodes[0].SelectSingleNode('failure|error|skipped|flakyFailure|flakyError|rerunFailure|rerunError')) {
            throw "权限验收用例缺失、重复或未一次通过 $Suite.$name"
        }
        $cases[$name] = 'PASS'
    }
    return @{ Suite = $class; Cases = $cases; ReportSha256 = (Get-FileHash -LiteralPath $file).Hash }
}

# 每次 Maven 执行只统计本步产生的 XML，拒绝复用历史测试报告。
function Read-VerificationReports {
    param([string]$Root, [string]$Folder, [datetime]$Since, [switch]$Benchmark)

    $Since = $Since.ToUniversalTime()
    $counts = @{ Tests = 0; Skipped = 0 }
    foreach ($module in Get-ChildItem -LiteralPath $Root -Directory) {
        $directory = Join-Path $module.FullName $Folder
        if (!(Test-Path -LiteralPath $directory -PathType Container)) { continue }
        foreach ($report in Get-ChildItem -LiteralPath $directory -File -Filter 'TEST-*.xml') {
            if ($report.LastWriteTimeUtc -lt $Since) { continue }
            $suite = ([xml](Get-Content -LiteralPath $report.FullName -Raw)).testsuite
            if (!$suite -or [int]$suite.errors -gt 0 -or [int]$suite.failures -gt 0) {
                throw "测试报告无效或包含失败 $($report.Name)"
            }
            $counts.Tests += [int]$suite.tests
            $counts.Skipped += [int]$suite.skipped
            if ($Benchmark -and $suite.name -eq 'com.hub.eval.analytics.ReportQueriesBenchmarkIT' -and
                [int]$suite.skipped -eq 0) {
                # 仅解析本轮指定测试的结构化输出，不将其他测试或原始日志写入发布清单。
                $output = $suite.SelectSingleNode("testcase[@name='aggregatesMillionRowsWithinOneSecond']/system-out")
                $pattern = '(?m)^ClickHouse benchmark storage=(wsl-tmp|native-tmp) rows=(\d+) metrics=(\d+)ms engineering=(\d+)ms\r?$'
                $samples = [regex]::Matches([string]$output.InnerText, $pattern)
                if ($samples.Count -ne 1 -or $counts.ContainsKey('Benchmark')) { throw '缺失或重复的基准测量记录' }
                $values = $samples[0].Groups
                $measurement = @{
                    Storage = $values[1].Value
                    Rows = [int]$values[2].Value
                    MetricsMs = [int]$values[3].Value
                    EngineeringMs = [int]$values[4].Value
                }
                if ($measurement.Rows -ne 1000000) { throw '基准行数必须为一百万' }
                if ($measurement.MetricsMs -ge 1000 -or $measurement.EngineeringMs -ge 1000) {
                    throw '基准耗时必须小于一秒'
                }
                $counts.Benchmark = $measurement
            }
        }
    }
    if ($counts.Tests -eq 0) { throw '本步骤没有产生有效测试报告' }
    if ($Benchmark -and !$counts.Benchmark -and !$counts.Skipped) { throw '没有产生本轮基准测量记录' }
    return $counts
}
