-- 使用 PostgreSQL 16 的 psql，以有建库及建角色权限的管理员执行。
-- 密码从环境读取，不放入连接 URL、SQL 文件或命令行参数。
\set ON_ERROR_STOP on
\getenv control_password HUB_CONTROL_DB_PASSWORD
\getenv pipeline_password HUB_PIPELINE_DB_PASSWORD
\getenv eval_password HUB_EVAL_DB_PASSWORD
\if :{?control_password}
\else
    DO $$ BEGIN RAISE EXCEPTION 'Missing HUB_CONTROL_DB_PASSWORD'; END $$;
\endif
\if :{?pipeline_password}
\else
    DO $$ BEGIN RAISE EXCEPTION 'Missing HUB_PIPELINE_DB_PASSWORD'; END $$;
\endif
\if :{?eval_password}
\else
    DO $$ BEGIN RAISE EXCEPTION 'Missing HUB_EVAL_DB_PASSWORD'; END $$;
\endif

-- 拒绝空密码，防止首次初始化创建无法进行密码认证的账号。
SELECT length(:'control_password') > 0 AND length(:'pipeline_password') > 0 AND length(:'eval_password') > 0 AS passwords_present \gset
\if :passwords_present
\else
    DO $$ BEGIN RAISE EXCEPTION 'Service database passwords must not be empty'; END $$;
\endif

-- format 的标识符及字面量转义避免特殊字符改变 SQL 语义；已有账号不自动修改密码。
SELECT format('CREATE ROLE hub_control LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L', :'control_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'hub_control') \gexec
SELECT format('CREATE ROLE hub_pipeline LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L', :'pipeline_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'hub_pipeline') \gexec
SELECT format('CREATE ROLE hub_eval LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L', :'eval_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'hub_eval') \gexec

-- CREATE DATABASE 必须在事务外执行；存在的数据库不覆盖、不清空、不修改所有者。
-- 已存在角色不能因名称相同就被视为安全；显式拒绝带管理能力的服务身份。
SELECT count(*) = 3 AND bool_and(
    rolcanlogin AND NOT rolsuper AND NOT rolcreatedb AND NOT rolcreaterole
    AND NOT rolreplication AND NOT rolbypassrls
) AS service_roles_restricted
FROM pg_roles
WHERE rolname IN ('hub_control', 'hub_pipeline', 'hub_eval') \gset
\if :service_roles_restricted
\else
    DO $$ BEGIN RAISE EXCEPTION 'Service roles must be restricted login roles; review existing role privileges'; END $$;
\endif

SELECT 'CREATE DATABASE hub_control OWNER hub_control TEMPLATE template0 ENCODING ''UTF8'''
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'hub_control') \gexec
SELECT 'CREATE DATABASE hub_pipeline OWNER hub_pipeline TEMPLATE template0 ENCODING ''UTF8'''
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'hub_pipeline') \gexec
SELECT 'CREATE DATABASE hub_eval OWNER hub_eval TEMPLATE template0 ENCODING ''UTF8'''
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'hub_eval') \gexec

-- PostgreSQL 默认向 PUBLIC 授予连接权限，必须撤销以隔离三个服务账号。
REVOKE ALL ON DATABASE hub_control FROM PUBLIC;
REVOKE ALL ON DATABASE hub_pipeline FROM PUBLIC;
REVOKE ALL ON DATABASE hub_eval FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE hub_control TO hub_control;
GRANT CONNECT, TEMPORARY ON DATABASE hub_pipeline TO hub_pipeline;
GRANT CONNECT, TEMPORARY ON DATABASE hub_eval TO hub_eval;

\connect hub_control
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO hub_control;
\connect hub_pipeline
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO hub_pipeline;
\connect hub_eval
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO hub_eval;
