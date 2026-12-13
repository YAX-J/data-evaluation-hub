<#
.SYNOPSIS
在临时 PostgreSQL 集群、两个随机本机版本桶及两个独立 ClickHouse Local 目录演练联合恢复。
.DESCRIPTION
仅接收本机工具路径。预先设置 HUB_S3_ENDPOINT、HUB_S3_ACCESS_KEY、HUB_S3_SECRET_KEY。
不使用已配置的业务数据库、对象桶或 ClickHouse 服务。请在独立 PowerShell 7 进程执行。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$PostgresBin,
    [Parameter(Mandatory)][string]$ClickHouseWsl
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$pg = (Resolve-Path -LiteralPath $PostgresBin).Path
if ($env:HUB_S3_ENDPOINT -notmatch '^https?://(127\.0\.0\.1|localhost)(:\d+)?/?$' -or
    -not $env:HUB_S3_ACCESS_KEY -or -not $env:HUB_S3_SECRET_KEY) {
    throw '需要本机 S3 端点及临时桶读写、版本管理与清理权限。'
}
if (-not $ClickHouseWsl.StartsWith('/')) { throw '请提供 WSL 内 ClickHouse 可执行文件绝对路径。' }
foreach ($tool in 'initdb', 'pg_ctl', 'pg_dump', 'pg_restore', 'createdb') {
    if (-not (Test-Path -LiteralPath "$pg/$tool.exe" -PathType Leaf)) { throw "缺少 PostgreSQL 工具 $tool" }
}
$null = Get-Command mvn, wsl.exe
$run = [guid]::NewGuid().ToString('N')
$report = Join-Path $root "target/recovery-$run.json"
$work = (New-Item -ItemType Directory -Path (Join-Path $root "target/dr-$run")).FullName
$started = $false
$previous = @{}
# 避免 libpq 从当前终端继承业务服务名、地址和连接选项。
foreach ($name in 'PGHOSTADDR','PGSERVICE','PGOPTIONS','PGSSLMODE','PGPASSWORD','PGPORT',
        'HUB_DR_PG_BIN','HUB_DR_WORK','HUB_DR_CLICKHOUSE','HUB_DR_REPORT') {
    $previous[$name] = [Environment]::GetEnvironmentVariable($name)
    # libpq 将空字符串当作服务名，必须删除变量本身。
    Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
}
Push-Location $root
try {
    $env:HUB_DR_PG_BIN = $pg
    $env:HUB_DR_WORK = $work
    $env:HUB_DR_CLICKHOUSE = $ClickHouseWsl
    $env:HUB_DR_REPORT = $report
    $env:PGPASSWORD = [guid]::NewGuid().ToString('N')
    $env:PGSSLMODE = 'disable'
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { $env:PGPORT = $listener.LocalEndpoint.Port } finally { $listener.Stop() }
    $pw = Join-Path $work 'init.pw'
    try {
        Set-Content -LiteralPath $pw -Value $env:PGPASSWORD -Encoding ascii
        & "$pg/initdb.exe" -D "$work/db" -U dr_admin -A scram-sha-256 --encoding=UTF8 --locale=C "--pwfile=$pw" > "$work/init.log"
        if ($LASTEXITCODE) { throw '初始化隔离 PostgreSQL 失败。' }
    } finally {
        if (Test-Path -LiteralPath $pw) { Clear-Content -LiteralPath $pw }
    }
    # 仅等待 pg_ctl 退出。若 postgres 继承调用者重定向的输出管道，脚本会一直等待管道关闭。
    $arguments = @('-D', ('"{0}/db"' -f $work), '-o', ('"-p {0} -h 127.0.0.1"' -f $env:PGPORT),
        '-l', ('"{0}/pg.log"' -f $work), '-w', 'start')
    $launcher = Start-Process -FilePath "$pg/pg_ctl.exe" -ArgumentList $arguments -WindowStyle Hidden -PassThru
    $launcher.WaitForExit()
    if ($launcher.ExitCode) { throw '启动隔离 PostgreSQL 失败。' }
    $started = $true
    mvn -B -Pisolated-build "-Disolated-build.directory=$work/build" -pl hub-control-plane -am test '-Dtest=JointRecoveryDrill' '-Dsurefire.failIfNoSpecifiedTests=false'
    if ($LASTEXITCODE -or -not (Test-Path -LiteralPath $report -PathType Leaf)) {
        throw '联合恢复失败或未生成本轮报告。'
    }
} finally {
    try {
        if ($started -and (Test-Path -LiteralPath "$work/db/postmaster.pid")) {
            & "$pg/pg_ctl.exe" -D "$work/db" -m fast -w stop
            if ($LASTEXITCODE) { throw "未能停止本次临时数据库，请检查 $work" }
        }
        # 只清理本次成功新建且已停机的演练目录，保留外部报告。
        if ((Split-Path $work -Parent) -eq (Join-Path $root 'target') -and
            (Split-Path $work -Leaf) -eq "dr-$run" -and
            -not (Test-Path -LiteralPath "$work/db/postmaster.pid")) {
            Remove-Item -LiteralPath $work -Recurse -Force
        }
    } finally {
        foreach ($name in $previous.Keys) {
            if ($null -eq $previous[$name]) {
                Remove-Item -LiteralPath "Env:$name" -ErrorAction SilentlyContinue
            } else {
                [Environment]::SetEnvironmentVariable($name, $previous[$name])
            }
        }
        Pop-Location
    }
}
Write-Output "恢复核对结果 $report"
Get-Content -LiteralPath $report -Raw
