# data-evaluation-hub（数据·评测中心）

[五阶段进度、监控告警、持续压测与联合容灾演练](./docs/上线阶段与运维验收.md)

> 面向全组织多项目通用的 **Java 21 企业级数据工程与自动化评测底座**，践行“**跨项目通用、插件化扩展、数据驱动评测、评测反哺数据**”核心理念。

---

## 仓库目录结构

```text
data-evaluation-hub/
├── AGENTS.md                       # 工程协作规范、架构红线与编码约定
├── .agents/skills/                 # 项目专属 Agent Skills（脚手架/适配器/算子/评测/门禁）
├── docs/                           # 建设规划方案与接口契约文档
│   ├── 数据评测中心综合建设规划方案.md
│   └── api/                        # OpenAPI 规范与外部集成契约文档
├── docker/                         # 本地应用编排（四服务 + 控制台 + 可选 Nacos），不启动中间件
├── hub-gateway/                    # Spring Cloud Gateway 独立网关
├── hub-clients/                    # 内部 OpenFeign 客户端公共库
├── hub-core/                       # 领域模型、数据契约和接口规范，不包含业务逻辑
├── hub-infra/                      # 无业务逻辑的公共安全与持久化基础设施
├── hub-logging/                    # 网关与业务服务共用的日志脱敏配置
├── hub-control-plane/              # Spring Boot 3 控制面（项目空间/RBAC/版本血缘/调度编排）
├── hub-pipeline/                   # 数据加工、去重、PII 脱敏与合成数据算子引擎
├── hub-eval-engine/                # 多维度自动化评测引擎、裁判消偏与质量门禁判定
├── hub-sdk/                        # 业务项目接入 Java SDK（Maven Starter）与 CLI 工具
└── hub-web/                        # 前端可视化控制台（React 19 + TypeScript）
```

## 前端启动

要求 Node.js >= 22.12。从仓库根目录进入 `hub-web` 后执行：

```powershell
cd hub-web
npm ci
Copy-Item .env.example .env.local
npm run dev
```

访问 `http://127.0.0.1:5173`。前端命令与依赖统一维护在 `hub-web/package.json`，仓库根目录不提供 npm 命令入口。在 `hub-web` 中运行 `npm run check` 可完成类型检查、接口契约检查（`api:check` 逐字节比对）、113 项单测与生产构建。Windows 检出若把 `docs/api/openapi.json` 转成 CRLF，`api:check` 会失败但契约语义并无差异；根 `.gitattributes` 已固定 `*.json` 为 LF，重新检出或规范化换行后即可通过。

后端提供 Java 21 多模块 Maven 构建和四个独立 Spring Cloud 应用。F2.1 已实现真实本地账号、持久化会话、项目与成员、四角色 RBAC、配额和审计，可通过网关联调登录与空间设置；F2.3~F6.4 的核心业务 API 已实现，覆盖持久化任务、数据集与不可变版本、防泄漏与受控共享、DAG 加工、SUT 与推理、套件与评测、裁判与盲测、报告与难例回流、质量门禁及 SDK/CLI。部署与升级步骤见 [微服务架构方案](./docs/architecture/微服务架构方案.md) 与 [开发与修改提示词](./docs/%E5%BC%80%E5%8F%91%E4%B8%8E%E4%BF%AE%E6%94%B9%E6%8F%90%E7%A4%BA%E8%AF%8D.md) 的 R2。首次管理员和安全配置见 [控制面说明](./hub-control-plane/README.md)，前端连接见 [hub-web/README.md](./hub-web/README.md)。

## 后端构建与核心实现

要求 JDK 21 与 Maven 3.9+，确保 `JAVA_HOME` 指向 JDK 21。在仓库根目录执行：

```powershell
mvn -B -Pisolated-build clean verify
mvn dependency:tree -Dverbose
```

