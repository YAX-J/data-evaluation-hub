# hub-sdk

面向全组织各业务研发项目的接入客户端 SDK（Maven Starter）与跨平台命令行工具（CLI）。

## 包职责规划

- `com.hub.sdk.client`：平台 OpenAPI 轻量级 Java 客户端（数据集上传/拉取、触发流水线与评测、查询门禁结果）
- `com.hub.sdk.starter`：Spring Boot AutoConfiguration 自动装配与注解式本地快速接入支持
- `com.hub.sdk.cli`：基于 Picocli 的 CLI 工具，用于本地调试与 GitLab CI / Jenkins 质量门禁卡点（标准化退出码 `0/1/2`）
- `resources/META-INF/spring`：Spring Boot 自动装配配置文件目录
