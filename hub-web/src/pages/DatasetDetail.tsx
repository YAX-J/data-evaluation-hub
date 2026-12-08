import { useEffect, useRef, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Descriptions,
  Form,
  Input,
  Modal,
  Select,
  Tabs,
  Tag,
  Upload,
} from 'antd';
import { useParams, Link } from 'react-router-dom';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Background, Controls, ReactFlow } from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { UploadCloud } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import {
  CreateModal,
  DataTable,
  EmptyState,
  JsonView,
  PageHeader,
  PermissionButton,
  QueryState,
  StatusTag,
} from '../components/common';
import { formatDate, formatNumber, isRunning } from '../lib/pipeline';
import type { DatasetVersion } from '../services/contracts';
import { DatasetDifference, DatasetReferences } from './DatasetReferences';
import { DatasetSharing, LeakageScan } from './DatasetGovernance';

function Lineage({ datasetId }: { datasetId: string }) {
  const query = useProjectQuery(['lineage', datasetId], (p, signal) =>
    api.lineage(p, datasetId, signal),
  );
  return (
    <QueryState query={query}>
      {(data) =>
        data.nodes.length ? (
          <div className="graph-canvas">
            <ReactFlow
              nodes={data.nodes.map((node, index) => ({
                id: node.id,
                data: { label: `${node.label} (${node.type})` },
                position: { x: index * 240, y: (index % 2) * 90 },
                style: { borderColor: '#b5c5f4', padding: 14 },
              }))}
              edges={data.edges.map((edge) => ({
                ...edge,
                label: edge.errorTags?.length
                  ? `${edge.operation} · ${edge.errorTags.join(', ')}`
                  : edge.operation,
              }))}
              fitView
              nodesDraggable={false}
              nodesConnectable={false}
              edgesReconnectable={false}
            >
              <Background gap={20} color="#dce2ee" />
              <Controls showInteractive={false} />
            </ReactFlow>
          </div>
        ) : (
          <EmptyState title="暂无血缘记录" description="导入、加工或评测后，由后端记录真实关联。" />
        )
      }
    </QueryState>
  );
}

function Samples({ datasetId, versionId }: { datasetId: string; versionId: string }) {
  const [page, setPage] = useState(1);
  const query = useProjectQuery(['samples', datasetId, versionId, page], (p, signal) =>
    api.samples(p, datasetId, versionId, page, signal),
  );
  return (
    <DataTable
      query={query}
      page={page}
      setPage={setPage}
      columns={[
        { title: '样本 ID', dataIndex: 'id' },
        { title: '分区', dataIndex: 'split', render: (value) => <Tag>{value}</Tag> },
        { title: '标签', dataIndex: 'tags', render: (tags) => tags.join('、') || '—' },
      ]}
      expandable={{ expandedRowRender: (row) => <JsonView value={row.payload} /> }}
    />
  );
}

