# 真实项目 CI/CD 质量门禁灰度接入指南（P1-3）

> 适用版本：`v0.1.0` 基线  
> 目标试点项目：星笺（Stellar）、myblog 或任意具备评测套件的业务仓库  
> 策略原则：**先观测（1～2 周 `observe` 不阻断），对账与误报率达标后再切换强阻断（`enforce`）**

---

## 1. 交付件清单

本仓库已提供开箱即用的 CI 灰度演练与集成资产：

| 文件 | 作用 |
| --- | --- |
| [scripts/ci/New-HubCiToken.ps1](../scripts/ci/New-HubCiToken.ps1) | 生成 `<token-id>.<secret>` 规范 CI 令牌及控制面 `sha256` YAML 配置（不落盘明文） |
| [scripts/ci/hub-ci-gate.sh](../scripts/ci/hub-ci-gate.sh) | GitHub Actions 与 GitLab CI 共用的标准执行脚本（支持 `observe` / `enforce`、幂等键、审计回放归档与退出码 `0/1/2`） |
| [scripts/ci/github-actions-hub-gate.yml](../scripts/ci/github-actions-hub-gate.yml) | GitHub Actions 工作流模板（默认 `observe`，自动写 Step Summary 与 PR 评论，上传 30 天审计产物） |
| [scripts/ci/gitlab-ci-hub-gate.yml](../scripts/ci/gitlab-ci-hub-gate.yml) | GitLab CI 模板（`hub:quality-gate:observe` 默认 `allow_failure: true`，就绪后切换 `hub:quality-gate:enforce`） |
| [scripts/tests/CiGrayPilot.test.mjs](../scripts/tests/CiGrayPilot.test.mjs) | 使用真实 `hub-cli-exec.jar` 验证 Bearer 换会话、全量评测、退出码 `0/1/2` 与同键幂等重放 |

---

## 2. 接入前准备（平台侧 3 步）

### 步骤 2.1：签发最小权限 CI 账号与令牌

1. 在目标 Hub 控制台为试点项目创建专用 CI 账号，仅授予该项目的评测与门禁执行最小权限（不授予组织管理员或其他项目权限）。
2. 在受控终端生成令牌与摘要（**切勿将原始令牌提交到任何仓库或工单**）：

```powershell
pwsh -NoProfile -File scripts/ci/New-HubCiToken.ps1 `
  -TokenId ci-stellar-pilot `
  -SubjectId <CI账号UUID> `
  -ValidDays 90
```

3. 将输出的 `hub.sdk-auth.tokens.<token-id>` YAML 片段写入控制面部署配置并滚动重启控制面；将 `HUB_API_TOKEN` 存入试点项目 CI 密钥库（GitHub Secrets 或 GitLab Protected/Masked Variable）。

### 步骤 2.2：分发可追溯 `hub-cli` 制品

在仓库根目录执行隔离构建并核对 SHA-256（与 [v0.1.0 发布与运维验收清单](./v0.1.0发布与运维验收清单.md) 保持一致）：

```powershell
mvn -B -Pisolated-build -pl hub-sdk/hub-cli -am package
Get-FileHash target/isolated-build/hub-cli/hub-cli-0.1.0-SNAPSHOT-exec.jar -Algorithm SHA256
```

将 `hub-cli-0.1.0-SNAPSHOT-exec.jar` 上传至组织内制品库，并把下载 URL 与 SHA-256 分别配置为试点仓库变量 `HUB_CLI_DOWNLOAD_URL`、`HUB_CLI_SHA256`。

### 步骤 2.3：在 Hub 中固化试点套件与动态基线门禁策略

1. 在试点项目中确保评测数据集版本已通过防泄漏扫描与隐私复核并发布（不可变 `EVAL` / `GOLD` 版本）。
2. 创建不可变 `EvalSuite`（推荐使用版本化 `TaskTemplate`），并在门禁页新建 `GatePolicy`：
   - **推荐基线模式**：`LAST_PASSED_RELEASE`（自动对齐同套件最近一次放行的全量发布任务，免去每次发版手工改基线 ID）；
   - **抗噪设置**：小样本套件（如 myblog 12 题、星笺 35 题）建议对相对退化规则启用 `requireStatisticalSignificance=true`（仅当退化超阈值且配对检验 $p < 0.05$ 时硬阻断，随机波动降级为 `WARN`）；
   - 先运行一次正常版本的全量性能模式评测并通过门禁，形成首个 `PASS` 基线。

---

## 3. 试点项目流水线接入（星笺 / myblog 通用）

1. 将 [scripts/ci/hub-ci-gate.sh](../scripts/ci/hub-ci-gate.sh) 复制到业务仓库相同路径。
2. 按 CI 平台选择复制：
   - GitHub Actions：复制 [scripts/ci/github-actions-hub-gate.yml](../scripts/ci/github-actions-hub-gate.yml) 为 `.github/workflows/hub-quality-gate.yml`；
   - GitLab CI：将 [scripts/ci/gitlab-ci-hub-gate.yml](../scripts/ci/gitlab-ci-hub-gate.yml) 引入 `.gitlab-ci.yml`。
3. 在业务仓库配置变量与密钥：

| 变量名 | 类型 | 示例 / 说明 |
| --- | --- | --- |
| `HUB_ENDPOINT` | Variable | `https://hub.example.org`（远程强制 HTTPS） |
| `HUB_PROJECT_ID` | Variable | 试点项目 UUID |
| `HUB_SUITE_ID` | Variable | 固定评测套件 UUID |
| `HUB_SUT_ID` | Variable | 候选版本 SUT UUID（其版本字段须与 `CI_COMMIT_SHA` 一致） |
| `HUB_GATE_POLICY_ID` | Variable | 质量门禁策略 UUID |
| `HUB_TOKEN_BUDGET` | Variable | `10000`（单次评测 Token 预算上限） |
| `HUB_GATE_MODE` | Variable | 灰度期固定 `observe`；转正后改为 `enforce` |
| `HUB_CLI_DOWNLOAD_URL` | Variable | 内网制品库 `hub-cli-0.1.0-SNAPSHOT-exec.jar` 下载地址 |
| `HUB_CLI_SHA256` | Variable | 制品 SHA-256 校验值 |
| `HUB_API_TOKEN` | **Secret** | 仅存密钥库，严禁明文回显 |

