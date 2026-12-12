import { useState } from 'react';
import { App, Descriptions, Result } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { useMutation } from '@tanstack/react-query';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage, useBreadcrumbTitle } from '../context';
import { DetailPage } from '../components/templates';
import { DataTable, JsonView, PermissionButton, QueryState, StatusTag } from '../components/common';
import { formatDate } from '../lib/pipeline';
import { ApiError } from '../services/http';
import type { EvalTask, Sut } from '../services/contracts';

/** 最近一次连通测试结果；只存在本机会话，刷新浏览器后仍可回看。 */
type StoredTest = { at: string; reachable: boolean; latencyMs: number; message: string };

function readStoredTest(key: string): StoredTest | undefined {
  try {
    const raw = sessionStorage.getItem(key);
    return raw ? (JSON.parse(raw) as StoredTest) : undefined;
  } catch {
    return undefined;
  }
}

/** 被测对象详情：基本信息、连通测试、关联评测与配置（JSON 折叠为高级信息）。 */
export default function SutDetail() {
  const { sutId } = useParams();
  const { projectId } = useWorkspace();
  const { message } = App.useApp();
  const query = useProjectQuery(['sut', sutId], (p, signal) => api.sut(p, sutId!, signal), {
    enabled: !!sutId,
  });
  useBreadcrumbTitle(query.data?.name);

  const storageKey = `hub:sut-test:${sutId}`;
  const [lastTest, setLastTest] = useState<StoredTest | undefined>(() =>
    readStoredTest(storageKey),
  );
  const test = useMutation({
    mutationFn: () => api.testSut(projectId, sutId!),
    onSuccess: (result) => {
      const stored: StoredTest = { at: new Date().toISOString(), ...result };
      setLastTest(stored);
      try {
        sessionStorage.setItem(storageKey, JSON.stringify(stored));
      } catch {
        // 浏览器存储不可用时只影响回看，不影响本次结果展示。
      }
      void message[result.reachable ? 'success' : 'warning'](
        result.reachable
          ? `连接正常，耗时 ${result.latencyMs} 毫秒`
          : `连接失败：${result.message}`,
      );
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const [page, setPage] = useState(1);
  const tasks = useProjectQuery(
    ['sut-tasks', sutId, page],
    (p, signal) => api.tasks(p, page, '', signal, 20, undefined, { sutId }),
    {
      enabled: !!sutId,
    },
  );
  const taskColumns = [
    {
      title: '评测任务',
      dataIndex: 'name',
      render: (name: string, row: EvalTask) => (
        <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>{name}</Link>
      ),
    },
    {
      title: '状态',
      dataIndex: 'status',
      render: (value: EvalTask['status']) => <StatusTag status={value} />,
    },
    { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
  ];
  const configEntries = Object.entries(query.data?.config ?? {});

  if (query.error instanceof ApiError && [403, 404].includes(query.error.status)) {
    const missing = query.error.status === 404;
    return (
      <Result
        status={missing ? '404' : '403'}
        title={missing ? '被测对象不存在或已移出项目' : '没有查看此被测对象的权限'}
        subTitle={missing ? '它可能已被移除，或链接已过期。' : '请联系项目管理员确认成员权限。'}
        extra={<Link to="/suts">返回被测对象列表</Link>}
      />
    );
  }

  return (
    <QueryState query={query}>
      {(sut: Sut) => (
        <DetailPage
          back={{ to: '/suts', label: '返回被测对象' }}
          title={sut.name}
          description="已登记的服务版本；连通测试只验证当前配置是否可达。"
          status={<StatusTag status={sut.status} />}
          meta={[
            { label: '版本', value: <code>{sut.version}</code> },
            { label: '适配器', value: <code>{sut.adapterId}</code> },
            { label: '服务地址', value: <code>{sut.endpoint}</code> },
            { label: '凭证引用', value: sut.credentialRef || '未引用' },
            { label: '登记时间', value: formatDate(sut.createdAt) },
          ]}
          actions={
            <PermissionButton
              permission="SUT_WRITE"
              type="primary"
              loading={test.isPending}
              onClick={() => test.mutate()}
            >
              测试连接
            </PermissionButton>
          }
        >
          <section className="panel">
            <div className="section-heading">
              <h2>连通测试</h2>
              <span className="muted">最近一次结果保存在本机会话</span>
            </div>
            {lastTest ? (
              <Descriptions
                size="small"
                column={{ xs: 1, sm: 2, lg: 4 }}
                items={[
                  { key: 'at', label: '测试时间', children: formatDate(lastTest.at) },
                  {
                    key: 'result',
                    label: '结果',
                    children: lastTest.reachable ? '正常' : '不可达',
                  },
                  { key: 'latency', label: '耗时', children: `${lastTest.latencyMs} 毫秒` },
                  { key: 'message', label: '说明', children: lastTest.message || '—' },
                ]}
              />
            ) : (
              <p className="muted">还没有测试记录；点击右上角「测试连接」验证服务是否可达。</p>
            )}
          </section>
          <section className="panel">
            <div className="section-heading">
              <h2>关联评测任务</h2>
            </div>
            <DataTable<EvalTask>
              query={tasks}
              page={page}
              setPage={setPage}
              scroll={{ x: 'max-content' }}
              columns={taskColumns}
              emptyText="暂无使用此被测对象的评测任务"
            />
          </section>
          <section className="panel">
            <div className="section-heading">
              <h2>配置</h2>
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
              <JsonView value={sut} />
            </details>
          </section>
        </DetailPage>
      )}
    </QueryState>
  );
}
