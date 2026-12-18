-- 管理员可在 V2 后执行；不改变旧分片或预测内容。
ALTER TABLE eval_sample_results ADD COLUMN IF NOT EXISTS report_answer String
    MATERIALIZED if(report_observation.present = 1, lowerUTF8(JSONExtractString(prediction_json, 'output', 'text')), '')
