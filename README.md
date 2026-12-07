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
├── docker/                         # 本地开发中间件编排（PostgreSQL/ClickHouse/MinIO/Redis/Kafka）
├── deploy/                         # 生产部署规划目录（K8s/Helm/可观测），按需创建
├── hub-gateway/                    # Spring Cloud Gateway 独立网关
├── hub-clients/                    # 内部 OpenFeign 客户端公共库
├── hub-core/                       # 领域模型、数据契约和接口规范，不包含业务逻辑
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

访问 `http://127.0.0.1:5173`。前端命令与依赖统一维护在 `hub-web/package.json`，仓库根目录不提供 npm 命令入口。在 `hub-web` 中运行 `npm run check` 可完成类型检查、接口契约检查、测试与生产构建。

后端提供 Java 21 七模块 Maven 构建和四个独立 Spring Cloud 应用。F2.1 已实现真实本地账号、持久化会话、项目与成员、四角色 RBAC、配额和审计，可通过网关联调登录与空间设置；数据集、加工及评测业务 API 仍待后续功能落地。首次管理员和安全配置见 [控制面说明](./hub-control-plane/README.md)，前端连接见 [hub-web/README.md](./hub-web/README.md)。

## 后端构建与首个功能

要求 JDK 21 与 Maven 3.9+，确保 `JAVA_HOME` 指向 JDK 21。在仓库根目录执行：

```powershell
mvn clean test
mvn dependency:tree -Dverbose
```

本机已有服务运行、默认 JAR 或日志被占用时，使用 `mvn -Pisolated-build clean verify` 在独立目录构建；真实数据库测试另加 `database-it` profile 并显式提供专用测试库。

后端统一采用 **Spring Boot 注解开发**，模型使用 Lombok `@Data`。`hub-core` 集中定义领域模型、DTO、VO、BO、数据契约和接口规范，模型仅检查字段约束并维护集合不可变性；业务服务、内部客户端与 SDK 直接依赖 core 复用。`hub-pipeline` 的 `DataSampleService`、`DataContractService` 实现样本指纹和字段映射；`hub-control-plane` 的 `DatasetVersionService` 校验版本血缘与存储地址。业务服务使用 `@Service` / `@Validated`，自动配置位于各业务模块。

创建和恢复模型不会自动计算或验证内容指纹，使用前须通过 `DataSampleFactory.create` / `verify`；字段提取通过 `DataContractMapper` 接口调用。F1.2 提供 SUT、逐条/批量算子、单点/成对评测接口及门禁规则契约，插件发现和校验测试已落地；实际执行、厂商接入与门禁判断由后续业务功能实现。详见 [hub-core/README.md](./hub-core/README.md)、[插件 SPI 契约](./docs/api/plugin-spi.md)、[hub-pipeline/README.md](./hub-pipeline/README.md) 与 [hub-control-plane/README.md](./hub-control-plane/README.md)。服务实现之间禁止 Maven 依赖，内部调用通过 hub-clients 或事件契约交互；存储及数据库基线仍按 F1.3 推进。

## 微服务启动

根 POM 锁定 Spring Boot 3.5.15、Spring Cloud 2025.0.3 与 Spring Cloud Alibaba 2025.0.0.0，保留 Java 21。先执行 `mvn clean verify`，然后分别运行四个 JAR：

```powershell
java -jar hub-control-plane/target/hub-control-plane-0.1.0-SNAPSHOT.jar
java -jar hub-pipeline/target/hub-pipeline-0.1.0-SNAPSHOT.jar
java -jar hub-eval-engine/target/hub-eval-engine-0.1.0-SNAPSHOT.jar
java -jar hub-gateway/target/hub-gateway-0.1.0-SNAPSHOT.jar
```

默认 `local` 模式直连，网关 8080、控制面 8081、加工 8082、评测 8083；各服务的 `/actuator/health` 可独立探活，业务服务提供 `/v3/api-docs`。`nacos` 模式启用注册与必需的远程配置导入。core、clients、SDK 不作为服务启动。

也可执行 `docker compose -f docker/docker-compose.yml up --build -d`。完整服务边界、路由、版本支持说明和 Nacos 启动步骤见 [微服务架构方案](./docs/architecture/微服务架构方案.md)。

## 已有中间件与数据库

三个业务服务增加显式 `middleware` profile，可与 `local` / `nacos` 组合。PostgreSQL 使用独立数据库和 Flyway 迁移；Redis、Kafka、MinIO/S3 和 ClickHouse 从本机私有配置或受控配置中心取得实际地址。默认调试模式不要求外部中间件。

复制 `config/middleware.env.example` 为已忽略的 `config/middleware.env.local`，填写实际参数后，在每个业务服务启动窗口运行 `scripts/Use-Middleware.ps1`。管理员初始化、真实 PostgreSQL 集成测试、权限与就绪验证见 [中间件与数据库接入](./docs/architecture/中间件与数据库接入.md)。当前采用连接已有服务的方式；实际连接信息与专用测试库尚待提供。

## 控制面持久层

控制面已迁移至 MyBatis-Plus 3.5.16，保留 JDBC 会话与 PostgreSQL 原有锁、约束和触发器；D4 加工持久化复用根 POM 统一版本。实体及 ORM 映射只属于业务服务。配置边界、游标和批处理规则、复验命令见 [持久层迁移说明](./docs/architecture/MyBatis-Plus持久层迁移.md)。

## D3 防泄漏与受控共享

F3.3 / F3.4 已实现：持久化自动扫描、跨区精确与 n-gram 近重复检测、完整血缘 DAG、固定版本共享审批和跨项目只读引用。新增 PostgreSQL V6；评测草稿须完成自动扫描及隐私审核后才能发布，已发布版本保持不可变。接口、执行预算、升级边界和验收见 [D3 说明](./docs/api/leakage-lineage-sharing.md)。

## 核心文档与扩展指南

D4 已落地本地 DAG 执行、冻结快照与幂等、前 100 条预览、节点指标和检查点，并经控制面创建真实新草稿与父血缘。页面步骤、资源边界和未实现后端见 [D4 说明](./docs/api/pipeline-dag.md)。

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
