#Requires -Version 7.4
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$StellarRoot,
    [string]$RuntimeDirectory = (Join-Path $PSScriptRoot '../target/stellar-sut-runtime'),
    [string]$StellarEnvFile,
    [string]$PythonSourceRoot,
    [string]$OllamaModelDirectory,
    [string]$NacosConfigFile = (Join-Path $PSScriptRoot '../config/nacos.env.local'),
    [ValidatePattern('^[A-Za-z0-9_-]+$')][string]$Namespace = 'stellar-hub-sut-local',
    [ValidateRange(0, 40000)][int]$PortOffset = 0,
    [ValidateRange(1, 65535)][int]$RedisPort = 6379,
    [ValidateRange(0, 15)][int]$RedisDatabase = 5,
    [ValidateRange(1, 65535)][int]$OllamaPort = 18201,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stellar-holdout/Common.ps1')
$root = (Resolve-Path -LiteralPath $StellarRoot).Path
$runtime = (New-Item -ItemType Directory -Path $RuntimeDirectory -Force).FullName
$logs = (New-Item -ItemType Directory -Path (Join-Path $runtime 'logs') -Force).FullName
$stateFile = Join-Path $runtime 'stellar-services.json'
$state = if (Test-Path -LiteralPath $stateFile) { Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json }

if ($Stop) {
    if (-not $state) { return }
    foreach ($record in $state.Processes) {
        $parent = Get-Process -Id $record.ProcessId -ErrorAction SilentlyContinue
        if (-not $parent) { continue }
        if ($parent.StartTime.ToUniversalTime().Ticks -ne $record.StartTicks) {
            throw "记录的 PID 已被其他进程重用：$($record.ProcessId)"
        }
        # Windows Python 虚拟环境的启动器可能派生实际监听的解释器。
        Get-NetTCPConnection -LocalPort $record.Port -State Listen -ErrorAction SilentlyContinue |
            Where-Object OwningProcess -ne $record.ProcessId |
            Select-Object -ExpandProperty OwningProcess -Unique | ForEach-Object {
                $child = Get-CimInstance Win32_Process -Filter "ProcessId=$_"
                if ($child.ParentProcessId -ne $record.ProcessId) { throw "端口 $($record.Port) 已被其他进程使用" }
                Stop-Process -Id $_
            }
        # Ollama 的模型子进程监听随机端口。只结束父进程会留下占用显存的 llama-server。
        if (-not $parent.HasExited -and $record.Name -eq 'ollama') {
            $parent.Kill($true)
            if (-not $parent.WaitForExit(10000)) { throw '等待本次启动的 Ollama 退出超时。' }
        } elseif (-not $parent.HasExited) {
            $parent | Stop-Process
        }
    }
    Remove-Item -LiteralPath $stateFile
    Write-Host '已停止脚本启动的星笺进程。'
    return
}

if ($state) { throw "运行目录已有启动记录。使用 -Stop 停止原实例后再启动：$stateFile" }
$pythonRoot = Join-Path $root 'stellar-ink-ai'
if (-not $StellarEnvFile) { $StellarEnvFile = Join-Path $pythonRoot '.env' }
$python = (Resolve-Path -LiteralPath (Join-Path $pythonRoot '.venv/Scripts/python.exe')).Path
# 双版本复测可使用受信的历史源码归档，共用同一虚拟环境、测试配置与冻结题集。
if ($PythonSourceRoot) { $pythonRoot = (Resolve-Path -LiteralPath $PythonSourceRoot).Path }
if (-not (Test-Path -LiteralPath (Join-Path $pythonRoot 'app/main.py'))) { throw '缺少星笺 Python 应用入口。' }
$modelDirectory = if ($OllamaModelDirectory) {
    (Resolve-Path -LiteralPath $OllamaModelDirectory).Path
} else {
    Join-Path $runtime 'ollama-models'
}
$java = Get-StellarJava
$keytool = Get-StellarJava 'keytool'
$ai = Read-StellarEnv $StellarEnvFile '^(MYSQL_[A-Z_]+|AI_INTERNAL_SECRET|AI_SECRET_MASTER_KEY)$'
foreach ($key in 'MYSQL_HOST','MYSQL_PORT','MYSQL_DB','MYSQL_USER','MYSQL_PASSWORD','AI_INTERNAL_SECRET','AI_SECRET_MASTER_KEY') {
    if (-not $ai[$key]) { throw "星笺测试环境缺少 $key" }
}
if ($ai.MYSQL_HOST -notin '127.0.0.1','localhost') { throw '星笺测试 MySQL 必须使用本机地址。' }
$nacos = Read-StellarEnv $NacosConfigFile '^NACOS_'
if ($nacos.NACOS_SERVER_ADDR -notmatch '^(127\.0\.0\.1|localhost):[0-9]+$') { throw '需要本机 NACOS_SERVER_ADDR。' }

