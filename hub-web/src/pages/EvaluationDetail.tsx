import { SuiteTrends, SliceTable } from '../components/EvaluationInsights';
import { randomUuid } from '../lib/uuid';
import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Descriptions,
  Dropdown,
  Form,
  InputNumber,
  Popconfirm,
  Progress,
  Select,
  Table,
  Tabs,
  Tag,
} from 'antd';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Download, Pause, Play, RefreshCw } from 'lucide-react';
import type { EChartsOption } from 'echarts';
import { canFeedback, feedbackLabel } from '../lib/feedback';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage, useBreadcrumbTitle } from '../context';
import {
  Chart,
  CreateModal,
  DataTable,
  EmptyState,
  PermissionButton,
  QueryState,
  StatusTag,
} from '../components/common';
import { PollStatus } from '../components/PollStatus';
import { DetailPage } from '../components/templates';
import { ResourceSelect } from '../components/ResourceSelect';
import { ArenaQueuePanel } from '../components/ArenaPanels';
import { EvidenceButton } from '../components/AnswerEvidence';
import { AnswerQualityPanel } from '../components/AnswerQualityPanel';
import { formatDate, formatNumber, isRunning, isTerminalStatus } from '../lib/pipeline';
import { arenaLabels } from '../lib/labels';
import { chartAxisColors, chartPalette, colors } from '../theme';

function SampleScores({ taskId }: { taskId: string }) {
  const [page, setPage] = useState(1);
  const query = useProjectQuery(['evaluation-scores', taskId, page], (project, signal) =>
    api.evaluationScores(project, taskId, page, signal),
  );
  return (
    <DataTable
      query={query}
      page={page}
      setPage={setPage}
      rowKey={(row) => JSON.stringify([row.sutId, row.sampleId])}
      emptyText="暂无评分"
      columns={[
        {
          title: '样本',
          render: (_, row) => (
            <EvidenceButton taskId={taskId} sutId={row.sutId} sampleId={row.sampleId} />
          ),
        },
        { title: '被测版本', dataIndex: 'sutId' },
        {
          title: '指标得分',
          render: (_, row) =>
            Object.entries(row.scores).map(([metric, score]) => (
              <Tag key={metric}>
                {metric} {formatNumber(score)}
              </Tag>
            )),
        },
        {
          title: '说明',
          render: (_, row) => row.errorCode || Object.values(row.reasons).join(' / '),
        },
      ]}
    />
  );
}

