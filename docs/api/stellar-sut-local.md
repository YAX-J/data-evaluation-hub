# 星笺 SUT 本地回归

查看 [S1、S2 双版本实测结果](stellar-qa-live-20261214.md) 和 [星海问答接入现状与开发计划](stellar-qa-plan.md)。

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

仅 Python 应用有变化时，可通过 `-PythonSourceRoot` 指定受信任的历史源码目录，目录下须有 `app/main.py`。脚本从该目录启动应用并计算构建摘要。虚拟环境、四个 JAR、测试配置、题集和来源核验仍使用 `-StellarRoot`，需确认这些依赖对两个版本一致。切换前用原参数加 `-Stop`，再从当前检出启动候选。新运行目录可通过 `-OllamaModelDirectory` 复用本地模型文件。

默认绑定 8101、8102、8107、8200 和 18443，Hub 继续使用 8080。-PortOffset 对这五个端口统一平移。SUT 原点随端口变更，评测端的绑定需要对应更新。-Namespace 默认为 stellar-hub-sut-local，-NacosConfigFile 可覆盖 Nacos 登录文件。已有 Ollama 可通过 -OllamaPort 复用，缺少模型时下载固定标签。脚本只在本地测试 Python 进程注入模型配置，记录实际标签和摘要。

运行目录存放日志、PID、证书、信任库以及后续报告；tls.env.local 存放本机 TLS 私钥库和测试 JWT 的口令。复用该目录时保留证书和 JWT 密钥，已登记的项目凭证才能继续使用。用相同参数加 -Stop 停止由该脚本拥有的进程；已存在的 Ollama 服务可以继续运行。

## 首次接入 Hub

已具备 Vault 和精确原点绑定的 Hub 可以直接进入「固定套件与双版本运行」。若密钥与中间件配置分开放置，为凭证通道另传 `-VaultEnv`，仅从中读取 `HUB_VAULT_KEY_V1` 和 `HUB_INFERENCE_SIGNING_KEY`。两处定义冲突时停止启动。

1. 在 Hub 本机配置里启用 HUB_VAULT_ENABLED，设置 HUB_VAULT_KEY_V1 为 Base64 编码的 32 字节随机值，设置 HUB_INFERENCE_SIGNING_KEY 为双方共享的专用随机值。沿用已有 Vault 时保留现有加密密钥与版本。将 HUB_INFERENCE_CREDENTIAL_SERVICE 设置为 https://127.0.0.1:58443。用 Start-LocalServices.ps1 启动正常的四个 Hub 服务。
2. 需要本机独立 HTTPS 凭证端口时，用下列脚本启动额外的控制面实例。它和主控制面共用测试数据库、Vault 密钥和推理签名密钥，后台任务由主实例执行。已有满足相同条件的直连 HTTPS 凭证通道可以复用。
3. Initialize 通过星笺测试网关登记读者，再通过 Hub 网关创建隔离项目和加密凭证。已有项目可传 -ProjectId。生成的 hub-connection.json 保存项目 ID、凭证引用、源站和显式指定的登录配置路径，实际 JWT 保存在 Vault。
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

## 固定套件与双版本运行

使用项目测试账号时，在本机未纳入版本管理的配置文件中提供 `HUB_USERNAME` 和 `HUB_PASSWORD`，用 `-MiddlewareEnv` 指向该文件。未提供这两个键时兼容 `HUB_BOOTSTRAP_USERNAME` 和 `HUB_BOOTSTRAP_PASSWORD`，登录失败不会切换账号。准备数据、登记 SUT、发起评测和读取报告仍按 Hub 的项目权限分别校验。客户端不需要 ClickHouse 凭证。

碰到登录 POST 返回 401 时，先确认网关对应的部署和账号。匿名访问 `/api/v1/auth/me` 返回 401 是正常的。登录配置依次使用显式 `-MiddlewareEnv`、本机 `hub-connection.json` 的 `middlewareEnv` 绝对路径、仓库 `config/middleware.env.local`。已保存的配置路径仅供同一 Hub 原点使用。已有账号改初始化配置不会重置密码。

`Prepare` 先调用星笺核验公开来源，再准备不可变资产，不预热或调用模型。仅对已经人工核实不含敏感字段的公开 `holdout_v3` 使用本流程。首次建集会将该确认作为隐私声明提交，并等待防泄漏扫描通过。运行目录下的 `assets/` 以 Hub 原点、项目 ID 与快照的联合摘要命名索引文件，记录已发布的数据版本、内容摘要、套件和指标绑定。并发准备同一快照时若遇到文件锁冲突，等待首次准备完成后再执行。

