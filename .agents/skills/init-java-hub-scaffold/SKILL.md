---
name: init-java-hub-scaffold
description: 扩展 data-evaluation-hub 的 Maven 模块、调整父 POM 与依赖管理，或配置本地 Compose、Nacos 和中间件接入。
---

# 维护现有工程与本地环境

## 模块与构建

- 先查 [根 POM](../../../pom.xml) 的模块、BOM、插件与 profiles。新增模块时沿用同类模块的父 POM 和依赖方向。Spring Boot、Cloud、Alibaba 联动升级时核对兼容性。
- 区分独立 Spring Boot 应用、普通库与命令行工具。网关和三个业务服务使用 Boot 重打包，`hub-sdk/hub-cli` 通过 Shade 附加 `exec` JAR。Starter 与 CLI 都由根 POM 直接聚合。
- 依赖冲突时用 `mvn dependency:tree -Dverbose` 定位。改动打包、插件或依赖管理后，在根目录运行 `mvn -Pisolated-build verify`，检查受影响产物。该命令已包含单测、Spotless 与 Checkstyle。

## 环境与验证

- [微服务架构](../../../docs/architecture/微服务架构方案.md) 描述直连和服务发现。默认 `local` 直连，`nacos` 显式导入远程配置并按服务名发现实例。改动启动或路由时检查受影响应用的健康端点、请求路径和状态码。
- [基础编排](../../../docker/docker-compose.yml) 启动应用和控制台，[Nacos 叠加配置](../../../docker/docker-compose.nacos.yml) 启用注册中心。改动后可运行 `docker compose -f docker/docker-compose.yml -f docker/docker-compose.nacos.yml config --quiet`，只校验直连时去掉第二个文件。
- 业务服务通过 `middleware` 组合接入外部中间件。按 [接入指南](../../../docs/architecture/中间件与数据库接入.md) 配置专用测试环境，勿提交本地凭证。涉及集成测试时按 [README](../../../README.md) 选择 `database-it`、`dataset-it` 或 `middleware-it` 运行 `verify`，区分静态配置检查和实际连通性验证。
