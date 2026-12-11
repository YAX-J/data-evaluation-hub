import { Alert, Button, Progress, Table } from 'antd';
import { Link } from 'react-router-dom';
import { Database, FlaskConical, Layers3, RefreshCw, ShieldCheck, Workflow } from 'lucide-react';
import { useMemo } from 'react';
import type { EChartsOption } from 'echarts';
import { useProjectQuery, useWorkspace } from '../context';
import { api } from '../services/api';
import { Chart, EmptyState, PageHeader, QueryState, StatusTag } from '../components/common';
import { formatDate, formatNumber } from '../lib/pipeline';
import { ApiError } from '../services/http';

export default function Overview() {
  const { project } = useWorkspace();
  const query = useProjectQuery(['overview'], api.overview, { poll: true });
  const data = query.data;
  const overviewUnavailable = query.error instanceof ApiError && query.error.status === 404;
  const option = useMemo<EChartsOption>(
    () => ({
      color: ['#244bc5', '#d78962'],
      tooltip: { trigger: 'axis' },
      legend: { bottom: 0, icon: 'circle' },
      grid: { top: 22, right: 18, bottom: 50, left: 40, containLabel: true },
      xAxis: {
        type: 'category',
        data: data?.trend.map((item) => item.date) || [],
        boundaryGap: false,
        axisLine: { lineStyle: { color: '#dde3ee' } },
        axisLabel: { color: '#758197' },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        splitLine: { lineStyle: { color: '#edf0f5', type: 'dashed' } },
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
  const metrics = [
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
      detail: '门禁数据在评测服务，接入后展示',
    },
  ];
  return (
    <>
      <PageHeader
        title="项目概览"
        description="从数据到决策，查看项目的每一次质量变化。"
        action={
          <Button
            icon={<RefreshCw size={15} />}
            loading={query.isFetching}
            onClick={() => void query.refetch()}
            disabled={!project}
          >
            刷新概览
          </Button>
        }
      />
      <section className="overview-banner">
        <div className="overview-banner-copy">
          <span className="banner-mark">
            <Workflow size={19} /> 数据与评测，形成闭环
          </span>
          <h2>{project ? `${project.name}的质量工作台` : '让每一次迭代都有依据'}</h2>
          <p>
            沉淀可信的数据版本，编排可复现的评测，
            <br className="desktop-break" />
            让结果回到下一轮改进。
          </p>
          <Link to="/evaluations">进入评测中心</Link>
        </div>
        <div className="flow-illustration" aria-hidden="true">
          <div className="flow-line" />
          <div className="flow-item">
            <Database />
            <span>数据资产</span>
          </div>
          <div className="flow-item">
            <Workflow />
            <span>加工编排</span>
          </div>
          <div className="flow-item">
            <FlaskConical />
            <span>自动评测</span>
          </div>
          <div className="flow-item">
            <ShieldCheck />
            <span>质量反馈</span>
          </div>
          <div className="flow-return">持续迭代与难例回流</div>
        </div>
      </section>
      <div className="metric-grid">
        {metrics.map((metric) => (
          <div className="metric" key={metric.name}>
            <div className="metric-label">
              {metric.name}
              <metric.icon size={18} />
            </div>
            <div className="metric-value">
              {typeof metric.value === 'string' ? metric.value : formatNumber(metric.value)}
              <small>{metric.value !== undefined && metric.unit}</small>
            </div>
            <p>{metric.detail}</p>
          </div>
        ))}
      </div>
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
              <div className="overview-columns">
                <section className="panel">
                  <div className="section-heading">
                    <h2>评测执行趋势</h2>
                    <span className="muted">任务完成与失败数量</span>
                  </div>
                  {overview.trend.length ? (
                    <Chart option={option} label="评测完成与失败任务趋势" height={260} />
                  ) : (
                    <EmptyState
                      title="暂无评测趋势"
                      description="完成评测后，执行记录将汇总于此。"
                    />
                  )}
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
                  scroll={{ x: 680 }}
                  locale={{
                    emptyText: (
                      <EmptyState
                        title={
                          overview.recentTasksAvailable === false
                            ? '评测服务暂不可用'
                            : '还没有评测任务'
                        }
                        action={
                          overview.recentTasksAvailable === false ? (
                            <Link to="/evaluations">打开评测任务</Link>
                          ) : (
                            <Link to="/evaluations">发起首次评测</Link>
                          )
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
                        <Progress percent={value} size="small" style={{ width: 130 }} />
                      ),
                    },
                    { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
                  ]}
                />
              </section>
            </>
          )}
        </QueryState>
      )}
    </>
  );
}
