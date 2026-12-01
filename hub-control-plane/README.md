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
