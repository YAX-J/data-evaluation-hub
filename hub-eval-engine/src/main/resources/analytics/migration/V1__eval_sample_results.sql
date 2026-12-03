-- 按月份控制分区数量；项目、任务和样本组成排序键，避免每个任务创建一个小分区。
-- 同一样本重试由业务幂等键和修订号保证，ReplacingMergeTree 的后台合并不是实时去重。
CREATE TABLE IF NOT EXISTS eval_sample_results (
    project_id String,
    eval_task_id String,
    target_id String,
    sut_version String,
    config_hash FixedString(64),
    sample_id String,
    sample_hash FixedString(64),
    dataset_version_id String,
    split Enum8('EVAL' = 1, 'GOLD' = 2),
    prediction_json String,
    scores Map(String, Float64),
    raw_scores Map(String, Float64),
    reasons Map(String, String),
    passed Map(String, UInt8),
    latency_ms Nullable(UInt64),
    ttft_ms Nullable(UInt64),
    input_tokens Nullable(UInt64),
    output_tokens Nullable(UInt64),
    error_code Nullable(String),
    error_message Nullable(String),
    event_month Date,
    observed_at DateTime64(3, 'UTC'),
    revision UInt64,
    CONSTRAINT project_required CHECK notEmpty(project_id),
    CONSTRAINT task_required CHECK notEmpty(eval_task_id),
    CONSTRAINT target_required CHECK notEmpty(target_id),
    CONSTRAINT sample_required CHECK notEmpty(sample_id),
    CONSTRAINT config_hash_valid CHECK match(config_hash, '^[0-9a-f]{64}$'),
    CONSTRAINT sample_hash_valid CHECK match(sample_hash, '^[0-9a-f]{64}$'),
    CONSTRAINT month_is_stable CHECK event_month = toStartOfMonth(event_month),
    CONSTRAINT normalized_scores_valid CHECK arrayAll(value -> isFinite(value) AND value >= 0 AND value <= 1, mapValues(scores)),
    CONSTRAINT raw_scores_finite CHECK arrayAll(value -> isFinite(value), mapValues(raw_scores)),
    CONSTRAINT passed_is_boolean CHECK arrayAll(value -> value <= 1, mapValues(passed))
)
ENGINE = ReplacingMergeTree(revision)
PARTITION BY toYYYYMM(event_month)
ORDER BY (project_id, eval_task_id, target_id, sample_id)
COMMENT '项目隔离的样本评测明细；event_month 取任务提交月份，重试必须保持相同分区与排序键'
