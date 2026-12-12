import { useEffect, useState } from 'react';
import { Alert, App, Button, Form, Modal, Space, Tag } from 'antd';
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
  QueryState,
  StatusTag,
  useListState,
} from '../components/common';
import { useDangerAction } from '../components/DangerAction';
import { ListPage } from '../components/templates';
import {
  PluginConfigFields,
  PluginConfigModeSwitch,
  pluginConfigInitialValues,
  readPluginConfig,
  type PluginConfigMode,
} from '../components/PluginConfigForm';

/** 从实际执行目录登记项目插件版本。 */
export default function Plugins() {
  const { projectId, ready, can } = useWorkspace();
  const client = useQueryClient();
  const { message } = App.useApp();
  const list = useListState();
  const query = useProjectQuery(['plugins', list.page, list.query, list.pageSize], (p, s) =>
    api.plugins(p, list.page, list.query, s, list.pageSize),
  );
  const catalog = useProjectQuery(['plugin-catalog'], api.pluginCatalog);
  const [install, setInstall] = useState(false);
  const [selected, setSelected] = useState<Plugin>();
  const [busy, setBusy] = useState(false);
  /** 插件启停的行级 loading，避免整页按钮同时变灰。 */
  const [pendingStatusId, setPendingStatusId] = useState<string>();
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
    // 行级 loading：只锁当前插件行，其他行保持可操作。
    setPendingStatusId(row.id);
    try {
      await api.pluginStatus(project, row.id, {
        status: row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE',
        expectedRevision: row.revision,
      });
      void client.invalidateQueries({ queryKey: ['project', project] });
      void message.success(row.status === 'ACTIVE' ? '插件已停用' : '插件已启用');
    } finally {
      setPendingStatusId(undefined);
    }
  }
  const danger = useDangerAction();
  return (
    <>
      <ListPage
        title="插件中心"
        description="从真实执行服务目录登记固定版本，查看配置契约并校验参数。"
        primaryAction={
          <Button
            type="primary"
            disabled={!ready || !can('PLUGIN_MANAGE')}
            onClick={() => setInstall(true)}
          >
            登记插件
          </Button>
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
        <DataTable<Plugin>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="尚未为项目登记插件。"
          emptyDescription="插件由执行服务部署后出现在服务目录中；登记前确认适配器类型与版本。"
          emptyAction={
            <Button onClick={() => void catalog.refetch()} loading={catalog.isFetching}>
              查看可注册插件
            </Button>
          }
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
                    disabled={!can('PLUGIN_MANAGE') || pendingStatusId === row.id}
                    loading={pendingStatusId === row.id}
                    onClick={() =>
                      danger({
                        title:
                          row.status === 'ACTIVE'
                            ? `停用插件「${row.name}」？`
                            : `启用插件「${row.name}」？`,
                        impact:
                          row.status === 'ACTIVE'
                            ? '停用后，引用该插件版本的流水线将无法继续执行；正在运行的任务不中断，但新任务不能再选用此版本。'
                            : '启用后，新发起的流水线或评测可以选用该插件；已有任务不受影响。',
                        okText: row.status === 'ACTIVE' ? '停用插件' : '启用插件',
                        onConfirm: () => status(row),
                      })
                    }
                  >
                    {row.status === 'ACTIVE' ? '停用' : '启用'}
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </ListPage>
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
  const [mode, setMode] = useState<PluginConfigMode>('form');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<z.infer<typeof schemaValidationSchema>>();
  const [error, setError] = useState<unknown>();
  async function validate(values: Record<string, unknown>) {
    setBusy(true);
    setError(undefined);
    setResult(undefined);
    try {
      const params = readPluginConfig(values, plugin.configSchema, mode);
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
      <Form
        form={form}
        layout="vertical"
        onFinish={(values) => void validate(values as Record<string, unknown>)}
        initialValues={pluginConfigInitialValues({})}
        disabled={busy}
        preserve={false}
      >
        <PluginConfigModeSwitch
          form={form}
          schema={plugin.configSchema}
          mode={mode}
          onChange={(value) => {
            setMode(value);
            setResult(undefined);
          }}
        />
        <PluginConfigFields schema={plugin.configSchema} mode={mode} />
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
