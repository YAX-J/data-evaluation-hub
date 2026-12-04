-- F2.2 项目插件快照和安全托管；主密钥永不进入数据库。
CREATE TABLE project_plugins (
    id varchar(36) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    execution_service varchar(20) NOT NULL CHECK (execution_service IN ('PIPELINE','EVAL_ENGINE')),
    kind varchar(20) NOT NULL CHECK (kind IN ('OPERATOR','EVALUATOR','ADAPTER')),
    plugin_id varchar(128) NOT NULL,
    version varchar(64) NOT NULL,
    name varchar(100) NOT NULL,
    descriptor jsonb NOT NULL,
    fingerprint char(64) NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('ACTIVE','DISABLED')),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision>0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(project_id,execution_service,kind,plugin_id,version)
);
CREATE INDEX project_plugins_page_idx ON project_plugins(project_id,created_at DESC,id);
COMMENT ON TABLE project_plugins IS '项目插件版本登记；元信息不可变，启停独立修订';

CREATE FUNCTION protect_plugin_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id,NEW.project_id,NEW.execution_service,NEW.kind,NEW.plugin_id,NEW.version,NEW.name,
        NEW.descriptor,NEW.fingerprint,NEW.created_at)
        IS DISTINCT FROM
       (OLD.id,OLD.project_id,OLD.execution_service,OLD.kind,OLD.plugin_id,OLD.version,OLD.name,
        OLD.descriptor,OLD.fingerprint,OLD.created_at) THEN
        RAISE EXCEPTION 'plugin snapshot is immutable';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER project_plugins_immutable BEFORE UPDATE ON project_plugins
    FOR EACH ROW EXECUTE FUNCTION protect_plugin_snapshot();

CREATE TABLE project_credentials (
    id varchar(36) PRIMARY KEY,
    project_id varchar(128) NOT NULL REFERENCES projects(project_id),
    name varchar(100) NOT NULL CHECK (btrim(name)<>''),
    description varchar(1000) NOT NULL,
    kind varchar(20) NOT NULL CHECK (kind IN ('API_KEY','BEARER_TOKEN','SECRET')),
    status varchar(10) NOT NULL CHECK (status IN ('ACTIVE','DISABLED')),
    revision bigint NOT NULL DEFAULT 1 CHECK (revision>0),
    key_id varchar(64) NOT NULL,
    iv bytea NOT NULL CHECK (octet_length(iv)=12),
    ciphertext bytea NOT NULL CHECK (octet_length(ciphertext)>=16),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX project_credentials_name_idx ON project_credentials(project_id,lower(name));
CREATE INDEX project_credentials_page_idx ON project_credentials(project_id,created_at DESC,id);
COMMENT ON TABLE project_credentials IS '仅保存 AES-256-GCM 密文与元数据，AAD 绑定项目及引用';