```powershell
# 以下命令使用首次接入时生成的 hub-connection.json。
# 没有该文件时，可在参数中加入 ProjectId 和已绑定该原点的 CredentialId。
$options = @{ RuntimeDirectory = $runtime; MiddlewareEnv = $envFile }
$session = Get-Date -Format 'yyyyMMdd-HHmmss'
$baseline = "$runtime/runs/$session-base"
$candidate = "$runtime/runs/$session-candidate"

# 准备可单独进行。直接 Run 也会按需准备。
./scripts/Invoke-StellarHoldout.ps1 @options -Action Prepare
./scripts/Invoke-StellarHoldout.ps1 @options -Action Run -RunDirectory $baseline

# 实际部署并启动候选版本后，保留同一测试项目、来源、证书与凭证绑定。
./scripts/Invoke-StellarHoldout.ps1 @options -Action Run -RunDirectory $candidate -BaselineDirectory $baseline

# 稳定性或延迟复测强制实际推理，跳过预测缓存读写。
./scripts/Invoke-StellarHoldout.ps1 @options -Action Run -PerformanceMode

# 只重导已经完成的原任务，包含该任务绑定的基线对比。
./scripts/Invoke-StellarHoldout.ps1 @options -Action Export -RunDirectory $candidate
```

- 每次 `Run` 核对来源、数据版本和套件，提交独立全量任务。题面、证据清单、语料、实际导入内容、指标版本或配置变化时，带旧基线的命令会在模型预热前停止。去掉 `-BaselineDirectory` 后准备新快照并建立新基线。既有快照和报告保留。跨运行目录可以从同项目的新版基线清单恢复资产绑定。
- [启动脚本](../../scripts/Start-StellarSut.ps1) 按四个 JAR 和 Python 应用源码生成构建摘要。旧启动记录需传 `-StellarBuild` 指定实际部署的构建标识。该参数只记录版本，不能代替部署。构建、模型摘要、语料、检索配置、端点及凭证引用一致时复用启用的 SUT。相同 SUT 的两轮仅表示复跑。
- 调用使用 `http-rest`、RAW Authorization、`topK=5` 和响应路径 `$.data`。请求模板只映射 `question` 和 `topK`。每次运行写入 `run.json`、题集、来源清单和校验凭据。首次接入如需更换服务端口，请同步调整凭证原点绑定。
- `Export` 按项目、任务和 SUT 请求 [逐样本 JSONL](README.md)，核对版本、EVAL 分区、16 个题号和预测绑定。新归档自带题集与来源清单，重导无需启动星笺。旧归档缺少快照时仍需原检出，只有摘要一致才可重导。旧任务不能跨套件追认成基线。
- `predictions.jsonl` 保留 Hub 导出的完整行，正文从 `prediction.output` 读取。同步生成 `scores.json`、`evaluation.json`、`report.json`、`report.md`、`citations.json` 和 `citations.md`。`observations.json` 分别统计实际推理样本、缓存命中和未知观测，非模型内部调用次数。性能模式不允许命中或未知观测。
- 指定基线时另生成结构对比 `comparison.json`、`comparison.md`。S4 套件还会生成正文对比 `citation-comparison.json`、`citation-comparison.md`。由 Hub 按样本 ID 与输入指纹配对，脚本再核对完整性与逐题分差。结构或正文核验失败会保留有效的对比结果并以非零退出。结构分数不代表语义正确率。未完成任务、缺失明细或配对不全时不报告成功。

## S4 结构与正文引用双指标

评测引擎需已加载 [StellarCitationEvaluator](../../hub-eval-engine/src/main/java/com/hub/eval/evaluator/deterministic/StellarCitationEvaluator.java)。首次运行按新样本和两项指标的版本、配置计算快照，创建新数据版本和套件。先重跑基线，再切换星笺构建，用同一套件重跑候选。实测两版时均加 `-PerformanceMode`。旧单指标任务仍可单独重导。

```json
{
  "evaluatorIds": ["hub.metric.json-schema", "hub.metric.stellar-citation"],
  "config": {
    "benchmark": "native",
    "metrics": {
      "hub.metric.stellar-citation": {
        "ignoreWhitespace": true,
        "requireSourceVersion": false
      }
    }
  }
}
```

