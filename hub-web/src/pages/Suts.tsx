import { useState } from 'react';
import { App, Button, Form, Input, Modal, Tag } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { Bot, PlugZap } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import {
  CreateModal,
  DataTable,
  JsonField,
  JsonView,
  ListToolbar,
  PageHeader,
  PermissionButton,
  StatusTag,
  plusIcon,
  useListState,
} from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, parseObject } from '../lib/pipeline';
import type { Sut } from '../services/contracts';

export default function Suts() {
  const { projectId, can } = useWorkspace();
  const { message } = App.useApp();
  const list = useListState();
  const query = useProjectQuery(['suts', list.page, list.query], (p, signal) =>
    api.suts(p, list.page, list.query, signal),
  );
  const [open, setOpen] = useState(false);
  const [detail, setDetail] = useState<Sut>();
  const test = useMutation({
    mutationFn: (id: string) => api.testSut(projectId, id),
    onSuccess: (result) =>
      void (result.reachable
        ? message.success(`${result.message}（${result.latencyMs} ms）`)
        : message.error(result.message)),
    onError: (error) => void message.error(errorMessage(error)),
  });
  return (
    <>
      <PageHeader
        title="被测对象"
        description="通过适配器接入模型、RAG、Agent 与业务服务，统一管理可复现的服务版本。"
        action={
          <PermissionButton
            permission="SUT_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            注册被测对象
          </PermissionButton>
        }
      />
      <section className="panel table-panel">
        <ListToolbar
          search={list.query}
          onSearch={list.setQuery}
          onRefresh={query.refetch}
          refreshing={query.isFetching}
        />
        <DataTable<Sut>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText="暂无被测对象，先注册适配器与服务版本。"
          columns={[
            {
              title: '被测对象',
              dataIndex: 'name',
              render: (value, row) => (
                <div className="entity-name">
                  <span className="entity-icon">
                    <Bot size={19} />
                  </span>
                  <Button type="link" onClick={() => setDetail(row)}>
                    {value}
                  </Button>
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
      </section>
      <CreateModal<
        {
          name: string;
          version: string;
          adapterId: string;
          endpoint: string;
          credentialRef: string;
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
            { type: 'url' },
            { pattern: /^https?:\/\//, message: '使用 HTTP 或 HTTPS 地址' },
          ]}
        >
          <Input placeholder="https://" />
        </Form.Item>
        <Form.Item
          name="credentialRef"
          label="凭证引用"
          rules={[{ required: true, whitespace: true }]}
          extra="填写服务端凭证管理中的引用名称，切勿填入 API Key。"
        >
          <Input autoComplete="off" />
        </Form.Item>
        <JsonField />
      </CreateModal>
      <Modal
        open={!!detail}
        title={detail?.name}
        onCancel={() => setDetail(undefined)}
        footer={null}
      >
        {detail && <JsonView value={detail} />}
      </Modal>
    </>
  );
}
