# hub-sdk

Java 21 项目可使用 `com.hub:hub-sdk` 直接调用公开网关。Spring Boot 3 项目可使用 `com.hub:hub-spring-boot-starter` 自动装配客户端和临时被测端点。命令行工具以 `hub-cli` 的 `exec` 分类 JAR 发布。

## 认证

```java
URI gateway = URI.create("https://hub.example.test");
try (var hub = HubClient.builder(gateway).apiToken(System.getenv("HUB_API_TOKEN")).build()) {
    var report = hub.getReport(projectId, evaluationId);
    System.out.println(report.getMetrics());
}
```

`.apiToken(...)`、`.login(username, password)` 和 `.session(sessionId, csrfToken)` 三选一。调用方提供的会话需要包含当前 CSRF 值才能写入。SDK 连接远程网关使用 HTTPS，本机回环允许 HTTP。客户端在收到 401 后可以为令牌或密码认证更新会话。网络异常与暂时不可用的业务请求会限次重试，并沿用相同的正文和 `Idempotency-Key`。跨进程重试由调用方保留同一请求键。

控制面以部署授权绑定已有账号。完整令牌使用 `<公开标识>.<随机值>`，随机部分至少 32 个 URL 安全字符。客户端的 `Authorization: Bearer` 只发往 `POST /api/v1/auth/token/session`。它先从 `GET /api/v1/auth/me` 取得初始会话与 CSRF，再交换最长 15 分钟的账号会话。业务请求继续验证该账号及项目 RBAC。

```yaml
# 控制面的部署配置
hub:
  sdk-auth:
    tokens:
      ci-release:
        subject-id: <现有账号-ID>
        sha256: ${HUB_CI_RELEASE_TOKEN_SHA256}
        expires-at: "2027-01-01T00:00:00Z"
```

`sha256` 是完整令牌 UTF-8 字节的十六进制 SHA-256。控制面保管摘要，CI 密钥管理保管原值。账号应按实际职责授予项目权限。

## 数据与评测 API

| 操作 | Java 方法 |
| --- | --- |
| 上传 JSONL、CSV 或 Parquet | `uploadDataset`、`getImport`、`awaitImport` |
| 拉取固定版本 | `getDatasetVersion`、`getDatasetSamples`、`downloadDatasetVersion` |
| 提交评测及读取报告 | `startEvaluation`、`getEvaluation`、`awaitEvaluation`、`getReport` |
| 执行门禁及查询审计 | `checkGate`、`getGateResult` |

方法均要求显式项目 ID。上传按常规导入流程创建新版本草稿。下载按实际样本序号将已发布版本写为可重新导入的 JSONL，调用方负责关闭输出流及处理写入异常后的部分输出。等待超时后，服务端任务仍可按原 ID 查询。

## Spring Boot Starter

在业务项目添加常规 Maven 依赖 `com.hub:hub-spring-boot-starter:0.1.0-SNAPSHOT`。若只暴露被测端点，可省略客户端地址和令牌。默认不注册本地被测路由。

```yaml
hub:
  sdk:
    base-url: https://hub.example.test
    api-token: ${HUB_API_TOKEN}
    target:
      enabled: true
      token: ${HUB_TEST_TARGET_TOKEN}
      ttl: 30m
```

```java
@Bean
LocalSutHandler localTarget(MyBusinessModel model) {
    return input -> LocalSutResult.builder()
            .output(Map.of("text", model.answer(input.get("question").toString())))
            .build();
}
```

在 Hub 中登记 `sdk-target`，HTTPS 地址使用业务应用的 `/hub-sdk/v1/target/predict`，凭证引用绑定到该 HTTPS origin。需要访问私网时，评测服务使用现有 `hub.inference.private-origins` 与 `hub.inference.credential-origins` 配置精确授权，origin 包含端口，例如 `https://model.example.test:443`。凭证库中的 Bearer 值与 Starter 目标令牌对应。结果可附带实际输入/输出 Token、TTFT、TPOT 及 Agent 轨迹。联调窗口从应用启动开始，过期后端点拒绝调用业务 Bean。

## CLI

从仓库根执行 `mvn -pl hub-sdk/hub-cli -am package`。可执行文件位于 `hub-sdk/hub-cli/target/hub-cli-0.1.0-SNAPSHOT-exec.jar`。启用 `isolated-build` profile 时，输出位于 `target/isolated-build/hub-cli`。

CLI 使用 Java 21 运行。Windows 上如果 PATH 中有其他 Java 版本，可在 PowerShell 使用 `& "$env:JAVA_HOME/bin/java.exe" -jar ...`，其中 `JAVA_HOME` 指向 JDK 21。

CLI 从环境读取 `HUB_ENDPOINT`、`HUB_PROJECT_ID` 和 `HUB_API_TOKEN`。网关和项目也可通过 `--endpoint` 和 `--project` 指定。会话凭证用 `HUB_SESSION` 和 `HUB_CSRF_TOKEN` 传入，或用 `HUB_USERNAME`、`HUB_PASSWORD` 登录。

```text
java -jar hub-cli-0.1.0-SNAPSHOT-exec.jar dataset push --dataset <id> --version v2 --file samples.jsonl --split EVAL --wait
java -jar hub-cli-0.1.0-SNAPSHOT-exec.jar eval run --suite <id> --sut <id> --token-budget 10000 --commit-sha <full-sha> --performance --wait
java -jar hub-cli-0.1.0-SNAPSHOT-exec.jar eval watch --task <id> --wait-seconds 300 --poll-millis 1000
java -jar hub-cli-0.1.0-SNAPSHOT-exec.jar eval trends --suite <id> --window-days 30 --sampling-percent 100
java -jar hub-cli-0.1.0-SNAPSHOT-exec.jar gate check --policy <id> --task <id> --commit-sha <full-sha> --idempotency-key <ci-event-id>
```

`gate check` 的退出码为 `0`（PASS）、`1`（FAIL）、`2`（请求、评测或配置出错，或者门禁返回需要人工确认的 WARN）。默认输出 Markdown，`--json` 输出完整审计。`--mr-id` 和 `--pipeline-url` 可补充 CI 来源。

评测必须指定每个被测版本的正整数 Token 预算。普通评测可省略 `--commit-sha`，性能模式用 `--performance` 绕过预测缓存。发布评测和门禁均须传入与 SUT 登记版本一致的完整小写 Git SHA，并使用全量样本。Java 调用对应 `EvalRunRequest.setTokenBudget`、`setCommitSha`、`setPerformanceMode` 及 `GateRunRequest.setCommitSha`。

## CI 灰度模板与演练

开箱即用的 GitHub Actions / GitLab CI 灰度流水线模板（默认 `observe` 观测不阻断，稳定 1～2 周后切 `enforce` 强阻断）、CI 令牌生成脚本与端到端回归测试位于：

- 接入与观测转正指南：[CI 灰度接入与演练指南](../docs/CI%E7%81%B0%E5%BA%A6%E6%8E%A5%E5%85%A5%E4%B8%8E%E6%BC%94%E7%BB%83%E6%8C%87%E5%8D%97.md)
- 流水线模板与脚本：`scripts/ci/hub-ci-gate.sh`、`scripts/ci/github-actions-hub-gate.yml`、`scripts/ci/gitlab-ci-hub-gate.yml`、`scripts/ci/New-HubCiToken.ps1`
- 本地可执行 JAR 端到端验证：`node --test scripts/tests/CiGrayPilot.test.mjs`
