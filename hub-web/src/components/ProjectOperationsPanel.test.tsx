import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { projectOperationsSchema } from '../services/contracts';
import { ProjectOperationsPanel } from './ProjectOperationsPanel';

const sample = {
  tasks: {
    queued: 0,
    oldestWaitSeconds: 0,
    expiredLeases: 0,
    finished: 0,
    failed: 0,
    p95DurationSeconds: null,
    overageTokens: 0,
    feedbackFailures: 0,
  },
  failureRate: null,
  pendingAnalytics: null,
  alerts: ['ANALYTICS_UNAVAILABLE'],
};

describe('项目监控', () => {
  it('区分未知积压、无样本与真实零值', () => {
    const html = renderToStaticMarkup(
      <ProjectOperationsPanel failed={false} data={projectOperationsSchema.parse(sample)} />,
    );
    expect(html).toContain('未知');
    expect(html).toContain('暂无样本');
    expect(html).toContain('无法读取积压');
    expect(html).not.toContain('0.0%');
    expect(projectOperationsSchema.safeParse({ ...sample, pendingAnalytics: -1 }).success).toBe(
      false,
    );
  });

  it('保留实际失败比例与排查提示', () => {
    const data = {
      ...sample,
      tasks: { ...sample.tasks, finished: 10, failed: 1 },
      failureRate: 0.1,
      pendingAnalytics: 0,
      alerts: ['HIGH_FAILURE_RATE'],
    };
    const html = renderToStaticMarkup(<ProjectOperationsPanel failed={false} data={data} />);
    expect(html).toContain('10.0%');
    expect(html).toContain('失败率偏高');
    expect(html).not.toContain('未知');
  });

  it('刷新失败时不继续展示此前授权的监控数据', () => {
    const html = renderToStaticMarkup(<ProjectOperationsPanel failed data={sample} />);
    expect(html).toContain('无法读取项目监控');
    expect(html).not.toContain('过期租约');
  });
});