- `reference` 保存结构 Schema。`gold.answerable` 声明作答预期。可答题的 `gold.sources` 逐篇保存 `kind`、`id`、`version` 和 `quotes`，另留 `gold.expectedAnswer` 供复核。原生 Benchmark 将 `reference` 和 `gold` 从推理输入移除。请求模板只发送 `question`、`topK`。
- 仅用于指定文章原句抽取。每段须以空格和 `[编号]` 结尾，段间空一行，编号从 1 起算。引用须指向对应文章的返回片段，原句须包含在片段内，各来源的冻结证据均须被覆盖。默认仅忽略排版空白，保留标点和字序。当前星笺片段不携带版本，运行前由来源证明校验。响应提供 `version` 时始终检查，开启 `requireSourceVersion` 后缺失也判失败。
- 应拒答题允许返回候选片段，状态须为 `refused` 且 `evidenceSufficient=false`。正文必须匹配 `gold.refusals` 中一条完整模板。缺失来源的题目另存 `gold.absentTitles`，可使用对应书名的拒答语。新增有效话术需复核并更新套件。此规则不评价一般改写答案的语义。
- 两项独立计分。引用规则全部通过得 1，否则得 0，在 `scores.json` 的 `reasons` 查看失败原因。评判异常会保留独立的错误状态。Hub 任务成功完成但基线有零分时，核对已导出的明细后仍可将其指定为候选的基线。

用 S1 两份历史重导和 S4 新导入文件做独立回放，可执行下列命令。留出题与预测只保存在本机。

```powershell
$root = (Resolve-Path 'target/stellar-live-1214/reexport').Path
$dataset = (Resolve-Path 'target/stellar-s4-20261214/prepare/dataset.jsonl').Path
mvn -pl hub-eval-engine -am test "-Dtest=StellarCitationEvaluatorTest,SutAdaptersTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dstellar.replayRoot=$root" "-Dstellar.citationDataset=$dataset"
```

本机结果见 [S4 真实双版本联调](stellar-qa-s4-live-20261214.md)。

## S5 单题证据与语义复核

2026-12-15 的[真实环境联调记录](stellar-qa-s5-live-20261215.md)包含两个版本的证据核对、独立测试任务标识、复核隔离结果和部署注意事项。

使用包含 V9 迁移的评测引擎和对应新版 `hub-web`。原有评测任务保留推理断点并能读取冻结样本时，可以直接查看。早期未保存 `gold` 的样本会显示预期未标注。

1. 打开评测详情的「基线对比」，选择同一套件下的基线、左右被测版本和正文引用指标。分差升序排列，从负分差样本点「对比证据」。在「样本评分」或「难例与回流」也可点「查看证据」只看一侧。
2. 核对冻结问题、来源、版本和预期原句。左右两侧按段落位置标出正文变化，点击正文编号可展开对应片段，逐字命中时高亮原句。片段按返回顺序编号，未被引用的候选不代表正文证据。结构错误、证据不符、待语义复核和调用失败分别展示。
3. 有 `ARENA_REVIEW` 权限时，在对应版本下判断语义，写明依据。拒答需明确核对正文是否夹带事实。调用失败或空答案不接受语义复核。历史按最新意见在前展示，自动分保持不变。旧指纹提交失败时重新加载证据并核对。复核不会生成回流草稿，留出题禁止进入开发难例库。

离线复核接口回放使用 S4 归档目录中的 `prepare/dataset.jsonl` 和两份 `predictions.jsonl`，以测试替身提供数据源。数据库集成测试 `AnswerReviewStorageIT` 使用 `HUB_IT_PG_URL`、`HUB_IT_PG_USERNAME`、`HUB_IT_PG_PASSWORD` 指定的测试库，在随机临时 Schema 内迁移和写入合成记录，用后清理。

```powershell
$archive = (Resolve-Path 'target/stellar-s4-20261214').Path
mvn -pl hub-eval-engine -am test "-Dtest=AnswerEvidenceServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dstellar.evidenceRoot=$archive"
```

前端启动后，在 `hub-web` 下将 `E2E_BASE_URL` 设为前端地址，运行 `npm run test:e2e -- answer-evidence.spec.ts`。该用例拦截 API，用独立构造题验证双版本退化定位与拒答提交，不会写入真实项目。

## S6 独立开发集难例回流

本机两轮演练的逐题结果与可复核任务标识见 [S6 联调记录](stellar-qa-s6-feedback-20261215.md)。

[Playwright 演练](../../hub-web/e2e/stellar-feedback.spec.ts)会新建独立测试项目，通过真实 Hub 网关、控制面、评测引擎和页面完成回流与复测。仅被测端使用[两条受控问答路径](../../hub-web/e2e/fixtures/stellar-qa.ts)，不消耗模型 Token。正常端引用唯一片段 `[1]`，错号端改成 `[2]`。另有一道拒答题作为对照。题目均为虚构内容，测试不读取星笺留出集。

