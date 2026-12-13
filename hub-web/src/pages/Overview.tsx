import { Alert, Button, Progress, Table, Tooltip } from 'antd';
import { Link } from 'react-router-dom';
import { Database, FlaskConical, Layers3, RefreshCw, ShieldCheck } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { useMemo, type ReactNode } from 'react';
import type { EChartsOption } from 'echarts';
import { useProjectQuery, useWorkspace } from '../context';
import { api } from '../services/api';
import { Chart, EmptyState, QueryState, StatusTag } from '../components/common';
import { ProjectOperationsPanel } from '../components/ProjectOperationsPanel';
import { GettingStarted } from '../components/GettingStarted';
import { PollStatus } from '../components/PollStatus';
import { chartAxisColors, chartPalette } from '../theme';
import { formatDate, formatNumber } from '../lib/pipeline';
import { projectRoleLabels } from '../lib/labels';
import { ApiError } from '../services/http';

/** 门禁数据未接入或无判定记录时的说明，不使用营销文案占位。 */
const GATE_UNAVAILABLE = '暂时无法读取门禁判定';

type Metric = {
  name: string;
  value?: string | number;
  icon: LucideIcon;
  unit: string;
  detail: ReactNode;
  /** 数值缺失时用 tooltip 说明原因，而不是留空。 */
  hint?: string;
};