function ReportView({ taskId }: { taskId: string }) {
  const { projectId } = useWorkspace();
  const { message } = App.useApp();
  const report = useProjectQuery(['report', taskId], (p, signal) => api.report(p, taskId, signal));
  const [metricKey, setMetricKey] = useState<string>();
  const metric =
    report.data?.metrics.find((item) => item.key === metricKey) || report.data?.metrics[0];
  const option = useMemo<EChartsOption>(
    () => ({
      color: [colors.brand],
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        valueFormatter: (value) => `${value} ${metric?.unit || ''}`,
      },
      grid: { left: 20, right: 25, bottom: 10, top: 25, containLabel: true },
      xAxis: {
        type: 'category',
        data: metric?.values.map((item) => item.sutName) || [],
        axisLabel: { interval: 0 },
      },
      yAxis: {
        type: 'value',
        name: metric?.unit,
        splitLine: { lineStyle: { color: chartAxisColors.splitLine, type: 'dashed' } },
      },
      series: [
        {
          type: 'bar',
          barMaxWidth: 50,
          itemStyle: { borderRadius: [5, 5, 0, 0] },
          data: metric?.values.map((item) => item.value) || [],
        },
      ],
    }),
    [metric],
  );
  // 雷达图只使用所有被测版本都有真实值的维度；缺失维度直接排除，不用 0 分冒充。
  const radar = useMemo(() => {
    const metrics = report.data?.metrics || [];
    const sutNames = new Map<string, string>();
    metrics.forEach((item) =>
      item.values.forEach((value) => sutNames.set(value.sutId, value.sutName)),
    );
    const sutIds = [...sutNames.keys()];
    const complete = metrics.filter((item) =>
      sutIds.every((sutId) => item.values.some((value) => value.sutId === sutId)),
    );
    if (sutIds.length < 2 || complete.length < 2) {
      return undefined;
    }
    const radarOption: EChartsOption = {
      color: [...chartPalette],
      tooltip: { trigger: 'item' },
      legend: { top: 0, type: 'scroll' },
      radar: {
        radius: '62%',
        splitNumber: 4,
        axisName: { color: colors.textSecondary },
        indicator: complete.map((item) => {
          const max = Math.max(...item.values.map((value) => value.value));
          return {
            name: item.unit ? `${item.name}（${item.unit}）` : item.name,
            max: max > 0 ? max : 1,
          };
        }),
      },
      series: [
        {
          type: 'radar',
          symbolSize: 4,
          data: sutIds.map((sutId) => ({
            name: sutNames.get(sutId),
            value: complete.map(
              (item) => item.values.find((value) => value.sutId === sutId)!.value,
            ),
          })),
        },
      ],
    };
    return {
      option: radarOption,
      dimensionCount: complete.length,
      skipped: metrics.length - complete.length,
    };
  }, [report.data]);
  const download = useMutation({
    mutationFn: async (format: 'md' | 'xlsx' | 'pdf') => {
      const file = await api.reportExport(projectId, taskId, format);
      const url = URL.createObjectURL(file);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = `evaluation-${taskId}.${format}`;
      anchor.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <QueryState query={report}>
      {(data) => (
        <>
          <div className="section-heading">
            <div>
              <h2>多维评测结果</h2>
              <p>生成时间：{formatDate(data.generatedAt)}</p>
            </div>
            <div className="inline-actions">
              <Button href={api.reportDetailsUrl(projectId, taskId)} icon={<Download size={15} />}>
                下载逐样本 JSONL
              </Button>
              <Dropdown
                trigger={['click']}
                menu={{
                  items: [
                    { key: 'md', label: 'Markdown' },
                    { key: 'xlsx', label: 'Excel' },
                    { key: 'pdf', label: 'PDF' },
                  ],
                  onClick: ({ key }) => {
                    if (key === 'md' || key === 'xlsx' || key === 'pdf') download.mutate(key);
                  },
                }}
              >
                <Button icon={<Download size={15} />} loading={download.isPending}>
                  导出报告
                </Button>
              </Dropdown>
            </div>
          </div>
          <div className="usage-grid">
            {[
              { label: '输入 Token', value: formatNumber(data.usage.inputTokens) },
              { label: '输出 Token', value: formatNumber(data.usage.outputTokens) },
              {
                label: '缓存命中率',
                value:
                  data.usage.cacheHitRate === null
                    ? '—'
                    : `${(data.usage.cacheHitRate * 100).toFixed(1)}%`,
              },
              { label: `调用费用（${data.usage.currency}）`, value: formatNumber(data.usage.cost) },
            ].map((item) => (
              <div key={item.label}>
                <span>{item.label}</span>
                <strong>{item.value}</strong>
              </div>
            ))}
          </div>
          {metric ? (
            <>
              <div className="chart-toolbar">
                <Select
                  aria-label="对比指标"
                  value={metric.key}
                  onChange={setMetricKey}
                  options={data.metrics.map((item) => ({ value: item.key, label: item.name }))}
                  style={{ minWidth: 200 }}
                />
                <span className="muted">
                  {metric.higherIsBetter ? '数值越高越好' : '数值越低越好'}
                </span>
              </div>
              <Chart option={option} label={`${metric.name}被测对象对比`} />
              <Table
                rowKey={(row) => `${row.key}-${row.sutId}`}
                pagination={false}
                scroll={{ x: 600 }}
                dataSource={data.metrics.flatMap((m) =>
                  m.values.map((value) => ({ ...value, key: m.key, metric: m.name, unit: m.unit })),
                )}
                columns={[
                  { title: '指标', dataIndex: 'metric' },
                  { title: '被测对象', dataIndex: 'sutName' },
                  { title: '得分', render: (_, row) => `${formatNumber(row.value)} ${row.unit}` },
                  {
                    title: '95% 置信区间',
                    render: (_, row) =>
                      row.ciLow === null || row.ciHigh === null
                        ? '未提供'
                        : `[${row.ciLow}, ${row.ciHigh}]`,
                  },
                ]}
              />
              <div className="section-heading">
                <div>
                  <h3>多模型能力雷达</h3>
                  <p>仅使用每个被测版本都存在的真实指标维度。</p>
                </div>
                {radar && <span className="muted">{radar.dimensionCount} 个完整维度</span>}
              </div>
              {radar ? (
                <>
                  <Chart option={radar.option} label="多模型多维度能力雷达" height={360} />
                  {radar.skipped > 0 && (
                    <Alert
                      type="warning"
                      showIcon
                      message={`${radar.skipped} 个维度缺少全部被测对象的评分，未在雷达图中合成。`}
                    />
                  )}
                </>
              ) : (
                <EmptyState
                  title="暂无可比较的完整维度"
                  description="雷达图需要至少两个被测版本，且同一维度均有真实评分。"
                />
              )}
            </>
          ) : (
            <EmptyState title="报告暂无指标" />
          )}
        </>
      )}
    </QueryState>
  );
}

function Badcases({ taskId }: { taskId: string }) {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const [page, setPage] = useState(1);
  const [selected, setSelected] = useState<React.Key[]>([]);
  const [open, setOpen] = useState(false);
  const [category, setCategory] = useState<string>();
  const [threshold, setThreshold] = useState(0.6);
  const clusters = useProjectQuery(['badcase-clusters', taskId, threshold], (p, signal) =>
    api.badcaseClusters(p, taskId, signal, threshold),
  );
  const query = useProjectQuery(
    ['badcases', taskId, page, category, threshold],
    (p, signal) => api.badcases(p, taskId, page, category, signal, threshold),
    {
      poll: true,
      pollWhile: (data) =>
        data?.items.some((row) => !!row.feedback && !isTerminalStatus(row.feedback.importStatus)) ??
        false,
    },
  );
  const rows =
    query.data?.items.filter((row) => selected.includes(row.id) && canFeedback(row)) ?? [];
  const samples = [...new Set(rows.map((row) => row.sampleId))];
  return (
    <>
      <div className="section-heading">
        <div>
          <h2>难例明细</h2>
          <label>
            低分阈值{' '}
            <InputNumber
              min={0.001}
              max={1}
              step={0.05}
              value={threshold}
              onChange={(value) => {
                if (value && value <= 1 && value > 0) {
                  setThreshold(value);
                  setPage(1);
                  setCategory(undefined);
                  setSelected([]);
                }
              }}
            />
          </label>
          <p>
            导入失败或取消后可重新勾选回流。审核发布后，用新版本创建套件，在同一套件上全量复评基线和候选。
          </p>
        </div>
        <PermissionButton
          permission="DATASET_WRITE"
          disabled={!samples.length}
          onClick={() => setOpen(true)}
        >
          回流所选难例（{samples.length}）
        </PermissionButton>
      </div>
      <div className="chart-toolbar">
        <Select
          allowClear
          placeholder="全部错误类型"
          value={category}
          options={clusters.data?.map((item) => ({
            value: item.category,
            label: `${item.label}（${item.count}）`,
          }))}
          onChange={(value) => {
            setCategory(value);
            setPage(1);
            setSelected([]);
          }}
          style={{ minWidth: 190 }}
        />
        <Button loading={query.isFetching} onClick={() => void query.refetch()}>
          刷新回流进度
        </Button>
      </div>
      <DataTable
        query={query}
        page={page}
        setPage={(value) => {
          setPage(value);
          setSelected([]);
        }}
        rowSelection={{
          selectedRowKeys: rows.map((row) => row.id),
          onChange: setSelected,
          getCheckboxProps: (row) => ({
            disabled: !can('DATASET_WRITE') || !canFeedback(row),
          }),
        }}
        columns={[
          {
            title: '样本 ID',
            render: (_, row) => (
              <EvidenceButton taskId={taskId} sutId={row.sutId} sampleId={row.sampleId} />
            ),
          },
          { title: '原被测版本', dataIndex: 'sutId', ellipsis: true },
          { title: '错误归因', dataIndex: 'reason' },
          { title: '得分', dataIndex: 'score', render: (value) => value ?? '—' },
          {
            title: '回流进度',
            render: (_, row) => {
              const progress = row.feedback;
              if (!progress) {
                return feedbackLabel(row);
              }
              return (
                <div>
                  <Tag>{feedbackLabel(row)}</Tag>
                  <Link to={`/datasets/${encodeURIComponent(progress.datasetId)}`}>
                    {progress.version}
                  </Link>
                  <div>
                    导入任务 <code>{progress.importTaskId}</code>
                  </div>
                  {progress.error && <div>{progress.error}</div>}
                  {progress.retests.length > 0 && (
                    <div>
                      复评套件 <code>{progress.retests[0].suiteId}</code>
                    </div>
                  )}
                  {progress.retests.map((result) => (
                    <div key={result.sutId}>
                      <Link to={`/evaluations/${encodeURIComponent(result.taskId)}?tab=report`}>
                        {result.sutId} · 复评最低分 {result.score ?? '未评分'}
                      </Link>
                    </div>
                  ))}
                </div>
              );
            },
          },
        ]}
        expandable={{
          expandedRowRender: (row) => (
            <div className="sample-comparison">
              <div>
                <h4>输入</h4>
                <pre>{row.input}</pre>
              </div>
              <div>
                <h4>期望输出</h4>
                <pre>{row.expected || '未提供参考答案'}</pre>
              </div>
              <div>
                <h4>实际输出</h4>
                <pre>{row.actual}</pre>
              </div>
            </div>
          ),
        }}
      />
      <CreateModal<{ datasetId: string }, Awaited<ReturnType<typeof api.feedback>>>
        open={open}
        onClose={() => setOpen(false)}
        title="将难例回流至数据集"
        submitText="创建回流版本"
        mutation={(values) =>
          api.feedback(
            projectId,
            taskId,
            samples,
            values.datasetId,
            rows.flatMap((row) => (row.feedback ? [row.feedback.importTaskId] : [])),
            threshold,
          )
        }
        onSuccess={(version) => {
          setSelected([]);
          void query.refetch();
          void message.success(`已创建版本 ${version.version}，导入后可审核发布`);
        }}
      >
        <Form.Item name="datasetId" label="目标数据集" rules={[{ required: true }]}>
          <ResourceSelect kind="datasets" />
        </Form.Item>
        <Alert type="info" showIcon message="新版本完成审核并发布后，难例池分支才会更新。" />
      </CreateModal>
    </>
  );
}

function Comparison({ taskId, sutIds }: { taskId: string; sutIds: string[] }) {
  const [baselineId, setBaselineId] = useState<string>();
  const [page, setPage] = useState(1);
  const [baselineSut, setBaselineSut] = useState<string>();
  const [candidateSut, setCandidateSut] = useState<string>();
  const [metric, setMetric] = useState<string>();
  const report = useProjectQuery(['report', taskId], (p, signal) => api.report(p, taskId, signal), {
    enabled: !!baselineId && baselineId !== taskId,
  });
  const baseline = useProjectQuery(
    ['evaluation', baselineId],
    (p, signal) => api.task(p, baselineId!, signal),
    { enabled: !!baselineId && baselineId !== taskId },
  );
  const query = useProjectQuery(
    ['comparison', taskId, baselineId, page, baselineSut, candidateSut, metric],
    (p, signal) =>
      api.compare(p, taskId, baselineId!, page, baselineSut, candidateSut, metric, signal),
    { enabled: !!baselineId && baselineId !== taskId },
  );
  /** 当前任务的版本名来自报告维度值；基线任务的版本名暂无法获取，回退短 ID。 */
  const candidateNames = new Map<string, string>();
  report.data?.metrics.forEach((item) =>
    item.values.forEach((value) => candidateNames.set(value.sutId, value.sutName)),
  );
  const labelOfSut = (id: string, index: number) =>
    candidateNames.get(id) ?? `版本 ${index + 1}（…${id.slice(-6)}）`;
  const renderComparison = () => {
    if (baselineId === taskId) {
      return <Alert type="warning" message="请选择不同于当前任务的基线。" />;
    } else if (!baselineId) {
      return (
        <EmptyState
          title="选择基线以查看逐样本变化"
          description="比较相同评测口径下的样本输出与得分变化。"
        />
      );
    } else {
      return (
        <QueryState query={query}>
          {(data) => (
            <>
              <div className="usage-grid">
                <div>
                  <span>变好</span>
                  <strong>{formatNumber(data.improved)}</strong>
                </div>
                <div>
                  <span>持平</span>
                  <strong>{formatNumber(data.unchanged)}</strong>
                </div>
                <div>
                  <span>退化</span>
                  <strong>{formatNumber(data.regressed)}</strong>
                </div>
              </div>
              <p className="muted">
                {data.testMethod && (
                  <Tag color={data.statisticallySignificant ? 'blue' : 'default'}>
                    {data.testMethod}{' '}
                    {data.pValue == null
                      ? '配对样本不足'
                      : 'p = ' +
                        data.pValue.toPrecision(4) +
                        (data.statisticallySignificant ? ' · 显著' : ' · 不显著')}
                  </Tag>
                )}
                指标 {data.metric}。基线独有 {data.baselineOnly} 条，候选独有 {data.candidateOnly}{' '}
                条，缺少评分 {data.unscored} 条。
              </p>
              <Table
                rowKey="sampleId"
                dataSource={data.items}
                pagination={{
                  current: data.page,
                  pageSize: data.pageSize,
                  total: data.total,
                  showSizeChanger: false,
                  onChange: setPage,
                }}
                columns={[
                  {
                    title: '样本',
                    render: (_, row) => (
                      <EvidenceButton
                        taskId={taskId}
                        sutId={data.candidateSutId}
                        sampleId={row.sampleId}
                        metric={data.metric}
                        delta={row.delta}
                        baseline={{ taskId: baselineId, sutId: data.baselineSutId }}
                      />
                    ),
                  },
                  {
                    title: '基线输出',
                    dataIndex: 'baseline',
                    render: (value) => <pre className="inline-pre">{value}</pre>,
                  },
                  {
                    title: '当前输出',
                    dataIndex: 'candidate',
                    render: (value) => <pre className="inline-pre">{value}</pre>,
                  },
                  {
                    title: '分数变化',
                    dataIndex: 'delta',
                    render: (value) => {
                      const resolveDeltaColor = () => {
                        if (value < 0) {
                          return 'red';
                        } else if (value > 0) {
                          return 'green';
                        } else {
                          return 'default';
                        }
                      };

                      return (
                        <Tag color={resolveDeltaColor()}>
                          {value > 0 ? '+' : ''}
                          {value}
                        </Tag>
                      );
                    },
                  },
                ]}
              />
            </>
          )}
        </QueryState>
      );
    }
  };

  return (
    <>
      <div className="comparison-select">
        <label>基线评测任务</label>
        <ResourceSelect
          kind="tasks"
          completedOnly
          value={baselineId}
          onChange={(value) => {
            setBaselineId(value);
            setBaselineSut(undefined);
            setPage(1);
          }}
        />
      </div>
      {baselineId && (
        <div className="chart-toolbar">
          <Select
            aria-label="基线被测版本"
            value={baselineSut ?? baseline.data?.sutIds[0]}
            options={baseline.data?.sutIds.map((id, index) => ({
              label: `基线版本 ${index + 1}（…${id.slice(-6)}）`,
              value: id,
            }))}
            onChange={(id) => {
              setBaselineSut(id);
              setPage(1);
            }}
          />
          <Select
            aria-label="候选被测版本"
            value={candidateSut ?? sutIds[0]}
            options={sutIds.map((id, index) => ({ label: labelOfSut(id, index), value: id }))}
            onChange={(id) => {
              setCandidateSut(id);
              setPage(1);
            }}
          />
          <Select
            aria-label="比较指标"
            placeholder="自动选择共用评分指标"
            value={metric}
            allowClear
            options={report.data?.metrics
              .filter((item) => item.unit === '')
              .map((item) => ({ value: item.key, label: item.name }))}
            onChange={(key) => {
              setMetric(key);
              setPage(1);
            }}
          />
        </div>
      )}
      {renderComparison()}
    </>
  );
}

export default function EvaluationDetail() {
  const taskId = useParams().taskId!;
  const [searchParams] = useSearchParams();
  const tab = searchParams.get('tab');
  const linkedProjectId = searchParams.get('projectId');
  const { projectId, authenticated, setProjectId, setSelected } = useWorkspace();
  const switchRequired = !!linkedProjectId && linkedProjectId !== projectId;
  // CI 链接指定项目时，先通过服务端检查成员访问权限，再打开评测报告。
  const linkedProject = useQuery({
    queryKey: ['evaluation-link-project', linkedProjectId],
    queryFn: ({ signal }) => api.project(linkedProjectId!, signal),
    enabled: authenticated && switchRequired,
    retry: false,
  });
  useEffect(() => {
    if (switchRequired && linkedProject.data) {
      setSelected(linkedProject.data);
      setProjectId(linkedProject.data.id);
    }
  }, [linkedProject.data, setProjectId, setSelected, switchRequired]);
  const { message } = App.useApp();
  const client = useQueryClient();
  const navigate = useNavigate();
  const [replayKey, setReplayKey] = useState('');
  const [arenaOpen, setArenaOpen] = useState(false);
  const query = useProjectQuery(
    ['evaluation', taskId],
    (p, signal) => api.task(p, taskId, signal),
    {
      poll: true,
      enabled: !switchRequired,
      pollWhile: (task) =>
        !task ||
        !isTerminalStatus(task.status) ||
        Object.values(task.childStatuses ?? {}).some((status) => !isTerminalStatus(status)),
    },
  );
  useBreadcrumbTitle(query.data?.name);
  const action = useMutation({
    mutationFn: (type: 'cancel' | 'resume') => api.taskAction(projectId, taskId, type),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['project', projectId] });
      void message.success('操作已提交');
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  if (switchRequired) {
    return linkedProject.isError ? (
      <Alert type="error" showIcon message={errorMessage(linkedProject.error)} />
    ) : (
      <EmptyState title="正在打开链接中的项目" />
    );
  }
  return (
    <>
      <DetailPage
        back={{ to: '/evaluations', label: '返回评测任务' }}
        title={query.data?.name || '评测任务详情'}
        description="追踪执行进度，检查评测结果与样本退化。"
        actions={
          <Button
            icon={<RefreshCw size={15} />}
            loading={query.isFetching}
            onClick={() => void query.refetch()}
          >
            刷新任务
          </Button>
        }
      >
        <QueryState query={query}>
          {(task) => (
            <>
              <section className="panel">
                <div className="section-heading">
                  <div className="inline-actions">
                    <StatusTag status={task.status} />
                    <span className="muted">{task.id}</span>
                    <PollStatus
                      query={query}
                      active={!isTerminalStatus(task.status)}
                      label="评测进度"
                    />
                  </div>
                  <div className="inline-actions">
                    {(task.cancellable ?? isRunning(task.status)) && (
                      <Popconfirm
                        title="取消当前评测任务？"
                        okText="取消任务"
                        cancelText="继续运行"
                        onConfirm={() => action.mutate('cancel')}
                      >
                        <PermissionButton
                          permission="EVAL_WRITE"
                          danger
                          icon={<Pause size={15} />}
                          loading={action.isPending}
                        >
                          取消任务
                        </PermissionButton>
                      </Popconfirm>
                    )}
                    {(task.status === 'PAUSED' ||
                      task.error === 'EVALUATION_SUBMISSION_INCOMPLETE') && (
                      <PermissionButton
                        permission="EVAL_WRITE"
                        icon={<Play size={15} />}
                        loading={action.isPending}
                        onClick={() => action.mutate('resume')}
                      >
                        {task.status === 'PAUSED' ? '从断点续评' : '补提缺失任务'}
                      </PermissionButton>
                    )}
                    {task.status === 'SUCCEEDED' && (
                      <PermissionButton
                        permission="EVAL_WRITE"
                        onClick={() => setReplayKey(randomUuid())}
                      >
                        基于当前预测重评指标
                      </PermissionButton>
                    )}
                    {task.status === 'SUCCEEDED' && task.sutIds.length >= 2 && (
                      <PermissionButton permission="EVAL_WRITE" onClick={() => setArenaOpen(true)}>
                        {arenaLabels.createBatch}
                      </PermissionButton>
                    )}
                  </div>
                </div>
                <Progress
                  percent={task.progress}
                  status={task.status === 'FAILED' ? 'exception' : undefined}
                />
                <Descriptions
                  column={{ xs: 1, sm: 2, lg: 4 }}
                  size="small"
                  items={[
                    { key: 'suite', label: '评测套件', children: task.suiteId },
                    {
                      key: 'commit',
                      label: '发布提交',
                      children: task.commitSha ? <code>{task.commitSha}</code> : '普通评测',
                    },
                    {
                      key: 'cache',
                      label: '预测缓存',
                      children: task.performanceMode ? '绕过' : '允许复用',
                    },
                    {
                      key: 'tokens',
                      label: '已计量 Token',
                      children:
                        task.actualTokens == null ? '未提供' : formatNumber(task.actualTokens),
                    },
                    {
                      key: 'budget',
                      label: '单版本预占',
                      children:
                        task.tokenBudget == null ? '未提供' : formatNumber(task.tokenBudget),
                    },
                    {
                      key: 'overage',
                      label: '累计超额',
                      children:
                        task.overageTokens == null ? '未提供' : formatNumber(task.overageTokens),
                    },
                    { key: 'suts', label: '被测版本', children: `${task.sutIds.length} 个` },
                    {
                      key: 'samples',
                      label: '完成样本',
                      children: `${formatNumber(task.completedSamples)} / ${formatNumber(task.totalSamples)}`,
                    },
                    { key: 'time', label: '创建时间', children: formatDate(task.createdAt) },
                  ]}
                />
                {task.childStatuses && Object.keys(task.childStatuses).length > 0 && (
                  <section aria-label="被测版本执行状态" className="inline-actions">
                    {task.sutIds.map((id, index) => (
                      <span key={id}>
                        被测版本 {index + 1}（…{id.slice(-6)}）{' '}
                        {task.childStatuses?.[id] ? (
                          <StatusTag status={task.childStatuses[id]} />
                        ) : (
                          '未提交'
                        )}
                      </span>
                    ))}
                  </section>
                )}
                {task.error && (
                  <Alert
                    type="error"
                    message={
                      task.error === 'EVALUATION_SUBMISSION_INCOMPLETE'
                        ? '部分被测版本未提交成功。原提交者可补提缺失任务，已关联的推理任务会保留。'
                        : task.error
                    }
                    showIcon
                    className="error-panel"
                  />
                )}
              </section>
              <CreateModal<{ suiteId: string }, { id: string }>
                open={!!replayKey}
                onClose={() => setReplayKey('')}
                title="基于当前预测重评指标"
                mutation={({ suiteId }) => api.reEvaluate(projectId, taskId, suiteId, replayKey)}
                onSuccess={(result) => {
                  setReplayKey('');
                  navigate('/evaluations/' + encodeURIComponent(result.id));
                }}
              >
                <Form.Item
                  name="suiteId"
                  label="目标套件"
                  rules={[{ required: true }]}
                  extra="选择相同数据版本和推理模板。沿用原采样范围与预算，只计新裁判用量。"
                >
                  <ResourceSelect kind="suites" />
                </Form.Item>
              </CreateModal>
              <CreateModal<{ sutIds: string[]; count: number }, { created: number }>
                open={arenaOpen}
                onClose={() => setArenaOpen(false)}
                title={arenaLabels.createBatch}
                initialValues={{ sutIds: task.sutIds.length === 2 ? task.sutIds : [], count: 10 }}
                mutation={({ sutIds, count }) =>
                  api.createArena(projectId, {
                    evaluationId: taskId,
                    firstSutId: sutIds[0],
                    secondSutId: sutIds[1],
                    count,
                  })
                }
                onSuccess={({ created }) => {
                  void message.success(
                    created ? `已加入 ${created} 条盲测样本` : '没有新的可配对样本',
                  );
                  void client.invalidateQueries({ queryKey: ['project', projectId] });
                }}
              >
                <Form.Item
                  name="sutIds"
                  label="选择两个被测版本"
                  rules={[{ type: 'array', required: true, len: 2 }]}
                >
                  <Select
                    mode="multiple"
                    maxCount={2}
                    options={task.sutIds.map((id, index) => ({
                      label: `被测版本 ${index + 1}（…${id.slice(-6)}）`,
                      value: id,
                    }))}
                  />
                </Form.Item>
                <Form.Item name="count" label="样本数" rules={[{ required: true }]}>
                  <InputNumber min={1} max={100} precision={0} style={{ width: '100%' }} />
                </Form.Item>
              </CreateModal>
              {task.status === 'SUCCEEDED' ? (
                <section className="panel">
                  <Tabs
                    destroyOnHidden
                    defaultActiveKey={
                      tab === 'report' || tab === 'badcases' || tab === 'quality' ? tab : 'scores'
                    }
                    items={[
                      {
                        key: 'scores',
                        label: '样本评分',
                        children: <SampleScores taskId={taskId} />,
                      },
                      {
                        key: 'report',
                        label: '评测报告',
                        children: (
                          <>
                            <ReportView taskId={taskId} />
                            <SliceTable taskId={taskId} />
                            <SuiteTrends suiteId={task.suiteId} />
                          </>
                        ),
                      },
                      {
                        key: 'quality',
                        label: '问答质量',
                        children: (
                          <AnswerQualityPanel
                            key={taskId}
                            taskId={taskId}
                            suiteId={task.suiteId}
                            sutIds={task.sutIds}
                          />
                        ),
                      },
                      {
                        key: 'badcases',
                        label: '难例与回流',
                        children: <Badcases taskId={taskId} />,
                      },
                      {
                        key: 'comparison',
                        label: '基线对比',
                        children: <Comparison taskId={taskId} sutIds={task.sutIds} />,
                      },
                      {
                        key: 'arena',
                        label: arenaLabels.batch,
                        children: (
                          <>
                            <div className="section-heading">
                              <div>
                                <h2>{arenaLabels.batch}</h2>
                                <p>查看待仲裁对比、手动封箱并校准人机一致性。</p>
                              </div>
                              <Link to={`/arena?evaluationId=${encodeURIComponent(taskId)}`}>
                                打开盲测评审
                              </Link>
                            </div>
                            <ArenaQueuePanel evaluationId={taskId} />
                          </>
                        ),
                      },
                    ]}
                  />
                </section>
              ) : (
                <section className="panel">
                  <EmptyState
                    title={isRunning(task.status) ? '评测正在进行' : '任务尚未产出完整报告'}
                    description={
                      isRunning(task.status)
                        ? '评测完成后，将展示指标、费用、难例与基线对比。'
                        : '检查失败原因或从断点继续执行。'
                    }
                  />
                </section>
              )}
            </>
          )}
        </QueryState>
      </DetailPage>
    </>
  );
}
