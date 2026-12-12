<#
.SYNOPSIS
按 R7 要求执行一键回归：构建护栏、依赖边界、后端集成测试、ClickHouse 基准与前端检查。
.DESCRIPTION
逐项执行并在结尾汇总「通过 / 失败 / 跳过」。缺少环境变量的集成步骤会被明确跳过而不是假装通过：
- database-it 需要 HUB_IT_PG_URL、HUB_IT_PG_USERNAME、HUB_IT_PG_PASSWORD（专用测试库）。
- dataset-it 额外需要 HUB_IT_S3_ENDPOINT、HUB_IT_S3_ACCESS_KEY、HUB_IT_S3_SECRET_KEY。
- middleware-it 需要 HUB_IT_CONTROL_URL 等已运行服务地址与中间件参数。
- 百万行基准需要 HUB_IT_CLICKHOUSE_LOCAL 与 HUB_IT_BENCHMARK=1。
- 前端检查需要 hub-web/node_modules（先执行 npm ci），E2E 需要 E2E_BASE_URL 等变量。
.PARAMETER IncludeFrontend
是否包含 hub-web 的格式、契约、类型、单测与构建检查，默认包含。
.PARAMETER IncludeEndToEnd
显式启用 Playwright E2E，缺少环境变量时标记跳过。
.PARAMETER Strict
已选步骤或其 Maven 测试被跳过时汇总后返回非零退出码。
.PARAMETER SkipDocker
显式排除 Compose 和 Docker 沙箱验收。
.EXAMPLE
pwsh -NoProfile -File scripts/Verify-All.ps1
#>
[CmdletBinding()]
param(
    [switch]$IncludeFrontend = $true,
    [switch]$IncludeEndToEnd,
    [switch]$Strict,
    [switch]$SkipDocker
)

$ErrorActionPreference = 'Continue'
$repositoryRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$results = [System.Collections.Generic.List[object]]::new()
$integrationGoals = @('test-compile', 'failsafe:integration-test', 'failsafe:verify')

function Invoke-Step {
    param(
        [string]$Name,
        [scriptblock]$Action,
        [string[]]$Requires = @(),
        [string]$TestReports
    )

    $missing = @($Requires | Where-Object { [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_)) })
    if ($missing.Count -gt 0) {
        $results.Add([pscustomobject]@{ Name = $Name; Result = 'SKIP'; Detail = "缺少环境变量：$($missing -join ', ')" })
        Write-Host ("[跳过] {0}：缺少 {1}" -f $Name, ($missing -join ', ')) -ForegroundColor Yellow

        return
    }

    Write-Host ("[执行] {0}" -f $Name) -ForegroundColor Cyan
    $started = Get-Date
    $global:LASTEXITCODE = 0
    try {
        & $Action
        if ($LASTEXITCODE -ne 0 -and $null -ne $LASTEXITCODE) {
            throw "命令退出码 $LASTEXITCODE"
        }
        $seconds = [int]((Get-Date) - $started).TotalSeconds
        if ($Strict -and $TestReports) {
            $root = Join-Path $repositoryRoot 'target/isolated-build'
            $reports = @(Get-ChildItem "$root/*/$TestReports/TEST-*.xml" -ErrorAction SilentlyContinue |
                Where-Object { $_.LastWriteTimeUtc -ge $started.ToUniversalTime() })
            if ($reports.Count -eq 0) {
                throw '没有本步骤产生的测试报告'
            }
            $skippedTests = foreach ($report in $reports) {
                $suite = ([xml](Get-Content -LiteralPath $report.FullName -Raw)).testsuite
                if ([int]$suite.skipped -gt 0) {
                    "$($suite.name) ($($suite.skipped))"
                }
            }
            if ($skippedTests) {
                $detail = $skippedTests -join ', '
                $results.Add([pscustomobject]@{ Name = $Name; Result = 'SKIP'; Detail = $detail })
                Write-Host ("[跳过用例] {0}：{1}" -f $Name, $detail) -ForegroundColor Yellow
                return
            }
        }
        $results.Add([pscustomobject]@{ Name = $Name; Result = 'PASS'; Detail = "$seconds 秒" })
    }
    catch {
        $seconds = [int]((Get-Date) - $started).TotalSeconds
        $results.Add([pscustomobject]@{ Name = $Name; Result = 'FAIL'; Detail = "$($_.Exception.Message)（$seconds 秒）" })
        Write-Host ("[失败] {0}：{1}" -f $Name, $_.Exception.Message) -ForegroundColor Red
    }
}

