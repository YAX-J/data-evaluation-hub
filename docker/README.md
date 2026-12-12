# 本地微服务环境

在仓库根目录执行 `mvn -B -Pisolated-build clean package`（`isolated-build` 避免本机已运行服务占用默认 JAR），再运行 `docker compose -f docker/docker-compose.yml up --build -d`，启动四个后端应用与控制台。四个镜像只复制根目录 `target/isolated-build/<模块>/` 的单一可执行包。默认 local 仅供启动检查，完整业务需另外启用 middleware 并提供中间件、凭证与数据源配置。仅网关 8080、控制台 8085 映射至本机回环地址，业务应用在容器网络内通信。

| 容器 | 端口 | 说明 |
| :--- | :--- | :--- |
| `hub-gateway` | `127.0.0.1:8080` | 统一 API 入口 |
| `hub-web` | `127.0.0.1:8085` | 控制台静态资源，`/api/` 反向代理到网关 |
| `hub-control-plane`、`hub-pipeline`、`hub-eval-engine` | 仅容器网络 | 不直接映射宿主端口 |

使用 Nacos 时先运行 `docker compose -f docker/docker-compose.yml --profile discovery up -d nacos`。在 `http://127.0.0.1:8849` 初始化管理员，创建或选择 `DATA_EVALUATION_HUB` 命名空间（ID：`336f08d9-c72f-4f3f-85bb-79a88fd428c8`），并在其中的 `DATA_EVALUATION_HUB` 分组发布 `nacos/` 下四份配置，之后执行：

```powershell
docker compose -f docker/docker-compose.yml -f docker/docker-compose.nacos.yml --profile discovery up --build -d
```

注册中心采用 Nacos 3.0.3 单机模式，数据保存到命名卷。完整配置及安全边界见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。本地 Compose 不作为生产配置。

## 中间件与部署目录

本机 Compose **只编排四个应用与控制台，不启动中间件容器**：F1.3 已确定采用「接入已有 PostgreSQL / ClickHouse / Redis / Kafka / MinIO」的方式，连接参数通过 `middleware` profile 从 `config/middleware.env.local`（Git 忽略）或受控配置中心读取，初始化脚本为 [scripts/database/bootstrap-postgres.sql](../scripts/database/bootstrap-postgres.sql) 与 [scripts/database/bootstrap-clickhouse.sql](../scripts/database/bootstrap-clickhouse.sql)。

`docker/postgres/`、`docker/clickhouse/`、`docker/minio/`、`deploy/k8s/`、`deploy/observability/` 目前**不随仓库交付**，属于后续生产化排期（容器化中间件一键编排、K8s 清单与监控告警）。需要这些能力时请先完成对应实现与验证再补目录，避免提交无法执行的空壳配置。
