import { useState } from 'react';
import { Select } from 'antd';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import { DataTable, EmptyState, ListToolbar, PageHeader, useListState } from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, formatNumber } from '../lib/pipeline';

// 小额调用费用保留有效数字，避免把真实支出显示为零。
const costFormat = new Intl.NumberFormat('zh-CN', { maximumSignificantDigits: 8 });

export default function Leaderboard() {
  const list = useListState();
  const [suiteId, setSuiteId] = useState<string>();
  const [order, setOrder] = useState('score');
  const [samplingPercent, setSamplingPercent] = useState(100);
  const query = useProjectQuery(
    ['leaderboard', list.page, list.query, suiteId, order, samplingPercent],
    (p, signal) =>
      api.leaderboard(p, list.page, list.query, suiteId, order, signal, samplingPercent),
    { enabled: !!suiteId },
  );
  return (
    <>
      <PageHeader
        title="效果榜单"
        description="同一套件按抽样比例分榜，仅展示样本齐全且全部指标评分完整的结果。比较时请核对选样指纹。"
      />
      <section className="panel table-panel">
        <div className="chart-toolbar">
          <ResourceSelect
            kind="suites"
            value={suiteId}
            onChange={(id) => {
              setSuiteId(id);
              list.setPage(1);
            }}
          />
          <Select
            aria-label="榜单抽样比例"
            showSearch
            optionFilterProp="label"
            value={samplingPercent}
            style={{ minWidth: 150 }}
            options={[
              { value: 100, label: '正式榜 · 全量' },
              ...Array.from({ length: 99 }, (_, index) => ({
                value: index + 1,
                label: `预检榜 · ${index + 1}%`,
              })),
            ]}
            onChange={(value) => {
              setSamplingPercent(value);
              list.setPage(1);
            }}
          />
          <Select
            aria-label="排行榜排序"
            value={order}
            options={[
              { value: 'score', label: '按综合分' },
              { value: 'efficiency', label: '按单位成本得分' },
            ]}
            onChange={(value) => {
              setOrder(value);
              list.setPage(1);
            }}
          />
        </div>
        {suiteId ? (
          <>
            <p>
              费用按本次被测对象实际调用合计，不含裁判。仅在缓存观测完整、无命中且费用为正并符合系统币种时计算单位成本得分。
            </p>
            <ListToolbar
              search={list.query}
              onSearch={list.setQuery}
              onRefresh={query.refetch}
              refreshing={query.isFetching}
            />
            <DataTable
              query={query}
              rowKey={(row) => `${row.sutId}-${row.suiteName}-${row.evaluatedAt}`}
              page={list.page}
              setPage={list.setPage}
              emptyText="暂无可排名的评测结果。"
              columns={[
                { title: '名次', dataIndex: 'rank' },
                { title: '被测对象', dataIndex: 'sutName' },
                { title: '版本', dataIndex: 'version', render: (value) => <code>{value}</code> },
                {
                  title: '有效评分 / 样本数',
                  render: (_, row) =>
                    `${row.scoredSamples} / ${row.sampleCount}（${formatNumber((100 * row.scoredSamples) / row.sampleCount)}%）`,
                },
                {
                  title: '选样指纹',
                  dataIndex: 'sampleFingerprint',
                  render: (value) => <code>{value}</code>,
                },
                {
                  title: '缓存命中 / 已观测',
                  render: (_, row) => `${row.cacheHits} / ${row.cacheObservations}`,
                },
                {
                  title: '综合分',
                  dataIndex: 'score',
                  align: 'right',
                  render: (value) => <strong className="score">{formatNumber(value)}</strong>,
                },
                {
                  title: '调用费用',
                  align: 'right',
                  render: (_, row) =>
                    row.cost === null ? '—' : `${costFormat.format(row.cost)} ${row.currency}`,
                },
                {
                  title: '单位成本得分',
                  dataIndex: 'efficiency',
                  render: (value) => formatNumber(value),
                },
                { title: '评测时间', dataIndex: 'evaluatedAt', render: formatDate },
              ]}
            />
          </>
        ) : (
          <EmptyState title="选择评测套件查看排行" />
        )}
      </section>
    </>
  );
}