默认构建覆盖 12 个 Maven 工程（根 POM 与 11 个子模块）。`verify` 执行 Spotless、Checkstyle 和 JaCoCo 报告。使用 `database-it`、`dataset-it` 和 `middleware-it` profile 运行对应的 `*IT` 用例，并配置所需的专用测试库、对象存储和服务地址。`DockerSandboxIT` 需要可用 Docker 和 `HUB_IT_SANDBOX_IMAGE`。百万行基准需要 `HUB_IT_CLICKHOUSE_LOCAL` 与 `HUB_IT_BENCHMARK=1`。`isolated-build` 将产物写入独立目录，避免现有服务占用 JAR 或日志。

后端统一采用 **Spring Boot 注解开发**，模型使用 Lombok `@Data`。`hub-core` 集中定义领域模型、DTO、VO、BO、数据契约和接口规范，模型仅检查字段约束并维护集合不可变性；业务服务、内部客户端与 SDK 直接依赖 core 复用，业务服务另依赖 `hub-infra` 复用共享安全过滤器与 SQL 注入策略。`hub-pipeline` 的 `DataSampleService`、`DataContractService` 实现样本指纹和字段映射；`hub-control-plane` 的 `DatasetVersionService` 校验版本血缘与存储地址。业务服务使用 `@Service` / `@Validated`，自动配置位于各业务模块。

创建和恢复模型不会自动计算或验证内容指纹，使用前须通过 `DataSampleFactory.create` / `verify`；字段提取通过 `DataContractMapper` 接口调用。F1.2 定义 SUT、逐条/批量算子、单点/成对评测接口及门禁规则契约；实际适配器、内置算子、评测指标与门禁判定已在 `hub-pipeline` 和 `hub-eval-engine` 落地（D5~D12）。详见 [hub-core/README.md](./hub-core/README.md)、[插件 SPI 契约](./docs/api/plugin-spi.md)、[hub-pipeline/README.md](./hub-pipeline/README.md) 与 [hub-control-plane/README.md](./hub-control-plane/README.md)。服务实现之间禁止 Maven 依赖，内部调用通过 hub-clients 或事件契约交互；存储与数据库基线由 F1.3 接入本机已有中间件。

### 工程护栏

```powershell
mvn -B -Pisolated-build spotless:apply     # 清理未使用导包、行尾空白并补文件尾换行
mvn -B -Pisolated-build spotless:check     # verify 阶段自动执行
mvn -B -Pisolated-build checkstyle:check   # verify 阶段自动执行，配置见 config/checkstyle.xml
pwsh -NoProfile -File scripts/Verify-All.ps1 -IncludeEndToEnd
pwsh -NoProfile -File scripts/Verify-All.ps1 -Strict -SkipDocker -IncludeEndToEnd
```

`Verify-All.ps1` 逐项执行构建与单测、SDK 依赖边界、各集成测试 profile、ClickHouse 基准、Docker 编排与沙箱以及前端检查。加上 `-IncludeEndToEnd` 会检查 E2E 所需配置并运行 Playwright。脚本在汇总中列出缺少依赖而跳过的步骤。每次执行生成 `target/verification/<UTC时间>-<提交前缀>/summary.json`，包含测试计数、跳过项和四服务 JAR 的 SHA-256。演练所需的两个 SUT、故障注入边界与制品复核见[上线演练指南](./docs/上线演练指南.md)。

`-Strict` 要求已选步骤及其测试全部执行。步骤失败返回 1，只有环境或 Maven 用例跳过时返回 2。`-SkipDocker` 可显式选择非容器验收范围。

`scripts/Start-LocalServices.ps1` 需要 PowerShell 7.4 或更新版本。脚本从 `target/local-services` 选取最新构建，按各服务所需变量启动四个 `nacos,middleware` 进程并写入 PID 和日志。使用 `-Profiles 'local,middleware'` 可在隔离测试环境直连。`scripts/Stop-LocalServices.ps1` 可根据 PID 文件停止这些进程。加工和评测只接收各自的内部服务凭证，控制面检查两套轮换候选互不重叠。

