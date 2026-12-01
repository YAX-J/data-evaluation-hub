import { Trophy } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import { DataTable, ListToolbar, PageHeader, useListState } from '../components/common';
import { formatDate, formatNumber } from '../lib/pipeline';

export default function Leaderboard() {
  const list = useListState();
  const query = useProjectQuery(['leaderboard', list.page, list.query], (p, signal) =>
    api.leaderboard(p, list.page, list.query, signal),
  );
  return (
    <>
      <PageHeader
        title="效果榜单"
        description="基于真实评测记录，比较相同套件下的模型表现与成本。"
      />
      <div className="domain-note">
        <Trophy size={19} />
        <span>在相同评测套件内比较综合分与成本，保持评测口径一致。</span>
      </div>
      <section className="panel table-panel">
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
              render: (_, row) => `${formatNumber(row.cost)} ${row.currency}`,
            },
            { title: '评测时间', dataIndex: 'evaluatedAt', render: formatDate },
          ]}
        />
      </section>
    </>
  );
}