在同机运行评测引擎和 Playwright，使用支持 S5 的前端、启用分析查询的评测引擎和允许创建项目的本地测试账号。选一个空闲且已列入评测引擎 `hub.inference.private-origins` 的回环端口。例如使用 55902 时，应在保留已有条目的同时为该测试环境配置精确原点 `http://127.0.0.1:55902`。用例自行监听和释放端口，端口已用时会失败。不要为演练放开其他地址。

在 `hub-web` 目录运行。通过本机环境提供 `E2E_USERNAME`、`E2E_PASSWORD`，不要将凭证写入仓库。使用已安装的 Chrome 时可以设置 `E2E_BROWSER_CHANNEL=chrome`。

```powershell
$env:E2E_BASE_URL = 'http://127.0.0.1:5173'
$env:E2E_STELLAR_PORT = '55902'
$env:HUB_E2E_EVIDENCE_DIR = (New-Item -ItemType Directory -Force ../target/stellar-feedback).FullName
npm run test:e2e -- stellar-feedback.spec.ts
```

未设置 `E2E_STELLAR_PORT` 时本用例跳过。确认输出为 `1 passed`，并检查 `stellar-feedback-*.json` 中的 `passed` 和 `mode`。文件记录任务、版本、内容摘要、父血缘、分区、两轮逐题分差与实际复测链接标识，不保存请求头和问答正文。每次运行创建新项目，项目内的重复回流检查使用原任务及原样本。

1. 在「基线对比」选择正文引用指标，打开退化行核对越界编号。两版的结构分应保持一致。
2. 在「难例与回流」只选错号题，目标选择原开发数据集。刷新时检查导入任务及草稿标识。同键重试复用原草稿，另起新键重复回流应返回 409。
3. 确认草稿仅含原分区的选中样本，父版本、评测任务和错误标签可追溯。通过发布向导执行防泄漏扫描和隐私复核。仅对本用例的虚构资料执行自动确认。发布后核对 `hardcases` 分支。
4. 为新版本创建新套件，先跑错号端再跑正确端，在该套件内比较两次全量任务。回到原难例行检查「已复评」和两个报告链接。受控分差验证回流链路，不用于衡量真实业务提升。真实星笺复测需单独核对两版构建、语料和真实调用证据。

## S3 用量计量与回放

[四轮真实模型实测](stellar-qa-s3-live-20261214.md) 验证了两层缓存的区别。`-PerformanceMode` 跳过 Hub 预测缓存，星笺仍可复用进程内的向量。需要复测嵌入和对话的完整用量时，先在空闲的专用测试环境重启星笺 Python 应用，再执行性能复跑。仅切换 Hub 版本不会清空星笺向量缓存。

发起新版 `Run` 前，评测服务须运行支持 [REST 用量映射](README.md) 的构建。脚本把 `usageMapping` 计入版本指纹并保存到 `run.json`。首次运行会登记新 SUT，继续复用原套件。旧归档使用原任务重导，不会根据响应补记历史用量。

星笺的 `$.data` 成为预测输出。脚本只映射 `usage` 顶层的 `promptTokens`、`completionTokens`、`totalTokens` 和 `usageComplete`。输出保留 `modelCalls` 供追溯，分模型计数不参与二次求和。嵌入和对话的单价可能不同，未提供可靠的统一单价时不估算实调费用。

| 查看位置 | 含义 |
| --- | --- |
| `predictions.jsonl` 的 `prediction.inputTokens`、`outputTokens`、`usageComplete` | 预测本身的已知用量与完整性。缓存命中仍保留首次预测的值 |
| `evaluation.json` 的 `actualTokens` | 任务已知预算消耗。实调已知的输入和输出计入预算，命中缓存的本次 SUT 增量为零 |
| `observations.json` 的 `usage` | `incompleteSamples` 统计预测用量不完整的样本，`unmeteredSamples` 统计断点累计消耗不完整的样本。存在后者时总量为空 |
| `report.json` 的 `usage` | 任务累计计量。脚本逐题汇总 `reporting.billedInputTokens` 和 `billedOutputTokens` 与报告核对，避免把缓存或续跑重复计入 |

默认 `mvn test` 使用两轮取值一致的[脱敏计数样例](../../hub-eval-engine/src/test/resources/stellar/usage.jsonl)。要回放 12 月 11 日的两个原任务，指定 S1 重导目录，目录下需有 `20261211-134331-44e9b733/predictions.jsonl` 和 `reusable-20261211-134743/predictions.jsonl`。

