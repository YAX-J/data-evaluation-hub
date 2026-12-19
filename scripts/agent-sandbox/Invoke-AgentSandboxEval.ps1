<#
.SYNOPSIS
在隔离 Docker 网段与受控 LLM 代理中拉起固定 Commit 的开源 Agent 源码并执行评测。
.DESCRIPTION
严格遵循安全红线：
1. Docker 不可用时立即报错失败，严禁回退宿主机直接执行开源源码。
2. 强制检出并核对 40 位小写 Commit SHA，构建本地不可变镜像。
3. Agent 容器位于 --internal 断外网隔离网段，非 root、--cap-drop=ALL、no-new-privileges、只读根文件系统及有界 /tmp。
4. 真实上游模型 API Key 仅注入受控 llm-proxy，Agent 仅持有单次会话伪造令牌。
5. 无论成功、失败或超时，finally 强制销毁容器、隔离网络与临时构建目录。
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ManifestPath,

    [int]$HostPort = 18090,

    [string]$SamplesPath,

    [string]$OutputPredictionsPath,

    [switch]$DryRunLocal,

    [switch]$SubmitToHub,

    [string]$HubEndpoint = 'http://127.0.0.1:8080',

    [string]$ProjectId,

    [string]$SuiteId,

    [int]$TokenBudget = 50000,

    [int]$ServeMinutes = 0
)

$ErrorActionPreference = 'Stop'
$scriptDir = $PSScriptRoot
$pythonExe = if ($env:PYTHON_EXE) { $env:PYTHON_EXE } else { 'python' }

# 1. 离线先校验声明式清单合法性
$validatedJson = & $pythonExe -X utf8 (Join-Path $scriptDir 'manifest.py') --manifest $ManifestPath --host-port $HostPort
if ($LASTEXITCODE -ne 0) {
    throw '沙箱清单校验未通过，已中止执行。'
}
$manifestMeta = $validatedJson | ConvertFrom-Json
$manifestRaw = (& $pythonExe -X utf8 -c "import json, sys; sys.path.insert(0, r'$scriptDir'); import manifest; m = manifest.load_manifest(sys.argv[1]); print(json.dumps({'name': m.name, 'repo': m.repo, 'sha': m.commit_sha, 'entryType': m.runtime.entry_type, 'entry': m.runtime.entry, 'dockerfile': m.runtime.dockerfile, 'baseImage': m.runtime.base_image, 'installCmd': m.runtime.install_cmd, 'port': m.runtime.port, 'healthPath': m.runtime.health_path, 'timeout': m.runtime.sample_timeout_seconds, 'ociRuntime': m.runtime.oci_runtime, 'cpus': m.resources.cpus, 'memory': m.resources.memory, 'pids': m.resources.pids_limit, 'upstreamUrl': m.llm_proxy.upstream_url, 'model': m.llm_proxy.model, 'maxCalls': m.llm_proxy.max_calls_per_sample, 'maxTokens': m.llm_proxy.max_tokens_per_sample}))" $ManifestPath) | ConvertFrom-Json

# 2. 检查 Docker 可用性（不可用时严禁回退宿主机）
$dockerCmd = Get-Command docker -ErrorAction SilentlyContinue
if (-not $dockerCmd) {
    throw 'SANDBOX_UNAVAILABLE: 未找到 docker 可执行文件，禁止回退宿主机执行开源源码。'
}
& docker info *> $null
if ($LASTEXITCODE -ne 0) {
    throw 'SANDBOX_UNAVAILABLE: Docker Engine 未就绪，禁止回退宿主机执行开源源码。'
}

$sessionId = ([guid]::NewGuid().ToString('N')).Substring(0, 12)
$internalNet = "hub-agent-int-$sessionId"
$egressNet = "hub-agent-egr-$sessionId"
$proxyContainer = "hub-llm-proxy-$sessionId"
$agentContainer = "hub-open-agent-$sessionId"
$proxyImage = "hub-agent-sandbox/llm-proxy:local"
$shortSha = $manifestRaw.sha.Substring(0, 12)
$agentImage = "hub-agent-sandbox/$($manifestRaw.name.ToLowerInvariant()):$shortSha"
$stagingDir = Join-Path ([System.IO.Path]::GetTempPath()) "hub-agent-build-$sessionId"

$sandboxToken = "sbx-" + ([guid]::NewGuid().ToString('N')) + ([guid]::NewGuid().ToString('N'))
$internalToken = "int-" + ([guid]::NewGuid().ToString('N')) + ([guid]::NewGuid().ToString('N'))
$upstreamApiKey = if ($env:HUB_LLM_UPSTREAM_API_KEY) { $env:HUB_LLM_UPSTREAM_API_KEY } else { '' }