## 微服务启动

根 POM 锁定 Spring Boot 3.5.15、Spring Cloud 2025.0.3 与 Spring Cloud Alibaba 2025.0.0.0，保留 Java 21。先执行 `mvn -B -Pisolated-build clean package`，然后分别运行四个 JAR：

```powershell
java -jar target/isolated-build/hub-control-plane/hub-control-plane-0.1.0-SNAPSHOT.jar
java -jar target/isolated-build/hub-pipeline/hub-pipeline-0.1.0-SNAPSHOT.jar
java -jar target/isolated-build/hub-eval-engine/hub-eval-engine-0.1.0-SNAPSHOT.jar
java -jar target/isolated-build/hub-gateway/hub-gateway-0.1.0-SNAPSHOT.jar
```

默认 `local` 模式直连，网关 8080、控制面 8081、加工 8082、评测 8083；各服务的 `/actuator/health` 可独立探活，业务服务提供 `/v3/api-docs`。`nacos` 模式启用注册与必需的远程配置导入。core、clients、infra、SDK 不作为服务启动。

也可执行 `docker compose -f docker/docker-compose.yml up --build -d`。完整服务边界、路由、版本支持说明和 Nacos 启动步骤见 [微服务架构方案](./docs/architecture/微服务架构方案.md)。

## 已有中间件与数据库

三个业务服务增加显式 `middleware` profile，可与 `local` / `nacos` 组合。PostgreSQL 使用独立数据库和 Flyway 迁移；Redis、Kafka、MinIO/S3 和 ClickHouse 从本机私有配置或受控配置中心取得实际地址。默认调试模式不要求外部中间件。

复制 `config/middleware.env.example` 为已忽略的 `config/middleware.env.local` 并填写已有中间件的参数。使用 `scripts/Start-LocalServices.ps1` 启动四个服务，让各进程接收对应配置。管理员初始化、打包启动、真实 PostgreSQL 集成测试和就绪验证见 [中间件与数据库接入](./docs/architecture/中间件与数据库接入.md)。

本地试用自助注册时，在控制面环境设置 `HUB_GOVERNANCE_SELF_REGISTRATION_ENABLED=true` 并重启控制面。组织管理员在「空间设置 → 组织账号」核对邮箱后签发邀请，将邀请码通过可信渠道交给邮箱持有者。邀请码绑定邮箱，24 小时内可使用一次。用户在登录页点「注册账号」兑换后即可登录，项目管理员可按已确认的邮箱分配角色。自助注册默认关闭。

升级前已有的普通账号可用原登录名、原密码及绑定原邮箱的邀请完成确认。已有成员权限继续生效，新项目成员授权要求邮箱已确认。组织管理员直接创建的账号由组织管理员负责确认身份。

## 控制面持久层

控制面已迁移至 MyBatis-Plus 3.5.16，保留 JDBC 会话与 PostgreSQL 原有锁、约束和触发器；D4 加工持久化复用根 POM 统一版本。实体及 ORM 映射只属于业务服务。配置边界、游标和批处理规则、复验命令见 [持久层迁移说明](./docs/architecture/MyBatis-Plus持久层迁移.md)。

## D3 防泄漏与受控共享

F3.3 / F3.4 已实现：持久化自动扫描、跨区精确与 n-gram 近重复检测、完整血缘 DAG、固定版本共享审批和跨项目只读引用。新增 PostgreSQL V6；评测草稿须完成自动扫描及隐私审核后才能发布，已发布版本保持不可变。向量余弦相似度按 R7.1 定位为外部 SPI（`LeakageSimilarityProvider`），不提供内置实现、不在当前 DoD；R3 起隐私复核必须绑定脱敏执行证据或结构化人工确认，发布、共享与引用校验证据。接口、执行预算、升级边界和验收见 [D3 说明](./docs/api/leakage-lineage-sharing.md)。

## D4 加工流水线

