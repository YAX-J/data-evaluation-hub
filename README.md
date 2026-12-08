# data-evaluation-hub（数据·评测中心）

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

访问 `http://127.0.0.1:5173`。前端命令与依赖统一维护在 `hub-web/package.json`，仓库根目录不提供 npm 命令入口。在 `hub-web` 中运行 `npm run check` 可完成类型检查、接口契约检查（`api:check` 逐字节比对）、47 项单测（7 个测试文件）与生产构建。Windows 检出若把 `docs/api/openapi.json` 转成 CRLF，`api:check` 会失败但契约语义并无差异；根 `.gitattributes` 已固定 `*.json` 为 LF，重新检出或规范化换行后即可通过。

后端提供 Java 21 多模块 Maven 构建和四个独立 Spring Cloud 应用。F2.1 已实现真实本地账号、持久化会话、项目与成员、四角色 RBAC、配额和审计，可通过网关联调登录与空间设置；F2.3~F6.4 的核心业务 API 已实现，覆盖持久化任务、数据集与不可变版本、防泄漏与受控共享、DAG 加工、SUT 与推理、套件与评测、裁判与盲测、报告与难例回流、质量门禁及 SDK/CLI。本机常驻服务仍是旧构建，D7~D12 的接口在运行态尚不可见，升级步骤见 [微服务架构方案](./docs/architecture/微服务架构方案.md) 与 [开发与修改提示词](./docs/%E5%BC%80%E5%8F%91%E4%B8%8E%E4%BF%AE%E6%94%B9%E6%8F%90%E7%A4%BA%E8%AF%8D.md) 的 R2。首次管理员和安全配置见 [控制面说明](./hub-control-plane/README.md)，前端连接见 [hub-web/README.md](./hub-web/README.md)。

## 后端构建与核心实现

要求 JDK 21 与 Maven 3.9+，确保 `JAVA_HOME` 指向 JDK 21。在仓库根目录执行：

```powershell
mvn -B -Pisolated-build clean verify
mvn dependency:tree -Dverbose
```

默认构建的 reactor 共 11 个 Maven 工程（根 POM + 10 个子模块，`hub-sdk` 下含 Starter 与 CLI，R5 新增 `hub-infra`），实测 450 项测试通过、0 失败、0 错误、1 跳过（PDF 中文字体用例，需 `HUB_IT_REPORT_PDF_FONT`）。`verify` 同时执行 Spotless、Checkstyle 与 JaCoCo 报告，任一样式违规都会失败。默认构建**不执行** 11 个 `*IT` 集成用例：真实 PostgreSQL/HTTP、数据集上传与中间件用例需分别叠加 `database-it`、`dataset-it`、`middleware-it` profile，并显式提供专用测试库与对象存储；容器沙箱用例需 `HUB_IT_SANDBOX_IMAGE` 和可用 Docker；百万行基准需 `HUB_IT_CLICKHOUSE_LOCAL` 与 `HUB_IT_BENCHMARK=1`。`isolated-build` 在独立目录构建和运行，避免本机已运行服务占用默认 JAR 或日志。

后端统一采用 **Spring Boot 注解开发**，模型使用 Lombok `@Data`。`hub-core` 集中定义领域模型、DTO、VO、BO、数据契约和接口规范，模型仅检查字段约束并维护集合不可变性；业务服务、内部客户端与 SDK 直接依赖 core 复用，业务服务另依赖 `hub-infra` 复用共享安全过滤器与 SQL 注入策略。`hub-pipeline` 的 `DataSampleService`、`DataContractService` 实现样本指纹和字段映射；`hub-control-plane` 的 `DatasetVersionService` 校验版本血缘与存储地址。业务服务使用 `@Service` / `@Validated`，自动配置位于各业务模块。

