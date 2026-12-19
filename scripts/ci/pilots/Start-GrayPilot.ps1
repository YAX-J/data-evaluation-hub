<#
.SYNOPSIS
星笺（stellar）与 myblog 真实项目 CI 灰度启动工具：导出即插即用流水线包、注册动态基线门禁策略、执行一次观测灰度演练。
.DESCRIPTION
严格遵循密钥零入库约束：所有令牌或账号密码均通过进程环境变量（HUB_API_TOKEN 或 HUB_USERNAME/HUB_PASSWORD）注入，
绝不写入导出的流水线包或日志。
.PARAMETER Pilot
试点项目：stellar 或 myblog。
.PARAMETER Action
操作类型：
- ExportWorkflow：在指定目录生成可直接拷贝到业务仓库的 CI 灰度包（GitHub Actions + GitLab CI + hub-ci-gate.sh + 变量清单）。
- InitPolicy：向 Hub 注册星笺/myblog 动态基线门禁策略（LAST_PASSED_RELEASE + 显著性抗噪），输出 policyId。
- RunObserve：调用本机已构建的 hub-cli-0.1.0-SNAPSHOT-exec.jar，以灰度观测模式（observe）执行全量评测 + 门禁判定 + 同键幂等重放，并落盘灰度日报。
.PARAMETER OutputDir
ExportWorkflow 或 RunObserve 的输出目录，默认 target/ci-pilot/<Pilot>。
.PARAMETER Gateway
Hub 网关地址（InitPolicy / RunObserve 必填，默认取 HUB_ENDPOINT；远程强制 HTTPS，仅回环允许 HTTP）。
.PARAMETER ProjectId
Hub 项目 UUID（默认取 HUB_PROJECT_ID）。
.PARAMETER SuiteId
已发布的评测套件 UUID（InitPolicy / RunObserve 必填，默认取 HUB_SUITE_ID）。
.PARAMETER SutId
被测对象 UUID（RunObserve 必填，默认取 HUB_SUT_ID）。
.PARAMETER PolicyId
门禁策略 UUID（RunObserve 必填，默认取 HUB_GATE_POLICY_ID）。
.PARAMETER CommitSha
40 或 64 位小写十六进制完整提交号（RunObserve 必填，默认取 CI_COMMIT_SHA）。
.PARAMETER TokenBudget
单次评测 Token 预算，默认取各试点推荐值（stellar: 20000，myblog: 10000）。
.PARAMETER IdempotencyKey
跨重试幂等基键（可选，默认基于 pilot + commitSha 生成）。
.PARAMETER CliJar
hub-cli 可执行 JAR 路径，默认自动查找 target/isolated-build/hub-cli/hub-cli-0.1.0-SNAPSHOT-exec.jar。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('stellar', 'myblog')]
    [string]$Pilot,

    [Parameter(Mandatory)]
    [ValidateSet('ExportWorkflow', 'InitPolicy', 'RunObserve')]
    [string]$Action,

    [string]$OutputDir,
    [string]$Gateway = $env:HUB_ENDPOINT,
    [string]$ProjectId = $env:HUB_PROJECT_ID,
    [string]$SuiteId = $env:HUB_SUITE_ID,
    [string]$SutId = $env:HUB_SUT_ID,
    [string]$PolicyId = $env:HUB_GATE_POLICY_ID,
    [string]$CommitSha = $env:CI_COMMIT_SHA,
    [int]$TokenBudget = 0,
    [string]$IdempotencyKey,
    [string]$CliJar
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
$pilotConfig = @{
    stellar = @{
        DisplayName = '星笺（stellar-ink）'
        RepoName = 'stellar-ink'
        TokenId = 'ci-stellar-pilot'
        DefaultBudget = 20000
        PolicyFile = Join-Path $PSScriptRoot 'stellar-gray-policy.json'
    }
    myblog = @{
        DisplayName = 'myblog'
        RepoName = 'myblog'
        TokenId = 'ci-myblog-pilot'
        DefaultBudget = 10000
        PolicyFile = Join-Path $PSScriptRoot 'myblog-gray-policy.json'
    }
}[$Pilot]

if ($TokenBudget -le 0) {
    $TokenBudget = $pilotConfig.DefaultBudget
}
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $repoRoot "target/ci-pilot/$Pilot"
}

