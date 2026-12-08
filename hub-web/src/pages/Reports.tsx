import { useMemo, useState } from 'react';
import { Input, Tag, Table } from 'antd';
import { Link } from 'react-router-dom';
import { FileText } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import { EmptyState, PageHeader, QueryState } from '../components/common';
import { formatDate, formatNumber } from '../lib/pipeline';
import type { EvalTask } from '../services/contracts';

/**
 * 报告汇总看板：分页读取真实评测任务，仅展示已完成任务并提供报告入口。
 * 后端未提供按状态过滤参数，因此按项目完整分页后在前端筛选，不伪造统计。
 */
export default function Reports() {
  const [search, setSearch] = useState('');
  const query = useProjectQuery(['reports'], async (project, signal) => {
    const items: EvalTask[] = [];
    for (let page = 1; ; page += 1) {
      const result = await api.tasks(project, page, '', signal, 50);
      items.push(...result.items);
      if (!result.items.length || page * result.pageSize >= result.total) {
        break;
      }
    }
    return items.filter((task) => task.status === 'SUCCEEDED');
  });
  const reports = useMemo(
    () =>
      query.data?.filter((task) =>
        [task.name, task.suiteId, task.id].some((value) =>
          value.toLocaleLowerCase().includes(search.trim().toLocaleLowerCase()),
        ),
      ) || [],
    [query.data, search],
  );
  return (
    <>
      <PageHeader
        title="报告汇总"
        description="汇集项目内已完成评测的报告入口，统一查看指标、难例与基线对比。"
      />
      <section className="panel table-panel">
        <div className="list-toolbar">
          <div>
            <Tag color="blue">已完成 {formatNumber(query.data?.length ?? 0)} 份</Tag>
            {query.data && query.data.length > 0 && (
              <span className="muted">按任务名称、套件或任务 ID 筛选</span>
            )}
          </div>
          <div className="chart-toolbar">
            <Input.Search
              aria-label="筛选报告"
              placeholder="筛选任务名称 / 套件 / ID"
              allowClear
              value={search}
              onChange={(event) => setSearch(event.target.value)}
              style={{ width: 280 }}
            />
          </div>
        </div>
        <QueryState
          query={query}
          empty={query.data?.length === 0}
          emptyText="暂无已完成评测报告"
          action={
            <Link to="/evaluations" className="back-link">
              前往评测任务
            </Link>
          }
        >
          {() =>
            reports.length ? (
              <Table<EvalTask>
                rowKey="id"
                dataSource={reports}
                pagination={{ pageSize: 10, showSizeChanger: false }}
                scroll={{ x: 'max-content' }}
                columns={[
                  {
                    title: '评测任务',
                    dataIndex: 'name',
                    render: (name, row) => (
                      <div className="entity-name">
                        <div>
                          <Link to={`/evaluations/${encodeURIComponent(row.id)}?tab=report`}>
                            {name}
                          </Link>
                          <small>{row.id}</small>
                        </div>
                      </div>
                    ),
                  },
                  { title: '评测套件', dataIndex: 'suiteId' },
                  { title: '被测版本', dataIndex: 'sutIds', render: (ids) => `${ids.length} 个` },
                  {
                    title: '样本覆盖',
                    render: (_, row) =>
                      `${formatNumber(row.completedSamples)} / ${formatNumber(row.totalSamples)}`,
                  },
                  { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
                  {
                    title: '报告入口',
                    render: (_, row) => (
                      <div className="inline-actions">
                        <Link to={`/evaluations/${encodeURIComponent(row.id)}?tab=report`}>
                          <FileText size={15} /> 查看报告
                        </Link>
                        <Link to={`/evaluations/${encodeURIComponent(row.id)}?tab=badcases`}>
                          难例与回流
                        </Link>
                      </div>
                    ),
                  },
                ]}
              />
            ) : (
              <EmptyState
                title="没有匹配的报告"
                description="调整筛选条件，或先在评测任务中发起并完成一次评测。"
              />
            )
          }
        </QueryState>
      </section>
    </>
  );
}
