import { useState } from 'react';
import { Select } from 'antd';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import { DataTable, EmptyState, ListToolbar, PageHeader, useListState } from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, formatNumber } from '../lib/pipeline';

export default function Leaderboard() {
  const list = useListState();
  const [suiteId, setSuiteId] = useState<string>();
  const [order, setOrder] = useState('score');
  const query = useProjectQuery(
    ['leaderboard', list.page, list.query, suiteId, order],
    (p, signal) => api.leaderboard(p, list.page, list.query, suiteId, order, signal),
    { enabled: !!suiteId },
  );
  return (
    <>
      <PageHeader
        title="效果榜单"
        description="基于真实评测记录，比较相同套件下的模型表现与成本。"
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
                { title: '评测套件', dataIndex: 'suiteName' },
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
                    row.cost === null ? '—' : `${formatNumber(row.cost)} ${row.currency}`,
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
