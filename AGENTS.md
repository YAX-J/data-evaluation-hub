# AGENTS.md — 数据·评测中心（data-evaluation-hub）工程协作规范

本文件定义了在 `data-evaluation-hub` 仓库中开发、扩展与维护代码的全局规范与架构约束。在编写代码、设计接口或调整配置前，请先遵循本规范。

> 完整产品与架构规划参见：[数据评测中心综合建设规划方案.md](./docs/%E6%95%B0%E6%8D%AE%E8%AF%84%E6%B5%8B%E4%B8%AD%E5%BF%83%E7%BB%BC%E5%90%88%E5%BB%BA%E8%AE%BE%E8%A7%84%E5%88%92%E6%96%B9%E6%A1%88.md)
> 代码排版与可读性规范参见：[code-style.md](./docs/code-style.md)

---

## 1. 项目定位与目标工程结构

`data-evaluation-hub` 是面向全组织多项目通用的 **Java 企业级数据工程与自动化评测底座**，核心理念为：**跨项目通用、插件化扩展、数据驱动评测、评测反哺数据**。

### 规划多模块结构（Maven / Gradle）

```text
data-evaluation-hub/
├── docs/                           # 架构与建设规划文档
├── hub-core/                       # 核心领域契约（DataContract/EvalSample/SUT/SPI接口）
├── hub-clients/                    # 内部 OpenFeign 客户端，不依赖服务实现
├── hub-infra/                      # 无业务逻辑的公共基础设施（共享安全过滤器/配置/SQL 注入策略）
├── hub-gateway/                    # 独立 Spring Cloud Gateway 入口
├── hub-control-plane/              # Spring Boot 3 控制面（项目空间/RBAC/版本血缘/任务编排）
├── hub-pipeline/                   # 数据加工、去重、PII脱敏与合成数据算子引擎
├── hub-eval-engine/                # 多维度自动化评测引擎、裁判消偏与质量门禁判定
├── hub-sdk/                        # 业务项目接入 Java SDK（Maven Starter）与 CLI
└── .agents/skills/                 # 项目专属 Agent Skills
```

**模块依赖方向约束**（严禁循环依赖）：
- `hub-core` 不得依赖其他业务模块，**只写领域模型、数据契约和接口规范，不写业务逻辑**。模型使用 Lombok、Jackson 与 Jakarta Validation 注解；业务实现按职责放在其他模块。
- `hub-infra` 只放无业务逻辑的公共基础设施（共享安全过滤器、授权配置与 SQL 注入策略），可依赖 `hub-core`、`hub-clients` 与通用框架；业务服务可按需依赖它，它不得依赖 `hub-control-plane`、`hub-pipeline`、`hub-eval-engine`、`hub-sdk` 等任何可部署业务服务模块。
- `hub-control-plane`、`hub-pipeline`、`hub-eval-engine`、`hub-sdk` 均直接依赖 `hub-core`，复用其中的领域模型、DTO、VO、BO 与接口规范，不在各业务模块重复定义同名或同职责的数据对象。
- `hub-pipeline` 与 `hub-eval-engine` 之间通过 `hub-core` 定义的事件/契约及控制面调度交互，禁止直接耦合彼此内部实现。
- 网关、控制面、加工与评测引擎是四个独立部署的 Spring Boot 应用，业务服务之间禁止添加实现模块的 Maven 依赖。内部同步调用通过 `hub-clients`，长任务通过异步任务与事件契约交互。
- `hub-clients` 仅依赖 `hub-core` 和调用框架，Feign 注解及客户端自动配置放在该模块；`hub-sdk` 面向外部调用方，不能依赖可部署服务实现。网关只负责入口治理，不引入业务实现。

---

## 2. 技术栈基准

- **语言与运行时**：Java 21 (LTS)，高并发 I/O 场景（如批量 LLM API 推理与裁判）优先使用虚拟线程（Virtual Threads）。
- **核心框架**：统一采用 **Spring Boot 3.x 注解开发**，配合 Lombok、Jackson、Jakarta Validation、Spring AI / LangChain4j、OpenAPI 3 (SpringDoc)、MapStruct。
- **微服务框架**：Spring Cloud Gateway、OpenFeign、LoadBalancer，使用 Spring Cloud Alibaba 接入 Nacos 注册与配置中心。版本由根 POM 的配套 BOM 锁定；默认 `local` 模式直连调试，`nacos` 模式显式导入远程配置并按服务名发现实例。
- **计算与编排**：Apache Spark / Flink（海量数据清洗与去重）、Temporal Java SDK / DolphinScheduler（长周期 DAG 与状态机）。
- **存储与中间件**：PostgreSQL 16（资产/版本/权限/血缘元数据）、ClickHouse（亿级样本评测明细与聚合分析）、MinIO / S3 + `parquet-java`（多模态与数据分片）、Milvus / Qdrant / pgvector（语义去重与难例检索）、Redis (Redisson) + Apache Kafka。
- **沙箱与可观测**：Docker / GraalVM 沙箱、Micrometer + Prometheus + OpenTelemetry。

