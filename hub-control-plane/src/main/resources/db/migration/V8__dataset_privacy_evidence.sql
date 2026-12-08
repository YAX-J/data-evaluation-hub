-- R3 合规修复：隐私复核通过必须绑定可核验的脱敏执行证据，或结构化的人工确认留痕。
-- 历史已发布/已共享行可能没有证据；ADD CONSTRAINT ... NOT VALID 只跳过历史行校验，
-- 新插入或更新行仍由 PostgreSQL 强制校验，从而不修改既有 V1~V7 脚本也不阻塞迁移。
ALTER TABLE dataset_versions ADD COLUMN privacy_evidence_kind text;
ALTER TABLE dataset_versions ADD COLUMN privacy_evidence_operator text;
ALTER TABLE dataset_versions ADD COLUMN privacy_evidence_operator_version text;
ALTER TABLE dataset_versions ADD COLUMN privacy_redacted_count bigint
    CHECK (privacy_redacted_count IS NULL OR privacy_redacted_count >= 0);
ALTER TABLE dataset_versions ADD COLUMN privacy_evidence_task_id text;
ALTER TABLE dataset_versions ADD COLUMN privacy_attested_by text;
ALTER TABLE dataset_versions ADD COLUMN privacy_attested_at timestamptz;
ALTER TABLE dataset_versions ADD COLUMN privacy_evidence_reason text;

-- 隐私状态置为 PASSED 时必须有明确证据种类；历史行由 NOT VALID 跳过，新写入仍强制。
ALTER TABLE dataset_versions ADD CONSTRAINT privacy_passed_requires_evidence
    CHECK (privacy_status <> 'PASSED'
        OR (privacy_evidence_kind IS NOT NULL
            AND privacy_evidence_kind IN ('OPERATOR_REDACTION','MANUAL_ATTESTATION')))
    NOT VALID;

-- 自动证据必须绑定真实算子、算子版本、来源任务与可核验的替换计数。
ALTER TABLE dataset_versions ADD CONSTRAINT privacy_operator_evidence_complete
    CHECK (privacy_status <> 'PASSED'
        OR privacy_evidence_kind <> 'OPERATOR_REDACTION'
        OR (privacy_evidence_operator IS NOT NULL
            AND btrim(privacy_evidence_operator) <> ''
            AND privacy_evidence_operator_version IS NOT NULL
            AND btrim(privacy_evidence_operator_version) <> ''
            AND privacy_redacted_count IS NOT NULL
            AND privacy_evidence_task_id IS NOT NULL))
    NOT VALID;

-- 人工确认必须留下真实主体、确认时间和理由，不能只提交一个布尔结论。
ALTER TABLE dataset_versions ADD CONSTRAINT privacy_manual_attestation_complete
    CHECK (privacy_status <> 'PASSED'
        OR privacy_evidence_kind <> 'MANUAL_ATTESTATION'
        OR (privacy_attested_by IS NOT NULL
            AND btrim(privacy_attested_by) <> ''
            AND privacy_attested_at IS NOT NULL
            AND privacy_evidence_reason IS NOT NULL
            AND btrim(privacy_evidence_reason) <> ''))
    NOT VALID;

COMMENT ON COLUMN dataset_versions.privacy_evidence_kind IS
    '隐私证据种类：OPERATOR_REDACTION 为真实脱敏算子执行，MANUAL_ATTESTATION 为管理员人工确认无敏感字段';
COMMENT ON COLUMN dataset_versions.privacy_evidence_operator IS
    '产生自动证据的脱敏算子标识，人工确认或历史行为空';
COMMENT ON COLUMN dataset_versions.privacy_evidence_operator_version IS
    '产生自动证据的脱敏算子版本，人工确认或历史行为空';
COMMENT ON COLUMN dataset_versions.privacy_redacted_count IS
    '自动证据累计替换或安全标记数量，仅用于合规审计，不保存原始敏感值';
COMMENT ON COLUMN dataset_versions.privacy_evidence_task_id IS
    '产生自动证据的真实流水线任务标识，人工确认或历史行为空';
COMMENT ON COLUMN dataset_versions.privacy_attested_by IS
    '人工确认无敏感字段的真实主体标识，自动证据或历史行为空';
COMMENT ON COLUMN dataset_versions.privacy_attested_at IS
    '人工确认无敏感字段的时间，自动证据或历史行为空';
COMMENT ON COLUMN dataset_versions.privacy_evidence_reason IS
    '本次复核或人工确认的依据，禁止写入原始敏感数据';