```powershell
$root = (Resolve-Path 'target/stellar-live-1214/reexport').Path
mvn -pl hub-eval-engine -am test "-Dtest=StellarUsageReplayTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dstellar.replayRoot=$root"
```

回放只将归档中每题的用量发给本机回环 HTTP 测试服务，经过真实适配器、预算计算及断点序列化，在写入数据库前校验。每轮 16 题，输入 28,420、输出 282、合计 28,702。此过程不调用模型、不更新历史账目。

## S7 真实开发回归

[S7 实测报告](stellar-qa-s7-dev-20261215.md) 使用独立的 [dev-v1 题集](../../scripts/stellar-dev/questions.json)。每行依次为问题、文章 ID、该文章的原文片段。多来源题用下一个数字切换文章，拒答题只列限定来源。准备阶段对照星笺公开可见性、文档摘要、标题解析和原句，同时排除与留出题规范化后相同的问题及留出正例文章。留出集只用于隔离检查，不导入开发数据集。

### 重建输入和重导已完成的任务

使用 PowerShell 7.4+、Node 22+ 和星笺自己的 Python 虚拟环境。在 Hub 根目录运行。以下命令沿用本机 2026-12-15 测试环境，其他部署请调整路径和本机 Hub 原点。

```powershell
$dir = 'target/stellar-dev-v1'
./scripts/Invoke-StellarDev.ps1 -Action Prepare -Directory $dir
./scripts/Invoke-StellarDev.ps1 -Action Report -Directory $dir -HubOrigin http://127.0.0.1:5173 -MiddlewareEnv target/recovery-runtime/config/middleware.env.local
```

`Prepare` 需要星笺测试环境的公开内容服务、投影库及 `target/stellar-sut-runtime/stellar-services.json`。输出 `strict.jsonl`、`open.jsonl` 和 `proof.json`。脚本按 [冻结摘要](../../scripts/stellar-dev/dev-v1.lock.json) 检查公开语料、留出文件原始字节及两份输入。不符时停止，先核对星笺检出、换行和文章更新，变更题集应单独建版。

`Report` 只需上述文件与 Hub 项目访问权。默认使用 [本次运行清单](../../scripts/stellar-dev/run-20261215.json)，可用 `-Manifest` 指向同一开发集的新任务清单。脚本核对数据、套件、实调、模型配置指纹、两端逐题评分、Token、复核和回流链接。输出 `comparison.json`，含全量与复测分组、逐题得分和耗时，不包含答案与评审人员。两步均不调用模型。已归档目录可直接执行第二步。

### 新一轮真实模型评测

1. 在同一项目复用已核对的发布版本和套件。首次使用时分别导入两份 JSONL 至独立 TEXT 数据集，仅使用 EVAL，逐条核对并完成防泄漏扫描、隐私审核和发布。
2. 两套件都选 `native` 和 `hub.metric.json-schema`。35 题严格组增加 `hub.metric.stellar-citation`，配置 `ignoreWhitespace=true`、`requireSourceVersion=false`，来源版本由准备步骤校验。15 题开放组只使用结构指标。
3. 用上述 HTTPS REST 登记，只映射 `question ← $.prompt` 和 `topK ← $.topK`，保留 S3 用量映射。先验证基线进程实际构建与模型摘要。每个套件单独创建单 SUT 任务，并发 1、采样率 1、性能模式开启。本次每题预留 6,000 Token 预算。
4. 在基线严格组复核确有证据的错误，按 S6 操作回流、核对父版本与样本、扫描审批发布。创建同评分规则的复测套件，先跑基线。共用网关时必须确认基线任务结束再切换服务进程，核对候选构建、模型和语料后，在三个原套件上分别跑候选。
5. 按实际任务更新清单副本，`feedback.ids` 只填本次已复核并回流的题号，`additionalReviews` 可选。运行 `Report`，检查所有退化项和复测明细。追加复核不会覆盖自动指标。

## S8 问答质量

从已成功的评测详情进入「问答质量」，按题型和被测版本查看复核覆盖、误拒、应拒未拒以及自动评分与复核结论的分歧。可选择同套件基线对比并导出 JSON。详见 [S8 统计口径、联调结果与浏览器回放](stellar-qa-s8-quality-20261215.md)。

## 脚本测试

在 Hub 仓库根执行 `node --test scripts/tests/*.test.mjs` 和 `python -B scripts/tests/test_stellar_dev.py`。星笺用例使用合成文档和回环 HTTP 服务，不访问实际模型或数据库。真实双版本联调另按上面的步骤执行。

本地 HTTPS 凭证通道可用 `Start-StellarCredentialBridge.ps1 -Stop` 停止。