D4 已落地本地流式/虚拟线程执行、冻结快照与幂等、前 100 条预览、节点指标和检查点，并经控制面创建真实新草稿与父血缘；Spark/Flink 仅有 `PipelineExecutionAdapter` 接口，按 R7.1 明确为后续路线、不在当前 DoD。页面步骤与资源边界见 [D4 说明](./docs/api/pipeline-dag.md)。

## D5~D12 进展

D5 已实现基础清洗、过滤、分层配额、精确与 MinHash/LSH 近重复去重及 PII 脱敏算子，向量语义去重按 R7.1 定位为外部 SPI、不在当前 DoD；D6 已实现合成数据与 AI 预标注；D7~D9 已实现 SUT 适配、虚拟线程并发与内容寻址缓存、客观指标与沙箱、LLM 裁判与人工盲测；D10~D12 已实现多维报告与 Regression Diff、难例回流、质量门禁、Java SDK/Starter/CLI。R3 把隐私复核绑定到真实脱敏证据，R4 按调用方拆分内部服务凭证并记录调用审计，R5 补齐 `/overview`、收敛只读模型并把 `DatasetVersionService` 归位到 `service.dataset`，R6 完成控制台交互缺口与 Playwright 用例，R7 引入 Spotless/Checkstyle/JaCoCo 与回归脚本。后续 E1~E6 与开源 Agent 沙箱演进已落地滑动窗口推理、多裁判并行与 Redis 裁判缓存、小样本 Bootstrap CI 与配对显著性检验、按 `tags` 分片分析、版本化 `TaskTemplate`、`SutCapability` 协商、零推理重评（`re-evaluate`）、多期趋势与动态门禁基线（`LAST_PASSED_RELEASE`）、`repeatN` 稳定性采样、Agent 工具轨迹指标及隔离容器沙箱向导。OpenAPI 共 108 条路径 / 132 个操作，全部有后端实现。详见 [数据算子](./docs/api/data-operators.md)、[合成数据](./docs/api/synthetic-operators.md)、[E1~E6 评测优化验收](./docs/%E8%AF%84%E6%B5%8B%E4%BC%98%E5%8C%96E1-E6%E4%BD%BF%E7%94%A8%E4%B8%8E%E9%AA%8C%E6%94%B6.md)、[开源 Agent 沙箱说明](./docs/api/agent-sandbox-local.md)、[接口与契约说明](./docs/api/README.md)、[SDK 使用说明](./hub-sdk/README.md)；未验证项见下节。

## 已知缺口与未验证项

后端用例数以本次 Surefire 报告为准，中文 PDF 导出用例需要受支持的 `HUB_IT_REPORT_PDF_FONT`。前端通过格式、类型、OpenAPI 契约、113 项单测及生产构建。验收范围和退出码见上方工程护栏。

本机验收范围

