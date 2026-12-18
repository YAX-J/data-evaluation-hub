-- 历史套件继续用已冻结的 benchmark 名称解析内置 1.0.0。
ALTER TABLE eval_suites ADD COLUMN task_template_snapshot jsonb
    CHECK (task_template_snapshot IS NULL OR jsonb_typeof(task_template_snapshot) = 'object');
