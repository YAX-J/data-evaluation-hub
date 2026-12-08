-- 管理员在 V1 之后执行，新增写入直接存储报告观测。历史数据可按需物化。
ALTER TABLE eval_sample_results ADD COLUMN IF NOT EXISTS report_observation
    Tuple(
        present UInt8,
        sample Tuple(
            tpotMs Nullable(Float64),
            reporting Tuple(
                cacheHit Nullable(UInt8),
                billedInputTokens Nullable(UInt64),
                billedOutputTokens Nullable(UInt64),
                cost Nullable(Decimal(38, 18)),
                currency String
            )
        )
    ) MATERIALIZED tuple(
        notEmpty(prediction_json),
        JSONExtract(prediction_json, concat(
            'Tuple(tpotMs Nullable(Float64), reporting Tuple(cacheHit Nullable(UInt8), ',
            'billedInputTokens Nullable(UInt64), billedOutputTokens Nullable(UInt64), ',
            'cost Nullable(Decimal(38, 18)), currency String))'
        ))
    )