$ports = @{ User = 8101 + $PortOffset; Content = 8102 + $PortOffset; Ai = 8107 + $PortOffset
    Python = 8200 + $PortOffset; Gateway = 18443 + $PortOffset }
if ($OllamaPort -in $ports.Values) { throw 'Ollama 端口与星笺冲突。' }
foreach ($port in $ports.Values) {
    if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) { throw "端口 $port 已占用。" }
}
$jars = @{}
foreach ($module in 'user-service','content-service','ai-service','gateway-nacos-sentinel') {
    $jars[$module] = (Resolve-Path -LiteralPath (Join-Path $root "stellar-ink-server/$module/target/$module.jar")).Path
}

$secretsFile = Join-Path $runtime 'tls.env.local'
if (-not (Test-Path -LiteralPath $secretsFile)) {
    @("TLS_PASSWORD=$([Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(20)))",
      "STELLAR_TEST_JWT=$([Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))") |
        Set-Content -LiteralPath $secretsFile
}
$secrets = Read-StellarEnv $secretsFile
if (-not $secrets.TLS_PASSWORD -or -not $secrets.STELLAR_TEST_JWT) { throw '本机 TLS 私有配置不完整。' }
$store = Join-Path $runtime 'service.p12'
$certificate = Join-Path $runtime 'service.crt'
$publicTrustStore = Join-Path $runtime 'stellar-ca.jks'
if (-not (Test-Path -LiteralPath $store)) {
    $env:STELLAR_TLS_STORE_PASSWORD = $secrets.TLS_PASSWORD
    try {
        $certArgs = @('-genkeypair','-alias','stellar-sut','-keyalg','RSA','-keysize','2048','-validity','365',
            '-storetype','PKCS12','-keystore',$store,'-storepass:env','STELLAR_TLS_STORE_PASSWORD',
            '-dname','CN=localhost','-ext','SAN=IP:127.0.0.1,DNS:localhost')
        & $keytool @certArgs
        if ($LASTEXITCODE) { throw '生成测试证书失败。' }
        & $keytool -exportcert -rfc -alias stellar-sut -keystore $store -storepass:env STELLAR_TLS_STORE_PASSWORD -file $certificate
        if ($LASTEXITCODE) { throw '导出测试证书失败。' }
    } finally {
        Remove-Item Env:STELLAR_TLS_STORE_PASSWORD -ErrorAction SilentlyContinue
    }
}
if (-not (Test-Path -LiteralPath $certificate)) { throw "测试证书文件缺失：$certificate" }
if (-not (Test-Path -LiteralPath $publicTrustStore)) {
    # 此信任库只有公开证书，评测 JVM 无需获得服务端密钥口令。
    & $keytool -importcert -noprompt -alias stellar-sut -storetype JKS -keystore $publicTrustStore -storepass changeit -file $certificate
    if ($LASTEXITCODE) { throw '生成仅含公开证书的评测信任库失败。' }
}

$base = "http://$($nacos.NACOS_SERVER_ADDR)/nacos"
$authHeaders = @{}
if ($nacos.NACOS_USERNAME) {
    $credentials = @{ username = $nacos.NACOS_USERNAME; password = $nacos.NACOS_PASSWORD }
    $auth = Invoke-RestMethod -Method Post -Uri "$base/v3/auth/user/login" -ContentType 'application/x-www-form-urlencoded' -Body $credentials -TimeoutSec 8
    $token = $auth.accessToken ?? $auth.data.accessToken
    if (-not $token) { throw '本机 Nacos 登录失败。' }
    $authHeaders.accessToken = $token
}
$namespaceResult = Invoke-WebRequest -Uri "$base/v3/admin/core/namespace?namespaceId=$Namespace" -Headers $authHeaders -SkipHttpErrorCheck -TimeoutSec 8
if ($namespaceResult.StatusCode -ne 200 -or ($namespaceResult.Content | ConvertFrom-Json).code -ne 0) {
    $namespaceBody = @{ namespaceId = $Namespace; namespaceName = $Namespace; namespaceDesc = 'Local Stellar Ink SUT' }
    $created = Invoke-RestMethod -Method Post -Uri "$base/v3/admin/core/namespace" -Headers $authHeaders -ContentType 'application/x-www-form-urlencoded' -Body $namespaceBody -TimeoutSec 8
    if ($created.code -ne 0) { throw '创建星笺本机 Nacos 命名空间失败。' }
}

