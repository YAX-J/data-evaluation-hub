-- 仅新执行协议可在完成导入时把全部已验证分片绑定到最终版本内容指纹。
ALTER TABLE dataset_versions ADD COLUMN privacy_coverage_valid boolean;
ALTER TABLE dataset_versions ADD COLUMN privacy_verified_content_hash char(64)
    CHECK (privacy_verified_content_hash IS NULL
        OR (content_hash IS NOT NULL AND privacy_verified_content_hash = content_hash));

COMMENT ON COLUMN dataset_versions.privacy_verified_content_hash IS
    '所有分片均经租约证明校验时绑定的最终内容 SHA-256，旧版自动证据没有此字段';
COMMENT ON COLUMN dataset_versions.privacy_coverage_valid IS
    '导入中的分片覆盖聚合；任何分片未获验证后保持 false，完成前不签发证据';
