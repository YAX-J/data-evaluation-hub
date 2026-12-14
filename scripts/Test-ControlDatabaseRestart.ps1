#requires -Version 7.4
<#
.SYNOPSIS
在专用本机 PostgreSQL 实例中验证断连回滚、恢复结算和数据库重启后的同会话重放。
.DESCRIPTION
使用指定的 PostgreSQL 工具目录，临时集群和凭据由本脚本创建，不重启现有数据库。
指定 OutageSeconds 时会先停库，在读写请求持续返回 503 达到指定时长后再启动。
指定 PromoteStandby 时仅提升本轮通过物理复制建立的回环备库，原主库保持关闭。
指定 NetworkCut 时只中断应用测试池的 TCP 连接，数据库保持运行。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$PostgresBin,
    [ValidateRange(10,120)][int]$OutageSeconds,
    [switch]$PromoteStandby,
    [switch]$NetworkCut
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$pg = (Resolve-Path -LiteralPath $PostgresBin).Path
$null = Get-Command mvn, "$pg/initdb.exe", "$pg/pg_ctl.exe"
if ($NetworkCut -and $PromoteStandby) { throw '主备提升与应用断链须分开演练' }
if ($NetworkCut -and !$OutageSeconds) { $OutageSeconds = 10 }
if ($PromoteStandby) {
    $null = Get-Command "$pg/pg_basebackup.exe", "$pg/psql.exe"
    if (!$OutageSeconds) { $OutageSeconds = 10 }
}
$run = [guid]::NewGuid().ToString('N')
$work = (New-Item -ItemType Directory -Path "$root/target/control-restart-$run").FullName
$db = Join-Path $work 'db'
$standby = Join-Path $work 'standby'
$previous = @{}
foreach ($key in 'HUB_IT_PG_URL','HUB_IT_PG_USERNAME','HUB_IT_PG_PASSWORD','HUB_IT_WAIT_FOR_PG_RESTART',
        'HUB_IT_OUTAGE_SECONDS','HUB_IT_STANDBY_PORT','HUB_IT_NETWORK_CUT','PGHOSTADDR','PGSERVICE','PGOPTIONS','PGPASSWORD','PGSSLMODE') {
    $previous[$key] = [Environment]::GetEnvironmentVariable($key)
}

# 隐藏启动窗口并显式写日志，避免后台服务器占用 Maven 输出管道。
function Invoke-DrillPostgres {
    param([ValidateSet('start','restart')][string]$Action, [switch]$Replica)

    $data = if ($Replica) { $standby } else { $db }
    $listen = if ($Replica) { $replicaPort } else { $port }
    $log = if ($Replica) { 'standby.log' } else { 'pg.log' }
    $options = @('-D', ('"{0}"' -f $data), '-l', ('"{0}/{1}"' -f $work,$log),
        '-o', ('"-p {0} -h 127.0.0.1"' -f $listen), '-m', 'fast', '-w', $Action)
    $launcher = Start-Process -FilePath "$pg/pg_ctl.exe" -ArgumentList $options -WindowStyle Hidden -PassThru
    $launcher.WaitForExit()
    if ($launcher.ExitCode) { throw "临时 PostgreSQL $Action 失败，详见 $work/$log" }
}

# 只用本轮随机端口与临时凭据，忽略用户 psql 启动文件。
function Read-DrillPostgres {
    param([int]$ListenPort, [string]$Sql)

    $result = & "$pg/psql.exe" -X -w -h 127.0.0.1 -p $ListenPort -U restart_admin -d postgres -At -v ON_ERROR_STOP=1 -c $Sql
    if ($LASTEXITCODE) { throw '主备状态查询失败' }
    return $result
}

# 仅在确认本轮备库处于流复制状态并追平业务提交水位后才允许停主。
function Wait-DrillReplica {
    $lsn = Read-DrillPostgres $port 'SELECT pg_current_wal_flush_lsn()'
    if ($lsn -cnotmatch '^[A-F0-9]+/[A-F0-9]+$') { throw '主库日志位置无效' }
    $sql = "SELECT pg_is_in_recovery() AND pg_last_wal_replay_lsn() >= '$lsn'::pg_lsn AND EXISTS " +
        "(SELECT FROM pg_stat_wal_receiver WHERE status='streaming' AND sender_port=$port)"
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ((Read-DrillPostgres $replicaPort $sql) -ceq 't') { return $lsn }
        Start-Sleep -Milliseconds 100
    } while ($watch.Elapsed.TotalSeconds -lt 10)
    throw '未追平主库提交位置，取消切换'
}

