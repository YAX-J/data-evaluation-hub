import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Form, Input, Modal, Select, Space, Typography } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { z } from 'zod';
import { api } from '../services/api';
import { credentialSchema, credentialWriteSchema } from '../services/contracts';
import { useProjectQuery, useWorkspace } from '../context';
import {
  DataTable,
  ErrorPanel,
  ListToolbar,
  PermissionButton,
  StatusTag,
  plusIcon,
  useListState,
} from '../components/common';
import { useDangerAction } from '../components/DangerAction';
import { ListPage } from '../components/templates';

type Credential = z.infer<typeof credentialSchema>;

type Write = z.infer<typeof credentialWriteSchema>;

/** 只写秘密不进入查询缓存、URL 或持久化存储。 */
export default function Credentials() {
  const { projectId, can, ready } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['credentials', list.page, list.query, list.pageSize], (p, s) =>
    api.credentials(p, list.page, list.query, s, list.pageSize),
  );
  const vault = useProjectQuery(['vault-status'], api.vaultStatus);
  const client = useQueryClient();
  const { message } = App.useApp();
  const [open, setOpen] = useState(false);
  const [selected, setSelected] = useState<Credential>();
  const [busy, setBusy] = useState(false);
  /** 行级操作键（`id:kind`），用于只锁当前行并显示 loading。 */
  const [pendingRow, setPendingRow] = useState<string>();
  const [error, setError] = useState<unknown>();
  const [form] = Form.useForm<Write>();
  const current = useRef(projectId);
  current.current = projectId;
  useEffect(() => {
    setOpen(false);
    setSelected(undefined);
    setError(undefined);
    form.resetFields();
  }, [projectId, form]);
  useEffect(() => {
    if (!open) {
      return;
    }
    // 弹窗销毁表单后重新挂载，必须在挂载完成后恢复安全元数据；秘密始终留空。
    form.resetFields();
    form.setFieldsValue({
      name: selected?.name || '',
      description: selected?.description || '',
      kind: selected?.kind || 'API_KEY',
    });
  }, [open, selected, form]);
  function close() {
    form.resetFields();
    setOpen(false);
    setSelected(undefined);
    setError(undefined);
  }
  function edit(row?: Credential) {
    setSelected(row);
    setError(undefined);
    setOpen(true);
  }
  async function save(values: Write) {
    const project = projectId;
    const row = selected;
    setBusy(true);
    setError(undefined);
    try {
      const body = { ...values, expectedRevision: row?.revision || 0 };
      // 已捕获本次提交值，立即清空秘密；失败后也需要重新输入。
      form.setFieldValue('secret', '');
      if (row) {
        await api.replaceCredential(project, row.id, body);
      } else {
        await api.createCredential(project, body);
      }
      void client.invalidateQueries({ queryKey: ['project', project] });
      if (current.current === project) {
        close();
        void message.success('凭证已保存，秘密值不会再次显示');
      }
    } catch (e) {
      if (current.current === project) {
        setError(e);
      }
    } finally {
      values.secret = '';
      setBusy(false);
    }
  }
  async function action(row: Credential, kind: 'status' | 'rewrap') {
    const project = projectId;
    // 行级 loading：只锁当前行，其他凭证仍可操作。
    setPendingRow(`${row.id}:${kind}`);
    try {
      if (kind === 'status') {
        await api.credentialStatus(project, row.id, {
          status: row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE',
          expectedRevision: row.revision,
        });
      } else {
        await api.rewrapCredential(project, row.id, row.revision);
      }
      void client.invalidateQueries({ queryKey: ['project', project] });
      void message.success(kind === 'rewrap' ? '已使用活动主密钥重包' : '状态已更新');
    } finally {
      setPendingRow(undefined);
    }
  }
  const danger = useDangerAction();
  return (
    <>
      <ListPage
        title="凭证托管"
        description="秘密值仅在创建或替换时输入；任务使用稳定引用，列表只展示固定掩码。"
        primaryAction={
          <Button
            type="primary"
            disabled={!ready || !can('CREDENTIAL_MANAGE') || !vault.data?.available || busy}
            onClick={() => edit()}
          >
            新建凭证
          </Button>
        }
        note={
          <>
            {vault.isError && <ErrorPanel error={vault.error} retry={vault.refetch} />}
            {vault.data && !vault.data.available && (
              <Alert
                showIcon
                type="info"
                message="凭证托管尚未启用"
                description="请由维护者在部署环境配置主密钥并启用托管后，再创建或替换凭证。"
              />
            )}
          </>
        }
        toolbar={
          <ListToolbar
            search={list.query}
            onSearch={list.setQuery}
            onRefresh={() => {
              void query.refetch();
              void vault.refetch();
            }}
            refreshing={query.isFetching}
          />
        }
      >
        <DataTable<Credential>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="项目还没有托管凭证。"
          emptyDescription="凭证只用于服务端调用外部模型；控制台只显示固定掩码与稳定引用。"
          emptyAction={
            can('CREDENTIAL_MANAGE') && vault.data?.available ? (
              <PermissionButton
                permission="CREDENTIAL_MANAGE"
                type="primary"
                icon={plusIcon}
                onClick={() => setOpen(true)}
              >
                托管新凭证
              </PermissionButton>
            ) : (
              <span className="muted">
                {vault.data?.available
                  ? '需要凭证管理权限，请联系项目管理员。'
                  : '凭证托管未启用，请联系维护者配置部署主密钥。'}
              </span>
            )
          }
          columns={[
            {
              title: '名称',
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
            {
              title: '引用',
              dataIndex: 'id',
              render: (id) => (
                <Typography.Text code copyable>
                  {id}
                </Typography.Text>
              ),
            },
            { title: '类型', dataIndex: 'kind' },
            { title: '秘密值', dataIndex: 'mask', render: (value) => <code>{value}</code> },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            { title: '修订', dataIndex: 'revision' },
            {
              title: '操作',
              render: (_, row) => (
                <Space>
                  <Button
                    type="link"
                    disabled={!can('CREDENTIAL_MANAGE') || !vault.data?.available || busy}
                    onClick={() => edit(row)}
                  >
                    替换
                  </Button>
                  <Button
                    type="link"
                    disabled={!can('CREDENTIAL_MANAGE') || !!pendingRow}
                    loading={pendingRow === `${row.id}:status`}
                    onClick={() =>
                      danger({
                        title:
                          row.status === 'ACTIVE'
                            ? `停用凭证「${row.name}」？`
                            : `启用凭证「${row.name}」？`,
                        impact:
                          row.status === 'ACTIVE'
                            ? '停用后，引用该凭证的被测对象在调用外部服务时会被拒绝，直到重新启用。'
                            : '启用后，引用该凭证的被测对象可以恢复调用外部服务；请确认对应秘密仍然有效。',
                        okText: row.status === 'ACTIVE' ? '停用凭证' : '启用凭证',
                        onConfirm: () => action(row, 'status'),
                      })
                    }
                  >
                    {row.status === 'ACTIVE' ? '停用' : '启用'}
                  </Button>
                  <Button
                    type="link"
                    disabled={!can('CREDENTIAL_MANAGE') || !vault.data?.available}
                    loading={pendingRow === `${row.id}:rewrap`}
                    onClick={() =>
                      danger({
                        title: `重包凭证「${row.name}」？`,
                        impact:
                          '将使用当前活动主密钥重新加密秘密值，引用关系与修订号保持不变；请确认部署主密钥已就绪，否则后续解密会失败。',
                        okText: '重包凭证',
                        onConfirm: () => action(row, 'rewrap'),
                      })
                    }
                  >
                    重包
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </ListPage>
      <Modal
        open={open}
        title={selected ? '替换凭证秘密' : '新建托管凭证'}
        okText="保存"
        cancelText="取消"
        confirmLoading={busy}
        closable={!busy}
        maskClosable={!busy}
        onOk={() => form.submit()}
        onCancel={() => {
          if (!busy) {
            close();
          }
        }}
        destroyOnHidden
      >
        <Form
          form={form}
          initialValues={{
            name: selected?.name || '',
            description: selected?.description || '',
            kind: selected?.kind || 'API_KEY',
          }}
          layout="vertical"
          onFinish={(values) => void save(values)}
          disabled={busy}
          preserve={false}
        >
          {error !== undefined && <ErrorPanel error={error} />}
          <Form.Item
            name="name"
            label="名称"
            rules={[{ required: true, whitespace: true, max: 100 }]}
          >
            <Input maxLength={100} />
          </Form.Item>
          <Form.Item name="description" label="说明" rules={[{ max: 1000 }]}>
            <Input.TextArea maxLength={1000} />
          </Form.Item>
          <Form.Item name="kind" label="类型" rules={[{ required: true }]}>
            <Select
              options={['API_KEY', 'BEARER_TOKEN', 'SECRET'].map((value) => ({
                value,
                label: value,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="secret"
            label={selected ? '新的秘密值' : '秘密值'}
            extra="只写入一次，不显示原值。"
            rules={[{ required: true, whitespace: true, max: 8192 }]}
          >
            <Input.Password autoComplete="new-password" maxLength={8192} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
