# 星笺 SUT 本地回归

验收从 Hub 网关发起，星笺 HTTPS 网关将请求转发给测试环境里的 Qwen3 4B。Qwen3 Embedding 0.6B 生成 1024 维向量，星笺以本机 MySQL 和内容服务提供的公开语料做内存检索。流程使用 Ollama 的本机 API。

## 前置条件

- Windows、PowerShell 7.4 或以上、JDK 21、Node.js 22 或以上、Ollama。将 JDK 的目录设置为 JAVA_HOME，其他工具加入 PATH。
- 星笺仓库已包含指定来源问答的原句抽取与引用编号核对。星笺 stellar-ink-ai/.venv 已安装 Python 依赖，stellar-ink-server 下四个服务均已构建出可执行 JAR。测试库已导入与 holdout_v3 来源清单匹配的原文和版本。
- 本机运行 Nacos 3、MySQL、Redis，以及 Hub 所需的 PostgreSQL、Kafka、对象存储和 ClickHouse。Hub 的连接配置格式见本仓库 config/middleware.env.example 和 config/nacos.env.example。用于验收的 Hub 数据库和星笺测试数据库应当是独立于生产的数据环境。
- 星笺 stellar-ink-ai/.env 提供 MYSQL_HOST、MYSQL_PORT、MYSQL_DB、MYSQL_USER、MYSQL_PASSWORD、AI_INTERNAL_SECRET 和 AI_SECRET_MASTER_KEY。可用 -StellarEnvFile 选择私有配置文件。MySQL 仅接受本机地址。Redis 脚本参数默认为 6379、数据库 5，需与本机环境匹配。

## 启动星笺

```powershell
$stellar = 'D:/myproject/stellar-ink'
$runtime = 'target/stellar-sut-runtime'
./scripts/Start-StellarSut.ps1 -StellarRoot $stellar -RuntimeDirectory $runtime -RedisPort 56379
```

默认绑定 8101、8102、8107、8200 和 18443，Hub 继续使用 8080。-PortOffset 对这五个端口统一平移。SUT 原点随端口变更，评测端的绑定需要对应更新。-Namespace 默认为 stellar-hub-sut-local，-NacosConfigFile 可覆盖 Nacos 登录文件。已有 Ollama 可通过 -OllamaPort 复用，缺少模型时下载固定标签。脚本只在本地测试 Python 进程注入模型配置，记录实际标签和摘要。

运行目录存放日志、PID、证书、信任库以及后续报告；tls.env.local 存放本机 TLS 私钥库和测试 JWT 的口令。复用该目录时保留证书和 JWT 密钥，已登记的项目凭证才能继续使用。用相同参数加 -Stop 停止由该脚本拥有的进程；已存在的 Ollama 服务可以继续运行。

## 首次接入 Hub

已具备 Vault 和精确原点绑定的 Hub 可以直接进入「全量运行与重导」。

1. 在 Hub 本机配置里启用 HUB_VAULT_ENABLED，设置 HUB_VAULT_KEY_V1 为 Base64 编码的 32 字节随机值，设置 HUB_INFERENCE_SIGNING_KEY 为双方共享的专用随机值。沿用已有 Vault 时保留现有加密密钥与版本。将 HUB_INFERENCE_CREDENTIAL_SERVICE 设置为 https://127.0.0.1:58443。用 Start-LocalServices.ps1 启动正常的四个 Hub 服务。
2. 需要本机独立 HTTPS 凭证端口时，用下列脚本启动额外的控制面实例。它和主控制面共用测试数据库、Vault 密钥和推理签名密钥，后台任务由主实例执行。已有满足相同条件的直连 HTTPS 凭证通道可以复用。
3. Initialize 通过星笺测试网关登记读者，再通过 Hub 网关创建隔离项目和加密凭证。已有项目可传 -ProjectId。生成的 hub-connection.json 只保存项目 ID、凭证引用和源站，实际 JWT 保存在 Vault。
4. 用同一信任库为评测 JVM 配置信任。把凭证引用绑定到星笺确切原点，并登记同一个私有原点。下列启动命令适用于独立验收环境，参数中的私有原点列表用于这套环境。按已有启动记录停止四个 Hub 服务后再启动。

