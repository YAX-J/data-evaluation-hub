import { useEffect, useMemo, useRef, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { Badge, Button, Popover, Progress } from 'antd';
import { Link } from 'react-router-dom';
import { ListChecks } from 'lucide-react';
import { useWorkspace } from '../context';
import { statusMeta } from '../lib/labels';
import type { Status } from '../services/contracts';

/** 视为「进行中」的状态，任务中心默认展开这些任务。 */
const ACTIVE_STATUSES: Status[] = ['QUEUED', 'PENDING', 'RUNNING', 'PAUSED'];
/** 失败任务也保留入口，便于从任务中心直接定位失败原因。 */
const FAILED_STATUSES: Status[] = ['FAILED', 'BLOCKED'];

type TaskRow = {
  key: string;
  name: string;
  status: Status;
  progress?: number;
  group: string;
  href: string;
  reason?: string;
};

/** 分页型任务来源：键名 -> 分组与详情链接。 */
const PAGE_SOURCES: Record<
  string,
  { group: string; href: (item: Record<string, unknown>, key: unknown[]) => string }
> = {
  evaluations: {
    group: '评测任务',
    href: (item) => `/evaluations/${encodeURIComponent(String(item.id))}`,
  },
  'pipeline-runs': {
    group: '流水线执行',
    href: (_item, key) => `/pipelines/${encodeURIComponent(String(key[3]))}`,
  },
};

/** 单对象任务来源：键名 -> 分组、名称与详情链接。 */
const SINGLE_SOURCES: Record<
  string,
  {
    group: string;
    href: (data: Record<string, unknown>, key: unknown[]) => string;
    name: (data: Record<string, unknown>, key: unknown[]) => string;
  }
> = {
  evaluation: {
    group: '评测任务',
    href: (data) => `/evaluations/${encodeURIComponent(String(data.id))}`,
    name: (data) => String(data.name ?? '评测任务'),
  },
  import: {
    group: '数据导入',
    href: (_data, key) => `/datasets/${encodeURIComponent(String(key[3]))}`,
    name: (_data, key) => `数据集导入 · ${String(key[3]).slice(-6)}`,
  },
  'leakage-task': {
    group: '防泄漏扫描',
    href: () => '/datasets',
    name: () => '防泄漏扫描任务',
  },
};

/**
 * 从查询缓存聚合进行中与失败任务。
 *
 * 说明：服务端暂未提供跨模块任务聚合接口（文档 BE-1），这里只读取本次会话
 * 已加载的查询结果，不额外发请求、不伪造任务；刷新页面后未访问的模块不会出现在列表中。
 *
 * @param client 查询客户端。
 * @param projectId 当前项目。
 * @returns 去重后的任务行，进行中优先。
 */
export function collectTasks(client: QueryClient, projectId: string): TaskRow[] {
  const rows: TaskRow[] = [];
  const seen = new Set<string>();
  const push = (row: TaskRow) => {
    // 同一任务可能同时出现在列表与详情两个查询缓存里，按任务 ID 去重。
    if (seen.has(row.key)) {
      return;
    }
    seen.add(row.key);
    rows.push(row);
  };
  for (const query of client.getQueryCache().getAll()) {
    const key = query.queryKey as unknown[];
    if (key[0] !== 'project' || key[1] !== projectId || typeof key[2] !== 'string') {
      continue;
    }
    const kind = key[2];
    const data = query.state.data as unknown;
    if (!data || typeof data !== 'object') {
      continue;
    }
    const page = PAGE_SOURCES[kind];
    if (page && Array.isArray((data as { items?: unknown[] }).items)) {
      for (const raw of (data as { items: unknown[] }).items) {
        const item = raw as Record<string, unknown>;
        const status = item.status as Status | undefined;
        if (!status || ![...ACTIVE_STATUSES, ...FAILED_STATUSES].includes(status)) {
          continue;
        }
        push({
          key: String(item.id),
          name: String(item.name ?? '未命名任务'),
          status,
          progress: typeof item.progress === 'number' ? item.progress : undefined,
          group: page.group,
          href: page.href(item, key),
          reason: typeof item.error === 'string' ? item.error : undefined,
        });
      }
      continue;
    }
    const single = SINGLE_SOURCES[kind];
    const record = data as Record<string, unknown>;
    const status = record.status as Status | undefined;
    if (single && status && [...ACTIVE_STATUSES, ...FAILED_STATUSES].includes(status)) {
      push({
        key: String(record.id ?? key.join(':')),
        name: single.name(record, key),
        status,
        progress: typeof record.progress === 'number' ? record.progress : undefined,
        group: single.group,
        href: single.href(record, key),
        reason: typeof record.error === 'string' ? record.error : undefined,
      });
    }
  }
  const active = rows.filter((row) => ACTIVE_STATUSES.includes(row.status));
  const failed = rows.filter((row) => FAILED_STATUSES.includes(row.status)).slice(0, 5);
  return [...active, ...failed];
}

/**
 * 顶栏任务中心：汇总本次会话已加载的进行中/失败任务，提供直达入口。
 *
 * 数据只来自查询缓存，不新增请求；完整任务列表依赖服务端聚合接口。
 */
export function TaskCenter() {
  const { projectId } = useWorkspace();
  const client = useQueryClient();
  const [tasks, setTasks] = useState<TaskRow[]>(() => collectTasks(client, projectId));
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  useEffect(() => {
    const refresh = () => {
      if (timer.current) {
        return;
      }
      // 查询缓存变更非常频繁，这里合并到 400ms 一次，避免顶栏反复重渲染。
      timer.current = setTimeout(() => {
        timer.current = undefined;
        setTasks(collectTasks(client, projectId));
      }, 400);
    };
    const unsubscribe = client.getQueryCache().subscribe(refresh);
    refresh();
    return () => {
      unsubscribe();
      if (timer.current) {
        clearTimeout(timer.current);
        timer.current = undefined;
      }
    };
  }, [client, projectId]);

  const activeCount = useMemo(
    () => tasks.filter((task) => ACTIVE_STATUSES.includes(task.status)).length,
    [tasks],
  );
  const groups = useMemo(() => {
    const map = new Map<string, TaskRow[]>();
    for (const task of tasks) {
      map.set(task.group, [...(map.get(task.group) ?? []), task]);
    }
    return [...map.entries()];
  }, [tasks]);

  const content = (
    <div className="task-center">
      {groups.length ? (
        groups.map(([group, items]) => (
          <div className="task-center-group" key={group}>
            <p className="task-center-title">{group}</p>
            {items.map((task) => {
              const meta = statusMeta[task.status];
              return (
                <Link className="task-center-row" to={task.href} key={task.key}>
                  <div className="task-center-row-head">
                    <span>{task.name}</span>
                    <span className={`task-center-status task-center-status--${task.status}`}>
                      {meta.label}
                    </span>
                  </div>
                  {typeof task.progress === 'number' && (
                    <Progress percent={task.progress} size="small" showInfo={false} />
                  )}
                  {task.reason && (
                    <small className="task-center-reason">失败原因：{task.reason}</small>
                  )}
                </Link>
              );
            })}
          </div>
        ))
      ) : (
        <p className="task-center-empty">暂无进行中或失败的任务。</p>
      )}
      <p className="task-center-note">
        仅汇总本次会话已加载的任务；完整任务列表待服务端聚合接口。
        {!groups.length && (
          <>
            {' '}
            <Link to="/evaluations">去发起评测</Link>
          </>
        )}
      </p>
    </div>
  );

  return (
    <Popover placement="bottomRight" content={content} trigger="click">
      <Badge count={activeCount} size="small" offset={[-2, 2]}>
        <Button
          type="text"
          className="task-center-trigger"
          aria-label={`任务中心，${activeCount} 个进行中任务`}
        >
          <ListChecks size={18} />
          <span>任务</span>
        </Button>
      </Badge>
    </Popover>
  );
}

export { ACTIVE_STATUSES, FAILED_STATUSES };
export type { TaskRow };