export default function DatasetDetail() {
  const datasetId = useParams().datasetId!;
  const { projectId, can } = useWorkspace();
  const client = useQueryClient();
  const { message, modal } = App.useApp();
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState(false);
  const [file, setFile] = useState<File>();
  const [sampleVersion, setSampleVersion] = useState<string>();
  const [importRunId, setImportRunId] = useState<string>();
  const [importPolling, setImportPolling] = useState(true);
  const reportedImport = useRef<string | undefined>(undefined);
  const [reviewVersion, setReviewVersion] = useState<string>();
  const [scanVersion, setScanVersion] = useState<DatasetVersion>();
  const importKey = useRef<{ file: File; options: string; key: string } | undefined>(undefined);
  useEffect(() => {
    setOpen(false);
    setFile(undefined);
    setSampleVersion(undefined);
    setReviewVersion(undefined);
    setScanVersion(undefined);
    setImportRunId(undefined);
    reportedImport.current = undefined;
    importKey.current = undefined;
  }, [projectId, datasetId]);
  const query = useProjectQuery(['dataset', datasetId], (p, signal) =>
    api.dataset(p, datasetId, signal),
  );
  const versions = useProjectQuery(['versions', datasetId, page], (p, signal) =>
    api.versions(p, datasetId, page, signal),
  );
  const importRun = useProjectQuery(
    ['import', datasetId, importRunId],
    (p, signal) => api.importRun(p, datasetId, importRunId!, signal),
    { enabled: !!importRunId, poll: !!importRunId && importPolling },
  );
  useEffect(() => {
    if (importRun.data && ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(importRun.data.status)) {
      setImportPolling(false);
      if (reportedImport.current === importRun.data.id) {
        return;
      }
      reportedImport.current = importRun.data.id;
      void client.invalidateQueries({ queryKey: ['project', projectId, 'versions', datasetId] });
      void client.invalidateQueries({ queryKey: ['project', projectId, 'dataset', datasetId] });
      if (importRun.data.status === 'CANCELLED') {
        void message.info('导入已取消，保留的草稿不可发布');
        return;
      }
      void (importRun.data.status === 'SUCCEEDED'
        ? message.success('数据导入完成，已生成新版本')
        : message.error(importRun.data.error || '导入失败，请重试'));
    }
  }, [importRun.data, client, projectId, datasetId, message]);
  const cancelImport = useMutation({
    mutationFn: () => api.cancelImport(projectId, datasetId, importRunId!),
    onSuccess: () => void importRun.refetch(),
    onError: (error) => void message.error(errorMessage(error)),
  });
  const publish = useMutation({
    mutationFn: (versionId: string) => api.publishVersion(projectId, datasetId, versionId),
    onSuccess: () => {
      void message.success('版本已发布');
      void client.invalidateQueries({ queryKey: ['project', projectId] });
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <Link to="/datasets" className="back-link">
        返回数据资产
      </Link>
      <PageHeader
        title={query.data?.name || '数据集详情'}
        description={query.data?.description || '查看不可变版本、样本内容与完整血缘。'}
        action={
          <PermissionButton
            permission="DATASET_WRITE"
            type="primary"
            icon={<UploadCloud size={16} />}
            onClick={() => setOpen(true)}
            disabled={
              (!!importRunId && (!importRun.data || isRunning(importRun.data.status))) ||
              !query.data
            }
          >
            导入新版本
          </PermissionButton>
        }
      />
      <QueryState query={query}>
        {(dataset) => (
          <section className="panel">
            <Descriptions
              size="small"
              column={{ xs: 1, sm: 2, lg: 4 }}
              items={[
                { key: 'id', label: '资产 ID', children: <code>{dataset.id}</code> },
                { key: 'visibility', label: '可见性', children: dataset.visibility },
                { key: 'count', label: '样本量', children: formatNumber(dataset.sampleCount) },
                {
                  key: 'version',
                  label: '最新版本',
                  children: dataset.latestVersion || '尚未导入',
                },
              ]}
            />
          </section>
        )}
      </QueryState>
      {importRunId && (
        <Alert
          className="connection-alert"
          type={importRun.isError ? 'error' : 'info'}
          showIcon
          message={
            importRun.isError
              ? errorMessage(importRun.error)
              : `导入任务${importRun.data ? `：${importRun.data.status}，${importRun.data.progress}%${importRun.data.cancelRequested ? '，已请求取消' : ''}${importRun.data.error ? '，' + importRun.data.error : ''}` : '正在加载'}`
          }
          action={
            <div className="inline-actions">
              <Button size="small" onClick={() => void importRun.refetch()}>
                查询进度
              </Button>
              {importRun.data && isRunning(importRun.data.status) && (
                <Button
                  size="small"
                  disabled={!can('DATASET_WRITE') || importRun.data.cancelRequested}
                  loading={cancelImport.isPending}
                  onClick={() => cancelImport.mutate()}
                >
                  取消导入
                </Button>
              )}
            </div>
          }
        />
      )}
      <section className="panel">
        <Tabs
          items={[
            {
              key: 'versions',
              label: '版本快照',
              children: (
                <DataTable<DatasetVersion>
                  query={versions}
                  page={page}
                  setPage={setPage}
                  emptyText="尚无版本，请导入真实数据。"
                  columns={[
                    {
                      title: '版本',
                      dataIndex: 'version',
                      render: (value, row) => (
                        <div>
                          <code>{value}</code>
                          <br />
                          <small>{row.id}</small>
                        </div>
                      ),
                    },
                    {
                      title: '状态',
                      dataIndex: 'status',
                      render: (value) => <StatusTag status={value} />,
                    },
                    { title: '内容哈希', dataIndex: 'contentHash', ellipsis: true, width: 180 },
                    { title: '样本量', dataIndex: 'sampleCount', render: formatNumber },
                    {
                      title: 'Train / Eval / Gold',
                      render: (_, row) =>
                        `${formatNumber(row.splits.TRAIN)} / ${formatNumber(row.splits.EVAL)} / ${formatNumber(row.splits.GOLD)}`,
                    },
                    {
                      title: '合规检查',
                      render: (_, row) => {
                        const resolvePrivacyColor = () => {
                          if (row.privacyStatus === 'PASSED') {
                            return 'green';
                          } else if (row.privacyStatus === 'FAILED') {
                            return 'red';
                          } else {
                            return 'default';
                          }
                        };

                        const resolveLeakageColor = () => {
                          if (row.leakageStatus === 'PASSED') {
                            return 'green';
                          } else if (row.leakageStatus === 'FAILED') {
                            return 'red';
                          } else {
                            return 'default';
                          }
                        };

                        return (
                          <div>
                            <Tag color={resolvePrivacyColor()}>隐私复核 {row.privacyStatus}</Tag>
                            <Tag color={resolveLeakageColor()}>防泄漏 {row.leakageStatus}</Tag>
                          </div>
                        );
                      },
                    },
                    { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
                    {
                      title: '操作',
                      render: (_, row) => (
                        <div className="inline-actions">
                          <Button type="link" onClick={() => setSampleVersion(row.id)}>
                            查看样本
                          </Button>
                          {row.importComplete && row.splits.TRAIN === 0 && (
                            <Button type="link" onClick={() => setScanVersion(row)}>
                              防泄漏扫描
                            </Button>
                          )}
                          {row.importTaskId && (
                            <Button
                              type="link"
                              onClick={() => {
                                setImportPolling(true);
                                setImportRunId(row.importTaskId!);
                              }}
                            >
                              导入进度
                            </Button>
                          )}
                          {row.status === 'DRAFT' &&
                            row.importComplete &&
                            can('PROJECT_MANAGE') && (
                              <Button type="link" onClick={() => setReviewVersion(row.id)}>
                                人工复核
                              </Button>
                            )}
                          {row.status === 'DRAFT' && (
                            <Button
                              type="link"
                              disabled={
                                !can('DATASET_WRITE') ||
                                !row.importComplete ||
                                row.privacyStatus !== 'PASSED' ||
                                row.leakageStatus !== 'PASSED'
                              }
                              loading={publish.isPending && publish.variables === row.id}
                              onClick={() =>
                                modal.confirm({
                                  title: '发布此版本？',
                                  content: '发布后样本内容不可修改。后续加工将生成新的版本。',
                                  okText: '发布版本',
                                  cancelText: '取消',
                                  onOk: () => publish.mutateAsync(row.id),
                                })
                              }
                            >
                              发布
                            </Button>
                          )}
                        </div>
                      ),
                    },
                  ]}
                  expandable={{
                    expandedRowRender: (row) => (
                      <JsonView
                        value={{
                          版本ID: row.id,
                          父版本ID: row.parentVersionIds,
                          导入完成: row.importComplete,
                          内容哈希: row.contentHash,
                        }}
                      />
                    ),
                  }}
                />
              ),
            },
            { key: 'lineage', label: '血缘追踪', children: <Lineage datasetId={datasetId} /> },
            {
              key: 'sharing',
              label: '共享审批',
              children: (
                <DatasetSharing
                  datasetId={datasetId}
                  visibility={query.data?.visibility || 'PRIVATE'}
                />
              ),
            },
            {
              key: 'refs',
              label: '分支与标签',
              children: <DatasetReferences datasetId={datasetId} />,
            },
            {
              key: 'diff',
              label: '版本差异',
              children: <DatasetDifference datasetId={datasetId} />,
            },
          ]}
          destroyOnHidden
        />
      </section>
      <CreateModal<
        { version: string; split: string; parentVersionId?: string; contract?: string },
        Awaited<ReturnType<typeof api.importDataset>>
      >
        open={open}
        onClose={() => {
          setOpen(false);
          setFile(undefined);
        }}
        title="导入数据并生成新版本"
        submitText="开始导入"
        initialValues={{ split: 'EVAL' }}
        mutation={async (values) => {
          if (!file) {
            throw new Error('请选择要上传的数据文件。');
          }
          if (file.size > 100 * 1024 * 1024) {
            throw new Error('单文件不能超过 100 MB。');
          }
          const body = new FormData();
          body.set('file', file);
          body.set('version', values.version);
          body.set('split', values.split);
          if (values.parentVersionId) {
            body.set('parentVersionId', values.parentVersionId);
          }
          if (values.contract?.trim()) {
            JSON.parse(values.contract);
            body.set('contract', values.contract);
          }
          const options = JSON.stringify(values);
          // 响应丢失后重试同一文件和选项复用提交键；更换输入才生成新键。
          if (importKey.current?.file !== file || importKey.current.options !== options) {
            importKey.current = { file, options, key: crypto.randomUUID() };
          }
          return api.importDataset(projectId, datasetId, body, importKey.current.key);
        }}
        onSuccess={(result) => {
          setImportPolling(true);
          setImportRunId(result.id);
          importKey.current = undefined;
        }}
      >
        <Form.Item label="数据文件" required>
          <Upload.Dragger
            accept=".jsonl,.csv,.parquet"
            maxCount={1}
            beforeUpload={(selected) => {
              setFile(selected);
              return false;
            }}
            onRemove={() => setFile(undefined)}
            fileList={file ? [{ uid: 'upload', name: file.name, status: 'done' }] : []}
          >
            <UploadCloud size={30} />
            <p>点击或拖拽上传数据文件</p>
            <small>JSONL / CSV / Parquet，最大 100 MiB</small>
          </Upload.Dragger>
        </Form.Item>
        <Form.Item
          name="version"
          label="版本名称"
          rules={[
            {
              required: true,
              pattern: /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}$/,
              message: '使用字母、数字、点、下划线或短横线',
            },
          ]}
        >
          <Input placeholder="输入新的版本名称" />
        </Form.Item>
        <Form.Item name="split" label="目标分区" rules={[{ required: true }]}>
          <Select options={['TRAIN', 'EVAL', 'GOLD'].map((value) => ({ value, label: value }))} />
        </Form.Item>
        <Form.Item name="parentVersionId" label="父版本 ID（可选）">
          <Input placeholder="同一数据集的已发布版本 ID" />
        </Form.Item>
        <Form.Item
          name="contract"
          label="字段映射契约 JSON（可选）"
          extra="sourcePath 使用 JSON Pointer；targetField 支持 prompt、reference、context、label。"
        >
          <Input.TextArea
            rows={4}
            placeholder={
              '{"name":"导入映射","version":"1","fieldMappings":[{"sourcePath":"/question","targetField":"prompt","required":true}]}'
            }
          />
        </Form.Item>
        <Alert
          type="info"
          showIcon
          message="导入后生成草稿。评测版本须通过自动防泄漏扫描，并由项目管理员审核隐私、记录依据后发布。"
        />
      </CreateModal>
      <CreateModal<
        { privacyPassed: boolean; leakagePassed: boolean; reason: string },
        DatasetVersion
      >
        open={!!reviewVersion}
        onClose={() => setReviewVersion(undefined)}
        title="数据集发布前人工复核"
        submitText="记录审核"
        mutation={(values) => api.reviewVersion(projectId, datasetId, reviewVersion!, values)}
      >
        <Alert
          type="info"
          message="请核实隐私处理并记录依据。评测版本仍须执行自动扫描，人工结论不能覆盖扫描失败。"
        />
        <Form.Item name="privacyPassed" label="隐私复核" rules={[{ required: true }]}>
          <Select
            options={[
              { value: true, label: '通过' },
              { value: false, label: '不通过' },
            ]}
          />
        </Form.Item>
        <Form.Item name="leakagePassed" label="防泄漏复核" rules={[{ required: true }]}>
          <Select
            options={[
              { value: true, label: '通过' },
              { value: false, label: '不通过' },
            ]}
          />
        </Form.Item>
        <Form.Item
          name="reason"
          label="复核依据"
          rules={[{ required: true, whitespace: true, max: 1000 }]}
        >
          <Input.TextArea rows={4} maxLength={1000} />
        </Form.Item>
      </CreateModal>
      <Modal
        open={!!scanVersion}
        onCancel={() => setScanVersion(undefined)}
        title="自动防泄漏扫描"
        width={1000}
        footer={null}
        destroyOnHidden
      >
        {scanVersion && (
          <LeakageScan key={scanVersion.id} datasetId={datasetId} version={scanVersion} />
        )}
      </Modal>
      <Modal
        open={!!sampleVersion}
        title="样本预览"
        width={900}
        footer={null}
        onCancel={() => setSampleVersion(undefined)}
        destroyOnHidden
      >
        {sampleVersion && (
          <Samples key={sampleVersion} datasetId={datasetId} versionId={sampleVersion} />
        )}
      </Modal>
    </>
  );
}
