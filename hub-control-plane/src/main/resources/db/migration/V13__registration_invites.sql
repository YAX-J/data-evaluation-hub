-- 历史记录未保存邮箱确认来源。保留既有成员授权，新授权须重新核对普通账号的邮箱。
ALTER TABLE user_accounts ADD COLUMN identity_confirmed boolean NOT NULL DEFAULT false;
UPDATE user_accounts SET identity_confirmed = true WHERE platform_admin;

CREATE TABLE registration_invites (
    code_hash varchar(64) PRIMARY KEY,
    email varchar(200) NOT NULL,
    issued_by varchar(128) NOT NULL REFERENCES user_accounts(subject_id),
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz
);
