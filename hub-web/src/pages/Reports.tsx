import { Input } from 'antd';
import { Link } from 'react-router-dom';
import { FileText } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import { DataTable, useListState } from '../components/common';
import { ListPage } from '../components/templates';
import { formatDate, formatNumber } from '../lib/pipeline';
import type { EvalTask } from '../services/contracts';

/** 报告汇总看板，使用服务端返回的已完成评测分页与匹配总数。 */
export default function Reports() {
  const list = useListState();
  const query = useProjectQuery(['reports', list.page, list.query], (project, signal) =>
    api.tasks(project, list.page, list.query, signal, 10, 'SUCCEEDED'),
  );
  return (
    <>
      <ListPage
        title="报告汇总"
        description="汇集项目内已完成评测的报告入口，统一查看指标、难例与基线对比。"
        toolbar={
          <div className="list-toolbar">
            <div>
              {query.data?.total === 0 && !list.query && (
                <Link to="/evaluations" className="back-link">
                  前往评测任务
                </Link>
              )}
            </div>
            <div className="chart-toolbar">
              <Input.Search
                aria-label="筛选报告"
                placeholder="筛选任务名称 / 套件 / ID"
                allowClear
                defaultValue={list.query}
                onSearch={(value) => list.setQuery(value.trim())}
                style={{ width: 280 }}
              />
            </div>
          </div>
        }
      >
        <DataTable<EvalTask>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText={list.query ? '没有匹配的报告' : '暂无已完成评测报告'}
          scroll={{ x: 'max-content' }}
          columns={[
            {
              title: '评测任务',
              dataIndex: 'name',
              render: (name, row) => (
                <div className="entity-name">
                  <div>
                    <Link to={`/evaluations/${encodeURIComponent(row.id)}?tab=report`}>{name}</Link>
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
      </ListPage>
    </>
  );
}
