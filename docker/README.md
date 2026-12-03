# 本地微服务环境

在仓库根目录执行 `mvn clean verify`，再运行 `docker compose -f docker/docker-compose.yml up --build -d`，启动四个独立应用。仅网关 8080 映射至本机回环地址，业务应用在容器网络内通信。

使用 Nacos 时先运行 `docker compose -f docker/docker-compose.yml --profile discovery up -d nacos`。在 `http://127.0.0.1:8849` 初始化管理员，创建或选择 `DATA_EVALUATION_HUB` 命名空间（ID：`336f08d9-c72f-4f3f-85bb-79a88fd428c8`），并在其中的 `DATA_EVALUATION_HUB` 分组发布 `nacos/` 下四份配置，之后执行：

```powershell
docker compose -f docker/docker-compose.yml -f docker/docker-compose.nacos.yml --profile discovery up --build -d
```

注册中心采用 Nacos 3.0.3 单机模式，数据保存到命名卷。完整配置及安全边界见 [微服务架构方案](../docs/architecture/微服务架构方案.md)。本地 Compose 不作为生产配置。

以下存储与生产部署目录仍按 F1.3 等对应功能逐项创建；各服务必须拥有独立数据库或 Schema、账号和迁移脚本。空目录占位文件不纳入版本管理。

- `docker/`：本地一键开发与联调所需的中间件容器编排及初始化目录
  - `docker/postgres/`：PostgreSQL 16 初始化配置目录
  - `docker/clickhouse/`：ClickHouse 样本明细分析库初始化配置目录
  - `docker/minio/`：MinIO 对象存储默认 Bucket 初始化配置目录
- `deploy/`：生产环境云原生部署与运维可观测性目录
  - `deploy/k8s/`：Kubernetes 部署清单 / Helm Chart 目录
  - `deploy/observability/`：Prometheus 告警规则、Grafana 看板与 OpenTelemetry 采集配置目录