创建和恢复模型不会自动计算或验证内容指纹，使用前须通过 `DataSampleFactory.create` / `verify`；字段提取通过 `DataContractMapper` 接口调用。F1.2 定义 SUT、逐条/批量算子、单点/成对评测接口及门禁规则契约；实际适配器、内置算子、评测指标与门禁判定已在 `hub-pipeline` 和 `hub-eval-engine` 落地（D5~D12）。详见 [hub-core/README.md](./hub-core/README.md)、[插件 SPI 契约](./docs/api/plugin-spi.md)、[hub-pipeline/README.md](./hub-pipeline/README.md) 与 [hub-control-plane/README.md](./hub-control-plane/README.md)。服务实现之间禁止 Maven 依赖，内部调用通过 hub-clients 或事件契约交互；存储与数据库基线由 F1.3 接入本机已有中间件。

### 工程护栏

```powershell
mvn -B -Pisolated-build spotless:apply     # 清理未使用导包、行尾空白并补文件尾换行
mvn -B -Pisolated-build spotless:check     # verify 阶段自动执行
mvn -B -Pisolated-build checkstyle:check   # verify 阶段自动执行，配置见 config/checkstyle.xml
pwsh -NoProfile -File scripts/Verify-All.ps1
```

`Verify-All.ps1` 逐项执行构建与单测、SDK 依赖边界、`database-it`/`dataset-it`/`middleware-it`、ClickHouse 百万行基准、Docker 编排与沙箱（有 docker 命令时）以及前端检查；缺少环境变量的步骤明确标记为跳过，不会当作通过。`scripts/Start-LocalServices.ps1` 从 `target/local-services` 的最新构建目录以 `nacos,middleware` profile 启动四个服务并写 PID/日志，`scripts/Stop-LocalServices.ps1` 按 PID 文件或 8080~8083 端口停止本仓库进程。

## 微服务启动

根 POM 锁定 Spring Boot 3.5.15、Spring Cloud 2025.0.3 与 Spring Cloud Alibaba 2025.0.0.0，保留 Java 21。先执行 `mvn -B -Pisolated-build clean package`，然后分别运行四个 JAR：

```powershell
java -jar hub-control-plane/target/hub-control-plane-0.1.0-SNAPSHOT.jar
java -jar hub-pipeline/target/hub-pipeline-0.1.0-SNAPSHOT.jar
java -jar hub-eval-engine/target/hub-eval-engine-0.1.0-SNAPSHOT.jar
java -jar hub-gateway/target/hub-gateway-0.1.0-SNAPSHOT.jar
```

默认 `local` 模式直连，网关 8080、控制面 8081、加工 8082、评测 8083；各服务的 `/actuator/health` 可独立探活，业务服务提供 `/v3/api-docs`。`nacos` 模式启用注册与必需的远程配置导入。core、clients、infra、SDK 不作为服务启动。

也可执行 `docker compose -f docker/docker-compose.yml up --build -d`。完整服务边界、路由、版本支持说明和 Nacos 启动步骤见 [微服务架构方案](./docs/architecture/微服务架构方案.md)。

## 已有中间件与数据库

三个业务服务增加显式 `middleware` profile，可与 `local` / `nacos` 组合。PostgreSQL 使用独立数据库和 Flyway 迁移；Redis、Kafka、MinIO/S3 和 ClickHouse 从本机私有配置或受控配置中心取得实际地址。默认调试模式不要求外部中间件。

复制 `config/middleware.env.example` 为已忽略的 `config/middleware.env.local`，填写实际参数后，在每个业务服务启动窗口运行 `scripts/Use-Middleware.ps1`。管理员初始化、真实 PostgreSQL 集成测试、权限与就绪验证见 [中间件与数据库接入](./docs/architecture/中间件与数据库接入.md)。当前采用连接已有服务的方式；实际连接信息与专用测试库尚待提供。

## 控制面持久层

控制面已迁移至 MyBatis-Plus 3.5.16，保留 JDBC 会话与 PostgreSQL 原有锁、约束和触发器；D4 加工持久化复用根 POM 统一版本。实体及 ORM 映射只属于业务服务。配置边界、游标和批处理规则、复验命令见 [持久层迁移说明](./docs/architecture/MyBatis-Plus持久层迁移.md)。

## D3 防泄漏与受控共享

