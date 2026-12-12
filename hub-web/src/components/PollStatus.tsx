import { useEffect, useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import { ApiError } from '../services/http';

type PollState = 'polling' | 'done' | 'blocked';

/**
 * 统一轮询指示：把「数据是不是新的」讲清楚。
 *
 * 此前 5 处轮询只有评测列表标注了「每 5 秒更新」，其余静默刷新，
 * 用户无法判断页面是否还在自动更新，只能反复手动刷新。
 *
 * @param query 对应查询，用于读取最近更新时间与终止原因。
 * @param active 是否仍有进行中的任务；false 表示到达终态已停止轮询。
 * @param label 名词，用于拼出「自动更新中」之外的说明。
 */
export function PollStatus({
  query,
  active,
  label = '任务',
}: {
  query: UseQueryResult<unknown>;
  active: boolean;
  label?: string;
}) {
  const [, setTick] = useState(0);
  useEffect(() => {
    if (!active) {
      return;
    }
    const timer = setInterval(() => setTick((value) => value + 1), 1000);
    return () => clearInterval(timer);
  }, [active]);

  const blocked = query.error instanceof ApiError && [403, 404].includes(query.error.status);
  const state: PollState = blocked ? 'blocked' : active ? 'polling' : 'done';
  const seconds = query.dataUpdatedAt
    ? Math.max(0, Math.round((Date.now() - query.dataUpdatedAt) / 1000))
    : undefined;
  const text = (() => {
    if (state === 'blocked') {
      return '已停止：能力未开放或无权限';
    }
    if (state === 'done') {
      return `已停止：${label}已全部完成`;
    }
    if (seconds === undefined) {
      return '自动更新中 · 等待首次数据';
    }
    return `自动更新中 · ${seconds} 秒前更新`;
  })();

  return (
    <span className={`poll-status poll-status--${state}`} role="status">
      <span className="poll-dot" aria-hidden="true" />
      {text}
    </span>
  );
}
