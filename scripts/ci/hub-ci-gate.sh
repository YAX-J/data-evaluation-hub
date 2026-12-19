#!/usr/bin/env bash
set -euo pipefail

# Data & Evaluation Hub 标准 CI 质量门禁执行脚本（支持观测灰度与强阻断切换）
# 必需环境变量：
#   HUB_ENDPOINT        Hub 网关地址（远程必须为 https://，仅本机回环允许 http://）
#   HUB_PROJECT_ID      项目 ID
#   HUB_API_TOKEN       最小权限 CI 令牌（格式 <token-id>.<secret>，严禁打印）
#   HUB_SUITE_ID        已发布不可变评测套件 ID
#   HUB_SUT_ID          被测对象登记 ID（版本须与 CI_COMMIT_SHA 一致）
#   HUB_GATE_POLICY_ID  门禁策略 ID
#   CI_COMMIT_SHA       40 或 64 位小写十六进制完整提交号
# 可选环境变量：
#   HUB_CLI_JAR         hub-cli 可执行 JAR 路径（默认 ./hub-cli-0.1.0-SNAPSHOT-exec.jar）
#   HUB_TOKEN_BUDGET    单次评测 Token 预算（默认 10000）
#   HUB_CONCURRENCY     评测并发度（默认 8）
#   HUB_WAIT_SECONDS    评测轮询等待秒数（默认 600）
#   HUB_GATE_MODE       observe（默认：仅观测留档、脚本退出 0）| enforce（强阻断：透传 0/1/2）
#   HUB_IDEMPOTENCY_KEY 跨重试幂等基键（默认取 CI 流水线事件 ID 或提交号）
#   CI_MR_ID            合并请求 / PR 编号（可选）
#   CI_PIPELINE_URL     CI 流水线链接（可选）
#   HUB_OUTPUT_DIR      结果产物目录（默认 ./hub-ci-artifacts）

HUB_CLI_JAR="${HUB_CLI_JAR:-./hub-cli-0.1.0-SNAPSHOT-exec.jar}"
HUB_TOKEN_BUDGET="${HUB_TOKEN_BUDGET:-10000}"
HUB_CONCURRENCY="${HUB_CONCURRENCY:-8}"
HUB_WAIT_SECONDS="${HUB_WAIT_SECONDS:-600}"
HUB_GATE_MODE="${HUB_GATE_MODE:-observe}"
HUB_OUTPUT_DIR="${HUB_OUTPUT_DIR:-./hub-ci-artifacts}"
JAVA_BIN="${JAVA_HOME:+${JAVA_HOME}/bin/java}"
JAVA_BIN="${JAVA_BIN:-java}"

require_env() {
  local name="$1"
  if [[ -z "${!name:-}" ]]; then
    echo "[hub-ci] 缺少必需环境变量: ${name}" >&2
    exit 2
  fi
}

require_env HUB_ENDPOINT
require_env HUB_PROJECT_ID
require_env HUB_API_TOKEN
require_env HUB_SUITE_ID
require_env HUB_SUT_ID
require_env HUB_GATE_POLICY_ID
require_env CI_COMMIT_SHA

if [[ ! -f "${HUB_CLI_JAR}" ]]; then
  echo "[hub-ci] 未找到 hub-cli 可执行包: ${HUB_CLI_JAR}" >&2
  exit 2
fi

if [[ ! "${CI_COMMIT_SHA}" =~ ^[0-9a-f]{40}([0-9a-f]{24})?$ ]]; then
  echo "[hub-ci] CI_COMMIT_SHA 必须为 40 或 64 位小写十六进制完整提交号" >&2
  exit 2
fi

if [[ "${HUB_GATE_MODE}" != "observe" && "${HUB_GATE_MODE}" != "enforce" ]]; then
  echo "[hub-ci] HUB_GATE_MODE 仅支持 observe 或 enforce，当前为: ${HUB_GATE_MODE}" >&2
  exit 2
fi

mkdir -p "${HUB_OUTPUT_DIR}"

BASE_KEY="${HUB_IDEMPOTENCY_KEY:-ci-${CI_COMMIT_SHA}}"
EVAL_KEY="eval-${BASE_KEY}"
GATE_KEY="gate-${BASE_KEY}"

EVAL_JSON="${HUB_OUTPUT_DIR}/eval-task.json"
GATE_MD="${HUB_OUTPUT_DIR}/gate-summary.md"
GATE_JSON="${HUB_OUTPUT_DIR}/gate-audit.json"
RESULT_ENV="${HUB_OUTPUT_DIR}/gate-result.env"

parse_json_field() {
  local file="$1"
  local field="$2"
  if command -v jq >/dev/null 2>&1; then
    jq -r --arg f "$field" '.[$f] // empty' "$file"
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import json,sys; d=json.load(open(sys.argv[1], encoding="utf-8")); print(d.get(sys.argv[2], "") or "")' "$file" "$field"
  elif command -v node >/dev/null 2>&1; then
    node -e 'const fs=require("fs"); const d=JSON.parse(fs.readFileSync(process.argv[1],"utf8")); console.log(d[process.argv[2]] ?? "");' "$file" "$field"
  else
    echo "[hub-ci] 需要 jq、python3 或 node 解析评测任务 JSON" >&2
    return 1
  fi
}

