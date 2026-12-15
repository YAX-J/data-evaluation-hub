import { useMemo, useState } from 'react';
import { Alert, Button, Select, Table, Tag } from 'antd';
import { Download } from 'lucide-react';
import { useProjectQuery, useWorkspace } from '../context';
import { api } from '../services/api';
import type { AnswerQuality as Row } from '../services/contracts';
import { citationMetric, structureMetric, verdictLabels } from '../lib/answerEvidence';
import {
  issueNames,
  issues,
  loadQuality,
  pairQuality,
  qualitySummary,
  type Issue,
} from '../lib/answerQuality';
import { EvidenceButton } from './AnswerEvidence';
import { ResourceSelect } from './ResourceSelect';
import { QueryState } from './common';

type Target = { taskId: string; sutId: string };

type Scope = Target & { rows: Row[] };

type Summary = ReturnType<typeof qualitySummary>;

const outcomes = { ANSWERED: '已回答', REFUSED: '已拒答', UNKNOWN: '未识别', ERROR: '调用失败' };

const metricLabels = new Map([
  [structureMetric, '结构'],
  [citationMetric, '正文引用'],
]);

const rates = [
  ['semantic', '语义正确率', '正确 / 明确复核'],
  ['coverage', '复核覆盖率', '已复核 / 全部'],
  ['falseRefusal', '误拒率', '误拒 / 可答'],
  ['refusalPrecision', '拒答准确率', '应拒且拒 / 实际拒答'],
  ['refusalRecall', '拒答召回率', '应拒且拒 / 应拒'],
  ['missedRefusal', '应拒未拒率', '漏拒 / 应拒'],
] as const;

function versionSelector(
  label: string,
  ids: string[],
  selected: string,
  change: (id: string) => void,
) {
  return (
    <Select
      aria-label={label}
      value={selected}
      onChange={change}
      options={ids.map((id, i) => ({
        value: id,
        label: label + ' ' + (i + 1) + '（…' + id.slice(-6) + '）',
      }))}
    />
  );
}

/** 统计请求按项目、评测任务和版本分开缓存。切换到另一个版本时不复用旧数据。 */
function useQuality(taskId: string, sutId: string) {
  return useProjectQuery(
    ['answer-quality', taskId, sutId],
    (project, signal) =>
      loadQuality((page) => api.answerQuality(project, taskId, sutId, page, signal)),
    { enabled: Boolean(taskId && sutId) },
  );
}

export function AnswerQualityPanel({
  taskId,
  suiteId,
  sutIds,
}: {
  taskId: string;
  suiteId: string;
  sutIds: string[];
}) {
  const [sut, setSut] = useState(sutIds[0]);
  const [baseId, setBaseId] = useState<string>();
  const [baseSut, setBaseSut] = useState<string>();
  const current = useQuality(taskId, sut);
  const baseline = useProjectQuery(
    ['evaluation', baseId],
    (p, signal) => api.task(p, baseId!, signal),
    { enabled: !!baseId && baseId !== taskId },
  );
  const compatible = baseline.data?.suiteId === suiteId && baseline.data.status === 'SUCCEEDED';
  const selected = baseSut ?? baseline.data?.sutIds[0] ?? '';
  const before = useQuality(compatible ? baseId! : '', selected);
  return (
    <div className="quality-panel">
      <div className="quality-controls">
        {versionSelector('当前版本', sutIds, sut, setSut)}
        <div className="quality-baseline">
          <ResourceSelect
            kind="tasks"
            suiteId={suiteId}
            completedOnly
            allowClear
            aria-label="质量基线任务"
            placeholder="选择同套件基线任务进行对比"
            value={baseId}
            onChange={(value) => {
              setBaseId(value);
              setBaseSut(undefined);
            }}
          />
        </div>
        {compatible &&
          baseline.data &&
          versionSelector('基线版本', baseline.data.sutIds, selected, setBaseSut)}
      </div>
      <QueryState query={current}>
        {(rows) => {
          const scope = { taskId, sutId: sut, rows };
          if (!baseId) return <QualityResults key={sut} suiteId={suiteId} current={scope} />;
          if (baseId === taskId)
            return <Alert type="warning" message="请选择不同于当前任务的基线。" />;
          return (
            <QueryState query={baseline}>
              {() =>
                compatible ? (
                  <QueryState query={before}>
                    {(previous) => (
                      <QualityResults
                        key={JSON.stringify([sut, baseId, selected])}
                        suiteId={suiteId}
                        current={scope}
                        baseline={{ taskId: baseId, sutId: selected, rows: previous }}
                      />
                    )}
                  </QueryState>
                ) : (
                  <Alert type="warning" message="请选择同一套件下已成功的评测任务。" />
                )
              }
            </QueryState>
          );
        }}
      </QueryState>
    </div>
  );
}

