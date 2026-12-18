-- 使用已有 ClickHouse 的管理员执行；密码使用原生查询参数提供。
-- 只创建缺失的专用库与账号，不覆盖现有数据或重置已有密码。
CREATE DATABASE IF NOT EXISTS hub_eval;
CREATE USER IF NOT EXISTS hub_eval IDENTIFIED WITH sha256_password BY {hub_eval_password:String};
GRANT SELECT, INSERT, CREATE TABLE ON hub_eval.* TO hub_eval;
-- ClickHouse 启用表引擎权限校验时，建表需要显式授予对应引擎权限。
GRANT TABLE ENGINE ON ReplacingMergeTree TO hub_eval;

-- 初次建表后由管理员依次应用 hub-eval-engine 的 analytics/migration/V2 和 V3。
-- 应用只检测物化列，旧库继续使用 JSON 查询，不给运行账户授予 ALTER。
