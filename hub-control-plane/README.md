# hub-control-plane

基于 Java 21 + Spring Boot 3.x 的平台控制面服务，负责多租户隔离、数据集资产与版本血缘、任务编排及插件治理。

## 包职责

- `controller/auth`、`controller/project`、`controller/registry`、`controller/credential`、`controller/common`：会话、项目、插件与只写凭证 HTTP 入口
- `service/auth`、`service/project`、`service/registry`、`service/credential` 与 `service/impl`：业务、事务及服务层 RBAC
- `mapper/auth`、`mapper/project`、`mapper/registry`、`mapper/credential`：只访问本服务拥有的表；凭证 Mapper 仅接收元数据和密文
- `controller.dataset`、`service.dataset`、`service.impl.dataset`、`mapper.dataset`、`converter.dataset`：数据集 API、不可变版本、防泄漏与血缘
- `controller.task`、`service.task`、`service.impl.task`、`mapper.task`：持久化异步任务和租约调度
- `service/registry`：通过 clients 读取真实执行目录、冻结登记快照并离线校验 Schema
- 通用项目授权和 SQL 策略由 `hub-infra` 的 `com.hub.infra.security.ProjectAuthorizationFilter` 和 `com.hub.infra.persistence.ProjectScopedSqlInjector` 提供
- `resources/db/migration`：Flyway 数据库版本迁移脚本目录

## D1/D2 持久化任务与数据集（2026-12-04）

已新增 `controller/task`、`controller/dataset`、`service/task`、`service/dataset` 及对应 impl/mapper/converter，提供持久化队列、租约与预算结算、JSONL/CSV/Parquet 异步导入、人工复核、不可变发布、分支标签和完整样本 Diff。模型集中在 core，内部任务接口集中在 clients，不依赖其他服务实现。

V4/V5 仅扩展控制面数据库；默认内置导入 Worker，其他任务类型等待后续真实执行器。发布前隐私和防泄漏采用已确认的项目管理员人工复核方案，自动扫描不在本轮范围。使用、运行参数、恢复边界和真实 PG/MinIO 测试方式见 [任务与数据集版本](../docs/api/tasks-and-datasets.md)。

## 已实现的版本元数据规则

F2.2 已实现插件注册中心与 AES-256-GCM 凭证托管，范围、密钥管理、接口和验收记录见 [开发约定](../docs/api/plugin-registry-vault.md)。该文档先于业务代码更新。本阶段不提供明文取密接口；生产插件清单来自执行服务实际发现结果。

新增 Flyway V3，不修改已执行 V1/V2。凭证托管默认关闭；启用前通过私有环境配置 HUB_VAULT_ENABLED=true、HUB_VAULT_ACTIVE_KEY_ID 和对应 HUB_VAULT_KEY_V1/V2（Base64 的 32 字节随机主密钥）。轮换期间保留旧密钥，完成重包并确认旧 key_id 无引用后再移除；配置示例没有真实密钥。

F2.1 接口、角色矩阵、归档及配额语义见 [控制面契约](../docs/api/README.md)。治理服务在 `middleware` profile 启用，默认 local 仅提供探活与契约，业务 API 返回 503，不生成可用默认账号。

首次启动前，从部署环境或私有配置提供 `HUB_BOOTSTRAP_ENABLED=true` 及 `HUB_BOOTSTRAP_USERNAME / NAME / EMAIL / PASSWORD`。用户名使用 3–100 位字母、数字或 `_.@-`；密码至少 12 字符且 UTF-8 不超过 72 字节。空库只初始化一次，已有账号时不会覆盖密码或权限；初始化后关闭该开关并移除密码环境变量。管理员可在空间设置中创建普通账号，再按邮箱绑定到项目。