# 1. 构建、单元测试与工程护栏（Spotless、Checkstyle、JaCoCo 均在 verify 阶段执行）。
Invoke-Step -Name '后端构建与单测 + 格式/风格护栏' -Action {
    mvn -B -Pisolated-build clean verify
} -Requires @('JAVA_HOME') -TestReports 'surefire-reports'

# 2. SDK 依赖边界：不得依赖任何可部署业务服务。
Invoke-Step -Name 'hub-sdk 依赖边界' -Action {
    $tree = mvn -B -Pisolated-build -pl hub-sdk dependency:tree 2>&1 | Out-String
    $forbidden = @('hub-control-plane', 'hub-pipeline', 'hub-eval-engine') | Where-Object { $tree -match $_ }
    if ($forbidden) {
        throw "SDK 依赖了业务服务实现：$($forbidden -join ', ')"
    }
}

# 3. 真实 PostgreSQL/HTTP 集成测试（需要专用测试库）。
Invoke-Step -Name 'database-it 集成测试' -Action {
    $databaseTests = '-Dit.test=*IT,!*MiddlewareIT,!*DatasetIT,!ReportQueriesBenchmarkIT,!DockerSandboxIT'
    mvn -B '-Pisolated-build,database-it' @integrationGoals $databaseTests '-Dfailsafe.failIfNoSpecifiedTests=false'
} -Requires @('HUB_IT_PG_URL', 'HUB_IT_PG_USERNAME', 'HUB_IT_PG_PASSWORD') -TestReports 'failsafe-reports'

# 4. 数据集导入验收（需要专用测试库与独立对象存储）。
Invoke-Step -Name 'dataset-it 数据集验收' -Action {
    mvn -B '-Pisolated-build,dataset-it' @integrationGoals
} -Requires @('HUB_IT_PG_URL', 'HUB_IT_PG_USERNAME', 'HUB_IT_PG_PASSWORD', 'HUB_IT_S3_ENDPOINT', 'HUB_IT_S3_ACCESS_KEY', 'HUB_IT_S3_SECRET_KEY') -TestReports 'failsafe-reports'

# 5. 已有中间件与四服务就绪验收。
Invoke-Step -Name 'middleware-it 中间件验收' -Action {
    mvn -B '-Pisolated-build,middleware-it' @integrationGoals
} -Requires @('HUB_IT_CONTROL_URL', 'HUB_IT_PIPELINE_URL', 'HUB_IT_EVAL_URL', 'HUB_IT_GATEWAY_URL') -TestReports 'failsafe-reports'

# 6. ClickHouse 百万行报告查询基准（默认 100 万行，单查询 < 1 秒）。
Invoke-Step -Name 'ClickHouse 百万行查询基准' -Action {
    $previousBenchmark = $env:HUB_IT_BENCHMARK
    try {
        $env:HUB_IT_BENCHMARK = '1'
        mvn -B '-Pisolated-build,database-it' @integrationGoals '-Dit.test=ReportQueriesBenchmarkIT' '-Dfailsafe.failIfNoSpecifiedTests=false'
    }
    finally {
        $env:HUB_IT_BENCHMARK = $previousBenchmark
    }
} -Requires @('HUB_IT_CLICKHOUSE_LOCAL') -TestReports 'failsafe-reports'

# 无 Docker 时也校验本轮制品和镜像复制路径，禁止退回各模块的历史包。
Invoke-Step -Name '四服务镜像输入校验' -Action {
    foreach ($module in 'hub-control-plane', 'hub-eval-engine', 'hub-gateway', 'hub-pipeline') {
        $folder = "target/isolated-build/$module"
        $files = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot $folder) -Filter "$module-*.jar" -File)
        $recipe = Get-Content -LiteralPath (Join-Path $repositoryRoot "$module/Dockerfile")
        if ($files.Count -ne 1 -or $recipe -notcontains "COPY $folder/$module-*.jar /app/app.jar") {
            throw "$module 镜像输入路径不匹配或制品数量不为一"
        }
        Get-FileHash -LiteralPath $files[0].FullName -Algorithm SHA256
    }
}

