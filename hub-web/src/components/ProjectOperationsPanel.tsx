import { Alert } from 'antd';
import type { ProjectOperations } from '../services/contracts';
import { formatNumber } from '../lib/pipeline';

/** 按告警给出可执行的排查方向，不输出请求内容、凭证或目标地址。 */
const instructions: Record<string, string> = {
  QUEUE_DELAY: '排队时间过长，检查执行器容量',
  EXPIRED_LEASE: '租约已过期，检查任务重领和执行器心跳',
  SLOW_TASKS: '任务耗时偏高，检查慢任务',
  HIGH_FAILURE_RATE: '失败率偏高，检查最近失败的任务',
  TOKEN_OVERAGE: '实际用量超出预占，核对 Token 账目',
  FEEDBACK_FAILURE: '难例回流失败，检查导入任务',
  ANALYTICS_BACKLOG: '分析投递积压，检查 ClickHouse 写入',
  ANALYTICS_UNAVAILABLE: '无法读取积压，检查评测服务和项目权限',
};

/** 仅管理员可见。刷新失败时隐藏旧数据，避免把旧状态当成当前无告警。 */
export function ProjectOperationsPanel({
  data,
  failed,
}: {
  data?: ProjectOperations;
  failed: boolean;
}) {
  if (failed)
    return (
      <Alert showIcon type="warning" message="无法读取项目监控，请检查权限和服务状态后刷新概览。" />
    );
  if (!data) return <p role="status">正在读取项目监控…</p>;
  const { tasks, failureRate, pendingAnalytics, alerts } = data;
  const current = [
    ['排队任务', formatNumber(tasks.queued)],
    ['最长等待', formatNumber(tasks.oldestWaitSeconds) + ' 秒'],
    ['过期租约', formatNumber(tasks.expiredLeases)],
    ['待投递样本', pendingAnalytics === null ? '未知' : formatNumber(pendingAnalytics)],
  ];
  const recent = [
    ['失败 / 已结束', formatNumber(tasks.failed) + ' / ' + formatNumber(tasks.finished)],
    ['失败率', failureRate === null ? '暂无样本' : (failureRate * 100).toFixed(1) + '%'],
    [
      '耗时 P95',
      tasks.p95DurationSeconds === null
        ? '暂无样本'
        : formatNumber(tasks.p95DurationSeconds) + ' 秒',
    ],
    ['超额 Token', formatNumber(tasks.overageTokens)],
    ['回流失败', formatNumber(tasks.feedbackFailures)],
  ];
  return (
    <section className="panel operations-panel" aria-label="项目监控">
      <h2>项目监控</h2>
      {alerts.length > 0 && (
        <Alert
          showIcon
          type="warning"
          message={alerts.map((code) => instructions[code] ?? code).join('。')}
        />
      )}
      {[current, recent].map((rows, index) => (
        <div className="operations-window" key={index}>
          <h3>{index === 0 ? '当前队列' : '近 24 小时'}</h3>
          <dl>
            {rows.map(([label, value]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
        </div>
      ))}
    </section>
  );
}
