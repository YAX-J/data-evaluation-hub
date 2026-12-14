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

# 只从当轮指定测试提取数值，不向验收摘要复制原始 SQL、会话或任意日志字段。
function Read-ControlContentionEvidence {
    param([string]$Root, [datetime]$Since, [ValidateRange(1,300)][int]$DurationSeconds, [int]$StaircasePoolSize)

    if ($StaircasePoolSize -and $StaircasePoolSize -notin 2..32) { throw '阶梯连接池大小无效' }
    $poolSize = if ($StaircasePoolSize) { $StaircasePoolSize } else { 5 }
    $levels = @(8,16,24,32)

    $class = 'com.hub.controlplane.database.GovernanceHttpIT'
    $path = Join-Path $Root "hub-control-plane/failsafe-reports/TEST-$class.xml"
    if (!(Test-Path -LiteralPath $path -PathType Leaf) -or
        (Get-Item -LiteralPath $path).LastWriteTimeUtc -lt $Since.ToUniversalTime()) {
        throw '缺少本轮控制面压测报告'
    }
    $suite = ([xml](Get-Content -LiteralPath $path -Raw)).testsuite
    if ($suite.name -cne $class -or $suite.failures -ne '0' -or $suite.errors -ne '0') {
        throw '控制面压测报告无效或包含失败'
    }
    $results = @{}
    $checks = [ordered]@{}
    $required = if (!$StaircasePoolSize) {
        'serializesReservationsButAllowsTokenSettlement','recoversQuotaAfterDatabaseDisconnect'
    }
    foreach ($name in $required) {
        $cases = $suite.SelectNodes("testcase[@name='$name']")
        if ($cases.Count -ne 1 -or $cases[0].classname -cne $class -or
            $cases[0].SelectSingleNode('*[not(self::system-out or self::system-err or self::properties)]')) {
            throw "配额并发或断连恢复用例缺失、重复、跳过或重试 $name"
        }
        $checks[$name] = 'PASS'
    }
    $fields = @('samples','poolCapacity','activePeak','pendingPeak','pendingSamples','acquisitions',
        'meanAcquireMs','acquireTimeouts','lockWaitersPeak','oldestObservedWaitMs','blockedSamples',
        'projectLockSamples','sessionLockSamples','monthlyLockSamples','reservationLockSamples')
    $types = if ($StaircasePoolSize) { 'STEP' } else { 'BLOCKED','MIXED' }
    foreach ($type in $types) {
        $forced = $type -eq 'BLOCKED'
        $name = if ($forced) { 'distinguishesProjectLockFromPoolQueue' } else { 'measuresMixedQuotaTraffic' }
        $cases = $suite.SelectNodes("testcase[@name='$name']")
        if ($cases.Count -ne 1 -or $cases[0].classname -cne $class -or
            $cases[0].SelectSingleNode('*[not(self::system-out or self::system-err or self::properties)]')) {
            throw '控制面压测用例缺失、重复、跳过或重试'
        }
        $output = $cases[0].SelectSingleNode('system-out')
        $lines = [regex]::Matches([string]$output.InnerText, "(?m)^CONTROL_$type (\{.*\})\r?$")
        $expected = if ($forced) { 1 } elseif ($StaircasePoolSize) { $levels.Count } else { 2 }
        if ($lines.Count -ne $expected) { throw '压测阶段记录缺失或重复' }
        $keys = $fields
        if (!$forced) {
            $keys += @('projects','distinctUsers','elapsedMs','readers','writers','reads','settlements',
                'httpRequests','readP95Ms','reserveAndSettleP95Ms')
        }
        if ($StaircasePoolSize) {
            $keys += @('meanPending','readP99Ms','reserveAndSettleP99Ms','reservationConcurrency','meanAdmissionMs')
        }
        $index = 0
        $results[$type] = @(foreach ($line in $lines) {
            $sample = $line.Groups[1].Value | ConvertFrom-Json
            $values = [ordered]@{}
            foreach ($key in $keys) {
                $value = $sample.$key
                if (($value -isnot [long] -and $value -isnot [int] -and
                    !($key -in 'meanAcquireMs','oldestObservedWaitMs','meanPending','meanAdmissionMs' -and $value -is [double] -and [double]::IsFinite($value))) -or
                    $value -lt 0) { throw "压测数值缺失或无效 $key" }
                $values[$key] = $value
            }
            if (!$sample.samples -or !$sample.acquisitions -or $sample.acquireTimeouts -or
                $sample.poolCapacity -ne $poolSize -or $sample.activePeak -gt $sample.poolCapacity -or
                $sample.pendingSamples -gt $sample.samples) {
                throw '连接池指标无效或出现借用超时'
            }
            if ($forced) {
                if (!$sample.pendingPeak -or !$sample.projectLockSamples -or !$sample.blockedSamples) {
                    throw '未观测到预期的连接池等待和项目锁竞争'
                }
            } else {
                $totals = $sample.settledPerProject
                $users = if ($StaircasePoolSize) { $levels[$index] } else { 8 }
                if ($StaircasePoolSize) {
                    if (!$index) { $admission = $sample.reservationConcurrency }
                    if ($admission -gt 32 -or $admission -ne $sample.reservationConcurrency -or
                        (!$admission -and $sample.meanAdmissionMs)) { throw '预占并发配置或等待耗时异常' }
                }
                if ($sample.distinctUsers -ne $users) { throw "混合读写独立用户数或阶梯顺序错误，预期 $users" }
                if ($StaircasePoolSize -and ($sample.projects -ne 1 -or $sample.meanPending -gt $sample.pendingPeak -or
                    $sample.readP99Ms -lt $sample.readP95Ms -or $sample.reserveAndSettleP99Ms -lt $sample.reserveAndSettleP95Ms)) {
                    throw '阶梯压测项目、排队或分位数异常'
                }
                if ($sample.elapsedMs -lt $DurationSeconds * 1000 -or $sample.readers -ne $users / 2 -or $sample.writers -ne $users / 2 -or
                    !$sample.reads -or !$sample.settlements -or $sample.httpRequests -ne ($sample.reads + 2 * $sample.settlements) -or
                    $totals -isnot [array] -or $totals.Count -ne $sample.projects -or
                    @($totals | Where-Object { $_ -isnot [long] -or $_ -lt 1 }).Count -or
                    ($totals | Measure-Object -Sum).Sum -ne $sample.settlements) {
                    throw '混合读写时长、请求数或结算记录不一致'
                }
                $values.settledPerProject = $totals
                $index++
            }
            $values
        })
    }
    if ($StaircasePoolSize) {
        return [ordered]@{
            Scope = 'isolated-control-plane-staircase'
            DurationSecondsPerPhase = $DurationSeconds
            ReportSha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
            Steps = $results.STEP
        }
    }
    if ($results.MIXED[0].projects -ne 1 -or $results.MIXED[1].projects -ne 4) { throw '缺少项目对照' }
    return [ordered]@{
        Scope = 'isolated-control-plane-quota'
        DurationSecondsPerPhase = $DurationSeconds
        ReportSha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
        Forced = $results.BLOCKED[0]
        Checks = $checks
        Mixed = $results.MIXED
    }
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