function Assert-SafeGateway {
    param([string]$Url)
    if ([string]::IsNullOrWhiteSpace($Url)) {
        throw '缺少 Hub 网关地址，请传入 -Gateway 或设置 HUB_ENDPOINT'
    }
    $uri = [Uri]$Url
    $isLoopback = $uri.IsLoopback -or $uri.Host -in @('localhost', '127.0.0.1', '::1')
    if ($uri.Scheme -ne 'https' -and !($uri.Scheme -eq 'http' -and $isLoopback)) {
        throw "远程 Hub 网关必须使用 https://，当前为: $Url"
    }
    return $Url.TrimEnd('/')
}

function Resolve-CliJar {
    param([string]$Provided)
    $candidates = @()
    if (![string]::IsNullOrWhiteSpace($Provided)) { $candidates += $Provided }
    $candidates += (Join-Path $repoRoot 'target/isolated-build/hub-cli/hub-cli-0.1.0-SNAPSHOT-exec.jar')
    $candidates += (Join-Path $repoRoot 'hub-sdk/hub-cli/target/hub-cli-0.1.0-SNAPSHOT-exec.jar')
    foreach ($c in $candidates) {
        if (Test-Path -LiteralPath $c) { return (Resolve-Path -LiteralPath $c).Path }
    }
    throw '未找到 hub-cli-0.1.0-SNAPSHOT-exec.jar，请先执行 mvn -B -Pisolated-build -pl hub-sdk/hub-cli -am package'
}

function Resolve-JavaBin {
    if (![string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $candidate = Join-Path $env:JAVA_HOME 'bin/java.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
        $candidateUnix = Join-Path $env:JAVA_HOME 'bin/java'
        if (Test-Path -LiteralPath $candidateUnix) { return $candidateUnix }
    }
    return 'java'
}

if ($Action -eq 'ExportWorkflow') {
    $bundleRoot = Join-Path $OutputDir 'bundle'
    $ghDir = Join-Path $bundleRoot '.github/workflows'
    $ciDir = Join-Path $bundleRoot 'scripts/ci'
    New-Item -ItemType Directory -Path $ghDir, $ciDir -Force | Out-Null

    Copy-Item -LiteralPath (Join-Path $repoRoot 'scripts/ci/hub-ci-gate.sh') -Destination (Join-Path $ciDir 'hub-ci-gate.sh') -Force

    $ghTemplate = Get-Content -LiteralPath (Join-Path $repoRoot 'scripts/ci/github-actions-hub-gate.yml') -Raw -Encoding utf8
    $ghCustomized = $ghTemplate.Replace('Hub Quality Gate (Gray Pilot)', "Hub Quality Gate - $($pilotConfig.DisplayName) (Gray Pilot)")
    $ghCustomized = $ghCustomized.Replace("|| '10000'", "|| '$TokenBudget'")
    [System.IO.File]::WriteAllText((Join-Path $ghDir 'hub-quality-gate.yml'), $ghCustomized.Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))

    $glTemplate = Get-Content -LiteralPath (Join-Path $repoRoot 'scripts/ci/gitlab-ci-hub-gate.yml') -Raw -Encoding utf8
    $glCustomized = $glTemplate.Replace('HUB_TOKEN_BUDGET: "10000"', "HUB_TOKEN_BUDGET: `"$TokenBudget`"")
    [System.IO.File]::WriteAllText((Join-Path $bundleRoot '.gitlab-ci.hub-gate.yml'), $glCustomized.Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))

    Copy-Item -LiteralPath $pilotConfig.PolicyFile -Destination (Join-Path $ciDir "$Pilot-gray-policy.json") -Force

    $cliSha = ''
    try {
        $jar = Resolve-CliJar -Provided $CliJar
        $cliSha = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash
    } catch {
        $cliSha = '<构建 hub-cli 后填入 SHA-256>'
    }

    $readme = @"
# $($pilotConfig.DisplayName) CI 灰度接入包（v0.1.0）

将本目录中的 `.github/workflows/hub-quality-gate.yml`（或 `.gitlab-ci.hub-gate.yml`）与 `scripts/ci/hub-ci-gate.sh` 复制到 `$($pilotConfig.RepoName)` 仓库根目录。

## 需在 CI 平台配置的变量（灰度观测期默认 HUB_GATE_MODE=observe）

- `HUB_ENDPOINT`: 目标 Hub 网关地址（远程强制 `https://`）
- `HUB_PROJECT_ID`: $($pilotConfig.DisplayName) 项目 UUID
- `HUB_SUITE_ID`: 已发布的评测套件 UUID
- `HUB_SUT_ID`: 候选被测对象 UUID（版本字段须与 `CI_COMMIT_SHA` 一致）
- `HUB_GATE_POLICY_ID`: 运行 `Start-GrayPilot.ps1 -Pilot $Pilot -Action InitPolicy` 返回的策略 ID
- `HUB_TOKEN_BUDGET`: `$TokenBudget`
- `HUB_GATE_MODE`: `observe`（连续 1～2 周稳定后改为 `enforce`）
- `HUB_CLI_DOWNLOAD_URL`: 内网制品库 `hub-cli-0.1.0-SNAPSHOT-exec.jar` 地址
- `HUB_CLI_SHA256`: `$cliSha`
- `HUB_API_TOKEN`（Secret / Masked）：使用 `scripts/ci/New-HubCiToken.ps1 -TokenId $($pilotConfig.TokenId) -SubjectId <CI账号UUID>` 生成
"@
    [System.IO.File]::WriteAllText((Join-Path $bundleRoot 'README-GRAY-PILOT.md'), $readme.Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))

    [ordered]@{
        pilot = $Pilot
        action = $Action
        bundleDir = $bundleRoot
        tokenId = $pilotConfig.TokenId
        defaultBudget = $TokenBudget
        cliSha256 = $cliSha
    } | ConvertTo-Json -Depth 4
    return
}