- 本机通过 53 项非 Docker 集成测试。测试使用隔离 PostgreSQL 和 Redis，以及本机 MinIO、Kafka 和 ClickHouse，四服务以 `nacos,middleware` 模式运行。
- `ReportQueriesBenchmarkIT` 验证评分与工程指标确实聚合一百万行，记录 ClickHouse SQL 执行耗时和本地 CLI 总耗时。WSL 使用发行版原生临时目录，详见[基准与日志验收](./docs/上线演练指南.md#基准与日志验收)。
- 包含加工产物发布的 5 条 Playwright 主流程已在本机 Nacos 模式下通过。第 6 条双版本发布演练仍需在目标部署上验证。基础环境使用 `E2E_BASE_URL`、`E2E_USERNAME`、`E2E_PASSWORD` 和 `E2E_SUT_ENDPOINT`，发布演练另需 `E2E_SUT_SHA`、`E2E_REGRESSED_SUT_ENDPOINT` 和 `E2E_REGRESSED_SUT_SHA`。
- 容器沙箱的 `DockerSandboxIT` 与 Compose 编排仍待实机验收。
- 生产交付：`docker/postgres`、`docker/clickhouse`、`docker/minio` 与 `deploy/k8s`、`deploy/observability` 不随仓库交付；`docker/README.md` 已删除虚构引用。

## 核心文档与扩展指南

- **综合建设方案**：[docs/数据评测中心综合建设规划方案.md](./docs/%E6%95%B0%E6%8D%AE%E8%AF%84%E6%B5%8B%E4%B8%AD%E5%BF%83%E7%BB%BC%E5%90%88%E5%BB%BA%E8%AE%BE%E8%A7%84%E5%88%92%E6%96%B9%E6%A1%88.md)
- **开源数据中心与评测中心对比**：[docs/开源数据中心与评测中心对比分析.md](./docs/%E5%BC%80%E6%BA%90%E6%95%B0%E6%8D%AE%E4%B8%AD%E5%BF%83%E4%B8%8E%E8%AF%84%E6%B5%8B%E4%B8%AD%E5%BF%83%E5%AF%B9%E6%AF%94%E5%88%86%E6%9E%90.md)
- **下一阶段演进与实施路线图**：[docs/下一阶段演进与实施路线图.md](./docs/%E4%B8%8B%E4%B8%80%E9%98%B6%E6%AE%B5%E6%BC%94%E8%BF%9B%E4%B8%8E%E5%AE%9E%E6%96%BD%E8%B7%AF%E7%BA%BF%E5%9B%BE.md)
- **v0.1.0 发布与运维验收清单**：[docs/v0.1.0发布与运维验收清单.md](./docs/v0.1.0%E5%8F%91%E5%B8%83%E4%B8%8E%E8%BF%90%E7%BB%B4%E9%AA%8C%E6%94%B6%E6%B8%85%E5%8D%95.md)
- **真实项目 CI 灰度接入指南**：[docs/CI灰度接入与演练指南.md](./docs/CI%E7%81%B0%E5%BA%A6%E6%8E%A5%E5%85%A5%E4%B8%8E%E6%BC%94%E7%BB%83%E6%8C%87%E5%8D%97.md)
- **评测优化 E1~E6 与开源 Agent 沙箱**：[docs/评测优化E1-E6使用与验收.md](./docs/%E8%AF%84%E6%B5%8B%E4%BC%98%E5%8C%96E1-E6%E4%BD%BF%E7%94%A8%E4%B8%8E%E9%AA%8C%E6%94%B6.md) ｜ [docs/api/agent-sandbox-local.md](./docs/api/agent-sandbox-local.md)
- **功能点拆分与开发指南**：[docs/功能点拆分与开发文档.md](./docs/%E5%8A%9F%E8%83%BD%E7%82%B9%E6%8B%86%E5%88%86%E4%B8%8E%E5%BC%80%E5%8F%91%E6%96%87%E6%A1%A3.md)
- **工程协作规范**：[AGENTS.md](./AGENTS.md)
- **前端启动与验证**：[hub-web/README.md](./hub-web/README.md) — React 19 控制台，直接请求真实 API
- **前端先行接口契约**：[docs/api/README.md](./docs/api/README.md) — 项目分析、OpenAPI 与后端实现约束
- **项目专属 Skills**：
  - [init-java-hub-scaffold](./.agents/skills/init-java-hub-scaffold/SKILL.md) — 初始化 Java 21 多模块 Maven 骨架与本地环境
  - [create-sut-adapter](./.agents/skills/create-sut-adapter/SKILL.md) — 新增被测对象 `SutAdapter` SPI 适配器
  - [develop-data-operator](./.agents/skills/develop-data-operator/SKILL.md) — 开发数据清洗、脱敏与合成算子
  - [create-evaluator-plugin](./.agents/skills/create-evaluator-plugin/SKILL.md) — 新增评测指标与 LLM-as-a-Judge 插件
  - [configure-quality-gate](./.agents/skills/configure-quality-gate/SKILL.md) — 设计与集成 CI/CD 质量门禁
