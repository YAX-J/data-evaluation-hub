import { SuiteTrends } from '../components/EvaluationInsights';
import { Alert, Descriptions, Tag } from 'antd';
import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, useBreadcrumbTitle } from '../context';
import { DetailPage } from '../components/templates';
import { DataTable, JsonView, QueryState, StatusTag } from '../components/common';
import { formatDate } from '../lib/pipeline';
import type { EvalTask } from '../services/contracts';

/** 长 ID 展示为「…后 6 位」，完整值放 title，避免详情页出现裸 ULID。 */
function shortId(id: string) {
  return `…${id.slice(-6)}`;
}

/** 读取项目内指定套件与按套件过滤的实际评测历史。 */
export default function SuiteDetail() {
  const { suiteId } = useParams();
  const { projectId } = useWorkspace();
  const [page, setPage] = useState(1);
  const suites = useProjectQuery(
    ['suite', suiteId],
    (p, signal) => api.suite(p, suiteId!, signal),
    { enabled: !!suiteId },
  );
  const plugins = useProjectQuery(
    ['plugin-options'],
    (p, signal) => api.plugins(p, 1, '', signal, 100),
    { enabled: !!projectId },
  );
  const tasks = useProjectQuery(
    ['suite-tasks', suiteId, page],
    (p, signal) => api.tasks(p, page, '', signal, 20, undefined, { suiteId }),
    { enabled: !!suiteId },
  );
  const suite = suites.data;
  useBreadcrumbTitle(suite?.name);

  const evaluatorNames = new Map(
    (plugins.data?.items ?? [])
      .filter((item) => item.kind === 'EVALUATOR')
      .map((item) => [item.id, item.name]),
  );
  const configEntries = Object.entries(suite?.config ?? {});

  return (
    <QueryState query={suites} empty={false}>
      {() =>
        suite ? (
          <DetailPage
            back={{ to: '/suites', label: '返回评测套件' }}
            title={suite.name}
            description="固定数据版本与评判器组合；套件创建后不可变。"
            status={<Tag color="blue">不可变</Tag>}
            meta={[
              {
                label: '数据集',
                value: (
                  <Link to={`/datasets/${encodeURIComponent(suite.datasetId)}`}>
                    {shortId(suite.datasetId)}
                  </Link>
                ),
              },
              {
                label: '数据版本',
                value: (
                  <code title={suite.datasetVersionId}>{shortId(suite.datasetVersionId)}</code>
                ),
              },
              { label: '评判器', value: `${suite.evaluatorIds.length} 个` },
              { label: '创建时间', value: formatDate(suite.createdAt) },
            ]}
            actions={
              <Link to="/evaluations" className="ant-btn ant-btn-primary">
                用此套件发起评测
              </Link>
            }
          >
            <Alert
              type="info"
              showIcon
              message="套件一经创建不可修改"
              description="需要调整数据或评判器时请新建套件；已有评测任务继续引用创建时的套件快照。"
            />
            <SuiteTrends suiteId={suite.id} />
            <section className="panel">
              <div className="section-heading">
                <h2>评判器</h2>
                <span className="muted">名称来自项目插件登记</span>
              </div>
              {suite.evaluatorIds.length ? (
                <div className="rule-tags">
                  {suite.evaluatorIds.map((id) => (
                    <Tag key={id} title={id}>
                      {evaluatorNames.get(id) ?? `评判器 ${shortId(id)}`}
                    </Tag>
                  ))}
                </div>
              ) : (
                <p className="muted">该套件没有绑定评判器。</p>
              )}
            </section>
            <section className="panel">
              <div className="section-heading">
                <h2>参数配置</h2>
                <span className="muted">只读</span>
              </div>
              {configEntries.length ? (
                <Descriptions
                  size="small"
                  column={{ xs: 1, sm: 2 }}
                  items={configEntries.map(([key, value]) => ({
                    key,
                    label: key,
                    children:
                      typeof value === 'object' ? (
                        <code>{JSON.stringify(value)}</code>
                      ) : (
                        String(value)
                      ),
                  }))}
                />
              ) : (
                <p className="muted">未配置额外参数。</p>
              )}
              <details className="error-detail">
                <summary>高级信息（JSON）</summary>
                <JsonView value={suite} />
              </details>
            </section>
            <section className="panel">
              <div className="section-heading">
                <h2>引用此套件的评测任务</h2>
              </div>
              <DataTable<EvalTask>
                query={tasks}
                page={page}
                setPage={setPage}
                scroll={{ x: 'max-content' }}
                emptyText="暂无使用此套件的评测任务"
                columns={[
                  {
                    title: '评测任务',
                    dataIndex: 'name',
                    render: (name, row) => (
                      <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>{name}</Link>
                    ),
                  },
                  {
                    title: '状态',
                    dataIndex: 'status',
                    render: (value: EvalTask['status']) => <StatusTag status={value} />,
                  },
                  { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
                ]}
              />
            </section>
          </DetailPage>
        ) : null
      }
    </QueryState>
  );
}
