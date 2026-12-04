import { useEffect, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Form,
  Input,
  InputNumber,
  Modal,
  Radio,
  Select,
  Space,
  Switch,
  Tag,
} from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { z } from 'zod';
import { api } from '../services/api';
import { pluginCatalogSchema, schemaValidationSchema, type Plugin } from '../services/contracts';
import { errorMessage, useProjectQuery, useWorkspace } from '../context';
import {
  DataTable,
  ErrorPanel,
  JsonView,
  ListToolbar,
  PageHeader,
  QueryState,
  StatusTag,
  useListState,
} from '../components/common';

/** 从实际执行目录登记项目插件版本。 */
export default function Plugins() {
  const { projectId, ready, can } = useWorkspace();
  const client = useQueryClient();
  const { message } = App.useApp();
  const list = useListState();
  const query = useProjectQuery(['plugins', list.page, list.query], (p, s) =>
    api.plugins(p, list.page, list.query, s),
  );
  const catalog = useProjectQuery(['plugin-catalog'], api.pluginCatalog);
  const [install, setInstall] = useState(false);
  const [selected, setSelected] = useState<Plugin>();
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    setInstall(false);
    setSelected(undefined);
  }, [projectId]);
  async function register(entry: z.infer<typeof pluginCatalogSchema>[number]) {
    const project = projectId;
    setBusy(true);
    try {
      await api.registerPlugin(project, {
        executionService: entry.executionService,
        kind: entry.descriptor.kind,
        pluginId: entry.descriptor.pluginId,
        version: entry.descriptor.version,
        fingerprint: entry.fingerprint,
      });
      void client.invalidateQueries({ queryKey: ['project', project] });
      void message.success('项目插件已登记');
    } catch (e) {
      void message.error(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }
  async function status(row: Plugin) {
    const project = projectId;
    setBusy(true);
    try {
      await api.pluginStatus(project, row.id, {
        status: row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE',
        expectedRevision: row.revision,
      });
      void client.invalidateQueries({ queryKey: ['project', project] });
    } catch (e) {
      void message.error(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <PageHeader
        title="插件中心"
        description="从真实执行服务目录登记固定版本，查看配置契约并校验参数。"
        action={
          <Button
            type="primary"
            disabled={!ready || !can('PLUGIN_MANAGE')}
            onClick={() => setInstall(true)}
          >
            登记插件
          </Button>
        }
      />
      <section className="panel table-panel">
        <ListToolbar
          search={list.query}
          onSearch={list.setQuery}
          onRefresh={query.refetch}
          refreshing={query.isFetching}
        />
        <DataTable<Plugin>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText="尚未为项目登记插件。"
          columns={[
            {
              title: '插件',
              dataIndex: 'name',
              render: (name, row) => (
                <div className="entity-name">
                  <div>
                    <strong>{name}</strong>
                    <small>{row.description}</small>
                  </div>
                </div>
              ),
            },
            { title: '执行服务', dataIndex: 'executionService' },
            { title: '类型', dataIndex: 'kind', render: (value) => <Tag>{value}</Tag> },
            { title: '版本', dataIndex: 'version' },
            { title: '修订', dataIndex: 'revision' },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            {
              title: '操作',
              render: (_, row) => (
                <Space>
                  <Button type="link" onClick={() => setSelected(row)}>
                    配置契约与校验
                  </Button>
                  <Button
                    type="link"
                    disabled={!can('PLUGIN_MANAGE') || busy}
                    onClick={() => void status(row)}
                  >
                    {row.status === 'ACTIVE' ? '停用' : '启用'}
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </section>
      <Modal
        open={install}
        title="登记执行服务插件"
        width={800}
        footer={null}
        onCancel={() => setInstall(false)}
        destroyOnHidden
      >
        <Button onClick={() => void catalog.refetch()} loading={catalog.isFetching}>
          刷新目录
        </Button>
        <QueryState
          query={catalog}
          empty={catalog.data?.length === 0}
          emptyText="执行服务没有部署可注册的插件。"
        >
          {(entries) => (
            <Space direction="vertical" style={{ width: '100%' }}>
              {entries.map((entry) => (
                <div className="panel" key={entry.executionService + entry.fingerprint}>
                  <strong>{entry.descriptor.name}</strong> <Tag>{entry.descriptor.version}</Tag>
                  <Tag>{entry.executionService}</Tag>
                  <p>{entry.descriptor.description}</p>
                  <Button
                    loading={busy}
                    disabled={
                      !can('PLUGIN_MANAGE') ||
                      query.data?.items.some(
                        (row) =>
                          row.fingerprint === entry.fingerprint &&
                          row.executionService === entry.executionService,
                      )
                    }
                    onClick={() => void register(entry)}
                  >
                    登记到当前项目
                  </Button>
                </div>
              ))}
            </Space>
          )}
        </QueryState>
      </Modal>
      {selected && (
        <PluginConfiguration
          key={projectId + selected.id}
          projectId={projectId}
          plugin={selected}
          onClose={() => setSelected(undefined)}
        />
      )}
    </>
  );
}

/** 常用字段按 Schema 生成表单，复杂结构使用 JSON，最终由服务端校验。 */
function PluginConfiguration({
  projectId,
  plugin,
  onClose,
}: {
  projectId: string;
  plugin: Plugin;
  onClose: () => void;
}) {
  const [form] = Form.useForm();
  const [mode, setMode] = useState('form');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<z.infer<typeof schemaValidationSchema>>();
  const [error, setError] = useState<unknown>();
  const properties = plugin.configSchema.properties as
    Record<string, Record<string, unknown>> | undefined;
  const required = (plugin.configSchema.required || []) as string[];
  const simple =
    !!properties &&
    Object.values(properties).every(
      (p) =>
        !!p &&
        typeof p === 'object' &&
        !Array.isArray(p) &&
        ['string', 'number', 'integer', 'boolean'].includes(String(p.type)) &&
        (!p.enum || (Array.isArray(p.enum) && p.enum.every((v) => typeof v === 'string'))),
    ) &&
    !['oneOf', 'anyOf', 'allOf', 'if', 'dependentSchemas', 'patternProperties'].some(
      (key) => key in plugin.configSchema,
    );
  async function validate(values: Record<string, unknown>) {
    setBusy(true);
    setError(undefined);
    setResult(undefined);
    try {
      const params =
        simple && mode === 'form'
          ? Object.fromEntries(
              Object.entries((values.parameters || {}) as Record<string, unknown>).filter(
                ([, v]) => v !== undefined,
              ),
            )
          : JSON.parse(String(values.jsonText || '{}'));
      if (!params || Array.isArray(params) || typeof params !== 'object') {
        throw new Error('配置必须为 JSON 对象');
      }
      setResult(await api.validatePlugin(projectId, plugin.id, params));
    } catch (e) {
      setError(e instanceof SyntaxError ? new Error('JSON 格式不正确，请检查配置。') : e);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Modal
      open
      title={plugin.name + ' 配置契约'}
      width={800}
      onCancel={onClose}
      footer={null}
      destroyOnHidden
    >
      <JsonView value={plugin.configSchema} />
      {simple && (
        <Radio.Group
          value={mode}
          onChange={(e) => {
            setMode(e.target.value);
            setResult(undefined);
          }}
          options={[
            { value: 'form', label: '字段表单' },
            { value: 'json', label: 'JSON' },
          ]}
        />
      )}
      <Form
        form={form}
        layout="vertical"
        onFinish={(v) => void validate(v)}
        initialValues={{ jsonText: '{}' }}
        disabled={busy}
        preserve={false}
      >
        {simple && mode === 'form' ? (
          Object.entries(properties!).map(([name, p]) => {
            const renderParameterInput = () => {
              if (Array.isArray(p.enum)) {
                return (
                  <Select
                    allowClear
                    options={p.enum.map((value) => ({
                      value: String(value),
                      label: String(value),
                    }))}
                  />
                );
              } else if (p.type === 'boolean') {
                return <Switch />;
              } else if (p.type === 'number' || p.type === 'integer') {
                return (
                  <InputNumber
                    style={{ width: '100%' }}
                    min={typeof p.minimum === 'number' ? p.minimum : undefined}
                    max={typeof p.maximum === 'number' ? p.maximum : undefined}
                    precision={p.type === 'integer' ? 0 : undefined}
                  />
                );
              } else {
                return (
                  <Input maxLength={typeof p.maxLength === 'number' ? p.maxLength : undefined} />
                );
              }
            };

            return (
              <Form.Item
                key={name}
                name={['parameters', name]}
                label={name}
                initialValue={p.type === 'boolean' ? false : undefined}
                valuePropName={p.type === 'boolean' ? 'checked' : 'value'}
                rules={[{ required: required.includes(name), message: '请填写必填字段' }]}
              >
                {renderParameterInput()}
              </Form.Item>
            );
          })
        ) : (
          <Form.Item name="jsonText" label="JSON 配置" rules={[{ required: true }]}>
            <Input.TextArea rows={8} maxLength={65536} />
          </Form.Item>
        )}
        <Button
          htmlType="submit"
          type="primary"
          loading={busy}
          disabled={plugin.status !== 'ACTIVE'}
        >
          校验配置
        </Button>
      </Form>
      {error !== undefined && <ErrorPanel error={error} />}
      {result && (
        <Alert
          showIcon
          type={result.valid ? 'success' : 'error'}
          message={result.valid ? '配置符合契约' : '配置未通过校验'}
          description={
            !result.valid && result.violations.map((v) => v.path + '：' + v.keyword).join('；')
          }
        />
      )}
    </Modal>
  );
}