Push-Location $root
try {
    foreach ($key in 'HUB_IT_STANDBY_PORT','PGHOSTADDR','PGSERVICE','PGOPTIONS','PGPASSWORD') {
        Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue
    }
    $env:PGSSLMODE = 'disable'
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { $port = $listener.LocalEndpoint.Port } finally { $listener.Stop() }
    $env:HUB_IT_PG_URL = "jdbc:postgresql://127.0.0.1:$port/postgres"
    $env:HUB_IT_PG_USERNAME = 'restart_admin'
    $env:HUB_IT_PG_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:HUB_IT_WAIT_FOR_PG_RESTART = 'true'
    $env:HUB_IT_OUTAGE_SECONDS = $OutageSeconds
    $env:HUB_IT_NETWORK_CUT = $NetworkCut.IsPresent.ToString()
    $pw = Join-Path $work 'init.pw'
    try {
        Set-Content -LiteralPath $pw -Value $env:HUB_IT_PG_PASSWORD -Encoding ascii
        & "$pg/initdb.exe" -D $db -U restart_admin -A scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$pw" *> "$work/init.log"
        if ($LASTEXITCODE) { throw "创建临时实例失败，详见 $work/init.log" }
    } finally {
        if (Test-Path -LiteralPath $pw) { Clear-Content -LiteralPath $pw }
    }
    Invoke-DrillPostgres start
    if ($PromoteStandby) {
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
        $listener.Start()
        try { $replicaPort = $listener.LocalEndpoint.Port } finally { $listener.Stop() }
        $env:PGPASSWORD = $env:HUB_IT_PG_PASSWORD
        # 不在命令行传递密码。备库使用临时数据目录内的复制配置，退出时一并清理。
        & "$pg/pg_basebackup.exe" -D $standby -h 127.0.0.1 -p $port -U restart_admin -w -X stream -c fast -R *> "$work/backup.log"
        if ($LASTEXITCODE) { throw "创建临时备库失败，详见 $work/backup.log" }
        Invoke-DrillPostgres start -Replica
        $env:HUB_IT_STANDBY_PORT = $replicaPort
        $env:HUB_IT_PG_URL = "jdbc:postgresql://127.0.0.1:$port,127.0.0.1:$replicaPort/postgres?targetServerType=primary&hostRecheckSeconds=1&connectTimeout=1"
    }
    $restarted = $false
    $stopped = $false
    $outage = $null
    $ready = $null
    $rejections = $null
    $recovered = $null
    $elapsed = $null
    $closed = $null
    $case = 'recoversQuotaAfterDatabaseDisconnect'
    $class = 'com.hub.controlplane.database.GovernanceHttpIT'
    $arguments = @('-B', '-Pisolated-build,database-it', "-Disolated-build.directory=$work/build",
        '-pl', 'hub-control-plane', '-am', 'test-compile', 'failsafe:integration-test', 'failsafe:verify',
        "-Dit.test=GovernanceHttpIT#$case", '-Dfailsafe.failIfNoSpecifiedTests=false')
    # 由已提交结算的测试发出信号，测试端用实例启动时间确认重启完成。
    mvn @arguments 2>&1 | ForEach-Object {
        $line = [string]$_
        if ($line -ceq 'CONTROL_RESTART_READY') {
            if ($NetworkCut) { throw '应用断链演练禁止停库' }
            if ($restarted -or $stopped) { throw '收到重复的重启请求' }
            if ($OutageSeconds) {
                if ($PromoteStandby) { $replayed = Wait-DrillReplica }
                & "$pg/pg_ctl.exe" -D $db -m fast -w stop *> "$work/outage-stop.log"
                if ($LASTEXITCODE) { throw "停止本轮实例失败，详见 $work/outage-stop.log" }
                $stopped = $true
            } else {
                Invoke-DrillPostgres restart
                $restarted = $true
            }
        }
        if ($line -ceq 'CONTROL_OUTAGE_FINISHED') {
            if ($NetworkCut) { throw '应用断链演练禁止重启数据库' }
            if (!$stopped -or $restarted) { throw '数据库停机与启动信号顺序无效' }
            if ($PromoteStandby) {
                if (!$replayed -or (Test-Path -LiteralPath "$db/postmaster.pid") -or
                    (Read-DrillPostgres $replicaPort 'SELECT pg_is_in_recovery()') -cne 't') {
                    throw '未确认旧主已停且备库处于恢复状态，拒绝提升'
                }
                & "$pg/pg_ctl.exe" -D $standby -w promote *> "$work/promote.log"
                if ($LASTEXITCODE -or (Read-DrillPostgres $replicaPort 'SELECT pg_is_in_recovery()') -cne 'f') {
                    throw '临时备库未成功提升'
                }
            } else {
                Invoke-DrillPostgres start
            }
            $restarted = $true
        }
        if ($line -cmatch '^CONTROL_NETWORK_CLOSED (\d+)$') { $closed = [int]$Matches[1] }
        if ($line -cmatch '^CONTROL_OUTAGE (\{.*\})$') { $outage = $Matches[1] | ConvertFrom-Json }
        if ($line -cmatch '^CONTROL_READY_MS (\d+)$') { $ready = [long]$Matches[1] }
        if ($line -cmatch '^CONTROL_READY_REJECTIONS (\d+)$') { $rejections = [long]$Matches[1] }
        if ($line -cmatch '^CONTROL_OUTAGE_RECOVERED_MS (\d+)$') { $recovered = [long]$Matches[1] }
        if ($line -cmatch '^CONTROL_RESTART_OBSERVED_MS (\d+)$') { $elapsed = [long]$Matches[1] }
        $line
    } | Set-Content -LiteralPath "$work/maven.log" -Encoding utf8
    if ($LASTEXITCODE -or (!$NetworkCut -and !$restarted) -or !$elapsed) { throw "恢复演练失败，详见 $work/maven.log" }

    $xml = Join-Path $work "build/hub-control-plane/failsafe-reports/TEST-$class.xml"
    $suite = ([xml](Get-Content -LiteralPath $xml -Raw)).testsuite
    $cases = $suite.SelectNodes("testcase[@name='$case' and @classname='$class']")
    if ($suite.name -cne $class -or $cases.Count -ne 1 -or
        $cases[0].SelectSingleNode('*[not(self::system-out or self::system-err or self::properties)]')) {
        throw '缺少本轮重启后一次通过的真实结算用例'
    }
    $summary = [ordered]@{
        Scope = 'isolated-postgres-fast-restart'
        FinishedUtc = [datetime]::UtcNow.ToString('o')
        RestartObservedMs = $elapsed
        ReplayAfterRestart = 'PASS'
        ReportSha256 = (Get-FileHash -LiteralPath $xml -Algorithm SHA256).Hash
    }
    if ($OutageSeconds) {
        if ((!$NetworkCut -and !$stopped) -or !$outage -or $outage.observedMs -lt $OutageSeconds * 1000 -or
            $outage.read503 -lt 2 -or $outage.read503 -ne $outage.write503 -or
            !$outage.validationTimeoutMs -or $outage.validationTimeoutMs -ge $outage.acquireTimeoutMs -or
            $null -eq $rejections -or !$ready -or $ready -lt $elapsed -or $ready -gt 45000 -or
            !$outage.maxPairMs -or !$recovered -or $recovered -lt $ready) {
            throw '停库时长、拒绝读写或恢复证据不完整'
        }
        $summary.Scope = 'isolated-postgres-sustained-outage'
        $summary.Outage = [ordered]@{
            MinimumSeconds = $OutageSeconds
            ObservedMs = $outage.observedMs
            AcquireTimeoutMs = $outage.acquireTimeoutMs
            ValidationTimeoutMs = $outage.validationTimeoutMs
            Read503 = $outage.read503
            Write503 = $outage.write503
            MaxPairMs = $outage.maxPairMs
            ReadyMs = $ready
            Readiness503AfterDatabaseUp = $rejections
            ReconciledMs = $recovered
        }
    }
    if ($NetworkCut) {
        if (!$closed -or $restarted -or $stopped) { throw '缺少独立断链证据' }
        if ($cases[0].SelectSingleNode('system-out').InnerText -cnotmatch '(?m)^CONTROL_ALERT_ROUNDTRIP_OK\r?$') {
            throw '未验证失联、重复采样和恢复通知'
        }
        $summary.Scope = 'isolated-postgres-network-cut'
        $summary.LoopbackAlerts = 'PASS'
        $summary.ClosedConnections = $closed
        $summary.Remove('RestartObservedMs')
        $summary.Remove('ReplayAfterRestart')
        $summary.ReplayAfterReconnect = 'PASS'
    }
    if ($PromoteStandby) {
        if (!$replayed -or $cases[0].SelectSingleNode('system-out').InnerText -cnotmatch '(?m)^CONTROL_STANDBY_WRITABLE\r?$') {
            throw '控制面未确认切至新主库'
        }
        $summary.Scope = 'isolated-postgres-standby-promotion'
        $summary.ReplayedThrough = $replayed
        $summary.PoolOnPromotedServer = $true
    }
    $summary | ConvertTo-Json | Set-Content -LiteralPath "$work/summary.json" -Encoding utf8
    Write-Output "$work/summary.json"
} finally {
    try {
        $failed = @()
        foreach ($name in 'standby','db') {
            $data = Join-Path $work $name
            if (!(Test-Path -LiteralPath $data)) { continue }
            if ((Resolve-Path -LiteralPath $data).Path -ne (Join-Path $root "target/control-restart-$run/$name")) {
                $failed += $name
                continue
            }
            if (Test-Path -LiteralPath "$data/postmaster.pid") {
                & "$pg/pg_ctl.exe" -D $data -m fast -w stop *> "$work/stop-$name.log"
                if ($LASTEXITCODE) { $failed += $name; continue }
            }
            if (!(Test-Path -LiteralPath "$data/postmaster.pid")) {
                Remove-Item -LiteralPath $data -Recurse -Force
            } else { $failed += $name }
        }
        if ($failed.Count) { throw "临时实例未回收，请检查 $work" }
    } finally {
        foreach ($key in $previous.Keys) {
            if ($null -eq $previous[$key]) {
                Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue
            } else {
                [Environment]::SetEnvironmentVariable($key, $previous[$key])
            }
        }
        Pop-Location
    }
}