---

## 3. 不可违背的架构红线

1. **多租户（Project / Workspace）强制隔离**
   - 所有数据集、流水线、评测任务、榜单与门禁查询及写入接口，必须在服务层显式校验 `projectId` 归属与 RBAC 权限。
   - 跨项目仅允许只读引用已脱敏且状态为 `SHARED` / `PUBLIC` 的资产，严禁越权读取私有项目原始样本或模型凭证。
2. **数据版本不可变（Immutable Snapshot）**
   - 已发布的 `DatasetVersion` 与 `EvalSuite` 一旦生成即不可变，禁止原地覆盖数据分片或篡改样本内容。
   - 任何清洗、脱敏、合成或难例回流均必须生成新的 `DatasetVersion` 并显式记录父血缘边（Lineage）。
3. **被测对象（SUT）与评测引擎解耦**
   - 评测指标与裁判逻辑严禁硬编码特定大模型厂商 SDK 或单一业务 HTTP 接口。
   - 所有待测模型、RAG、Agent 或业务算法服务必须通过统一的 `SutAdapter` 契约接入。
4. **插件化优先与沙箱安全**
   - 特定业务的数据清洗算子与评测指标，必须通过 Java SPI（`ServiceLoader`）或 Spring 插件规范挂载，严禁将单一业务的私有规则硬编码进 `hub-core` 或通用引擎主流程。
   - 任何用户提交的代码评测（如 `pass@k`）或自定义动态脚本必须在无外网、资源受限的容器/GraalVM 沙箱中执行，禁止直接在控制面 JVM 中执行不可信代码。
5. **防泄漏与合规脱敏**
   - `Train` 与 `Eval / Gold` 分区必须严格隔离，发布评测集前需支持指纹/相似度防泄漏校验。
   - 含 PII 敏感信息的数据集在通过脱敏算子校验并经审批前，禁止公开或跨项目共享。
6. **hub-core 职责边界**
   - `hub-core` **只写领域模型、数据契约和接口规范，不写业务逻辑**，统一维护 DTO、VO、BO 等数据对象（包括接口专用对象），以及枚举、事件、SPI 接口、错误码及领域异常定义；其他模块添加 core 依赖后直接使用。
   - 禁止在 `hub-core` 中实现业务 Service、字段映射执行、数据加工、评测计算、权限判断、任务编排、持久化或外部服务调用；实现按职责放入 `hub-control-plane`、`hub-pipeline`、`hub-eval-engine` 或 `hub-sdk`。
   - 模型可声明字段约束并维护不可变性；Spring 业务 Bean 与业务自动配置放在对应业务模块，禁止以“通用服务”为由将业务实现放入 `hub-core`。

---

## 4. Java 编码与测试规范

