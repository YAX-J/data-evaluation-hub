import { useState } from 'react';
import { Alert, Form, Input, InputNumber, Progress, Tag } from 'antd';
import { Link, useNavigate } from 'react-router-dom';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ListToolbar,
  PageHeader,
  PermissionButton,
  StatusTag,
  plusIcon,
  useListState,
} from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, formatNumber, isTerminalStatus } from '../lib/pipeline';
import type { EvalTask } from '../services/contracts';

export default function Evaluations() {
  const { projectId } = useWorkspace();
  const navigate = useNavigate();
  const list = useListState();
  const query = useProjectQuery(
    ['evaluations', list.page, list.query],
    (p, signal) => api.tasks(p, list.page, list.query, signal),
    {
      poll: true,
      // 列表内全部任务到达终态后立即停止轮询。
      pollWhile: (page) => !page || page.items.some((task) => !isTerminalStatus(task.status)),
    },
  );
  const [open, setOpen] = useState(false);
  return (
    <>
      <PageHeader
        title="评测任务"
        description="固定数据、套件与被测版本，运行一次可复现的质量评测。"
        action={
          <PermissionButton
            permission="EVAL_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            发起评测
          </PermissionButton>
        }
      />
      <section className="panel table-panel">
        <ListToolbar
          search={list.query}
          onSearch={list.setQuery}
          onRefresh={query.refetch}
          refreshing={query.isFetching}
          extra={<Tag className="refresh-tag">每 5 秒更新</Tag>}
        />
        <DataTable<EvalTask>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText="暂无评测任务，选择套件与被测对象发起首次评测。"
          columns={[
            {
              title: '任务名称',
              dataIndex: 'name',
              render: (name, row) => (
                <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>{name}</Link>
              ),
            },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            { title: '被测对象', dataIndex: 'sutIds', render: (ids) => `${ids.length} 个版本` },
            {
              title: '执行进度',
              render: (_, row) => (
                <div style={{ minWidth: 150 }}>
                  <Progress
                    percent={row.progress}
                    status={row.status === 'FAILED' ? 'exception' : undefined}
                    size="small"
                  />
                  <small className="muted">
                    {formatNumber(row.completedSamples)} / {formatNumber(row.totalSamples)} 条
                  </small>
                </div>
              ),
            },
            { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
            {
              title: '操作',
              render: (_, row) => (
                <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>
                  {row.status === 'SUCCEEDED' ? '查看报告' : '查看任务'}
                </Link>
              ),
            },
          ]}
        />
      </section>
      <CreateModal<
        {
          name: string;
          suiteId: string;
          sutIds: string[];
          concurrency: number;
          samplingPercent: number;
          tokenBudget: number;
        },
        EvalTask
      >
        open={open}
        onClose={() => setOpen(false)}
        title="发起评测任务"
        submitText="发起评测"
        initialValues={{ concurrency: 8, samplingPercent: 100, tokenBudget: 0 }}
        mutation={(values) =>
          api.createTask(projectId, {
            name: values.name,
            suiteId: values.suiteId,
            sutIds: values.sutIds,
            concurrency: values.concurrency,
            samplingRate: values.samplingPercent / 100,
            tokenBudget: values.tokenBudget,
          })
        }
        onSuccess={(result) => void navigate(`/evaluations/${encodeURIComponent(result.id)}`)}
      >
        <Form.Item name="name" label="任务名称" rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="suiteId" label="评测套件" rules={[{ required: true }]}>
          <ResourceSelect kind="suites" />
        </Form.Item>
        <Form.Item name="sutIds" label="被测对象版本" rules={[{ required: true }]}>
          <ResourceSelect kind="suts" mode="multiple" />
        </Form.Item>
        <div className="form-columns">
          <Form.Item name="concurrency" label="并发数" rules={[{ required: true }]}>
            <InputNumber min={1} max={32} precision={0} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="samplingPercent" label="抽样比例（%）" rules={[{ required: true }]}>
            <InputNumber min={1} max={100} precision={0} style={{ width: '100%' }} />
          </Form.Item>
        </div>
        <Form.Item
          name="tokenBudget"
          label="每个被测版本的 Token 预算"
          rules={[{ required: true }]}
        >
          <InputNumber min={0} precision={0} style={{ width: '100%' }} />
        </Form.Item>
        <Alert
          type="info"
          message="推理缓存由服务端按被测版本、配置与样本内容寻址。实际并发受项目配额约束。"
          showIcon
        />
      </CreateModal>
    </>
  );
}
