-- 领取过期后恢复分发关联。已有父任务进入核对队列，成功状态沿用基线索引。
ALTER TABLE eval_tasks
    ADD COLUMN dispatch_token uuid,
    ADD COLUMN dispatch_until timestamptz,
    ADD COLUMN reconcile_at timestamptz DEFAULT now(),
    ADD CONSTRAINT eval_tasks_dispatch_lease CHECK ((dispatch_token IS NULL) = (dispatch_until IS NULL));

CREATE INDEX eval_tasks_reconcile_idx ON eval_tasks(reconcile_at, task_id)
    WHERE reconcile_at IS NOT NULL;
