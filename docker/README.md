# docker & deploy 目录说明

以下为基础设施目录规划，实际配置随对应功能开发创建；空目录占位文件不纳入版本管理。

- `docker/`：本地一键开发与联调所需的中间件容器编排及初始化目录
  - `docker/postgres/`：PostgreSQL 16 初始化配置目录
  - `docker/clickhouse/`：ClickHouse 样本明细分析库初始化配置目录
  - `docker/minio/`：MinIO 对象存储默认 Bucket 初始化配置目录
- `deploy/`：生产环境云原生部署与运维可观测性目录
  - `deploy/k8s/`：Kubernetes 部署清单 / Helm Chart 目录
  - `deploy/observability/`：Prometheus 告警规则、Grafana 看板与 OpenTelemetry 采集配置目录
