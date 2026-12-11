<#
.SYNOPSIS
按当前构建目录启动四个后端服务，并把进程环境与日志固定到可排查的位置。
.DESCRIPTION
逐一解析 config 下的本机私有配置（只接受 HUB_/NACOS_ 的 KEY=VALUE，不执行文件内容、不输出凭证），
以 nacos,middleware profile 启动 hub-control-plane、hub-pipeline、hub-eval-engine、hub-gateway，
把 PID 写入 PID 文件，把标准输出与错误写入日志目录。启动前会拒绝已在监听的端口，避免误杀他人进程。
.PARAMETER BuildDirectory
包含四个可执行 JAR 的目录，默认取 target/local-services 下最新的时间戳目录。
.PARAMETER ConfigDirectory
本机私有配置目录，默认仓库 config。
.PARAMETER LogDirectory
日志与 PID 文件目录，默认与 BuildDirectory 同级的 logs 目录。
.PARAMETER Profiles
四服务使用的 Spring profile，默认 nacos,middleware。本机隔离联调可选 local,middleware。
.PARAMETER EvaluationJvmArguments
仅传给评测服务的 JVM 参数，例如本机 SUT 的专用信任库。
.PARAMETER EvaluationArguments
仅传给评测服务的 Spring 启动参数。
.EXAMPLE
pwsh -NoProfile -File scripts/Start-LocalServices.ps1
#>
[CmdletBinding()]
param(
    [string]$BuildDirectory,
    [string]$ConfigDirectory = (Join-Path $PSScriptRoot '../config'),
    [string]$LogDirectory,
    [ValidatePattern('^[a-zA-Z0-9_,.-]+$')]
    [string]$Profiles = 'nacos,middleware',
    [string[]]$EvaluationJvmArguments = @(),
    [string[]]$EvaluationArguments = @()
)

$ErrorActionPreference = 'Stop'
$repositoryRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$configRoot = (Resolve-Path -LiteralPath $ConfigDirectory).Path

if (-not $BuildDirectory) {
    $candidates = Get-ChildItem -LiteralPath (Join-Path $repositoryRoot 'target/local-services') -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'jars/hub-gateway.jar') } |
        Sort-Object Name -Descending
    if (-not $candidates) {
        throw '未找到可用构建目录，请先执行 mvn -B -Pisolated-build clean package。'
    }
    $BuildDirectory = $candidates[0].FullName
}
$BuildDirectory = (Resolve-Path -LiteralPath $BuildDirectory).Path
$jarsRoot = Join-Path $BuildDirectory 'jars'

if (-not $LogDirectory) {
    $LogDirectory = Join-Path $BuildDirectory 'logs'
}
if (-not (Test-Path -LiteralPath $LogDirectory)) {
    New-Item -ItemType Directory -Path $LogDirectory | Out-Null
}
$LogDirectory = (Resolve-Path -LiteralPath $LogDirectory).Path

# 保留当前终端的已知项目参数作默认值，文件覆盖后仍只向相应服务传入。
$environmentValues = @{}
foreach ($entry in Get-ChildItem Env:) {
    if ($entry.Name -match '^(HUB|NACOS)_') {
        $environmentValues[$entry.Name] = $entry.Value
    }
}
$inheritedKeys = @($environmentValues.Keys)

# 只接受受控前缀与 KEY=VALUE 形式，避免把任意脚本当作环境变量来源执行。
$environmentFiles = @('middleware.env.local', 'nacos.env.local')
foreach ($name in $environmentFiles) {
    $path = Join-Path $configRoot $name
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        Write-Warning "跳过缺失的配置文件：$name"

        continue
    }

    $lineNumber = 0
    foreach ($line in [IO.File]::ReadAllLines($path)) {
        $lineNumber++
        if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')) {
            continue
        }
        if ($line -notmatch '^\s*((?:HUB|NACOS)_[A-Z0-9_]+)\s*=(.*)$') {
            throw "配置文件 $name 第 $lineNumber 行格式不正确，应使用 KEY=VALUE。"
        }

        $variableName = $Matches[1]
        $variableValue = $Matches[2].Trim()
        if ($variableValue.Length -ge 2 -and (
            ($variableValue.StartsWith('"') -and $variableValue.EndsWith('"')) -or
            ($variableValue.StartsWith("'") -and $variableValue.EndsWith("'")))) {
            $variableValue = $variableValue.Substring(1, $variableValue.Length - 2)
        }
        $environmentValues[$variableName] = $variableValue
    }
}

