-- 策略保留固定基线版本；执行记录从插入开始由既有触发器保护。
ALTER TABLE gate_policies ADD COLUMN baseline_sut_id varchar(128);

ALTER TABLE gate_executions
    ADD COLUMN candidate_sut_id varchar(128),
    ADD COLUMN badcase_sample_ids jsonb NOT NULL DEFAULT '[]'::jsonb
        CHECK (jsonb_typeof(badcase_sample_ids) = 'array');

CREATE INDEX gate_executions_project_recent_idx
    ON gate_executions(project_id, evaluated_at DESC, execution_id);

-- 回写状态独立于不可变判定审计，便于可靠重试。
CREATE TABLE gate_comment_receipts (
    execution_id varchar(128) PRIMARY KEY REFERENCES gate_executions(execution_id),
    delivered_at timestamptz NOT NULL DEFAULT now()
);