try {
    New-Item -ItemType Directory -Path $stagingDir -Force | Out-Null
    $repoDir = Join-Path $stagingDir 'repo'
    & git clone --no-checkout $manifestRaw.repo $repoDir
    if ($LASTEXITCODE -ne 0) { throw '无法拉取目标仓库源码' }
    & git -C $repoDir checkout --detach $manifestRaw.sha
    if ($LASTEXITCODE -ne 0) { throw '无法检出指定 Commit SHA' }
    $actualSha = (& git -C $repoDir rev-parse --verify HEAD).Trim()
    if ($actualSha -ne $manifestRaw.sha) {
        throw "检出提交摘要不匹配：期望 $($manifestRaw.sha)，实际 $actualSha"
    }
    Remove-Item -LiteralPath (Join-Path $repoDir '.git') -Recurse -Force -ErrorAction SilentlyContinue

    Copy-Item -LiteralPath (Join-Path $scriptDir 'agent_bridge.py') -Destination (Join-Path $stagingDir 'agent_bridge.py')
    Copy-Item -LiteralPath (Join-Path $scriptDir 'Dockerfile.agent') -Destination (Join-Path $stagingDir 'Dockerfile.agent')

    & docker build -f (Join-Path $scriptDir 'Dockerfile.proxy') -t $proxyImage $scriptDir
    if ($LASTEXITCODE -ne 0) { throw '构建受控 LLM 代理镜像失败' }

    if ($manifestRaw.dockerfile) {
        $customDockerfile = Join-Path $repoDir $manifestRaw.dockerfile
        & docker build -f $customDockerfile -t $agentImage $repoDir
    } else {
        $installArg = if ($manifestRaw.installCmd) { $manifestRaw.installCmd } else { '' }
        & docker build -f (Join-Path $stagingDir 'Dockerfile.agent') `
            --build-arg "BASE_IMAGE=$($manifestRaw.baseImage)" `
            --build-arg "INSTALL_CMD=$installArg" `
            -t $agentImage $stagingDir
    }
    if ($LASTEXITCODE -ne 0) { throw '构建开源 Agent 沙箱镜像失败' }

    & docker network create --internal $internalNet | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '创建内部断网隔离网段失败' }
    & docker network create $egressNet | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '创建代理出站网段失败' }

    & docker run -d --name $proxyContainer `
        --network $egressNet `
        --cap-drop=ALL `
        --security-opt=no-new-privileges `
        --read-only `
        --cpus=0.5 `
        --memory=256m `
        --pids-limit=64 `
        -p "127.0.0.1:${HostPort}:18080" `
        -e "HUB_LLM_UPSTREAM_URL=$($manifestRaw.upstreamUrl)" `
        -e "HUB_LLM_UPSTREAM_API_KEY=$upstreamApiKey" `
        -e "HUB_SANDBOX_LLM_TOKEN=$sandboxToken" `
        -e "HUB_PROXY_INTERNAL_TOKEN=$internalToken" `
        -e "HUB_LLM_ALLOWED_MODEL=$($manifestRaw.model)" `
        -e "HUB_MAX_CALLS_PER_SAMPLE=$($manifestRaw.maxCalls)" `
        -e "HUB_MAX_TOKENS_PER_SAMPLE=$($manifestRaw.maxTokens)" `
        -e "HUB_AGENT_BRIDGE_URL=http://${agentContainer}:8080" `
        -e "HUB_AGENT_TIMEOUT_SECONDS=$($manifestRaw.timeout + 15)" `
        $proxyImage | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '启动受控 LLM 代理容器失败' }

    & docker network connect $internalNet $proxyContainer
    if ($LASTEXITCODE -ne 0) { throw '挂载代理至内部隔离网段失败' }

    $agentRunArgs = @(
        'run', '-d', '--name', $agentContainer,
        '--network', $internalNet,
        '--cap-drop=ALL',
        '--security-opt=no-new-privileges',
        '--read-only',
        '--user=65534:65534',
        "--cpus=$($manifestRaw.cpus)",
        "--memory=$($manifestRaw.memory)",
        "--memory-swap=$($manifestRaw.memory)",
        "--pids-limit=$($manifestRaw.pids)",
        '--tmpfs', '/tmp:rw,noexec,nosuid,nodev,size=64m',
        '-e', "HUB_AGENT_ENTRY_TYPE=$($manifestRaw.entryType)",
        '-e', "HUB_AGENT_ENTRY=$($manifestRaw.entry)",
        '-e', 'HUB_AGENT_ROOT=/workspace/repo',
        '-e', "HUB_LLM_PROXY_URL=http://${proxyContainer}:18080",
        '-e', "HUB_SANDBOX_LLM_TOKEN=$sandboxToken",
        '-e', "HUB_PROXY_INTERNAL_TOKEN=$internalToken",
        '-e', "HUB_SAMPLE_TIMEOUT_SECONDS=$($manifestRaw.timeout)"
    )
    if ($manifestRaw.ociRuntime -eq 'runsc') {
        $agentRunArgs += '--runtime=runsc'
    }
    $agentRunArgs += $agentImage
    & docker @agentRunArgs | Out-Null
    if ($LASTEXITCODE -ne 0) { throw '启动开源 Agent 隔离容器失败' }

    $healthUrl = "http://127.0.0.1:${HostPort}/health"
    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $resp = Invoke-RestMethod -Uri $healthUrl -Method Get -TimeoutSec 2
            if ($resp.status -eq 'UP') {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Seconds 1
        }
    }
    if (-not $ready) {
        throw '开源 Agent 沙箱容器在超时时间内未通过健康探活'
    }

    if ($DryRunLocal) {
        if (-not $SamplesPath) { throw 'DryRunLocal 需要指定 -SamplesPath' }
        $lines = Get-Content -LiteralPath $SamplesPath -Encoding UTF8 | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
        $outputs = [System.Collections.Generic.List[string]]::new()
        foreach ($line in $lines) {
            $prediction = Invoke-RestMethod -Uri "http://127.0.0.1:${HostPort}/predict" -Method Post `
                -ContentType 'application/json; charset=utf-8' -Body $line -TimeoutSec ($manifestRaw.timeout + 10)
            $outputs.Add(($prediction | ConvertTo-Json -Depth 16 -Compress))
        }
        if ($OutputPredictionsPath) {
            Set-Content -LiteralPath $OutputPredictionsPath -Value $outputs -Encoding UTF8
        } else {
            $outputs | ForEach-Object { Write-Output $_ }
        }
    }

    if ($SubmitToHub) {
        if (-not $ProjectId -or -not $SuiteId) {
            throw 'SubmitToHub 需要同时提供 -ProjectId 与 -SuiteId'
        }
        $sutBody = & $pythonExe -X utf8 (Join-Path $scriptDir 'manifest.py') --manifest $ManifestPath --host-port $HostPort --emit-sut-request
        $webSession = New-Object Microsoft.PowerShell.Commands.WebRequestSession
        try {
            Invoke-WebRequest -Uri "$HubEndpoint/api/v1/auth/me" -WebSession $webSession -SkipHttpErrorCheck | Out-Null
        } catch {}
        if ($env:HUB_USERNAME -and $env:HUB_PASSWORD) {
            $xsrf = ($webSession.Cookies.GetCookies($HubEndpoint) | Where-Object { $_.Name -eq 'XSRF-TOKEN' } | Select-Object -First 1).Value
            $loginPayload = @{ username = $env:HUB_USERNAME; password = $env:HUB_PASSWORD } | ConvertTo-Json -Compress
            Invoke-RestMethod -Uri "$HubEndpoint/api/v1/auth/login" -Method Post -WebSession $webSession `
                -Headers @{ 'X-XSRF-TOKEN' = $xsrf } -ContentType 'application/json' -Body $loginPayload | Out-Null
        }
        $xsrf = ($webSession.Cookies.GetCookies($HubEndpoint) | Where-Object { $_.Name -eq 'XSRF-TOKEN' } | Select-Object -First 1).Value
        $sut = Invoke-RestMethod -Uri "$HubEndpoint/api/v1/projects/$ProjectId/suts" -Method Post -WebSession $webSession `
            -Headers @{ 'X-XSRF-TOKEN' = $xsrf; 'Idempotency-Key' = "sbx-sut-$sessionId" } `
            -ContentType 'application/json; charset=utf-8' -Body ($sutBody -join "`n")
        $evalReq = @{
            name = "AgentSandbox-$($manifestRaw.name)-$shortSha"
            suiteId = $SuiteId
            sutIds = @($sut.id)
            concurrency = 2
            samplingRate = 1
            tokenBudget = $TokenBudget
            commitSha = $manifestRaw.sha
            performanceMode = $true
        } | ConvertTo-Json -Compress
        $evalRun = Invoke-RestMethod -Uri "$HubEndpoint/api/v1/projects/$ProjectId/evaluations" -Method Post -WebSession $webSession `
            -Headers @{ 'X-XSRF-TOKEN' = $xsrf; 'Idempotency-Key' = "sbx-eval-$sessionId" } `
            -ContentType 'application/json; charset=utf-8' -Body $evalReq
        for ($wait = 0; $wait -lt 300; $wait++) {
            $current = Invoke-RestMethod -Uri "$HubEndpoint/api/v1/projects/$ProjectId/evaluations/$($evalRun.id)" -Method Get -WebSession $webSession
            if ($current.status -in @('SUCCEEDED', 'FAILED', 'CANCELLED', 'PAUSED')) {
                Write-Output ($current | ConvertTo-Json -Depth 10)
                break
            }
            Start-Sleep -Seconds 2
        }
    }
    if ($ServeMinutes -gt 0 -and -not $DryRunLocal -and -not $SubmitToHub) {
        $cappedMinutes = [Math]::Min(240, $ServeMinutes)
        Write-Host "开源 Agent 隔离沙箱已就绪：http://127.0.0.1:${HostPort}/predict （最长驻留 $cappedMinutes 分钟，按 Ctrl+C 随时安全销毁）"
        Start-Sleep -Seconds ($cappedMinutes * 60)
    }
} finally {
    & docker rm -f $agentContainer $proxyContainer *> $null
    & docker network rm $internalNet $egressNet *> $null
    if (Test-Path -LiteralPath $stagingDir) {
        Remove-Item -LiteralPath $stagingDir -Recurse -Force -ErrorAction SilentlyContinue
    }
}