# Start-Process 的独立子进程环境需要 PowerShell 7.4。
if ($PSVersionTable.PSVersion -lt [version]'7.4') {
    throw '请使用 PowerShell 7.4 或更新版本以隔离各服务凭证。'
}
$commonKeys = '^NACOS_(SERVER_ADDR|GROUP|NAMESPACE|USERNAME|PASSWORD)$|^HUB_(CONTROL_PLANE|PIPELINE|EVAL_ENGINE)_URL$'
$middlewareKeys = '^HUB_(REDIS|KAFKA|S3|OBJECT_?STORAGE)_'
$services = @(
    @{
        Name = 'hub-control-plane'; Port = 8081
        EnvironmentKeys = @(
            '^HUB_(CONTROL_DB|BOOTSTRAP|GOVERNANCE|VAULT|TASKS?|LEAKAGE|SDK_?AUTH)_'
            '^HUB_INTERNAL_(PIPELINE|EVAL)_TOKENS$'
            '^HUB_(SECURE_COOKIES|INFERENCE_SIGNING_KEY)$'
        ) -join '|'
        Arguments = @('--hub.governance.secure-cookies=false', '--hub.tasks.worker-enabled=true')
    },
    @{
        Name = 'hub-pipeline'; Port = 8082
        EnvironmentKeys = '^HUB_(PIPELINE|SYNTHETIC|PRIVACY)_|^HUB_INTERNAL_PIPELINE_(TOKEN|CATALOG_TOKENS)$'
        Arguments = @('--hub.pipeline.batch-size=100')
    },
    @{
        Name = 'hub-eval-engine'; Port = 8083
        EnvironmentKeys = @(
            '^HUB_(EVAL|EVALUATION|INFERENCE|ANALYTICS|CLICKHOUSE|SANDBOX|SUT|JUDGE|REPORTING|GATE)_'
            '^HUB_INTERNAL_EVAL_(TOKEN|CATALOG_TOKENS)$'
        ) -join '|'
        Arguments = @()
    },
    @{ Name = 'hub-gateway'; Port = 8080; EnvironmentKeys = '^HUB_GATEWAY_'; Arguments = @() }
)

# 必须使用 JDK 21：PATH 中的 java 可能是旧版本，直接启动可执行 JAR 会报类版本错误。
$javaExecutable = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
$javaCommand = Get-Command $javaExecutable -ErrorAction SilentlyContinue
if (-not $javaCommand) {
    throw "未找到 Java 可执行文件，请设置 JAVA_HOME 指向 JDK 21：$javaExecutable"
}
$versionOutput = & $javaExecutable -version 2>&1 | Out-String
if ($versionOutput -notmatch '"(\d+)') {
    throw "无法识别 Java 版本：$versionOutput"
}
$javaMajor = [int]$Matches[1]
if ($javaMajor -lt 21) {
    throw "当前 Java 主版本为 $javaMajor，服务需要 JDK 21；请把 JAVA_HOME 指向 JDK 21。"
}
Write-Host ("使用 Java {0}（{1}）" -f $javaMajor, $javaExecutable)

foreach ($service in $services) {
    $jar = Join-Path $jarsRoot ($service.Name + '.jar')
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
        throw "缺少可执行 JAR：$jar"
    }
    $listening = Get-NetTCPConnection -LocalPort $service.Port -State Listen -ErrorAction SilentlyContinue
    if ($listening) {
        throw "端口 $($service.Port) 已被进程 $($listening[0].OwningProcess) 占用，请先停止旧服务。"
    }
}

$started = @()
foreach ($service in $services) {
    $jar = Join-Path $jarsRoot ($service.Name + '.jar')
    $standardOutput = Join-Path $LogDirectory ($service.Name + '.out.log')
    $standardError = Join-Path $LogDirectory ($service.Name + '.err.log')
    $childEnvironment = @{}
    foreach ($key in $inheritedKeys) {
        $childEnvironment[$key] = $null
    }
    foreach ($key in $environmentValues.Keys) {
        if ($key -match $commonKeys -or $key -match $service.EnvironmentKeys -or
            ($service.Name -ne 'hub-gateway' -and $key -match $middlewareKeys)) {
            $childEnvironment[$key] = $environmentValues[$key]
        }
    }
    $jvmArguments = @('-Xmx512m', '-Dfile.encoding=UTF-8')
    $applicationArguments = @("--spring.profiles.active=$Profiles") + $service.Arguments
    if ($service.Name -eq 'hub-eval-engine') {
        $jvmArguments += $EvaluationJvmArguments
        $applicationArguments += $EvaluationArguments
    }
    $arguments = ($jvmArguments + @('-jar', $jar) + $applicationArguments) | ForEach-Object {
        if ($_ -match '\s') { '"{0}"' -f $_ } else { $_ }
    }
    $process = Start-Process -FilePath $javaExecutable -ArgumentList $arguments -Environment $childEnvironment `
        -RedirectStandardOutput $standardOutput -RedirectStandardError $standardError -WindowStyle Hidden -PassThru
    $started += [pscustomobject]@{ Name = $service.Name; Port = $service.Port; ProcessId = $process.Id; Log = $standardOutput }
    Write-Host ("已启动 {0} (pid {1})，端口 {2}" -f $service.Name, $process.Id, $service.Port)
}

$stateFile = Join-Path $LogDirectory 'local-services.json'
$started | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $stateFile -Encoding utf8
Write-Host ("PID 与日志状态已写入 {0}" -f $stateFile)
Write-Host '就绪检查：Invoke-RestMethod http://127.0.0.1:8081/actuator/health'
