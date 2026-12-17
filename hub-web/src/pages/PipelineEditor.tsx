import { randomUuid } from '../lib/uuid';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Drawer, Form, Input, InputNumber, Modal, Table } from 'antd';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  addEdge,
  Background,
  Controls,
  ReactFlow,
  useEdgesState,
  useNodesState,
  type Connection,
  type Node,
  type Edge,
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { Play, Plus, Save, Trash2 } from 'lucide-react';
import { api } from '../services/api';
import { colors } from '../theme';
import { useProjectQuery, useWorkspace, errorMessage, useBreadcrumbTitle } from '../context';
import {
  CreateModal,
  DataTable,
  JsonView,
  PermissionButton,
  QueryState,
  StatusTag,
} from '../components/common';
import { useDangerAction } from '../components/DangerAction';
import { PollStatus } from '../components/PollStatus';
import { DetailPage } from '../components/templates';
import {
  isSimpleConfigSchema,
  PluginConfigFields,
  PluginConfigModeSwitch,
  pluginConfigInitialValues,
  readPluginConfig,
  type PluginConfigMode,
} from '../components/PluginConfigForm';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, isTerminalStatus, validateDag } from '../lib/pipeline';
import type { Pipeline, Plugin } from '../services/contracts';

type OperatorNode = Node<{ label: string; pluginId: string; config: Record<string, unknown> }>;