# 7. 容器编排与沙箱实机验证：没有 Docker 引擎时明确跳过，不能假装通过。
if ($SkipDocker) {
    Write-Host '[已排除] Docker 编排与沙箱'
}
elseif (Get-Command docker -ErrorAction SilentlyContinue) {
    Invoke-Step -Name 'Compose 编排语法校验' -Action {
        docker compose -f (Join-Path $repositoryRoot 'docker/docker-compose.yml') config --quiet
    }
    Invoke-Step -Name 'Docker 沙箱隔离实机验证' -Action {
        mvn -B '-Pisolated-build,database-it' @integrationGoals '-Dit.test=DockerSandboxIT' '-Dfailsafe.failIfNoSpecifiedTests=false'
    } -Requires @('HUB_IT_SANDBOX_IMAGE') -TestReports 'failsafe-reports'
}
else {
    $results.Add([pscustomobject]@{ Name = 'Docker 编排与沙箱'; Result = 'SKIP'; Detail = '本机没有 docker 命令' })
    Write-Host '[跳过] Docker 编排与沙箱：本机没有 docker 命令' -ForegroundColor Yellow
}

if ($IncludeFrontend) {
    Invoke-Step -Name '前端格式、契约、单测与构建' -Action {
        Push-Location (Join-Path $repositoryRoot 'hub-web')
        try {
            npm run format:check
            if ($LASTEXITCODE -ne 0) {
                throw 'format:check 失败'
            }
            npm run check
        }
        finally {
            Pop-Location
        }
    }

    if ($IncludeEndToEnd) {
        Invoke-Step -Name 'Playwright 端到端主流程' -Action {
            Push-Location (Join-Path $repositoryRoot 'hub-web')
            $report = $null
            $previousReport = $env:PLAYWRIGHT_JSON_OUTPUT_FILE
            try {
                if ($Strict) {
                    $report = [IO.Path]::GetTempFileName()
                    $env:PLAYWRIGHT_JSON_OUTPUT_FILE = $report
                    npm run test:e2e -- --reporter=list,json
                    if ($LASTEXITCODE -eq 0) {
                        $stats = (Get-Content -LiteralPath $report -Raw | ConvertFrom-Json).stats
                        if ($null -eq $stats -or $stats.expected -eq 0) {
                            throw 'Playwright 未产生成功用例'
                        }
                        if ($stats.skipped -gt 0) {
                            throw "Playwright 跳过了 $($stats.skipped) 项用例"
                        }
                    }
                }
                else {
                    npm run test:e2e
                }
            }
            finally {
                $env:PLAYWRIGHT_JSON_OUTPUT_FILE = $previousReport
                if ($report) {
                    Remove-Item -LiteralPath $report -ErrorAction SilentlyContinue
                }
                Pop-Location
            }
        } -Requires @('E2E_BASE_URL', 'E2E_USERNAME', 'E2E_PASSWORD', 'E2E_SUT_ENDPOINT')
    }
}

Write-Host ''
Write-Host '===== 回归汇总 =====' -ForegroundColor Cyan
$results | Format-Table -AutoSize | Out-String | Write-Host

$failed = @($results | Where-Object { $_.Result -eq 'FAIL' })
$skipped = @($results | Where-Object { $_.Result -eq 'SKIP' })
Write-Host ("通过 {0} 项，跳过 {1} 项，失败 {2} 项" -f ($results.Count - $failed.Count - $skipped.Count), $skipped.Count, $failed.Count)

if ($skipped.Count -gt 0) {
    Write-Host '汇总中的跳过项需要提供所列条件后复验。' -ForegroundColor Yellow
}
if ($failed.Count -gt 0) {
    exit 1
}
if ($Strict -and $skipped.Count -gt 0) {
    Write-Host '严格模式要求所有已选验收项通过。' -ForegroundColor Red
    exit 2
}
exit 0