echo "[hub-ci] 步骤 1/3：以性能全量模式提交评测任务（mode=${HUB_GATE_MODE}）..."
set +e
"${JAVA_BIN}" -jar "${HUB_CLI_JAR}" eval run \
  --suite "${HUB_SUITE_ID}" \
  --sut "${HUB_SUT_ID}" \
  --token-budget "${HUB_TOKEN_BUDGET}" \
  --concurrency "${HUB_CONCURRENCY}" \
  --commit-sha "${CI_COMMIT_SHA}" \
  --idempotency-key "${EVAL_KEY}" \
  --performance \
  --wait \
  --wait-seconds "${HUB_WAIT_SECONDS}" \
  > "${EVAL_JSON}"
EVAL_EXIT=$?
set -e

if [[ "${EVAL_EXIT}" -ne 0 ]]; then
  echo "[hub-ci] 评测执行未成功（exit=${EVAL_EXIT}），详见 ${EVAL_JSON}" >&2
  {
    echo "HUB_EVAL_EXIT=${EVAL_EXIT}"
    echo "HUB_GATE_EXIT=2"
    echo "HUB_GATE_VERDICT=ERROR"
    echo "HUB_GATE_MODE=${HUB_GATE_MODE}"
  } > "${RESULT_ENV}"
  if [[ "${HUB_GATE_MODE}" == "observe" ]]; then
    echo "[hub-ci] 当前处于 observe 灰度模式，记录异常后放行（请人工核查日志）。"
    exit 0
  fi
  exit 2
fi

EVAL_TASK_ID="$(parse_json_field "${EVAL_JSON}" "id")"
if [[ -z "${EVAL_TASK_ID}" ]]; then
  echo "[hub-ci] 无法从 ${EVAL_JSON} 解析评测任务 ID" >&2
  exit 2
fi
echo "[hub-ci] 评测完成，taskId=${EVAL_TASK_ID}"

GATE_ARGS=(
  gate check
  --policy "${HUB_GATE_POLICY_ID}"
  --task "${EVAL_TASK_ID}"
  --sut "${HUB_SUT_ID}"
  --commit-sha "${CI_COMMIT_SHA}"
  --idempotency-key "${GATE_KEY}"
)
if [[ -n "${CI_MR_ID:-}" ]]; then
  GATE_ARGS+=(--mr-id "${CI_MR_ID}")
fi
if [[ -n "${CI_PIPELINE_URL:-}" ]]; then
  GATE_ARGS+=(--pipeline-url "${CI_PIPELINE_URL}")
fi

echo "[hub-ci] 步骤 2/3：执行质量门禁判定（Idempotency-Key=${GATE_KEY}）..."
set +e
"${JAVA_BIN}" -jar "${HUB_CLI_JAR}" "${GATE_ARGS[@]}" > "${GATE_MD}"
GATE_EXIT=$?
set -e

# 使用同一幂等键回放拉取结构化审计 JSON，不重复计数，同时验证审计幂等一致性。
echo "[hub-ci] 步骤 3/3：使用同一幂等键归档门禁审计 JSON..."
set +e
"${JAVA_BIN}" -jar "${HUB_CLI_JAR}" "${GATE_ARGS[@]}" --json > "${GATE_JSON}"
REPLAY_EXIT=$?
set -e

AUDIT_ID=""
VERDICT="ERROR"
if [[ -s "${GATE_JSON}" ]]; then
  AUDIT_ID="$(parse_json_field "${GATE_JSON}" "id" || true)"
  VERDICT="$(parse_json_field "${GATE_JSON}" "status" || echo "ERROR")"
fi

if [[ "${REPLAY_EXIT}" -ne "${GATE_EXIT}" ]]; then
  echo "[hub-ci] 警告：幂等回放退出码（${REPLAY_EXIT}）与首次判定（${GATE_EXIT}）不一致。" >&2
fi

{
  echo "HUB_EVAL_TASK_ID=${EVAL_TASK_ID}"
  echo "HUB_GATE_AUDIT_ID=${AUDIT_ID}"
  echo "HUB_GATE_VERDICT=${VERDICT}"
  echo "HUB_GATE_EXIT=${GATE_EXIT}"
  echo "HUB_GATE_MODE=${HUB_GATE_MODE}"
} > "${RESULT_ENV}"

cat "${GATE_MD}"

if [[ -n "${GITHUB_STEP_SUMMARY:-}" && -f "${GATE_MD}" ]]; then
  {
    cat "${GATE_MD}"
    echo ""
    echo "- **模式**：\`${HUB_GATE_MODE}\` | **评测任务**：\`${EVAL_TASK_ID}\` | **门禁审计 ID**：\`${AUDIT_ID:-N/A}\` | **CLI 退出码**：\`${GATE_EXIT}\`"
  } >> "${GITHUB_STEP_SUMMARY}"
fi

echo "[hub-ci] 门禁结束：verdict=${VERDICT}, auditId=${AUDIT_ID:-N/A}, exit=${GATE_EXIT}, mode=${HUB_GATE_MODE}"

if [[ "${HUB_GATE_MODE}" == "observe" ]]; then
  echo "[hub-ci] 当前为灰度观测模式（observe），不阻断流水线；待 1~2 周观察稳定后将 HUB_GATE_MODE 改为 enforce。"
  exit 0
fi

exit "${GATE_EXIT}"