F3.3 / F3.4 已实现：持久化自动扫描、跨区精确与 n-gram 近重复检测、完整血缘 DAG、固定版本共享审批和跨项目只读引用。新增 PostgreSQL V6；评测草稿须完成自动扫描及隐私审核后才能发布，已发布版本保持不可变。向量余弦相似度按 R7.1 定位为外部 SPI（`LeakageSimilarityProvider`），不提供内置实现、不在当前 DoD；R3 起隐私复核必须绑定脱敏执行证据或结构化人工确认，发布、共享与引用校验证据。接口、执行预算、升级边界和验收见 [D3 说明](./docs/api/leakage-lineage-sharing.md)。

## D4 加工流水线

D4 已落地本地流式/虚拟线程执行、冻结快照与幂等、前 100 条预览、节点指标和检查点，并经控制面创建真实新草稿与父血缘；Spark/Flink 仅有 `PipelineExecutionAdapter` 接口，按 R7.1 明确为后续路线、不在当前 DoD。页面步骤与资源边界见 [D4 说明](./docs/api/pipeline-dag.md)。

## D5~D12 进展

D5 已实现基础清洗、过滤、分层配额、精确与 MinHash/LSH 近重复去重及 PII 脱敏算子，向量语义去重按 R7.1 定位为外部 SPI、不在当前 DoD；D6 已实现合成数据与 AI 预标注；D7~D9 已实现 SUT 适配、虚拟线程并发与内容寻址缓存、客观指标与沙箱、LLM 裁判与人工盲测；D10~D12 已实现多维报告与 Regression Diff、难例回流、质量门禁、Java SDK/Starter/CLI。R3 把隐私复核绑定到真实脱敏证据，R4 按调用方拆分内部服务凭证并记录调用审计，R5 补齐 `/overview`、收敛只读模型并把 `DatasetVersionService` 归位到 `service.dataset`，R6 完成控制台交互缺口与 Playwright 用例，R7 引入 Spotless/Checkstyle/JaCoCo 与回归脚本。OpenAPI 共 88 条路径 / 111 个操作，全部有后端实现。详见 [数据算子](./docs/api/data-operators.md)、[合成数据](./docs/api/synthetic-operators.md)、[接口与契约说明](./docs/api/README.md)、[SDK 使用说明](./hub-sdk/README.md)；未验证项见下节。

## 已知缺口与未验证项

已完成并验证：后端默认构建覆盖 10 个子模块（根 POM 共 11 个 Maven 工程）、450 项测试通过、1 项跳过；前端格式、类型、契约、47 项单测与生产构建通过；`hub-infra` 抽取、R3 隐私证据、R4 内部凭证与审计、R5 概览与只读模型、R6 控制台功能、R7 工程护栏均已落地。

以下不能按已验证理解：

- 集成测试：`database-it`、`dataset-it`、`middleware-it` 需要专用 PostgreSQL/MinIO 与已运行服务地址，本机未执行；`scripts/Verify-All.ps1` 在缺少环境变量时明确跳过。
- 容器沙箱：本机无 Docker，`DockerSandboxIT` 与 Compose 编排未实机验证。
- 百万行基准：`ReportQueriesBenchmarkIT` 受 `HUB_IT_CLICKHOUSE_LOCAL` + `HUB_IT_BENCHMARK=1` 门控，本机未执行。
- 端到端：Playwright 5 条用例已配置，`E2E_*` 未提供且本机后端为旧构建，未执行。
- 运行态：本机 8080~8083 仍是旧 JAR，D7~D12 接口需按 R2 升级后复验。
- 生产交付：`docker/postgres`、`docker/clickhouse`、`docker/minio` 与 `deploy/k8s`、`deploy/observability` 不随仓库交付；`docker/README.md` 已删除虚构引用。

## 核心文档与扩展指南

- **综合建设方案**：[docs/数据评测中心综合建设规划方案.md](./docs/%E6%95%B0%E6%8D%AE%E8%AF%84%E6%B5%8B%E4%B8%AD%E5%BF%83%E7%BB%BC%E5%90%88%E5%BB%BA%E8%AE%BE%E8%A7%84%E5%88%92%E6%96%B9%E6%A1%88.md)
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