function Rate({ rate }: { rate: Summary['semantic'] }) {
  return (
    <span className="quality-rate">
      <strong>{rate.value === null ? '—' : (rate.value * 100).toFixed(1) + '%'}</strong>
      <span>
        {rate.numerator} / {rate.denominator}
      </span>
    </span>
  );
}

function Metrics({ current, baseline }: { current: Summary; baseline?: Summary }) {
  return (
    <>
      <div className="quality-metrics">
        {rates.map(([key, label, description]) => (
          <div key={key}>
            <div>{label}</div>
            <Rate rate={current[key]} />
            {baseline && (
              <div className="quality-prev">
                基线 <Rate rate={baseline[key]} />
              </div>
            )}
            <small>{description}</small>
          </div>
        ))}
      </div>
      <p className="muted">
        当前 {current.total} 题，未复核 {current.pending} 题，存疑 {current.unsure} 题。
        {baseline && (
          <>
            基线 {baseline.total} 题，未复核 {baseline.pending} 题，存疑 {baseline.unsure} 题。
          </>
        )}
        语义正确率仅统计最新明确结论。拒答指标按标注与作答状态计算，排除缺少标注、调用失败或输出未识别的{' '}
        {current.excluded} 题{baseline && <>（基线 {baseline.excluded} 题）</>}。
      </p>
    </>
  );
}

