#requires -Version 7.4
<#
.SYNOPSIS
使用专用 PostgreSQL 测试库验证配额锁竞争、八用户混合读写及结算断连恢复。
.DESCRIPTION
需要 HUB_IT_PG_URL、HUB_IT_PG_USERNAME、HUB_IT_PG_PASSWORD。每次仅创建并回收随机测试 Schema。
DurationSeconds 是每个混合阶段的时长。受控阻塞、抢占及单笔事务主动断开自身连接均不计入两个阶段。
指定 StaircasePoolSize 时仅运行 8、16、24、32 用户同项目阶梯压测，预热 3 秒单独核账。
#>
[CmdletBinding()]
param(
    [ValidateRange(1,300)][int]$DurationSeconds = 60,
    [ValidateRange(2,32)][int]$StaircasePoolSize
)

$ErrorActionPreference = 'Stop'
foreach ($name in 'HUB_IT_PG_URL','HUB_IT_PG_USERNAME','HUB_IT_PG_PASSWORD') {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "缺少专用测试库参数 $name"
    }
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$run = Join-Path $root ("target/control-contention-" + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $run
$previous = $env:HUB_IT_MIXED_SECONDS
$previousPool = $env:HUB_IT_STAIR_POOL
$started = [datetime]::UtcNow
Push-Location $root
try {
    $env:HUB_IT_MIXED_SECONDS = $DurationSeconds
    $cases = 'GovernanceHttpIT#distinguishesProjectLockFromPoolQueue+measuresMixedQuotaTraffic' +
        '+serializesReservationsButAllowsTokenSettlement+recoversQuotaAfterDatabaseDisconnect'
    if ($StaircasePoolSize) {
        $env:HUB_IT_STAIR_POOL = $StaircasePoolSize
        $cases = 'GovernanceHttpIT#measuresMixedQuotaTraffic'
    } else {
        Remove-Item -LiteralPath Env:HUB_IT_STAIR_POOL -ErrorAction SilentlyContinue
    }
    $arguments = @('-B', '-Pisolated-build,database-it', "-Disolated-build.directory=$run/build",
        '-pl', 'hub-control-plane', '-am', 'test-compile', 'failsafe:integration-test', 'failsafe:verify',
        "-Dit.test=$cases", '-Dfailsafe.failIfNoSpecifiedTests=false')
    mvn @arguments *> "$run/maven.log"
    if ($LASTEXITCODE) { throw "控制面混合压测失败，详见 $run/maven.log" }

    . (Join-Path $PSScriptRoot 'ReleaseEvidence.ps1')
    $summary = Read-ControlContentionEvidence -Root "$run/build" -Since $started -DurationSeconds $DurationSeconds -StaircasePoolSize $StaircasePoolSize
    $summary.StartedUtc = $started.ToString('o')
    $summary | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath "$run/summary.json" -Encoding utf8
    Write-Output "$run/summary.json"
} finally {
    if ($null -eq $previousPool) {
        Remove-Item -LiteralPath Env:HUB_IT_STAIR_POOL -ErrorAction SilentlyContinue
    } else {
        $env:HUB_IT_STAIR_POOL = $previousPool
    }
    if ($null -eq $previous) {
        Remove-Item -LiteralPath Env:HUB_IT_MIXED_SECONDS -ErrorAction SilentlyContinue
    } else {
        $env:HUB_IT_MIXED_SECONDS = $previous
    }
    Pop-Location
}
