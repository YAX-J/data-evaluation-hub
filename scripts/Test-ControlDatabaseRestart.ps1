#requires -Version 7.4
<#
.SYNOPSIS
在专用本机 PostgreSQL 实例中验证断连回滚、恢复结算和数据库重启后的同会话重放。
.DESCRIPTION
仅接受 PostgreSQL 工具目录，临时集群和凭据由本脚本创建，不重启现有数据库。
#>
[CmdletBinding()]
param([Parameter(Mandatory)][string]$PostgresBin)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$pg = (Resolve-Path -LiteralPath $PostgresBin).Path
$null = Get-Command mvn, "$pg/initdb.exe", "$pg/pg_ctl.exe"
$run = [guid]::NewGuid().ToString('N')
$work = (New-Item -ItemType Directory -Path "$root/target/control-restart-$run").FullName
$db = Join-Path $work 'db'
$previous = @{}
foreach ($key in 'HUB_IT_PG_URL','HUB_IT_PG_USERNAME','HUB_IT_PG_PASSWORD','HUB_IT_WAIT_FOR_PG_RESTART') {
    $previous[$key] = [Environment]::GetEnvironmentVariable($key)
}

# 隐藏启动窗口并显式写日志，避免后台服务器占用 Maven 输出管道。
function Invoke-DrillPostgres {
    param([ValidateSet('start','restart')][string]$Action)

    $options = @('-D', ('"{0}"' -f $db), '-l', ('"{0}/pg.log"' -f $work),
        '-o', ('"-p {0} -h 127.0.0.1"' -f $port), '-m', 'fast', '-w', $Action)
    $launcher = Start-Process -FilePath "$pg/pg_ctl.exe" -ArgumentList $options -WindowStyle Hidden -PassThru
    $launcher.WaitForExit()
    if ($launcher.ExitCode) { throw "临时 PostgreSQL $Action 失败，详见 $work/pg.log" }
}

Push-Location $root
try {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { $port = $listener.LocalEndpoint.Port } finally { $listener.Stop() }
    $env:HUB_IT_PG_URL = "jdbc:postgresql://127.0.0.1:$port/postgres"
    $env:HUB_IT_PG_USERNAME = 'restart_admin'
    $env:HUB_IT_PG_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:HUB_IT_WAIT_FOR_PG_RESTART = 'true'
    $pw = Join-Path $work 'init.pw'
    try {
        Set-Content -LiteralPath $pw -Value $env:HUB_IT_PG_PASSWORD -Encoding ascii
        & "$pg/initdb.exe" -D $db -U restart_admin -A scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$pw" *> "$work/init.log"
        if ($LASTEXITCODE) { throw "创建临时实例失败，详见 $work/init.log" }
    } finally {
        if (Test-Path -LiteralPath $pw) { Clear-Content -LiteralPath $pw }
    }
    Invoke-DrillPostgres start
    $restarted = $false
    $elapsed = $null
    $case = 'recoversQuotaAfterDatabaseDisconnect'
    $class = 'com.hub.controlplane.database.GovernanceHttpIT'
    $arguments = @('-B', '-Pisolated-build,database-it', "-Disolated-build.directory=$work/build",
        '-pl', 'hub-control-plane', '-am', 'test-compile', 'failsafe:integration-test', 'failsafe:verify',
        "-Dit.test=GovernanceHttpIT#$case", '-Dfailsafe.failIfNoSpecifiedTests=false')
    # 由已提交结算的测试发出信号，测试端用实例启动时间确认重启完成。
    mvn @arguments 2>&1 | ForEach-Object {
        $line = [string]$_
        if ($line -ceq 'CONTROL_RESTART_READY') {
            if ($restarted) { throw '收到重复的重启请求' }
            Invoke-DrillPostgres restart
            $restarted = $true
        }
        if ($line -cmatch '^CONTROL_RESTART_OBSERVED_MS (\d+)$') { $elapsed = [long]$Matches[1] }
        $line
    } | Set-Content -LiteralPath "$work/maven.log" -Encoding utf8
    if ($LASTEXITCODE -or !$restarted -or !$elapsed) { throw "重启演练失败，详见 $work/maven.log" }

    $xml = Join-Path $work "build/hub-control-plane/failsafe-reports/TEST-$class.xml"
    $suite = ([xml](Get-Content -LiteralPath $xml -Raw)).testsuite
    $cases = $suite.SelectNodes("testcase[@name='$case' and @classname='$class']")
    if ($suite.name -cne $class -or $cases.Count -ne 1 -or
        $cases[0].SelectSingleNode('*[not(self::system-out or self::system-err or self::properties)]')) {
        throw '缺少本轮重启后一次通过的真实结算用例'
    }
    [ordered]@{
        Scope = 'isolated-postgres-fast-restart'
        FinishedUtc = [datetime]::UtcNow.ToString('o')
        RestartObservedMs = $elapsed
        ReplayAfterRestart = 'PASS'
        ReportSha256 = (Get-FileHash -LiteralPath $xml -Algorithm SHA256).Hash
    } | ConvertTo-Json | Set-Content -LiteralPath "$work/summary.json" -Encoding utf8
    Write-Output "$work/summary.json"
} finally {
    try {
        if (Test-Path -LiteralPath "$db/postmaster.pid") {
            & "$pg/pg_ctl.exe" -D $db -m fast -w stop *> "$work/stop.log"
            if ($LASTEXITCODE) { throw "停止临时实例失败，请检查 $work/stop.log" }
        }
        # 只回收刚创建、位于仓库本轮目录且已停机的数据库，保留报告和日志。
        if ((Test-Path -LiteralPath $db) -and
            (Resolve-Path -LiteralPath $db).Path -eq (Join-Path $root "target/control-restart-$run/db") -and
            !(Test-Path -LiteralPath "$db/postmaster.pid")) {
            Remove-Item -LiteralPath $db -Recurse -Force
        }
    } finally {
        foreach ($key in $previous.Keys) {
            [Environment]::SetEnvironmentVariable($key, $previous[$key])
        }
        Pop-Location
    }
}