$chat = 'qwen3:4b-instruct-2507-q4_K_M'
$embedding = 'qwen3-embedding:0.6b'
$ollamaOrigin = "http://127.0.0.1:$OllamaPort"
$state = [ordered]@{
    BuildId = Get-StellarBuildId -Jars $jars -PythonRoot $pythonRoot
    PythonSourceRoot = $pythonRoot
    StellarRoot = $root; EnvironmentFile = (Resolve-Path -LiteralPath $StellarEnvFile).Path
    Origin = "https://127.0.0.1:$($ports.Gateway)"; ContentUrl = "http://127.0.0.1:$($ports.Content)"
    Certificate = $certificate; TrustStore = $publicTrustStore; OllamaOrigin = $ollamaOrigin
    ChatModel = $chat; EmbeddingModel = $embedding; Processes = @()
}

function Start-StellarProcess($Name, $Port, $Executable, $Arguments, $Directory, $Environment) {
    $childEnvironment = @{}
    Get-ChildItem Env: | Where-Object Name -match '^(HUB|NACOS|AI|MYSQL|REDIS|SA_TOKEN)_' |
        ForEach-Object { $childEnvironment[$_.Name] = $null }
    foreach ($key in $Environment.Keys) { $childEnvironment[$key] = $Environment[$key] }
    $start = @{
        FilePath = $Executable; ArgumentList = $Arguments; WorkingDirectory = $Directory; Environment = $childEnvironment
        WindowStyle = 'Hidden'; PassThru = $true
        RedirectStandardOutput = "$logs/$Name.out.log"; RedirectStandardError = "$logs/$Name.err.log"
    }
    $process = Start-Process @start
    $state.Processes += [pscustomobject]@{
        Name = $Name; Port = $Port; ProcessId = $process.Id; StartTicks = $process.StartTime.ToUniversalTime().Ticks
    }
    $state | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $stateFile
    Write-Host "$Name 已启动，端口 $Port，PID $($process.Id)"
}

$ollama = (Get-Command ollama.exe -ErrorAction Stop).Source
if (-not (Get-NetTCPConnection -LocalPort $OllamaPort -State Listen -ErrorAction SilentlyContinue)) {
    Start-StellarProcess 'ollama' $OllamaPort $ollama @('serve') $runtime @{
        OLLAMA_HOST = "127.0.0.1:$OllamaPort"; OLLAMA_MODELS = $modelDirectory; OLLAMA_NO_CLOUD = '1'
    }
}
Wait-StellarEndpoint "$ollamaOrigin/api/tags" 45
$installed = (Invoke-RestMethod "$ollamaOrigin/api/tags" -TimeoutSec 8).models
$previousOllamaHost = $env:OLLAMA_HOST
try {
    $env:OLLAMA_HOST = "127.0.0.1:$OllamaPort"
    foreach ($model in $embedding,$chat) {
        if ($model -notin $installed.name) {
            & $ollama pull $model
            if ($LASTEXITCODE) { throw "本地模型下载失败：$model" }
        }
    }
} finally {
    $env:OLLAMA_HOST = $previousOllamaHost
}
$state.Models = @((Invoke-RestMethod "$ollamaOrigin/api/tags" -TimeoutSec 8).models |
    Where-Object name -in $embedding,$chat | Select-Object name,digest)