---

## 4. 退出码约定与三类必测场景

`hub-cli gate check` 遵循严格三态退出码，并在 `observe` 模式下仍将真实退出码写入 `hub-ci-artifacts/gate-result.env`：

| `HUB_GATE_EXIT` | 门禁状态 | 灰度模式 (`observe`) | 强阻断模式 (`enforce`) | 灰度首周必测构造 |
| :---: | :---: | --- | --- | --- |
| `0` | `PASS` | 评论/归档并放行 | 放行 | 正常候选提交全量跑批通过 |
| `1` | `FAIL` | 评论/归档但不阻断，记录真实退化 | **自动阻断合并/发布** | 刻意构造退化分支验证拦截 |
| `2` | `WARN` 或配置/网络/证据异常 | 评论/归档并告警人工核查 | **阻断并交人工确认** | 传错 SHA 或缺失基线验证拒放行 |

此外，脚本会在步骤 3 以**同一 `Idempotency-Key`** 回放拉取 `gate-audit.json`，验证返回同一 `HUB_GATE_AUDIT_ID` 且不产生重复门禁审计。

---

## 5. 灰度观察期（1～2 周）退出标准与切强阻断

灰度期间每日核对 `hub-ci-artifacts/gate-result.env`、`gate-audit.json` 与 Hub 控制台项目监控面板，全部满足后即可将 `HUB_GATE_MODE` 从 `observe` 切换为 `enforce`：

- [ ] 连续 1～2 周稳定触发评测与门禁，无非预期认证/网络/超时失败（`exit=2` 异常率可控）；
- [ ] 完成达标（`0`）、退化（`1`）、异常/告警（`2`）与同键幂等重放 4 类实测并留存审计 ID；
- [ ] 门禁误报率可接受，实际 Token 消耗与预算预占对账无异常漂移；
- [ ] 明确故障应急方案：若 Hub 维护或误报，项目负责人可通过手动变量临时回切 `HUB_GATE_MODE=observe`（并留存审批记录）。

---

## 6. 星笺与 myblog 一键灰度启动包

仓库已在 `scripts/ci/pilots/` 内置星笺（`stellar`）与 `myblog` 的动态基线策略模板与一键灰度脚本：

- [stellar-gray-policy.json](../scripts/ci/pilots/stellar-gray-policy.json)：对齐星笺 S9 检索基线（Recall@5 ≥ 0.95、MRR@5 ≥ 0.90、nDCG@5 ≥ 0.90，容忍 0.02 + 显著性抗噪 + `LAST_PASSED_RELEASE`）。
- [myblog-gray-policy.json](../scripts/ci/pilots/myblog-gray-policy.json)：对齐 myblog S11 12 题检索基线（Recall@5 ≥ 0.85、MRR@5 ≥ 0.90、nDCG@5 ≥ 0.85，容忍 0.02 + 显著性抗噪 + `LAST_PASSED_RELEASE`）。
- [Start-GrayPilot.ps1](../scripts/ci/pilots/Start-GrayPilot.ps1)：三步一键启动灰度：

```powershell
# 1) 导出星笺 / myblog 即插即用 CI 灰度包（复制到对应业务仓库即可启用）
pwsh -NoProfile -File scripts/ci/pilots/Start-GrayPilot.ps1 -Pilot stellar -Action ExportWorkflow
pwsh -NoProfile -File scripts/ci/pilots/Start-GrayPilot.ps1 -Pilot myblog  -Action ExportWorkflow

# 2) 在目标 Hub 上为试点套件一键注册动态基线灰度门禁策略（通过环境变量注入 HUB_API_TOKEN）
pwsh -NoProfile -File scripts/ci/pilots/Start-GrayPilot.ps1 -Pilot stellar -Action InitPolicy `
  -Gateway https://<target-gateway> -ProjectId <projectId> -SuiteId <suiteId>

# 3) 执行一次灰度观测实跑（不阻断，生成 pilot-observe-report.json 与幂等重放证据）
pwsh -NoProfile -File scripts/ci/pilots/Start-GrayPilot.ps1 -Pilot stellar -Action RunObserve `
  -Gateway https://<target-gateway> -ProjectId <projectId> -SuiteId <suiteId> `
  -SutId <sutId> -PolicyId <policyId> -CommitSha <40位小写SHA>
```
