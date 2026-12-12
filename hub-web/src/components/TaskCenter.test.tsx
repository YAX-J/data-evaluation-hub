import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { QueryClient, type UseQueryResult } from '@tanstack/react-query';
import { PollStatus } from './PollStatus';
import { collectTasks } from './TaskCenter';
import { ApiError } from '../services/http';

/** 构造 PollStatus 所需的查询替身，只覆盖它读取的字段。 */
function fakeQuery(overrides: Partial<UseQueryResult<unknown>> = {}): UseQueryResult<unknown> {
  return {
    error: null,
    dataUpdatedAt: Date.now(),
    isFetching: false,
    ...overrides,
  } as UseQueryResult<unknown>;
}

describe('统一轮询指示', () => {
  it('进行中显示自动更新与最近更新时间', () => {
    const html = renderToStaticMarkup(<PollStatus query={fakeQuery()} active label="评测任务" />);
    expect(html).toContain('自动更新中');
    expect(html).toContain('秒前更新');
  });

  it('全部完成时说明已停止及原因', () => {
    const html = renderToStaticMarkup(
      <PollStatus query={fakeQuery()} active={false} label="评测任务" />,
    );
    expect(html).toContain('已停止');
    expect(html).toContain('评测任务已全部完成');
  });

  it('403/404 终止轮询时给出能力未开放或无权限', () => {
    const html = renderToStaticMarkup(
      <PollStatus
        query={fakeQuery({ error: new ApiError('无权限', 403, 'FORBIDDEN') })}
        active
        label="评测任务"
      />,
    );
    expect(html).toContain('能力未开放或无权限');
  });
});

describe('任务中心聚合', () => {
  it('只汇总当前项目的进行中/失败任务，并按任务 ID 去重', () => {
    const client = new QueryClient();
    client.setQueryData(['project', 'p-1', 'evaluations', 1, '', 20], {
      items: [
        { id: 't-1', name: 'RAG 基线回归', status: 'RUNNING', progress: 40 },
        { id: 't-2', name: '已完成任务', status: 'SUCCEEDED', progress: 100 },
        { id: 't-3', name: '失败任务', status: 'FAILED', error: '上游超时' },
      ],
      total: 3,
      page: 1,
      pageSize: 20,
    });
    // 同一任务在详情页缓存中也存在，不应重复出现。
    client.setQueryData(['project', 'p-1', 'evaluation', 't-1'], {
      id: 't-1',
      name: 'RAG 基线回归',
      status: 'RUNNING',
      progress: 40,
    });
    client.setQueryData(['project', 'p-2', 'evaluations', 1, '', 20], {
      items: [{ id: 'x-1', name: '别的项目', status: 'RUNNING' }],
      total: 1,
      page: 1,
      pageSize: 20,
    });

    const rows = collectTasks(client, 'p-1');
    expect(rows.map((row) => row.key)).toEqual(['t-1', 't-3']);
    expect(rows[0]).toMatchObject({
      name: 'RAG 基线回归',
      group: '评测任务',
      href: '/evaluations/t-1',
      progress: 40,
    });
    expect(rows[1]).toMatchObject({ status: 'FAILED', reason: '上游超时' });
  });

  it('没有可汇总任务时返回空数组，不伪造任务', () => {
    expect(collectTasks(new QueryClient(), 'p-1')).toEqual([]);
  });
});