export default function Overview() {
  const { project, can } = useWorkspace();
  const showOperations = !!project && can('PROJECT_MANAGE');
  const operations = useProjectQuery(['operations'], api.operations, {
    enabled: showOperations,
    poll: true,
  });
  const query = useProjectQuery(['overview'], api.overview, { poll: true });
  const data = query.data;
  const overviewUnavailable = query.error instanceof ApiError && query.error.status === 404;
  const option = useMemo<EChartsOption>(
    () => ({
      color: [chartPalette[0], chartPalette[1]],
      tooltip: { trigger: 'axis' },
      legend: { bottom: 0, icon: 'circle' },
      grid: { top: 22, right: 18, bottom: 50, left: 40, containLabel: true },
      xAxis: {
        type: 'category',
        data: data?.trend.map((item) => item.date) || [],
        boundaryGap: false,
        axisLine: { lineStyle: { color: chartAxisColors.line } },
        axisLabel: { color: chartAxisColors.label },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        splitLine: { lineStyle: { color: chartAxisColors.splitLine, type: 'dashed' } },
      },
      series: [
        {
          name: '完成任务',
          type: 'line',
          smooth: 0.25,
          symbolSize: 6,
          areaStyle: { opacity: 0.05 },
          data: data?.trend.map((item) => item.completed) || [],
        },
        {
          name: '失败任务',
          type: 'line',
          smooth: 0.25,
          symbolSize: 6,
          data: data?.trend.map((item) => item.failed) || [],
        },
      ],
    }),
    [data?.trend],
  );

  const roleLabel = project ? projectRoleLabels[project.role] : '';
  const summary = data
    ? `数据集 ${formatNumber(data.datasetCount)} · 样本 ${formatNumber(data.sampleCount)} · 运行中 ${formatNumber(data.runningTaskCount)}`
    : '正在加载项目统计…';

  const metrics: Metric[] = [
    {
      name: '数据集资产',
      value: data?.datasetCount,
      icon: Database,
      unit: '个',
      detail: data?.versionCount ? `共 ${data.versionCount} 个数据版本` : '项目内注册的数据集',
    },
    {
      name: '样本总量',
      value: data?.sampleCount,
      icon: Layers3,
      unit: '条',
      detail: '已发布版本的样本汇总',
    },
    {
      name: '运行中任务',
      value: data?.runningTaskCount,
      icon: FlaskConical,
      unit: '个',
      detail: '排队、运行或暂停中的任务',
    },
    {
      name: '门禁通过率',
      value: data?.gatePassRate == null ? undefined : `${(data.gatePassRate * 100).toFixed(1)}%`,
      icon: ShieldCheck,
      unit: '',
      detail:
        data?.gatePassRate == null ? (
          <Link to="/gates">{data?.gateStatsAvailable ? '近 14 天暂无判定' : '查看质量门禁'}</Link>
        ) : (
          `近 14 天（UTC）共 ${formatNumber(data.gateDecisionCount ?? 0)} 次判定`
        ),
      hint: data?.gateStatsAvailable ? '近 14 天暂无判定' : GATE_UNAVAILABLE,
    },
  ];

  return (
    <>
      {/* 上下文条替代原营销横幅：一屏内先给出项目、角色与关键数字，再进入图表。 */}
      <section className="page-context" aria-label="项目上下文">
        <div className="page-context-main">
          <h1>项目概览</h1>
          <p>
            {project ? <strong>{project.name}</strong> : '未选择项目空间'}
            {roleLabel && (
              <>
                <span className="context-sep">·</span>
                {roleLabel}
              </>
            )}
            <span className="context-sep">·</span>
            {summary}
          </p>
        </div>
        <div className="page-context-actions">
          <Link to="/evaluations" className="text-link">
            进入评测中心
          </Link>
          <Button
            icon={<RefreshCw size={15} />}
            loading={query.isFetching || operations.isFetching}
            onClick={() => {
              void query.refetch();
              if (showOperations) void operations.refetch();
            }}
            disabled={!project}
          >
            刷新概览
          </Button>
        </div>
      </section>
      <div className="metric-grid">
        {metrics.map((metric) => (
          <div className="metric" key={metric.name}>
            <div className="metric-label">
              {metric.name}
              <metric.icon size={16} />
            </div>
            <div className="metric-value">
              {metric.value === undefined ? (
                <Tooltip title={metric.hint || '暂无数据'}>
                  <span className="metric-empty">—</span>
                </Tooltip>
              ) : (
                <>
                  {typeof metric.value === 'string' ? metric.value : formatNumber(metric.value)}
                  <small>{metric.unit}</small>
                </>
              )}
            </div>
            <p className="metric-detail">{metric.detail}</p>
          </div>
        ))}
      </div>
      {showOperations && (
        <ProjectOperationsPanel data={operations.data} failed={operations.isError} />
      )}
      <GettingStarted />
      {overviewUnavailable && (
        <Alert
          showIcon
          type="info"
          message="项目统计暂未开放"
          description="当前可以管理项目、成员权限和资源配额。评测统计将在相关能力开放后提供。"
          action={<Link to="/settings">前往空间设置</Link>}
        />
      )}
      {!overviewUnavailable && (
        <QueryState query={query}>
          {(overview) => (
            <>
              <section className="panel">
                <div className="section-heading">
                  <h2>评测执行趋势</h2>
                  <span className="section-heading-aside">
                    <span className="muted">任务完成与失败数量</span>
                    <PollStatus query={query} active label="项目统计" />
                  </span>
                </div>
                {overview.trend.length ? (
                  <Chart option={option} label="评测完成与失败任务趋势" height={260} />
                ) : (
                  <EmptyState title="暂无评测趋势" description="完成评测后，执行记录将汇总于此。" />
                )}
              </section>
              <div className="overview-columns">
                <section className="panel">
                  <div className="section-heading">
                    <div>
                      <h2>最近评测任务</h2>
                      <p>追踪执行进度与评测结果</p>
                    </div>
                    <Link to="/evaluations" className="text-link">
                      查看全部
                    </Link>
                  </div>
                  <Table
                    rowKey="id"
                    dataSource={overview.recentTasks}
                    pagination={false}
                    size="small"
                    scroll={{ x: 620 }}
                    locale={{
                      emptyText: (
                        <EmptyState
                          compact
                          title={
                            overview.recentTasksAvailable === false
                              ? '评测服务暂不可用'
                              : '还没有评测任务'
                          }
                          action={
                            <Link to="/evaluations">
                              {overview.recentTasksAvailable === false
                                ? '打开评测任务'
                                : '发起首次评测'}
                            </Link>
                          }
                        />
                      ),
                    }}
                    columns={[
                      {
                        title: '任务名称',
                        dataIndex: 'name',
                        render: (name, row) => (
                          <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>{name}</Link>
                        ),
                      },
                      {
                        title: '状态',
                        dataIndex: 'status',
                        render: (status) => <StatusTag status={status} />,
                      },
                      {
                        title: '进度',
                        dataIndex: 'progress',
                        render: (value) => (
                          <Progress percent={value} size="small" style={{ width: 110 }} />
                        ),
                      },
                      { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
                    ]}
                  />
                </section>
                <section className="panel activity-panel">
                  <div className="section-heading">
                    <h2>最近动态</h2>
                    <span className="subtle-label">项目活动</span>
                  </div>
                  {overview.activities.length ? (
                    <ul className="activity-list">
                      {overview.activities.map((item) => (
                        <li key={item.id}>
                          <span className="activity-dot" />
                          <div>
                            <p>{item.title}</p>
                            <div>
                              <span className="subtle-label">{item.type}</span>
                              <time>{formatDate(item.createdAt)}</time>
                            </div>
                          </div>
                        </li>
                      ))}
                    </ul>
                  ) : (
                    <EmptyState
                      title="暂无项目动态"
                      description="数据与任务操作会在这里留下记录。"
                    />
                  )}
                </section>
              </div>
            </>
          )}
        </QueryState>
      )}
    </>
  );
}