$embeddingProbe = @{ model = $embedding; input = @('星笺本地检索', '模型向量测试') } | ConvertTo-Json -Compress
$probe = Invoke-RestMethod "$ollamaOrigin/v1/embeddings" -Method Post -ContentType 'application/json; charset=utf-8' -Body $embeddingProbe -TimeoutSec 90
if ($probe.data.Count -ne 2 -or $probe.data[0].embedding.Count -ne 1024 -or
    $probe.data[1].embedding.Count -ne 1024 -or $probe.data[0].embedding[0] -eq $probe.data[1].embedding[0]) {
    throw '本地嵌入接口未返回两个不同的 1024 维向量。'
}
$modelConfigs = @(
    @{ role='embedding'; provider='openai_compatible'; base_url="$ollamaOrigin/v1"; model=$embedding
        api_key='local-ollama'; dimension=1024; timeout_ms=60000; price_input_per_million='0' },
    @{ role='chat'; provider='openai_compatible'; base_url="$ollamaOrigin/v1"; model=$chat
        api_key='local-ollama'; timeout_ms=30000; max_tokens=384; price_input_per_million='0'; price_output_per_million='0' }
)
$py = @{
    AI_APP_ENV='test'; AI_DENSE_STORE_ENABLED='false'; AI_CORPUS_SOURCE='online'
    CONTENT_SERVICE_URL=$state.ContentUrl; AI_PORT=[string]$ports.Python
    PYTHONDONTWRITEBYTECODE='1'; PYTHONUNBUFFERED='1'; AI_PROVIDER_CONFIG_JSON=($modelConfigs | ConvertTo-Json -Compress)
}
foreach ($key in $ai.Keys) { $py[$key] = $ai[$key] }
Start-StellarProcess 'stellar-python' $ports.Python $python @('-m','uvicorn','app.main:app','--host','127.0.0.1','--port',$ports.Python) $pythonRoot $py

$javaEnv = @{
    SERVER_ADDRESS='127.0.0.1'; NACOS_ADDR=$nacos.NACOS_SERVER_ADDR; NACOS_NAMESPACE=$Namespace
    NACOS_USERNAME=$nacos.NACOS_USERNAME; NACOS_PASSWORD=$nacos.NACOS_PASSWORD
    SPRING_CLOUD_NACOS_DISCOVERY_IP='127.0.0.1'; REDIS_HOST='127.0.0.1'; REDIS_PORT=[string]$RedisPort
    REDIS_DATABASE=[string]$RedisDatabase; REDIS_PASSWORD=$null; SA_TOKEN_JWT_SECRET=$secrets.STELLAR_TEST_JWT
    STORAGE_TYPE='local'; MYSQL_HOST='127.0.0.1'
}
foreach ($key in 'MYSQL_PORT','MYSQL_DB','MYSQL_USER','MYSQL_PASSWORD') { $javaEnv[$key] = $ai[$key] }
$modulePorts = [ordered]@{ 'user-service'=$ports.User; 'content-service'=$ports.Content
    'ai-service'=$ports.Ai; 'gateway-nacos-sentinel'=$ports.Gateway }
foreach ($module in $modulePorts.Keys) {
    $environment = $javaEnv.Clone()
    $environment.SERVER_PORT = [string]$modulePorts[$module]
    if ($module -eq 'ai-service') {
        $environment.AI_INTERNAL_SECRET = $ai.AI_INTERNAL_SECRET
        $environment.AI_SECRET_MASTER_KEY = $ai.AI_SECRET_MASTER_KEY
        $environment.AI_PYTHON_BASE_URL = "http://127.0.0.1:$($ports.Python)"
    }
    if ($module -eq 'gateway-nacos-sentinel') {
        $environment.SERVER_SSL_ENABLED = 'true'
        $environment.SERVER_SSL_KEY_STORE_TYPE = 'PKCS12'
        $environment.SERVER_SSL_KEY_STORE = ([uri]$store).AbsoluteUri
        $environment.SERVER_SSL_KEY_STORE_PASSWORD = $secrets.TLS_PASSWORD
    }
    $javaArgs = @('-Xmx384m','-Dfile.encoding=UTF-8','-jar',('"{0}"' -f $jars[$module]),'--spring.profiles.active=test')
    Start-StellarProcess $module $modulePorts[$module] $java $javaArgs $runtime $environment
}
Wait-StellarEndpoint "http://127.0.0.1:$($ports.Python)/health"
foreach ($port in $ports.User,$ports.Content,$ports.Ai) { Wait-StellarEndpoint "http://127.0.0.1:$port/actuator/health" }
Wait-StellarEndpoint "$($state.Origin)/actuator/health" 90 $certificate
Write-Host "星笺 SUT 已就绪：$($state.Origin)/ai/qa"