export default function PipelineEditor() {
  const { pipelineId } = useParams();
  const { projectId, ready, can } = useWorkspace();
  const navigate = useNavigate();
  const client = useQueryClient();
  const { message } = App.useApp();
  const query = useProjectQuery(
    ['pipeline', pipelineId],
    (p, signal) => api.pipeline(p, pipelineId!, signal),
    { enabled: !!pipelineId },
  );
  useBreadcrumbTitle(query.data?.name);
  const [runPage, setRunPage] = useState(1);
  /** 发起执行后高亮最新一行，让用户确认「已生效」而不是重复点击。 */
  const [highlightRun, setHighlightRun] = useState<string>();
  const runsPanelRef = useRef<HTMLElement>(null);
  const runs = useProjectQuery(
    ['pipeline-runs', pipelineId, runPage],
    (p, signal) => api.pipelineRuns(p, pipelineId!, runPage, signal),
    {
      enabled: !!pipelineId,
      poll: !!pipelineId,
      pollWhile: (page) => !page || page.items.some((run) => !isTerminalStatus(run.status)),
    },
  );
  const [nodes, setNodes, onNodesChange] = useNodesState<OperatorNode>([]);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>([]);
  // 节点只保存项目插件登记 ID，配置表单需要按 ID 读取真实 configSchema。
  const operators = useProjectQuery(['pipeline-operator-configs'], async (p, signal) => {
    const items: Plugin[] = [];
    for (let page = 1; ; page += 1) {
      const result = await api.plugins(p, page, '', signal, 100);
      items.push(...result.items);
      if (!result.items.length || page * result.pageSize >= result.total || page >= 50) {
        break;
      }
    }
    return items.filter(
      (plugin) => plugin.kind === 'OPERATOR' && plugin.executionService === 'PIPELINE',
    );
  });
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [revision, setRevision] = useState<number>();
  const [runMode, setRunMode] = useState<'run' | 'preview'>('run');
  const [preview, setPreview] = useState<Awaited<ReturnType<typeof api.previewPipeline>>>();
  const runKey = useRef<{ signature: string; key: string } | undefined>(undefined);
  const [dirty, setDirty] = useState(false);
  const [addOpen, setAddOpen] = useState(false);
  const [runOpen, setRunOpen] = useState(false);
  const [selected, setSelected] = useState<string>();
  const [nodeLabel, setNodeLabel] = useState('');
  const [configMode, setConfigMode] = useState<PluginConfigMode>('json');
  const [addMode, setAddMode] = useState<PluginConfigMode>('json');
  const [nodeForm] = Form.useForm();
  const initialized = useRef<string | undefined>(undefined);
  const [addForm] = Form.useForm();
  const selectedNode = nodes.find((node) => node.id === selected);
  const selectedPlugin = operators.data?.find(
    (plugin) => plugin.id === selectedNode?.data.pluginId,
  );
  const addPluginId = Form.useWatch('pluginId', addForm);
  const addPlugin = operators.data?.find((plugin) => plugin.id === addPluginId);
  useEffect(() => {
    if (!query.data || initialized.current === query.data.id) {
      return;
    }
    initialized.current = query.data.id;
    setName(query.data.name);
    setDescription(query.data.description);
    setRevision(query.data.revision);
    setNodes(
      query.data.nodes.map((node) => ({
        id: node.id,
        position: node.position,
        data: { label: node.label, pluginId: node.pluginId, config: node.config },
      })),
    );
    setEdges(query.data.edges);
    setDirty(false);
  }, [query.data, setNodes, setEdges]);
  useEffect(() => {
    const handler = (event: BeforeUnloadEvent) => {
      if (dirty) {
        event.preventDefault();
      }
    };
    window.addEventListener('beforeunload', handler);
    return () => window.removeEventListener('beforeunload', handler);
  }, [dirty]);
  const serialize = (): Pipeline['nodes'] =>
    nodes.map((node) => ({
      id: node.id,
      position: node.position,
      pluginId: node.data.pluginId,
      label: node.data.label,
      config: node.data.config,
    }));
  const save = useMutation({
    mutationFn: () => {
      if (!name.trim()) {
        throw new Error('请输入流水线名称。');
      }
      if (name.trim().length > 200) {
        throw new Error('流水线名称最多 200 个字符。');
      }
      const serialized = serialize();
      const issue = validateDag(serialized, edges);
      if (issue) {
        throw new Error(issue);
      }
      return api.savePipeline(projectId, pipelineId, {
        name: name.trim(),
        description,
        expectedRevision: pipelineId ? revision : undefined,
        nodes: serialized,
        edges: edges.map(({ id, source, target }) => ({ id, source, target })),
      });
    },
    onSuccess: (result) => {
      setRevision(result.revision);
      setDirty(false);
      void message.success('流水线已保存');
      void client.invalidateQueries({ queryKey: ['project', projectId] });
      if (!pipelineId) {
        void navigate(`/pipelines/${encodeURIComponent(result.id)}`, { replace: true });
      }
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  const cancel = useMutation({
    mutationFn: (taskId: string) => api.cancelPersistentTask(projectId, taskId),
    onSuccess: () => {
      void message.info('已请求取消，等待任务状态确认');
      void runs.refetch();
    },
  });
  const danger = useDangerAction();
  const connect = useCallback(
    (connection: Connection) => {
      setEdges((current) => {
        const next = addEdge({ ...connection, id: randomUuid() }, current);
        const issue = validateDag(serialize(), next);
        if (issue && !issue.includes('未连接')) {
          void message.warning(issue);
          return current;
        }
        setDirty(true);
        return next;
      });
    },
    [nodes, setEdges, message],
  );
  const editable = can('PIPELINE_WRITE') && !save.isPending;
  const canvas = (
    <>
      <div className="pipeline-meta">
        <Input
          value={name}
          onChange={(event) => {
            setName(event.target.value);
            setDirty(true);
          }}
          maxLength={200}
          aria-label="流水线名称"
          placeholder="输入流水线名称"
          disabled={!editable}
        />
        <Input
          value={description}
          onChange={(event) => {
            setDescription(event.target.value);
            setDirty(true);
          }}
          maxLength={1000}
          aria-label="流水线描述"
          placeholder="描述这条流水线的用途"
          disabled={!editable}
        />
      </div>
      <div className="editor-layout">
        <aside className="operator-panel">
          <h3>算子编排</h3>
          <p>从插件中心选择已注册的算子，连接输入与输出。</p>
          <Button
            block
            icon={<Plus size={16} />}
            disabled={!editable || !ready}
            onClick={() => setAddOpen(true)}
          >
            添加算子
          </Button>
          <div className="editor-help">
            <h4>画布操作</h4>
            <p>拖动节点调整位置</p>
            <p>点击或拖拽端口创建连接</p>
            <p>双击节点编辑参数</p>
            <p>选中连接后按退格删除</p>
          </div>
          <div className="form-hint">每次执行绑定已发布的数据版本，输出新的版本与血缘记录。</div>
        </aside>
        <div className="pipeline-canvas">
          {!nodes.length && (
            <div className="canvas-empty">
              <Plus size={28} />
              <h3>开始编排数据处理过程</h3>
              <p>添加真实算子，并连接处理步骤</p>
            </div>
          )}
          <ReactFlow
            nodes={nodes}
            edges={edges}
            onNodesChange={(changes) => {
              onNodesChange(changes);
              // 画布测量尺寸不改变已保存定义，只有实际编辑才标记待保存。
              if (
                changes.some((change) => change.type !== 'select' && change.type !== 'dimensions')
              ) {
                setDirty(true);
              }
            }}
            onEdgesChange={(changes) => {
              onEdgesChange(changes);
              if (changes.some((change) => change.type !== 'select')) {
                setDirty(true);
              }
            }}
            onConnect={connect}
            onNodeDoubleClick={(_, node) => {
              const schema = operators.data?.find(
                (plugin) => plugin.id === node.data.pluginId,
              )?.configSchema;
              setSelected(node.id);
              setNodeLabel(node.data.label);
              setConfigMode(isSimpleConfigSchema(schema) ? 'form' : 'json');
              nodeForm.setFieldsValue(pluginConfigInitialValues(node.data.config));
            }}
            nodesDraggable={editable}
            nodesConnectable={editable}
            elementsSelectable
            minZoom={0.15}
            fitView
            deleteKeyCode={editable ? ['Backspace', 'Delete'] : null}
          >
            <Background gap={22} color={colors.border} />
            <Controls />
          </ReactFlow>
          <span className="canvas-status">
            {nodes.length} 个算子 / {edges.length} 条连接{dirty ? ' · 未保存' : ''}
          </span>
        </div>
      </div>
    </>
  );
  const renderCanvas = () => {
    if (!ready) {
      return <Alert type="info" message="连接控制面并选择项目后创建流水线。" />;
    } else if (pipelineId) {
      return <QueryState query={query}>{() => canvas}</QueryState>;
    } else {
      return canvas;
    }
  };

  return (
    <>
      <DetailPage
        back={{
          to: '/pipelines',
          label: '返回流水线',
          dirty,
          confirm: {
            title: '离开未保存的流水线？',
            content: '当前画布修改尚未保存。',
            okText: '离开',
            cancelText: '继续编辑',
          },
        }}
        title={pipelineId ? '编辑流水线' : '新建流水线'}
        description="用可追溯的算子编排数据处理过程。"
        actions={
          <>
            <PermissionButton
              permission="PIPELINE_WRITE"
              icon={<Save size={16} />}
              loading={save.isPending}
              disabled={!!pipelineId && !query.data}
              onClick={() => save.mutate()}
            >
              保存流水线
            </PermissionButton>
            <PermissionButton
              permission="PIPELINE_WRITE"
              disabled={!pipelineId || dirty || !query.data}
              blockedReasons={[
                { ok: !!pipelineId, text: '请先保存流水线' },
                { ok: !dirty, text: '当前画布有未保存修改' },
                { ok: !!query.data, text: '流水线数据尚未加载完成' },
              ]}
              onClick={() => {
                setRunMode('preview');
                setRunOpen(true);
              }}
            >
              预览100条
            </PermissionButton>
            <PermissionButton
              permission="PIPELINE_WRITE"
              type="primary"
              icon={<Play size={16} />}
              disabled={!pipelineId || dirty || !query.data}
              blockedReasons={[
                { ok: !!pipelineId, text: '请先保存流水线' },
                { ok: !dirty, text: '当前画布有未保存修改' },
                { ok: !!query.data, text: '流水线数据尚未加载完成' },
              ]}
              onClick={() => {
                setRunMode('run');
                setRunOpen(true);
              }}
            >
              运行
            </PermissionButton>
          </>
        }
      >
        {renderCanvas()}
        {pipelineId && (
          <section className="panel" ref={runsPanelRef}>
            <div className="section-heading">
              <h2>执行记录</h2>
              <div className="inline-actions">
                <PollStatus
                  query={runs}
                  active={!!runs.data?.items.some((run) => !isTerminalStatus(run.status))}
                  label="执行记录"
                />
                <Button onClick={() => void runs.refetch()} loading={runs.isFetching}>
                  刷新
                </Button>
              </div>
            </div>
            <DataTable
              query={runs}
              page={runPage}
              setPage={setRunPage}
              rowKey="id"
              rowClassName={(row) => (row.id === highlightRun ? 'row-highlight' : '')}
              scroll={{ x: 650 }}
              expandable={{
                expandedRowRender: (row) => (
                  <Table
                    rowKey="nodeId"
                    dataSource={row.nodes}
                    pagination={false}
                    columns={[
                      { title: '节点', dataIndex: 'nodeId' },
                      { title: '输入', dataIndex: 'inputCount' },
                      { title: '输出', dataIndex: 'outputCount' },
                      { title: '过滤', dataIndex: 'filteredCount' },
                      { title: 'Token', dataIndex: 'tokens', render: (value) => value ?? 0 },
                      { title: '耗时（毫秒）', dataIndex: 'elapsedMillis' },
                      {
                        title: '状态',
                        dataIndex: 'status',
                        render: (value) => <StatusTag status={value} />,
                      },
                    ]}
                  />
                ),
              }}
              columns={[
                { title: '执行 ID', dataIndex: 'id' },
                {
                  title: '状态',
                  dataIndex: 'status',
                  render: (status) => <StatusTag status={status} />,
                },
                { title: '进度', dataIndex: 'progress', render: (value) => `${value}%` },
                {
                  title: '产出版本',
                  dataIndex: 'outputVersionId',
                  render: (value, row) =>
                    value ? (
                      <Link to={`/datasets/${encodeURIComponent(row.datasetId)}`}>{value}</Link>
                    ) : (
                      '—'
                    ),
                },
                { title: '错误', dataIndex: 'error', render: (value) => value || '—' },
                { title: '发起时间', dataIndex: 'createdAt', render: formatDate },
                {
                  title: '操作',
                  render: (_, row) => (
                    <Button
                      danger
                      disabled={
                        !can('PIPELINE_WRITE') ||
                        !row.taskId ||
                        !['QUEUED', 'RUNNING'].includes(row.status)
                      }
                      loading={cancel.isPending && cancel.variables === row.taskId}
                      onClick={() =>
                        danger({
                          title: '取消这次执行？',
                          impact:
                            '已完成的节点结果会保留，未执行的节点不再运行。取消后不能恢复，需要重新发起执行。',
                          okText: '取消执行',
                          onConfirm: () => cancel.mutateAsync(row.taskId!),
                        })
                      }
                    >
                      取消
                    </Button>
                  ),
                },
              ]}
            />
          </section>
        )}
        <Modal
          open={addOpen}
          title="添加算子节点"
          onCancel={() => {
            setAddOpen(false);
            addForm.resetFields();
          }}
          okText="添加节点"
          cancelText="取消"
          onOk={() => addForm.submit()}
        >
          <Form
            form={addForm}
            layout="vertical"
            initialValues={pluginConfigInitialValues({})}
            onFinish={(values) => {
              try {
                const config = readPluginConfig(values, addPlugin?.configSchema, addMode);
                setNodes((current) => [
                  ...current,
                  {
                    id: randomUuid(),
                    position: { x: current.length * 230, y: 100 },
                    data: { label: values.label.trim(), pluginId: values.pluginId, config },
                  },
                ]);
                setDirty(true);
                setAddOpen(false);
                addForm.resetFields();
                setAddMode('json');
              } catch (error) {
                void message.error(errorMessage(error));
              }
            }}
          >
            <Form.Item name="pluginId" label="算子插件" rules={[{ required: true }]}>
              <ResourceSelect
                kind="plugins"
                pluginKind="OPERATOR"
                onChange={(value) => {
                  const plugin = operators.data?.find((item) => item.id === value);
                  setAddMode(isSimpleConfigSchema(plugin?.configSchema) ? 'form' : 'json');
                  addForm.setFieldsValue(pluginConfigInitialValues({}));
                }}
              />
            </Form.Item>
            <Form.Item name="label" label="节点名称" rules={[{ required: true, whitespace: true }]}>
              <Input />
            </Form.Item>
            <PluginConfigModeSwitch
              form={addForm}
              schema={addPlugin?.configSchema}
              mode={addMode}
              onChange={setAddMode}
            />
            <PluginConfigFields schema={addPlugin?.configSchema} mode={addMode} />
          </Form>
        </Modal>
        <Drawer
          open={!!selectedNode}
          title="编辑算子节点"
          onClose={() => setSelected(undefined)}
          width={400}
        >
          <Form
            form={nodeForm}
            layout="vertical"
            initialValues={pluginConfigInitialValues({})}
            disabled={!editable}
          >
            <Form.Item label="节点名称">
              <Input
                value={nodeLabel}
                onChange={(event) => setNodeLabel(event.target.value)}
                disabled={!editable}
              />
            </Form.Item>
            <PluginConfigModeSwitch
              form={nodeForm}
              schema={selectedPlugin?.configSchema}
              mode={configMode}
              onChange={setConfigMode}
              disabled={!editable}
            />
            <PluginConfigFields
              schema={selectedPlugin?.configSchema}
              mode={configMode}
              disabled={!editable}
            />
          </Form>
          {operators.isError && (
            <Alert
              type="warning"
              showIcon
              message="未能读取插件配置契约，将回退为高级 JSON；保存时由服务端校验。"
              className="error-panel"
            />
          )}
          <div className="inline-actions">
            <Button
              type="primary"
              disabled={!editable}
              onClick={async () => {
                try {
                  if (!nodeLabel.trim()) {
                    throw new Error('请输入节点名称');
                  }
                  const values = await nodeForm.validateFields();
                  const config = readPluginConfig(
                    values as Record<string, unknown>,
                    selectedPlugin?.configSchema,
                    configMode,
                  );
                  setNodes((current) =>
                    current.map((node) =>
                      node.id === selected
                        ? { ...node, data: { ...node.data, label: nodeLabel.trim(), config } }
                        : node,
                    ),
                  );
                  setDirty(true);
                  setSelected(undefined);
                } catch (error) {
                  if (error && typeof error === 'object' && 'errorFields' in error) {
                    return;
                  }
                  void message.error(errorMessage(error));
                }
              }}
            >
              保存节点
            </Button>
            <Button
              danger
              disabled={!editable}
              icon={<Trash2 size={15} />}
              onClick={() => {
                setNodes((current) => current.filter((node) => node.id !== selected));
                setEdges((current) =>
                  current.filter((edge) => edge.source !== selected && edge.target !== selected),
                );
                setDirty(true);
                setSelected(undefined);
              }}
            >
              删除节点
            </Button>
          </div>
        </Drawer>
        <CreateModal<
          { datasetId: string; versionId: string; storageMiB: number; tokenBudget?: number },
          | Awaited<ReturnType<typeof api.runPipeline>>
          | Awaited<ReturnType<typeof api.previewPipeline>>
        >
          open={runOpen}
          onClose={() => setRunOpen(false)}
          title={runMode === 'preview' ? '预览流水线' : '运行流水线'}
          submitText={runMode === 'preview' ? '执行预览' : '发起执行'}
          initialValues={{ storageMiB: 100 }}
          mutation={(values) => {
            if (runMode === 'preview') {
              return api.previewPipeline(
                projectId,
                pipelineId!,
                values.datasetId,
                values.versionId,
              );
            }
            const storageBytes = Math.round(values.storageMiB * 1024 * 1024);
            const signature = JSON.stringify([
              projectId,
              pipelineId,
              revision,
              values.datasetId,
              values.versionId,
              storageBytes,
              values.tokenBudget,
            ]);
            if (runKey.current?.signature !== signature) {
              runKey.current = { signature, key: randomUuid() };
            }
            return api.runPipeline(
              projectId,
              pipelineId!,
              values.datasetId,
              values.versionId,
              runKey.current.key,
              storageBytes,
              values.tokenBudget ?? undefined,
            );
          }}
          onSuccess={(result) => {
            if ('samples' in result) {
              setPreview(result);
            } else {
              runKey.current = undefined;
              // 发起执行后把用户带到执行记录并高亮新行，避免误以为没生效而重复发起。
              setHighlightRun(result.id);
              void runs.refetch();
              window.setTimeout(() => setHighlightRun(undefined), 4000);
              void message.success('已提交执行，进度见下方执行记录');
              runsPanelRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
            }
          }}
        >
          {(form) => (
            <>
              <Form.Item name="datasetId" label="输入数据集" rules={[{ required: true }]}>
                <ResourceSelect
                  kind="datasets"
                  onChange={() => form.setFieldValue('versionId', undefined)}
                />
              </Form.Item>
              <Form.Item noStyle shouldUpdate={(prev, next) => prev.datasetId !== next.datasetId}>
                {({ getFieldValue }) => (
                  <Form.Item name="versionId" label="输入版本" rules={[{ required: true }]}>
                    <ResourceSelect
                      key={getFieldValue('datasetId')}
                      kind="versions"
                      datasetId={getFieldValue('datasetId')}
                    />
                  </Form.Item>
                )}
              </Form.Item>
              {runMode === 'run' && (
                <>
                  <Form.Item
                    name="storageMiB"
                    label="新版本存储预算（MiB）"
                    rules={[{ required: true }]}
                  >
                    <InputNumber min={1} max={1024} precision={0} />
                  </Form.Item>
                  <Form.Item name="tokenBudget" label="Token 预算" extra="含模型算子时必填">
                    <InputNumber min={0} max={5000000} precision={0} />
                  </Form.Item>
                </>
              )}
              <Alert
                type="info"
                showIcon
                message={
                  runMode === 'preview'
                    ? '预览最多处理前 100 条输入。模型算子需要正式运行。'
                    : '执行冻结的已保存定义，产出同分区的新草稿版本，发布仍需审核。'
                }
              />
            </>
          )}
        </CreateModal>
        <Modal
          open={!!preview}
          title="流水线预览结果"
          width={1000}
          footer={null}
          onCancel={() => setPreview(undefined)}
          destroyOnHidden
        >
          <Table
            rowKey="nodeId"
            dataSource={preview?.nodes}
            pagination={false}
            columns={[
              { title: '节点', dataIndex: 'nodeId' },
              { title: '输入', dataIndex: 'inputCount' },
              { title: '输出', dataIndex: 'outputCount' },
              { title: '过滤', dataIndex: 'filteredCount' },
              { title: '耗时（毫秒）', dataIndex: 'elapsedMillis' },
            ]}
          />
          <Table
            rowKey="id"
            dataSource={preview?.samples}
            pagination={{ pageSize: 10 }}
            columns={[
              { title: '样本', dataIndex: 'id' },
              { title: '分区', dataIndex: 'split' },
              {
                title: '标签',
                dataIndex: 'tags',
                render: (tags: string[]) => tags.join('、') || '—',
              },
            ]}
            expandable={{ expandedRowRender: (row) => <JsonView value={row.payload} /> }}
          />
        </Modal>
      </DetailPage>
    </>
  );
}