```powershell
$hubBuild = 'target/local-services/<本机构建目录>'
$hubConfig = './config'
$envFile = Join-Path $hubConfig 'middleware.env.local'
./scripts/Start-StellarCredentialBridge.ps1 -RuntimeDirectory $runtime -MiddlewareEnv $envFile -ControlPlaneJar (Join-Path $hubBuild 'jars/hub-control-plane.jar')
./scripts/Invoke-StellarHoldout.ps1 -Action Initialize -RuntimeDirectory $runtime -MiddlewareEnv $envFile

$connection = Get-Content "$runtime/hub-connection.json" -Raw | ConvertFrom-Json
$stellarState = Get-Content "$runtime/stellar-services.json" -Raw | ConvertFrom-Json
$jvm = @("-Djavax.net.ssl.trustStore=$($stellarState.TrustStore)", '-Djavax.net.ssl.trustStorePassword=changeit')
$evaluation = @(
    "--hub.inference.private-origins[0]=$($connection.origin)",
    "--hub.inference.credential-origins[$($connection.credentialId)]=$($connection.origin)"
)
./scripts/Start-LocalServices.ps1 -BuildDirectory $hubBuild -ConfigDirectory $hubConfig -EvaluationJvmArguments $jvm -EvaluationArguments $evaluation
```

BuildDirectory 使用 Start-LocalServices.ps1 的目录约定，包含 jars/hub-control-plane.jar、jars/hub-pipeline.jar、jars/hub-eval-engine.jar 和 jars/hub-gateway.jar。使用默认的 Nacos 模式时，先备齐 Hub 各服务在对应命名空间和分组里的配置。已经通过其他方式启动 Hub 时，可用相同的 JVM 和 Spring 参数配置评测服务。信任库仅含公开证书，changeit 是该信任库的固定口令。

如果本机尚未归档可执行 JAR，可以从仓库根目录构建并按上述目录约定复制。

```powershell
mvn -B -Pisolated-build -DskipTests package
$hubBuild = Join-Path 'target/local-services' (Get-Date -Format 'yyyyMMdd-HHmmss')
$jars = (New-Item -ItemType Directory -Path (Join-Path $hubBuild 'jars') -Force).FullName
foreach ($module in 'hub-control-plane','hub-pipeline','hub-eval-engine','hub-gateway') {
    $jar = @(Get-ChildItem "target/isolated-build/$module" -File -Filter "$module-*.jar")
    if ($jar.Count -ne 1) { throw "请核对 $module 的可执行 JAR" }
    Copy-Item -LiteralPath $jar[0].FullName -Destination (Join-Path $jars "$module.jar")
}
```

## 全量运行与重导

```powershell
./scripts/Invoke-StellarHoldout.ps1 -RuntimeDirectory $runtime -MiddlewareEnv $envFile

# 已有按源站绑定的凭证可直接复用，省去 Initialize。
./scripts/Invoke-StellarHoldout.ps1 -RuntimeDirectory $runtime -MiddlewareEnv $envFile -ProjectId '<项目 UUID>' -CredentialId '<凭证 UUID>'

# 从原任务重新读报告和样本，不重新提交任务。
./scripts/Invoke-StellarHoldout.ps1 -Action Export -RuntimeDirectory $runtime -MiddlewareEnv $envFile -RunDirectory "$runtime/runs/<运行目录>"
```

每次 Run 都先用星笺校验当前公开原文、版本和证据，再创建新数据集版本、SUT 版本、套件和父任务。冻结题集及来源清单快照保存在运行目录，便于后续重导。调用配置为 http-rest、RAW Authorization、topK=5、响应路径 $.data。

脚本等待 Hub 完成后导出 report.md、report.json、scores.json、evaluation.json。随后只读查询当前项目、数据版本和 SUT 版本的 ClickHouse 记录，生成 predictions.jsonl 和正文引用验收文件 citations.md、citations.json。每条正文编号须指向正确文章中包含该原句的片段，正文还须覆盖冻结来源清单里的直接证据。ClickHouse 读取要求本机地址和本轮 Hub 对应的账号。失败时命令返回非零，保留已生成的报告和运行记录。

本地 HTTPS 凭证通道可用 Start-StellarCredentialBridge.ps1 -Stop 停止。
