import { useEffect, useState } from 'react';
import { Alert, App, Button, Descriptions, Form, Input, Modal, Select, Table, Tabs } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../services/api';
import { errorMessage, useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  JsonView,
  ListToolbar,
  QueryState,
  StatusTag,
  useListState,
} from '../components/common';
import { formatDate, isRunning } from '../lib/pipeline';
import { labelOf, visibilityLabels } from '../lib/labels';
import { PollStatus } from '../components/PollStatus';
import { ResourceSelect } from '../components/ResourceSelect';
import type { DatasetVersion } from '../services/contracts';

/** 查询扫描真实任务及疑似项，任务失败或取消后停止轮询。 */
export function LeakageScan({
  datasetId,
  version,
}: {
  datasetId: string;
  version: DatasetVersion;
}) {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const client = useQueryClient();
  const [polling, setPolling] = useState(true);
  const [page, setPage] = useState(1);
  const report = useProjectQuery(
    ['leakage', datasetId, version.id],
    (project, signal) => api.leakageReport(project, datasetId, version.id, signal),
    { poll: polling },
  );
  const taskId = report.data?.taskId;
  const task = useProjectQuery(
    ['leakage-task', taskId],
    (project, signal) => api.persistentTask(project, taskId!, signal),
    { enabled: !!taskId, poll: polling },
  );
  const matches = useProjectQuery(
    ['leakage-matches', datasetId, version.id, taskId, page],
    (project, signal) => api.leakageMatches(project, datasetId, version.id, taskId!, page, signal),
    { enabled: !!taskId, poll: polling },
  );
  useEffect(() => {
    if (task.data && !isRunning(task.data.status)) {
      setPolling(false);
      void report.refetch();
      void matches.refetch();
      void client.invalidateQueries({ queryKey: ['project', projectId, 'versions', datasetId] });
    }
  }, [task.data?.status, task.data?.id, projectId, datasetId, client]);
  const scan = useMutation({
    mutationFn: () => api.scanLeakage(projectId, datasetId, version.id),
    onSuccess: () => {
      setPolling(true);
      setPage(1);
      void report.refetch();
      void message.success('扫描已入队');
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <Alert
        type="info"
        showIcon
        message="发布评测版本前执行自动扫描"
        description="与本项目已发布训练集进行精确和近重复比较。训练基线变化后须重新扫描；人工审核不能覆盖扫描失败。"
      />
      <div className="inline-actions">
        <PollStatus query={report} active={polling} label="扫描任务" />
        <Button
          type="primary"
          loading={scan.isPending}
          disabled={
            !can('DATASET_WRITE') ||
            version.status !== 'DRAFT' ||
            !version.importComplete ||
            version.splits.TRAIN > 0 ||
            (!!task.data && isRunning(task.data.status))
          }
          onClick={() => scan.mutate()}
        >
          {report.data ? '重新扫描' : '开始扫描'}
        </Button>
        <Button onClick={() => void report.refetch()}>刷新报告</Button>
      </div>
      <QueryState query={report}>
        {(data) =>
          data ? (
            <Descriptions
              column={2}
              items={[
                { key: 'status', label: '扫描结论', children: <StatusTag status={data.status} /> },
                { key: 'task', label: '任务状态', children: task.data?.status || '读取中' },
                {
                  key: 'progress',
                  label: '已扫描',
                  children: `${data.scannedCount} / ${data.candidateCount}`,
                },
                { key: 'matches', label: '疑似污染样本', children: data.matchedCount },
                {
                  key: 'rate',
                  label: '污染率',
                  children:
                    data.pollutionRate === null
                      ? '尚未完成'
                      : `${(data.pollutionRate * 100).toFixed(2)}%`,
                },
                { key: 'policy', label: '近重复阈值', children: data.similarityThreshold },
              ]}
            />
          ) : (
            <Alert type="info" message="此版本尚无自动扫描报告。" />
          )
        }
      </QueryState>
      {task.isError && <Alert type="error" message={errorMessage(task.error)} />}
      {task.data?.error && <Alert type="error" message={`扫描未完成：${task.data.error}`} />}
      {taskId && (
        <DataTable
          query={matches}
          page={page}
          setPage={setPage}
          emptyText="暂无疑似污染样本；最终结论以完成报告为准。"
          columns={[
            { title: '候选样本', dataIndex: 'id' },
            { title: '训练版本', dataIndex: 'trainingVersionId' },
            { title: '训练样本', dataIndex: 'trainingSampleId' },
            { title: '检测方法', dataIndex: 'method' },
            {
              title: '相似度',
              dataIndex: 'similarity',
              render: (value: number) => value.toFixed(4),
            },
          ]}
        />
      )}
    </>
  );
}

/** 为明确发布版本申请共享并展示真实审批记录。 */
export function DatasetSharing({
  datasetId,
  visibility,
}: {
  datasetId: string;
  visibility: string;
}) {
  const { projectId, can } = useWorkspace();
  const { message, modal } = App.useApp();
  const client = useQueryClient();
  const [open, setOpen] = useState(false);
  const [decision, setDecision] = useState<{ id: string; approved: boolean }>();
  const query = useProjectQuery(['sharing', datasetId], (project, signal) =>
    api.sharingRequests(project, datasetId, signal),
  );
  const revoke = useMutation({
    mutationFn: () => api.revokeSharing(projectId, datasetId),
    onSuccess: () => {
      void message.success('已撤回共享，既有引用停止读取');
      void client.invalidateQueries({ queryKey: ['project', projectId] });
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <Alert type="info" message="仅共享审批指定的已发布版本，后续草稿和未来版本须另行申请。" />
      <Alert
        type="warning"
        showIcon
        message="共享与跨项目引用必须绑定隐私证据"
        description="仅当版本已发布、隐私与防泄漏均通过，且存在自动脱敏算子执行证据或管理员人工确认记录时才可共享。缺少证据时后端会拒绝申请或审批，前端不会代填结论。"
      />
      <div className="inline-actions">
        <Button disabled={!can('DATASET_WRITE')} onClick={() => setOpen(true)}>
          申请共享版本
        </Button>
        <Button
          danger
          disabled={!can('PROJECT_MANAGE') || visibility === 'PRIVATE'}
          loading={revoke.isPending}
          onClick={() =>
            modal.confirm({
              title: '撤回全部版本共享？',
              content: '现有跨项目引用将立即停止读取。',
              onOk: () => revoke.mutateAsync(),
            })
          }
        >
          撤回共享
        </Button>
        <Button onClick={() => void query.refetch()}>刷新审批</Button>
      </div>
      <QueryState query={query}>
        {(data) => (
          <Table
            rowKey="id"
            dataSource={data}
            columns={[
              { title: '版本 ID', dataIndex: 'versionId' },
              {
                title: '目标范围',
                dataIndex: 'targetVisibility',
                render: (value) => labelOf(visibilityLabels, value),
              },
              {
                title: '审批状态',
                dataIndex: 'status',
                render: (status) => <StatusTag status={status} />,
              },
              { title: '申请依据', dataIndex: 'reason' },
              { title: '时间', dataIndex: 'createdAt', render: formatDate },
              {
                title: '操作',
                render: (_, row) =>
                  row.status === 'PENDING' && can('PROJECT_MANAGE') ? (
                    <div className="inline-actions">
                      <Button onClick={() => setDecision({ id: row.id, approved: true })}>
                        批准
                      </Button>
                      <Button danger onClick={() => setDecision({ id: row.id, approved: false })}>
                        拒绝
                      </Button>
                    </div>
                  ) : (
                    '—'
                  ),
              },
            ]}
          />
        )}
      </QueryState>
      <CreateModal<
        { versionId: string; targetVisibility: 'SHARED' | 'PUBLIC'; reason: string },
        Awaited<ReturnType<typeof api.requestSharing>>
      >
        open={open}
        onClose={() => setOpen(false)}
        title="申请共享已发布版本"
        submitText="提交申请"
        initialValues={{ targetVisibility: visibility === 'PRIVATE' ? 'SHARED' : 'PUBLIC' }}
        mutation={(values) => api.requestSharing(projectId, datasetId, values)}
      >
        <Form.Item name="versionId" label="已发布版本" rules={[{ required: true }]}>
          <ResourceSelect kind="versions" datasetId={datasetId} placeholder="搜索版本号并选择" />
        </Form.Item>
        <Form.Item name="targetVisibility" label="共享范围" rules={[{ required: true }]}>
          <Select
            options={[
              { value: 'SHARED', label: '受控共享' },
              { value: 'PUBLIC', label: '组织公开', disabled: visibility === 'PRIVATE' },
            ]}
          />
        </Form.Item>
        <Form.Item
          name="reason"
          label="共享依据"
          rules={[{ required: true, whitespace: true, max: 1000 }]}
        >
          <Input.TextArea rows={4} maxLength={1000} />
        </Form.Item>
      </CreateModal>
      <CreateModal<{ reason: string }, Awaited<ReturnType<typeof api.decideSharing>>>
        open={!!decision}
        onClose={() => setDecision(undefined)}
        title={decision?.approved ? '批准共享版本' : '拒绝共享申请'}
        submitText="记录审批"
        mutation={(values) =>
          api.decideSharing(projectId, datasetId, decision!.id, {
            ...values,
            approved: decision!.approved,
          })
        }
      >
        <Alert
          type="warning"
          showIcon
          message={
            decision?.approved
              ? '批准前请核实该版本具备隐私证据；缺少证据时后端会拒绝本次审批。'
              : '拒绝申请不需要隐私证据，请记录拒绝依据。'
          }
        />
        <Form.Item
          name="reason"
          label="审批依据"
          rules={[{ required: true, whitespace: true, max: 1000 }]}
        >
          <Input.TextArea rows={4} maxLength={1000} />
        </Form.Item>
      </CreateModal>
    </>
  );
}

/** 展示组织批准的共享快照并在当前项目建立只读引用。 */
export function SharedDatasetMarket() {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const client = useQueryClient();
  const list = useListState();
  const [referencePage, setReferencePage] = useState(1);
  const [selected, setSelected] = useState<string>();
  const [samplePage, setSamplePage] = useState(1);
  const catalog = useProjectQuery(
    ['shared-market', list.page, list.query, list.pageSize],
    (project, signal) => api.sharedDatasets(project, list.page, list.query, signal, list.pageSize),
  );
  const references = useProjectQuery(['readonly-references', referencePage], (project, signal) =>
    api.readonlyReferences(project, referencePage, signal),
  );
  const samples = useProjectQuery(
    ['referenced-samples', selected, samplePage],
    (project, signal) => api.referencedSamples(project, selected!, samplePage, signal),
    { enabled: !!selected },
  );
  const create = useMutation({
    mutationFn: (source: {
      sourceProjectId: string;
      sourceDatasetId: string;
      sourceVersionId: string;
    }) => api.createDatasetReference(projectId, source),
    onSuccess: () => {
      void message.success('已创建只读引用');
      void client.invalidateQueries({ queryKey: ['project', projectId, 'readonly-references'] });
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <Alert
        type="info"
        message="共享引用仅可读取审批固定版本；源项目撤回后，已有引用也会停止读取。"
      />
      <Tabs
        items={[
          {
            key: 'catalog',
            label: '组织共享目录',
            children: (
              <>
                <ListToolbar
                  search={list.query}
                  onSearch={list.setQuery}
                  onRefresh={catalog.refetch}
                  refreshing={catalog.isFetching}
                />
                <DataTable
                  query={catalog}
                  page={list.page}
                  setPage={list.setPage}
                  pageSize={list.pageSize}
                  setPageSize={list.setPageSize}
                  rowKey={(row) => `${row.sourceProjectId}/${row.versionId}`}
                  columns={[
                    { title: '数据集', dataIndex: 'name' },
                    { title: '批准版本', dataIndex: 'version' },
                    { title: '样本数', dataIndex: 'sampleCount' },
                    {
                      title: '可见范围',
                      dataIndex: 'visibility',
                      render: (value) => labelOf(visibilityLabels, value),
                    },
                    {
                      title: '操作',
                      render: (_, row) => (
                        <Button
                          disabled={!can('DATASET_WRITE')}
                          loading={create.isPending}
                          onClick={() =>
                            create.mutate({
                              sourceProjectId: row.sourceProjectId,
                              sourceDatasetId: row.id,
                              sourceVersionId: row.versionId,
                            })
                          }
                        >
                          创建只读引用
                        </Button>
                      ),
                    },
                  ]}
                />
              </>
            ),
          },
          {
            key: 'references',
            label: '当前项目只读引用',
            children: (
              <DataTable
                query={references}
                page={referencePage}
                setPage={setReferencePage}
                columns={[
                  { title: '源项目', dataIndex: 'sourceProjectId' },
                  { title: '源数据集', dataIndex: 'sourceDatasetId' },
                  { title: '固定版本', dataIndex: 'sourceVersionId' },
                  {
                    title: '操作',
                    render: (_, row) => (
                      <Button
                        onClick={() => {
                          setSamplePage(1);
                          setSelected(row.id);
                        }}
                      >
                        只读预览
                      </Button>
                    ),
                  },
                ]}
              />
            ),
          },
        ]}
      />
      <Modal
        open={!!selected}
        onCancel={() => setSelected(undefined)}
        title="共享版本只读预览"
        width={900}
        footer={null}
        destroyOnHidden
      >
        {selected && (
          <DataTable
            query={samples}
            page={samplePage}
            setPage={setSamplePage}
            columns={[
              { title: '样本 ID', dataIndex: 'id' },
              { title: '分区', dataIndex: 'split' },
            ]}
            expandable={{ expandedRowRender: (row) => <JsonView value={row.payload} /> }}
          />
        )}
      </Modal>
    </>
  );
}
