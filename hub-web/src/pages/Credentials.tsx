import { useEffect, useRef, useState } from 'react';
import { Alert, App, Button, Form, Input, Modal, Select, Space, Typography } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { z } from 'zod';
import { api } from '../services/api';
import { credentialSchema, credentialWriteSchema } from '../services/contracts';
import { errorMessage, useProjectQuery, useWorkspace } from '../context';
import {
  DataTable,
  ErrorPanel,
  ListToolbar,
  PageHeader,
  StatusTag,
  useListState,
} from '../components/common';

type Credential = z.infer<typeof credentialSchema>;

type Write = z.infer<typeof credentialWriteSchema>;

/** 只写秘密不进入查询缓存、URL 或持久化存储。 */
export default function Credentials() {
  const { projectId, can, ready } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['credentials', list.page, list.query], (p, s) =>
    api.credentials(p, list.page, list.query, s),
  );
  const vault = useProjectQuery(['vault-status'], api.vaultStatus);
  const client = useQueryClient();
  const { message } = App.useApp();
  const [open, setOpen] = useState(false);
  const [selected, setSelected] = useState<Credential>();
  const [busy, setBusy] = useState(false);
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
    setBusy(true);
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
    } catch (e) {
      void message.error(errorMessage(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <PageHeader
        title="凭证托管"
        description="秘密值仅在创建或替换时输入；任务使用稳定引用，列表只展示固定掩码。"
        action={
          <Button
            type="primary"
            disabled={!ready || !can('CREDENTIAL_MANAGE') || !vault.data?.available || busy}
            onClick={() => edit()}
          >
            新建凭证
          </Button>
        }
      />
      {vault.isError && <ErrorPanel error={vault.error} retry={vault.refetch} />}
      {vault.data && !vault.data.available && (
        <Alert
          showIcon
          type="info"
          message="凭证托管尚未启用"
          description="请由维护者在部署环境配置主密钥并启用托管后，再创建或替换凭证。"
        />
      )}
      <section className="panel table-panel">
        <ListToolbar
          search={list.query}
          onSearch={list.setQuery}
          onRefresh={() => {
            void query.refetch();
            void vault.refetch();
          }}
          refreshing={query.isFetching}
        />
        <DataTable<Credential>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText="项目还没有托管凭证。"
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
                    disabled={!can('CREDENTIAL_MANAGE') || busy}
                    onClick={() => void action(row, 'status')}
                  >
                    {row.status === 'ACTIVE' ? '停用' : '启用'}
                  </Button>
                  <Button
                    type="link"
                    disabled={!can('CREDENTIAL_MANAGE') || !vault.data?.available || busy}
                    onClick={() => void action(row, 'rewrap')}
                  >
                    重包
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </section>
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
