-- 按项目裁剪当前队列与最近结束的任务，避免监控轮询扫描整个历史。
CREATE INDEX async_tasks_operations_active_idx ON async_tasks(project_id, status, task_id)
    WHERE status IN ('QUEUED','PENDING','RUNNING');
CREATE INDEX async_tasks_operations_recent_idx ON async_tasks(project_id, updated_at DESC)
    WHERE status IN ('SUCCEEDED','FAILED','CANCELLED');
