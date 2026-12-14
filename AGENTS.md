# data-evaluation-hub 工程协作规范

## 开始工作

- 先检查工作区和现有分支。同一功能复用一个开发分支，修复、测试和整理不另开分支。归并时保留全部改动。
- 仅在用户明确要求提交本次改动时才执行 `git commit`、amend 或会产生提交的合并。以前的授权、测试通过或“下一步”均不算提交指令。
- 模块与版本查 [根 POM](pom.xml)，启动与环境查 [README](README.md)。[建设规划](docs/数据评测中心综合建设规划方案.md) 用于了解目标，判断当前能力以源码、配置和测试为准。
- 按任务读取对应技能，路径为 `.agents/skills/<名称>/SKILL.md`。跨领域改动可组合使用。

| 任务 | 技能 |
| --- | --- |
| Maven 模块、依赖管理、Compose 与本地环境 | [init-java-hub-scaffold](.agents/skills/init-java-hub-scaffold/SKILL.md) |
| 被测对象接入与推理适配 | [create-sut-adapter](.agents/skills/create-sut-adapter/SKILL.md) |
| 加工、去重、脱敏与合成算子 | [develop-data-operator](.agents/skills/develop-data-operator/SKILL.md) |
| 评测指标、Benchmark、沙箱与模型裁判 | [create-evaluator-plugin](.agents/skills/create-evaluator-plugin/SKILL.md) |
| 发布门禁、基线回归、门禁 CLI 与 Webhook | [configure-quality-gate](.agents/skills/configure-quality-gate/SKILL.md) |

## 模块边界

- Java 21、Spring Boot 3、Maven。网关 `hub-gateway` 只治理入口。控制面 `hub-control-plane` 负责项目、权限、版本与编排，`hub-pipeline` 负责加工，`hub-eval-engine` 负责评测与门禁。四个应用独立部署，不相互依赖实现模块，禁止循环依赖。
- 三个业务服务和 `hub-sdk` 直接依赖 `hub-core`。内部同步调用走 `hub-clients`（仅依赖 core 和调用框架，含 Feign 及自动配置），长任务通过控制面调度与 core 任务、事件契约交互。
- `hub-infra` 只放安全过滤、授权配置、SQL 策略等公共设施，可依赖 core、clients 和通用框架。`hub-logging` 共享日志脱敏配置。基础库与对外 SDK（含 Starter、CLI）不得依赖服务实现，infra 不依赖 SDK。
- `hub-core` 不依赖其他业务模块，只放数据定义与接口规范。按 `model/dto/vo/bo/contract/enums/spi/exception` 分类，可按业务细分。DTO、VO、BO（含接口专用对象）统一在此定义并复用。模型及 `util` 仅做字段约束和不可变性保护。业务接口、Bean、映射执行、权限判断、计算、持久化和外部调用留在所属服务。
- 各服务独占数据库或 Schema、账号和迁移脚本。禁止跨服务查表、共享 Mapper 或开启跨服务数据库事务。

## 安全与数据约束

- 项目 API 保留 `/api/v1/projects/{projectId}/...`。每次读写均由服务层验证身份、项目归属与 RBAC，不信任外传用户、角色或内部身份头。未实现的认证、异步任务和 API 不得模拟成功。
- 跨项目只读引用已脱敏的 `SHARED` / `PUBLIC` 资产。含 PII 的数据公开或共享前须通过脱敏校验与审批。防止私有样本和模型凭证经日志、错误或响应泄露。
- 已发布的 `DatasetVersion`、`EvalSuite` 及分片不可覆盖。清洗、脱敏、合成、难例回流生成新版本并记录父血缘。严格隔离 `TRAIN` 与 `EVAL/GOLD`，发布评测集前支持指纹或相似度防泄漏校验。
- 被测对象统一走 `SutAdapter`。算子与评判器通过 Spring 或 Java SPI 注册，通用流程不硬编码业务规则或厂商调用。用户代码和动态脚本仅在断网、限时、限资源的隔离沙箱执行。
- 任务节点、推理缓存和门禁执行保证幂等并支持断点续跑。推理缓存按项目隔离，以 SUT 版本、含凭证修订的配置指纹和样本指纹寻址。高并发 I/O 优先使用虚拟线程。

## 编码

- Java 与 `hub-web` 的 TypeScript/TSX 遵循 [代码风格](docs/code-style.md)。同步维护中文注释。Java 类型、字段、枚举值、显式方法和构造器使用中文 Javadoc，按签名写 `@param`、`@return`，说明重要前提和异常。测试类和方法说明场景，关键算法与边界分支解释原因。
- Spring 按职责使用注解和构造器注入。按需建立 `controller/<业务>`（请求与 `@Valid`）、`service/<业务>`（接口、`@Validated`）、`service/impl/<业务>`（业务、事务、鉴权）、`mapper/<业务>` 和 `converter/<业务>`，不建空壳。配置用 `@ConfigurationProperties` 和 `@Validated`。领域对象、枚举和无状态工具不注册为共享 Bean。领域异常继承统一基类并携带可读错误码。
- DTO、事件与契约用普通类、Lombok `@Data` 和 JavaBean 访问器，不用 `record`。快照使用 final 类、private final 字段和 `@Builder`，构造时校验、复制集合，不提供 setter。请求 DTO 可变。用 Jackson `@JsonCreator` / `@JsonProperty` 声明恢复入口，用 Jakarta Validation 声明约束。Lombok 依赖和注解处理器由父 POM 统一管理，避免手写样板代码。

## 验证

- 后端改动完成后在仓库根执行 `mvn test`。若需打包和静态检查可用包含测试的 `mvn verify`。文件占用时加 `-Pisolated-build`。核心契约、算子、评测指标和门禁变更须补 JUnit 5 正常、空值、边界和异常用例。
- 前端改动在 `hub-web` 执行 `npm run format:check` 和 `npm run check`。跨端改动验证两端。
- 仅改文档或技能时核对链接与实现，修改技能还要校验元数据。交付时说明验证结果和未通过或未能执行的相关检查。