会话只在控制面 PostgreSQL 持久化，默认 30 分钟未活动失效。生产默认 Secure/HttpOnly/SameSite=Lax；本机 HTTP 调试显式设置 `HUB_SECURE_COOKIES=false`。GET auth/me 包括 401 均初始化 CSRF，登录、退出后轮换 CSRF 和会话。登录限流持久化到数据库，每个登录标识每分钟 20 次、容器观测来源每分钟 60 次，不信任外部转发头。

实现依据：[Spring Security 6.5 CSRF](https://docs.spring.io/spring-security/reference/6.5/servlet/exploits/csrf.html)、[Spring Session JDBC](https://docs.spring.io/spring-session/reference/configuration/jdbc.html)。CSRF 预期值保存在服务器会话中，前端 Cookie 仅发布可读取值，登录及退出后重新生成。

控制面内部接口按调用方拆分凭证：`hub.governance.service-tokens.hub-pipeline` 与 `hub.governance.service-tokens.hub-eval-engine` 分别配置至少 32 位的逗号分隔密钥列表，环境变量为 `HUB_INTERNAL_PIPELINE_TOKENS / HUB_INTERNAL_EVAL_TOKENS`。调用方必须同时发送 `X-Hub-Service` 与 `X-Hub-Service-Token`；列表支持双密钥轮换窗口，但不再接受旧的共享 `HUB_INTERNAL_SERVICE_TOKEN`。浏览器不得持有这些值；网关删除外部伪造的同名头。V1 已部署迁移保持不变，V2 由 Flyway 在控制面启动时执行。

默认根目录 `mvn test` 验证单元测试及本地 HTTP 协议。已有服务占用默认 JAR 或日志时，使用 `mvn -Pisolated-build clean verify`，产物写入根目录 `target/isolated-build/<模块名>`。显式提供专用 `HUB_IT_PG_URL / USERNAME / PASSWORD` 后，`mvn '-Pisolated-build,database-it' clean verify` 额外验证真实 PostgreSQL、会话、HTTP 权限和并发预占；测试只操作自行创建的随机 Schema。

`com.hub.controlplane.service.dataset.DatasetVersionService` 承接从 core 模型迁出的业务校验，使用 `@Service` / `@Validated`，由本模块的 `HubControlPlaneAutoConfiguration` 注册。

- `validateVersion(DatasetVersion)`：父版本不得重复或引用自身；存储 URI 须为绝对地址，禁止用户信息、查询参数和片段。
- `validateLineage(LineageEdge)`：父、子版本不得相同。

这些方法只检查传入元数据，不读写数据存储，也不代表已完成发布和授权校验。`DatasetVersion`、`LineageEdge` 的构造及 JSON 恢复只执行字段约束；使用或发布前须显式调用本服务。后续资源服务还需执行 projectId/RBAC、父版本存在与归属、完整血缘图无环、Schema 及实际分片校验。

根目录 `mvn clean test` 运行元数据规则、治理权限及会话协议测试；F2.1 已有真实 HTTP API、JDBC 会话和项目持久化，元数据规则服务仍只负责其声明的业务检查。

## 独立微服务运行

本模块现在是独立 Spring Cloud 应用，入口为 `HubControlPlaneApplication`，默认端口 `8081`，依赖 core 与 clients，不依赖其他服务实现。构建后执行 `java -jar hub-control-plane/target/hub-control-plane-0.1.0-SNAPSHOT.jar`。

默认 local profile 直连，nacos profile 启用服务发现和必需配置导入；提供 `/actuator/health` 和 `/v3/api-docs`。已实现的治理、插件、持久化任务及数据集 API 在 middleware 模式提供，后续加工评测能力按功能计划开发。完整说明见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。

## 已有中间件接入

启用 middleware profile 后使用本服务独立的 PostgreSQL 数据源和 Flyway 迁移，并装配 Redis、Kafka 与对象存储；评测服务额外连接 ClickHouse。未启用时保留独立调试能力。地址及凭证使用本机私有配置或受控配置中心，真实初始化和测试步骤见 [中间件与数据库接入](../docs/architecture/中间件与数据库接入.md)。