/** 导出当前题型范围的原始计数和逐题判定，不含样本正文、意见内容及评审身份。 */
function exportQuality(taskId: string, report: unknown) {
  const file = new Blob([JSON.stringify(report, null, 2)], { type: 'application/json' });
  const link = document.createElement('a');
  link.href = URL.createObjectURL(file);
  link.download = 'answer-quality-' + taskId + '.json';
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

function QualityResults({
  suiteId,
  current,
  baseline,
}: {
  suiteId: string;
  current: Scope;
  baseline?: Scope;
}) {
  const { projectId } = useWorkspace();
  const [category, setCategory] = useState<string>();
  const [issue, setIssue] = useState<Issue>();
  const [page, setPage] = useState(1);
  const categories = [
    ...new Set([...current.rows, ...(baseline?.rows ?? [])].map((r) => r.category ?? '')),
  ];
  const view = useMemo(() => {
    const filter = (r: Row) => category === undefined || (r.category ?? '') === category;
    const rows = current.rows.filter(filter);
    const previous = baseline?.rows.filter(filter);
    const paired = previous && pairQuality(rows, previous);
    const summary = qualitySummary(rows);
    const prior = previous && qualitySummary(previous);
    const items = rows.map((row) => {
      const before = paired?.matches.get(row.sampleId);
      return { row, before, tags: issues(row, before) };
    });
    return { rows, previous, summary, prior, items, stats: paired?.stats };
  }, [current.rows, baseline?.rows, category]);
  const { summary, prior, items, stats } = view;
  const visible = items.filter((item) => !issue || item.tags.includes(issue));
  const contrasts = [summary, ...(prior ? [prior] : [])].flatMap((entry, index) =>
    entry.divergence.map((metric) => ({ ...metric, side: index ? '基线' : '当前' })),
  );
  const verdict = (r: Row) => (r.verdict ? verdictLabels[r.verdict] : '未复核');
  return (
    <>
      <div className="section-heading">
        <div className="quality-controls">
          <h2>作答与复核</h2>
          <Select
            aria-label="按题型分析"
            placeholder="全部题型"
            allowClear
            value={category}
            options={categories.map((value) => ({ value, label: value || '未分类' }))}
            onChange={(value) => {
              setCategory(value);
              setIssue(undefined);
              setPage(1);
            }}
          />
        </div>
        <Button
          icon={<Download size={16} />}
          onClick={() =>
            exportQuality(current.taskId, {
              projectId,
              suiteId,
              category,
              generatedAt: new Date().toISOString(),
              current: { ...current, rows: view.rows, summary },
              baseline: baseline && { ...baseline, rows: view.previous, summary: prior },
              comparison: stats,
              diagnostics: items.map(({ row, tags }) => ({ sampleId: row.sampleId, tags })),
            })
          }
        >
          导出质量报告
        </Button>
      </div>
      <Metrics current={summary} baseline={prior} />
      {stats && (
        <Alert
          type="info"
          showIcon
          message={'配对 ' + stats.paired + ' 题 · 双侧明确复核 ' + stats.comparable + ' 题'}
          description={
            <>
              {stats.comparable
                ? '语义改善 ' +
                  stats.improved +
                  ' 题，持平 ' +
                  stats.unchanged +
                  ' 题，退化 ' +
                  stats.regressed +
                  ' 题。'
                : '暂无两侧都已明确复核的同题，无法判断语义变化。'}
              基线独有 {stats.baselineOnly} 题，当前独有 {stats.candidateOnly}{' '}
              题。上方比例分别按各版本计算。
            </>
          }
        />
      )}
      <h3>自动评分与语义复核分歧</h3>
      <Table
        size="small"
        pagination={false}
        dataSource={contrasts}
        rowKey={(r) => JSON.stringify([r.side, r.metric])}
        scroll={{ x: 600 }}
        locale={{ emptyText: '暂无自动通过标记' }}
        columns={[
          { title: '版本', dataIndex: 'side', width: 80 },
          {
            title: '指标',
            dataIndex: 'metric',
            render: (key: string) => metricLabels.get(key) ?? key,
          },
          { title: '可比较', dataIndex: 'comparable' },
          { title: '通过但复核错误', dataIndex: 'falsePass' },
          { title: '未通过但复核正确', dataIndex: 'falseFail' },
        ]}
      />
      <div className="quality-controls">
        <h3>逐题核对 · {visible.length} 题</h3>
        <Select
          aria-label="筛选错误与复核状态"
          allowClear
          placeholder="全部错误与复核状态"
          value={issue}
          onChange={(value) => {
            setIssue(value);
            setPage(1);
          }}
          options={(Object.keys(issueNames) as Issue[])
            .filter((k) => baseline || !['regressed', 'improved'].includes(k))
            .map((value) => ({
              value,
              label:
                issueNames[value] + ' (' + items.filter((i) => i.tags.includes(value)).length + ')',
            }))}
        />
      </div>
      <Table
        size="small"
        dataSource={visible}
        rowKey={(item) => item.row.sampleId}
        scroll={{ x: 850 }}
        pagination={{
          current: Math.min(page, Math.max(1, Math.ceil(visible.length / 10))),
          pageSize: 10,
          onChange: setPage,
          showSizeChanger: false,
        }}
        columns={[
          {
            title: '题号与证据',
            width: 190,
            render: (_, item) => (
              <EvidenceButton
                taskId={current.taskId}
                sutId={current.sutId}
                sampleId={item.row.sampleId}
                baseline={
                  item.before && baseline
                    ? { taskId: baseline.taskId, sutId: baseline.sutId }
                    : undefined
                }
              />
            ),
          },
          { title: '题型', render: (_, item) => item.row.category ?? '未分类' },
          {
            title: '预期 / 实际',
            render: (_, { row }) =>
              (row.answerable == null ? '未标注' : row.answerable ? '可答' : '应拒') +
              ' / ' +
              outcomes[row.outcome],
          },
          {
            title: '自动判定',
            render: (_, { row }) =>
              Object.entries(row.passed).map(([key, pass]) => (
                <div key={key}>
                  {metricLabels.get(key) ?? key} · {pass ? '通过' : '未通过'}
                </div>
              )),
          },
          {
            title: baseline ? '复核（基线 → 当前）' : '语义复核',
            render: (_, { row, before }) =>
              (baseline ? (before ? verdict(before) : '未配对') + ' → ' : '') + verdict(row),
          },
          {
            title: '核对项',
            render: (_, { tags }) =>
              tags.map((tag) => (
                <Tag
                  key={tag}
                  color={tag === 'improved' ? 'green' : tag === 'regressed' ? 'red' : undefined}
                >
                  {issueNames[tag]}
                </Tag>
              )),
          },
        ]}
      />
    </>
  );
}