if ($Action -eq 'InitPolicy') {
    $base = Assert-SafeGateway -Url $Gateway
    if ([string]::IsNullOrWhiteSpace($ProjectId)) { throw '缺少 -ProjectId 或 HUB_PROJECT_ID' }
    if ([string]::IsNullOrWhiteSpace($SuiteId)) { throw '缺少 -SuiteId 或 HUB_SUITE_ID' }
    if ([string]::IsNullOrWhiteSpace($env:HUB_API_TOKEN)) { throw 'InitPolicy 需要通过环境变量 HUB_API_TOKEN 注入最小权限 CI 令牌' }

    $session = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
    try {
        Invoke-WebRequest -Uri "$base/api/v1/auth/me" -Method Get -WebSession $session -MaximumRedirection 0 -ErrorAction Stop | Out-Null
    } catch {
        # 401 时仍需保留初始化的 XSRF-TOKEN Cookie
    }
    $csrfCookie = $session.Cookies.GetCookies([Uri]$base) | Where-Object { $_.Name -eq 'XSRF-TOKEN' } | Select-Object -First 1
    if (!$csrfCookie) { throw '未能从 /api/v1/auth/me 获取 XSRF-TOKEN' }

    Invoke-WebRequest -Uri "$base/api/v1/auth/token/session" -Method Post -WebSession $session -MaximumRedirection 0 `
        -Headers @{ Authorization = "Bearer $($env:HUB_API_TOKEN)"; 'X-XSRF-TOKEN' = $csrfCookie.Value } | Out-Null

    $csrfAfter = $session.Cookies.GetCookies([Uri]$base) | Where-Object { $_.Name -eq 'XSRF-TOKEN' } | Select-Object -First 1
    $policyObj = Get-Content -LiteralPath $pilotConfig.PolicyFile -Raw -Encoding utf8 | ConvertFrom-Json
    $policyObj.suiteId = $SuiteId
    $payload = $policyObj | ConvertTo-Json -Depth 8

    $resp = Invoke-RestMethod -Uri "$base/api/v1/projects/$ProjectId/gates" -Method Post -WebSession $session -MaximumRedirection 0 `
        -ContentType 'application/json; charset=utf-8' `
        -Headers @{ 'X-XSRF-TOKEN' = $csrfAfter.Value } `
        -Body $payload

    [ordered]@{
        pilot = $Pilot
        action = $Action
        projectId = $ProjectId
        suiteId = $SuiteId
        policyId = $resp.id
        baselineMode = $policyObj.baselineMode
        baselineMissingBehavior = $policyObj.baselineMissingBehavior
    } | ConvertTo-Json -Depth 4
    return
}

