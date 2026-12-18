import { useState } from 'react';
import { Alert, App, Button, Form, Input, InputNumber, Modal, Select, Space, Tag } from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { Bot, Container, Copy, PlugZap } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import {
  CreateModal,
  DataTable,
  JsonField,
  ListToolbar,
  PermissionButton,
  StatusTag,
  plusIcon,
  useListState,
} from '../components/common';
import { ListPage } from '../components/templates';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, parseObject } from '../lib/pipeline';
import type { AgentSandboxPlan, AgentSandboxPlanRequest, Sut } from '../services/contracts';

const SANDBOX_DEFAULTS: AgentSandboxPlanRequest = {
  name: 'open-agent',
  repoUrl: 'https://github.com/org/open-agent.git',
  commitSha: '',
  entryType: 'python-callable',
  entry: 'agent:solve',
  hostPort: 18090,
  upstreamUrl: 'http://host.docker.internal:11434/v1',
  model: 'qwen2.5:14b',
  maxCallsPerSample: 15,
  maxTokensPerSample: 32000,
  cpus: 2,
  memoryMb: 2048,
  sampleTimeoutSeconds: 120,
  ociRuntime: 'default',
};

export default function Suts() {
  const { projectId, can } = useWorkspace();
  const client = useQueryClient();
  const { message } = App.useApp();
  const list = useListState();
  const query = useProjectQuery(['suts', list.page, list.query, list.pageSize], (p, signal) =>
    api.suts(p, list.page, list.query, signal, list.pageSize),
  );
  const [open, setOpen] = useState(false);
  const [sandboxOpen, setSandboxOpen] = useState(false);
  const [sandboxPlan, setSandboxPlan] = useState<AgentSandboxPlan>();
  const [sandboxForm] = Form.useForm<AgentSandboxPlanRequest>();

  const test = useMutation({
    mutationFn: (id: string) => api.testSut(projectId, id),
    onSuccess: (result) =>
      void (result.reachable
        ? message.success(`${result.message}（${result.latencyMs} ms）`)
        : message.error(result.message)),
    onError: (error) => void message.error(errorMessage(error)),
  });

  const planMutation = useMutation({
    mutationFn: (values: AgentSandboxPlanRequest) => api.planAgentSandbox(projectId, values),
    onSuccess: (result) => {
      setSandboxPlan(result);
      void message.success('沙箱运行清单已通过安全校验并生成');
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const registerPreset = useMutation({
    mutationFn: (plan: AgentSandboxPlan) =>
      api.createSut(projectId, {
        ...plan.sutRegistration,
        credentialRef: plan.sutRegistration.credentialRef ?? undefined,
      }),
    onSuccess: () => {
      void message.success('已登记开源 Agent 沙箱被测版本');
      void client.invalidateQueries({ queryKey: ['project', projectId, 'suts'] });
      setSandboxOpen(false);
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const copyText = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text);
      void message.success(`已复制${label}`);
    } catch {
      void message.warning(`请手动选中复制${label}`);
    }
  };

  return (
    <>
      <ListPage
        title="被测对象"
        description="通过适配器接入模型、RAG、Agent 与业务服务，统一管理可复现的服务版本。"
        primaryAction={
          <PermissionButton
            permission="SUT_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            注册被测对象
          </PermissionButton>
        }
        secondaryActions={
          <PermissionButton
            permission="SUT_WRITE"
            icon={<Container size={16} />}
            onClick={() => {
              setSandboxPlan(undefined);
              sandboxForm.resetFields();
              sandboxForm.setFieldsValue(SANDBOX_DEFAULTS);
              setSandboxOpen(true);
            }}
          >
            开源 Agent 沙箱向导
          </PermissionButton>
        }
        toolbar={
          <ListToolbar
            search={list.query}
            onSearch={list.setQuery}
            onRefresh={query.refetch}
            refreshing={query.isFetching}
          />
        }
      >
        <DataTable<Sut>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="暂无被测对象，先注册适配器与服务版本。"
          emptyDescription="登记服务地址与适配器后，可用「测试连接」验证连通性，再参与评测。"
          emptyAction={
            can('SUT_WRITE') ? (
              <PermissionButton
                permission="SUT_WRITE"
                type="primary"
                icon={plusIcon}
                onClick={() => setOpen(true)}
              >
                注册被测对象
              </PermissionButton>
            ) : (
              <span className="muted">需要被测对象写入权限，请联系项目管理员。</span>
            )
          }
          columns={[
            {
              title: '被测对象',
              dataIndex: 'name',
              render: (value, row) => (
                <div className="entity-name">
                  <span className="entity-icon">
                    <Bot size={19} />
                  </span>
                  <Link to={`/suts/${encodeURIComponent(row.id)}`}>{value}</Link>
                </div>
              ),
            },
            { title: '版本', dataIndex: 'version', render: (value) => <code>{value}</code> },
            { title: '适配器', dataIndex: 'adapterId', render: (value) => <Tag>{value}</Tag> },
            { title: '服务地址', dataIndex: 'endpoint', ellipsis: true, width: 240 },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            { title: '注册时间', dataIndex: 'createdAt', render: formatDate },
            {
              title: '操作',
              render: (_, row) => (
                <Button
                  type="link"
                  icon={<PlugZap size={15} />}
                  disabled={!can('SUT_WRITE')}
                  loading={test.isPending && test.variables === row.id}
                  onClick={() => test.mutate(row.id)}
                >
                  测试连接
                </Button>
              ),
            },
          ]}
        />
      </ListPage>
      <CreateModal<
        {
          name: string;
          version: string;
          adapterId: string;
          endpoint: string;
          credentialRef?: string;
          config: string;
        },
        Sut
      >
        open={open}
        onClose={() => setOpen(false)}
        title="注册被测对象"
        mutation={(values) =>
          api.createSut(projectId, { ...values, config: parseObject(values.config) })
        }
      >
        <Form.Item name="name" label="名称" rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="version" label="服务版本" rules={[{ required: true, whitespace: true }]}>
          <Input placeholder="可复现的模型或策略版本" />
        </Form.Item>
        <Form.Item name="adapterId" label="协议适配器" rules={[{ required: true }]}>
          <ResourceSelect kind="plugins" pluginKind="ADAPTER" />
        </Form.Item>
        <Form.Item
          name="endpoint"
          label="服务地址"
          rules={[
            { required: true },
            { pattern: /^(https?|grpcs?):\/\//i, message: '使用 HTTP(S) 或 gRPC(S) 地址' },
          ]}
        >
          <Input placeholder="https://" />
        </Form.Item>
        <Form.Item
          name="credentialRef"
          label="凭证引用"
          extra="需要鉴权时填写项目凭证标识。"
          normalize={(value: string | undefined) => value?.trim() || undefined}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <JsonField />
      </CreateModal>
      <Modal
        open={sandboxOpen}
        onCancel={() => {
          if (!planMutation.isPending && !registerPreset.isPending) {
            setSandboxOpen(false);
          }
        }}
        title="开源 Agent 隔离沙箱接入向导"
        width={780}
        footer={null}
        destroyOnHidden
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message="开源仓库代码仅在断外网 Docker 隔离网段与只读非特权容器中运行；真实模型 API Key 仅驻留受控 llm-proxy，不进入 Agent 容器。"
        />
        <Form<AgentSandboxPlanRequest>
          form={sandboxForm}
          layout="vertical"
          initialValues={SANDBOX_DEFAULTS}
          onFinish={(values) => planMutation.mutate(values)}
        >
          <div className="form-columns">
            <Form.Item
              name="name"
              label="被测 Agent 标识"
              rules={[
                { required: true },
                {
                  pattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/,
                  message: '仅允许字母、数字、点、下划线和连字符',
                },
              ]}
            >
              <Input placeholder="open-agent" />
            </Form.Item>
            <Form.Item
              name="commitSha"
              label="固定 40 位 Commit SHA"
              rules={[
                { required: true },
                { pattern: /^[0-9a-f]{40}$/, message: '必须填写完整的 40 位小写十六进制提交号' },
              ]}
            >
              <Input maxLength={40} placeholder="40 位小写 Git Commit SHA" />
            </Form.Item>
          </div>
          <Form.Item
            name="repoUrl"
            label="Git 仓库地址"
            rules={[{ required: true, whitespace: true }]}
          >
            <Input placeholder="https://github.com/org/repo.git" />
          </Form.Item>
          <div className="form-columns">
            <Form.Item name="entryType" label="容器入口模式" rules={[{ required: true }]}>
              <Select
                options={[
                  { value: 'python-callable', label: 'Python 函数 (module:callable)' },
                  { value: 'cli', label: '标准输入输出 CLI 命令' },
                  { value: 'http', label: '自带 HTTP 服务' },
                ]}
              />
            </Form.Item>
            <Form.Item name="entry" label="入口声明" rules={[{ required: true, whitespace: true }]}>
              <Input placeholder="agent:solve 或 python main.py" />
            </Form.Item>
          </div>
          <div className="form-columns">
            <Form.Item
              name="upstreamUrl"
              label="受控代理上游模型地址"
              rules={[{ required: true, whitespace: true }]}
            >
              <Input placeholder="http://host.docker.internal:11434/v1" />
            </Form.Item>
            <Form.Item
              name="model"
              label="白名单模型名称"
              rules={[{ required: true, whitespace: true }]}
            >
              <Input placeholder="qwen2.5:14b" />
            </Form.Item>
          </div>
          <div className="form-columns">
            <Form.Item
              name="maxCallsPerSample"
              label="单题最大调用轮次（防死循环）"
              rules={[{ required: true }]}
            >
              <InputNumber min={1} max={100} precision={0} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item
              name="maxTokensPerSample"
              label="单题最大 Token 上限"
              rules={[{ required: true }]}
            >
              <InputNumber min={64} max={500000} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </div>
          <div className="form-columns">
            <Form.Item name="hostPort" label="宿主机回环映射端口" rules={[{ required: true }]}>
              <InputNumber min={1024} max={65535} precision={0} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="ociRuntime" label="容器隔离运行时" rules={[{ required: true }]}>
              <Select
                options={[
                  { value: 'default', label: 'Docker 默认运行时 (runc)' },
                  { value: 'runsc', label: 'gVisor 强隔离内核 (runsc)' },
                ]}
              />
            </Form.Item>
          </div>
          <div className="form-columns">
            <Form.Item name="cpus" label="CPU 核数上限" rules={[{ required: true }]}>
              <InputNumber min={0.25} max={16} step={0.5} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="memoryMb" label="内存上限（MB）" rules={[{ required: true }]}>
              <InputNumber
                min={256}
                max={16384}
                step={256}
                precision={0}
                style={{ width: '100%' }}
              />
            </Form.Item>
            <Form.Item
              name="sampleTimeoutSeconds"
              label="单题超时（秒）"
              rules={[{ required: true }]}
            >
              <InputNumber min={1} max={600} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </div>
          <Space>
            <Button type="primary" htmlType="submit" loading={planMutation.isPending}>
              校验并生成沙箱清单
            </Button>
            {sandboxPlan && (
              <Button
                onClick={() => registerPreset.mutate(sandboxPlan)}
                loading={registerPreset.isPending}
              >
                一键登记为 agent-trace 被测对象
              </Button>
            )}
          </Space>
        </Form>
        {sandboxPlan && (
          <div style={{ marginTop: 16 }}>
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={`本地联调评测引擎须显式放行沙箱回环原点：${sandboxPlan.privateOriginFlag}`}
            />
            <div style={{ marginBottom: 12 }}>
              <Space style={{ marginBottom: 4 }}>
                <strong>1. 保存为 hub-agent-sandbox.yaml</strong>
                <Button
                  size="small"
                  icon={<Copy size={13} />}
                  onClick={() => void copyText(sandboxPlan.manifestYaml, '沙箱清单 YAML')}
                >
                  复制 YAML
                </Button>
              </Space>
              <Input.TextArea
                readOnly
                rows={8}
                value={sandboxPlan.manifestYaml}
                style={{ fontFamily: 'monospace' }}
              />
            </div>
            <div>
              <Space style={{ marginBottom: 4 }}>
                <strong>2. 在本机启动隔离沙箱容器</strong>
                <Button
                  size="small"
                  icon={<Copy size={13} />}
                  onClick={() => void copyText(sandboxPlan.launchCommand, '沙箱启动命令')}
                >
                  复制启动命令
                </Button>
              </Space>
              <Input
                readOnly
                value={sandboxPlan.launchCommand}
                style={{ fontFamily: 'monospace' }}
              />
            </div>
          </div>
        )}
      </Modal>
    </>
  );
}
