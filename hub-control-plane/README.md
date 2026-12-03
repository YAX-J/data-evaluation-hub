# hub-control-plane

基于 Java 21 + Spring Boot 3.x 的平台控制面服务，负责多租户隔离、数据集资产与版本血缘、任务编排及插件治理。

## 包职责规划

- `com.hub.controlplane.api`：OpenAPI 3 REST 控制器、请求/响应校验与全局异常处理
- `com.hub.controlplane.project`：多租户 `Project / Workspace` 管理、配额控制与 RBAC 权限校验
- `com.hub.controlplane.dataset`：数据集注册、不可变版本快照（Commit/Branch/Tag）、防泄漏检测与血缘 DAG 服务
- `com.hub.controlplane.orchestration`：DAG 加工流水线与评测任务的异步调度编排（Temporal Java SDK / 状态机）
- `com.hub.controlplane.registry`：算子、评测指标与 SUT 适配器插件注册中心
- `com.hub.controlplane.infrastructure`：PostgreSQL 持久化、MinIO/S3 对象存储、Redis 缓存与 Kafka 事件总线
- `resources/db/migration`：Flyway 数据库版本迁移脚本目录

## 已实现的版本元数据规则

`com.hub.controlplane.dataset.DatasetVersionService` 承接从 core 模型迁出的业务校验，使用 `@Service` / `@Validated`，由本模块的 `HubControlPlaneAutoConfiguration` 注册。

- `validateVersion(DatasetVersion)`：父版本不得重复或引用自身；存储 URI 须为绝对地址，禁止用户信息、查询参数和片段。
- `validateLineage(LineageEdge)`：父、子版本不得相同。

这些方法只检查传入元数据，不读写数据存储，也不代表已完成发布和授权校验。`DatasetVersion`、`LineageEdge` 的构造及 JSON 恢复只执行字段约束；使用或发布前须显式调用本服务。后续资源服务还需执行 projectId/RBAC、父版本存在与归属、完整血缘图无环、Schema 及实际分片校验。

根目录 `mvn clean test` 运行元数据规则单元测试和 Spring 服务自动注册、方法参数校验测试。当前尚无业务 HTTP API、会话或数据库持久化实现。

## 独立微服务运行

本模块现在是独立 Spring Cloud 应用，入口为 `HubControlPlaneApplication`，默认端口 `8081`，依赖 core 与 clients，不依赖其他服务实现。构建后执行 `java -jar hub-control-plane/target/hub-control-plane-0.1.0-SNAPSHOT.jar`。

默认 local profile 直连，nacos profile 启用服务发现和必需配置导入；提供 `/actuator/health` 和 `/v3/api-docs`。业务 API、权限、数据库及异步任务仍按功能计划开发，现有业务规则实现继续保留。完整说明见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。

## 已有中间件接入

启用 middleware profile 后使用本服务独立的 PostgreSQL 数据源和 Flyway 迁移，并装配 Redis、Kafka 与对象存储；评测服务额外连接 ClickHouse。未启用时保留独立调试能力。地址及凭证使用本机私有配置或受控配置中心，真实初始化和测试步骤见 [中间件与数据库接入](../docs/architecture/中间件与数据库接入.md)。