if ($Action -eq 'RunObserve') {
    $base = Assert-SafeGateway -Url $Gateway
    if ([string]::IsNullOrWhiteSpace($ProjectId)) { throw '缺少 -ProjectId 或 HUB_PROJECT_ID' }
    if ([string]::IsNullOrWhiteSpace($SuiteId)) { throw '缺少 -SuiteId 或 HUB_SUITE_ID' }
    if ([string]::IsNullOrWhiteSpace($SutId)) { throw '缺少 -SutId 或 HUB_SUT_ID' }
    if ([string]::IsNullOrWhiteSpace($PolicyId)) { throw '缺少 -PolicyId 或 HUB_GATE_POLICY_ID' }
    if ([string]::IsNullOrWhiteSpace($CommitSha) -or $CommitSha -cnotmatch '^[0-9a-f]{40}([0-9a-f]{24})?$') {
        throw 'RunObserve 要求提供 40 或 64 位小写十六进制 -CommitSha（或 CI_COMMIT_SHA）'
    }
    if ([string]::IsNullOrWhiteSpace($env:HUB_API_TOKEN) -and [string]::IsNullOrWhiteSpace($env:HUB_SESSION)) {
        throw 'RunObserve 需要环境变量 HUB_API_TOKEN（或 HUB_SESSION + HUB_CSRF_TOKEN）'
    }

    $jar = Resolve-CliJar -Provided $CliJar
    $java = Resolve-JavaBin
    $stamp = [datetime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
    $runDir = Join-Path $OutputDir "observe-$stamp"
    New-Item -ItemType Directory -Path $runDir -Force | Out-Null

    $baseKey = if ([string]::IsNullOrWhiteSpace($IdempotencyKey)) { "pilot-$Pilot-$($CommitSha.Substring(0, 12))-$stamp" } else { $IdempotencyKey }
    $evalKey = "eval-$baseKey"
    $gateKey = "gate-$baseKey"

    $previousEndpoint = $env:HUB_ENDPOINT
    $previousProject = $env:HUB_PROJECT_ID
    try {
        $env:HUB_ENDPOINT = $base
        $env:HUB_PROJECT_ID = $ProjectId

        $evalOut = & $java -jar $jar eval run `
            --suite $SuiteId --sut $SutId --token-budget $TokenBudget `
            --commit-sha $CommitSha --idempotency-key $evalKey `
            --performance --wait --wait-seconds 600 --poll-millis 200
        $evalExit = $LASTEXITCODE
        $evalText = ($evalOut -join "`n")
        [System.IO.File]::WriteAllText((Join-Path $runDir 'eval-task.json'), $evalText, [System.Text.UTF8Encoding]::new($false))
        if ($evalExit -ne 0) {
            throw "评测任务未成功（exit=$evalExit），详情见 $runDir/eval-task.json"
        }
        $evalTask = $evalText | ConvertFrom-Json
        $taskId = $evalTask.id
        if ([string]::IsNullOrWhiteSpace($taskId)) {
            throw '无法从评测输出解析 taskId'
        }

        $gateMdOut = & $java -jar $jar gate check `
            --policy $PolicyId --task $taskId --sut $SutId `
            --commit-sha $CommitSha --idempotency-key $gateKey
        $gateExit = $LASTEXITCODE
        [System.IO.File]::WriteAllText((Join-Path $runDir 'gate-summary.md'), ($gateMdOut -join "`n"), [System.Text.UTF8Encoding]::new($false))

        $gateJsonOut = & $java -jar $jar gate check `
            --policy $PolicyId --task $taskId --sut $SutId `
            --commit-sha $CommitSha --idempotency-key $gateKey --json
        $replayExit = $LASTEXITCODE
        $gateJsonText = ($gateJsonOut -join "`n")
        [System.IO.File]::WriteAllText((Join-Path $runDir 'gate-audit.json'), $gateJsonText, [System.Text.UTF8Encoding]::new($false))

        $audit = if (![string]::IsNullOrWhiteSpace($gateJsonText)) { $gateJsonText | ConvertFrom-Json } else { $null }
        $report = [ordered]@{
            pilot = $Pilot
            mode = 'observe'
            commitSha = $CommitSha
            evalTaskId = $taskId
            gatePolicyId = $PolicyId
            gateAuditId = if ($audit) { $audit.id } else { $null }
            verdict = if ($audit) { $audit.status } else { 'ERROR' }
            gateExitCode = $gateExit
            replayExitCode = $replayExit
            idempotentMatch = ($gateExit -eq $replayExit)
            outputDir = $runDir
        }
        $reportJson = $report | ConvertTo-Json -Depth 5
        [System.IO.File]::WriteAllText((Join-Path $runDir 'pilot-observe-report.json'), $reportJson, [System.Text.UTF8Encoding]::new($false))
        Write-Output $reportJson
    } finally {
        $env:HUB_ENDPOINT = $previousEndpoint
        $env:HUB_PROJECT_ID = $previousProject
    }
}
