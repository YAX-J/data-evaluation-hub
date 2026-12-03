-- F2.1 只新增迁移；已部署的 V1 校验和保持不变。
CREATE TABLE user_accounts (
    subject_id varchar(128) PRIMARY KEY,
    username varchar(100) NOT NULL,
    display_name varchar(100) NOT NULL CHECK (btrim(display_name) <> ''),
    email varchar(200) NOT NULL,
    password_hash varchar(100) NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    platform_admin boolean NOT NULL DEFAULT false,
    project_creator boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (username ~ '^[A-Za-z0-9_.@-]{3,100}$'),
    CHECK (btrim(email) <> '')
);
CREATE UNIQUE INDEX user_accounts_username_idx ON user_accounts(lower(username));
CREATE UNIQUE INDEX user_accounts_email_idx ON user_accounts(lower(email));
COMMENT ON TABLE user_accounts IS '真实本地账号；只保存 BCrypt 哈希，组织管理员没有项目越权特权';

-- 登录限流跨实例持久化，只保存来源和登录标识的哈希，不保存明文密码。
CREATE TABLE auth_login_attempts (
    scope_hash varchar(80) PRIMARY KEY,
    window_start timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL CHECK (attempts > 0)
);
CREATE INDEX auth_login_attempts_window_idx ON auth_login_attempts(window_start);

-- 兼容 V1 已使用的角色；开发者与评测员在新角色矩阵中分别授权。
ALTER TABLE project_members DROP CONSTRAINT project_members_role_check;
UPDATE project_members SET role = 'PROJECT_ADMIN' WHERE role = 'ADMIN';
UPDATE project_members SET role = 'DEVELOPER' WHERE role = 'EDITOR';
ALTER TABLE project_members ADD CONSTRAINT project_members_role_check
    CHECK (role IN ('PROJECT_ADMIN','DEVELOPER','EVALUATOR','VIEWER'));
CREATE INDEX project_members_subject_idx ON project_members(subject_id, project_id);
ALTER TABLE projects ADD COLUMN archived boolean NOT NULL DEFAULT false;
ALTER TABLE projects ADD COLUMN storage_limit_bytes bigint NOT NULL DEFAULT 10737418240 CHECK (storage_limit_bytes >= 0);
ALTER TABLE projects ADD COLUMN monthly_token_limit bigint NOT NULL DEFAULT 1000000 CHECK (monthly_token_limit >= 0);
ALTER TABLE projects ADD COLUMN storage_used_bytes bigint NOT NULL DEFAULT 0 CHECK (storage_used_bytes >= 0);
COMMENT ON COLUMN projects.archived IS '删除采用归档，保留不可变资产及审计；归档项目拒绝后续业务读写';

-- 会话表只由控制面访问，其他服务通过内部授权客户端验证，不共享 Mapper。
CREATE TABLE spring_session (
    primary_id char(36) NOT NULL PRIMARY KEY,
    session_id char(36) NOT NULL UNIQUE,
    creation_time bigint NOT NULL,
    last_access_time bigint NOT NULL,
    max_inactive_interval integer NOT NULL,
    expiry_time bigint NOT NULL,
    principal_name varchar(100)
);
CREATE INDEX spring_session_expiry_idx ON spring_session(expiry_time);
CREATE INDEX spring_session_principal_idx ON spring_session(principal_name);
CREATE TABLE spring_session_attributes (
    session_primary_id char(36) NOT NULL REFERENCES spring_session(primary_id) ON DELETE CASCADE,
    attribute_name varchar(200) NOT NULL,
    attribute_bytes bytea NOT NULL,
    PRIMARY KEY (session_primary_id, attribute_name)
);

CREATE TABLE project_monthly_usage (
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    month char(7) NOT NULL CHECK (month ~ '^[0-9]{4}-[0-9]{2}$'),
    tokens_used bigint NOT NULL DEFAULT 0 CHECK (tokens_used >= 0),
    PRIMARY KEY (project_id, month)
);
CREATE TABLE quota_reservations (
    reservation_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    subject_id varchar(128) NOT NULL,
    request_key varchar(128) NOT NULL CHECK (btrim(request_key) <> ''),
    storage_bytes bigint NOT NULL CHECK (storage_bytes >= 0),
    tokens bigint NOT NULL CHECK (tokens >= 0),
    month char(7) NOT NULL,
    permission varchar(32) NOT NULL CHECK (permission IN ('DATASET_WRITE','PIPELINE_WRITE','EVAL_WRITE','GATE_WRITE')),
    settled boolean NOT NULL DEFAULT false,
    actual_storage_bytes bigint,
    actual_tokens bigint,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, subject_id, request_key),
    CHECK ((NOT settled AND actual_storage_bytes IS NULL AND actual_tokens IS NULL) OR
        (settled AND actual_storage_bytes IS NOT NULL AND actual_tokens IS NOT NULL
         AND actual_storage_bytes BETWEEN 0 AND storage_bytes AND actual_tokens BETWEEN 0 AND tokens))
);
CREATE INDEX quota_reservations_project_idx ON quota_reservations(project_id, settled, month);
COMMENT ON TABLE quota_reservations IS '任务提交前的幂等资源预占；结算不得突破预占上界';

CREATE TABLE project_audit_events (
    event_id varchar(128) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    subject_id varchar(128) NOT NULL,
    action varchar(100) NOT NULL,
    resource_id varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX project_audit_events_project_idx ON project_audit_events(project_id, created_at DESC, event_id);
COMMENT ON TABLE project_audit_events IS '只追加审计，不记录密码、密钥、Cookie 或完整请求正文';
CREATE FUNCTION reject_audit_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Project audit is append only' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER project_audit_events_immutable BEFORE UPDATE OR DELETE ON project_audit_events
    FOR EACH ROW EXECUTE FUNCTION reject_audit_change();