- **代码排版与可读性**：所有 Java 与前端 TypeScript/TSX 代码的换行、注解独占一行、注释与代码分行、空格空行、显式导包及 Text Block 等排版约定，统一遵循 [code-style.md](./docs/code-style.md)。
- **服务分层**：业务模块按职责使用 `controller/<业务>`、`service/<业务>`、`service/impl/<业务>`、`mapper/<业务>`、`converter/<业务>` 包。Controller 接收与校验请求，Service 声明本服务业务能力，Impl 执行业务、事务及权限校验，Mapper 只访问本服务拥有的数据，Converter 负责对象转换。业务接口和数据库 Mapper 不放入 core；按实际功能创建类，不生成空壳层次。
- **微服务数据与调用边界**：各服务拥有独立数据库或 Schema、账号与迁移脚本，禁止跨服务直接操作表、共享 Mapper 或跨服务数据库事务。公开 API 保留 `/api/v1/projects/{projectId}/...` 项目边界；网关路由不代替业务服务的身份验证与 RBAC。不得相信外部传入的用户、角色或内部身份头；未开发的认证、异步执行和业务 API 不能以模拟成功响应代替。
- **分支管理**：每个功能点只维护一个开发分支，先检查并复用该功能点已有分支；开发、修复、测试和代码整理等阶段不得重复创建分支。用户要求归并分支时保留全部代码改动。
- **提交授权**：仅在用户明确要求提交当前改动时执行 `git commit`（包括 amend 或会生成提交的合并操作）。开发完成、测试通过或用户要求“下一步”均不代表提交授权；此前某次提交授权不自动适用于后续功能。未获当前提交指令时，将改动保留在工作区，等待用户说“提交”。
- **中文注释**：开发和修改代码时必须编写并同步维护中文注释。Java 类、接口、枚举、显式声明的方法和构造函数使用中文 Javadoc，说明职责或方法作用；有参数、返回值时补充中文 `@param`、`@return`，重要异常和使用前提用 `@throws` 或正文说明。领域字段、枚举值及关键算法、边界分支说明含义和设计原因；测试类与测试方法说明验证场景。注释应准确、简洁，避免逐行复述代码；Lombok 自动生成的方法通过字段及类注释说明，不手写重复方法。
- **统一开发方式**：所有后端模块采用 **Spring Boot 注解开发**。启动入口使用 `@SpringBootApplication`，接口使用 `@RestController`，业务服务使用 `@Service`，持久化组件使用 `@Repository`，配置使用 `@Configuration` / `@AutoConfiguration` 与 `@Bean`，按职责选择注解。
- **core 包组织**：按类型组织公共定义：`model` 放领域模型，`dto` 放请求与传输对象，`vo` 放响应视图对象，`bo` 放业务过程的数据载体，`contract` 放共享数据契约，`enums` 放枚举及错误码，`spi` 放接口规范，`exception` 放异常，`util` 放字段检查与不可变复制等模型辅助工具。DTO、VO、BO 统一放在 `hub-core`，可继续按 dataset、project、eval 等能力划分子包；DO/PO 等纯数据定义也可按类型集中管理，ORM 映射、持久化操作、对象转换及业务实现保留在对应业务模块。业务算法及业务工具不得放入 core 的 `util`。
- **Lombok 依赖**：父 POM 统一声明 `org.projectlombok:lombok`（`provided`、`optional`），所有 Java 子模块继承；依赖与 `maven-compiler-plugin` 注解处理器使用同一个 `lombok.version`，不在各模块重复声明或手写可由 Lombok 生成的样板代码。
- **领域对象风格**：跨层 DTO、事件载荷与契约模型统一使用普通 Java 类及 Lombok `@Data`，采用 JavaBean `getXxx()` / `isXxx()` 访问方式，不使用 `record`。只读快照使用 final 类、private final 字段及 `@Data` 配合 `@Builder`，由 Lombok 生成 getter、equals/hashCode/toString，final 字段不生成 setter；构造入口保留集合防御性复制与字段约束校验，业务逻辑遵循 `hub-core` 职责边界。可变请求 DTO 使用 private 非 final 字段，按需配合 `@NoArgsConstructor`、`@AllArgsConstructor`、`@Builder`，不得给已发布快照生成 setter。枚举保留 `enum`，SPI 使用接口。
- **序列化与校验**：使用 Jackson `@JsonCreator` / `@JsonProperty` 声明对象恢复入口，字段使用 Jakarta Validation `@NotNull`、`@NotBlank`、`@Valid` 等约束，业务模块的服务入口使用 `@Validated`，控制器请求使用 `@Valid`。模型构造入口负责字段约束和不可变性保护，业务规则的执行与校验放在对应业务模块。
- **依赖注入**：Spring Bean 统一使用构造函数注入，可使用 Lombok `@RequiredArgsConstructor`，单构造函数可省略 `@Autowired`；配置项通过 `@ConfigurationProperties` 强类型绑定并附带 `@Validated`。领域对象、枚举和无状态工具按职责建模，不注册为共享 Spring Bean。
- **异常与幂等**：领域异常继承统一基类并携带可读错误码；分布式任务节点、推理缓存与门禁执行必须保证幂等性，支持断点续跑。
- **推理缓存与成本意识**：评测调用默认以 `(sutVersion, configHash, sampleHash)` 作为内容寻址缓存键，避免重复消耗推理 Token。
- **测试要求**：
  - 核心契约、算子、评测指标与门禁判定变更必须附带 JUnit 5 单元测试（覆盖正常路径、边界空值与异常分支）。
  - 代码修改完成后，必须在仓库根目录执行构建与测试验证（例如 `./mvnw test` 或 `mvn test`），确认全部通过后再交付。

---

## 5. 本项目专属 Skills 索引

当遇到以下专项任务时，请优先读取并按对应 `.agents/skills/` 中的操作指南执行：

| Skill 名称 | 适用场景 | 路径 |
| :--- | :--- | :--- |
| `init-java-hub-scaffold` | 初始化或扩展 Java 21 多模块 Maven 工程骨架与本地中间件环境 | [.agents/skills/init-java-hub-scaffold/SKILL.md](./.agents/skills/init-java-hub-scaffold/SKILL.md) |
| `create-sut-adapter` | 新增被测对象（LLM/RAG/Agent/gRPC/HTTP服务）`SutAdapter` SPI 适配器 | [.agents/skills/create-sut-adapter/SKILL.md](./.agents/skills/create-sut-adapter/SKILL.md) |
| `develop-data-operator` | 开发或修改数据清洗、去重、PII脱敏、合成数据算子 | [.agents/skills/develop-data-operator/SKILL.md](./.agents/skills/develop-data-operator/SKILL.md) |
| `create-evaluator-plugin` | 新增客观规则指标、Benchmark 或 LLM-as-a-Judge 评测器插件 | [.agents/skills/create-evaluator-plugin/SKILL.md](./.agents/skills/create-evaluator-plugin/SKILL.md) |
| `configure-quality-gate` | 设计与实现 CI/CD 质量门禁策略、基线回归比对与流水线卡点 | [.agents/skills/configure-quality-gate/SKILL.md](./.agents/skills/configure-quality-gate/SKILL.md) |
