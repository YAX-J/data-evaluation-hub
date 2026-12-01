import { useState } from 'react';
import { Alert, Button, Form, Input, Modal, Tag } from 'antd';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  JsonField,
  JsonView,
  ListToolbar,
  PageHeader,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, parseObject } from '../lib/pipeline';
import type { Suite } from '../services/contracts';

export default function Suites() {
  const { projectId } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['suites', list.page, list.query], (p, signal) =>
    api.suites(p, list.page, list.query, signal),
  );
  const [open, setOpen] = useState(false);
  const [detail, setDetail] = useState<Suite>();
  return (
    <>
      <PageHeader
        title="评测套件"
        description="将固定数据版本与评判器组合为不可变的评测标准。"
        action={
          <PermissionButton
            permission="EVAL_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            创建评测套件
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
        <DataTable<Suite>
          query={query}
          page={list.page}
          setPage={list.setPage}
          emptyText="暂无评测套件，先发布 Eval/Gold 数据版本并注册评判器。"
          columns={[
            {
              title: '套件名称',
              dataIndex: 'name',
              render: (name, row) => (
                <Button type="link" onClick={() => setDetail(row)}>
                  {name}
                </Button>
              ),
            },
            {
              title: '数据版本 ID',
              dataIndex: 'datasetVersionId',
              render: (value) => <code>{value}</code>,
            },
            {
              title: '评判器',
              dataIndex: 'evaluatorIds',
              render: (ids) => ids.map((id: string) => <Tag key={id}>{id}</Tag>),
            },
            { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
            { title: '状态', render: () => <Tag color="blue">不可变</Tag> },
          ]}
        />
      </section>
      <CreateModal<
        {
          name: string;
          datasetId: string;
          datasetVersionId: string;
          evaluatorIds: string[];
          config: string;
        },
        Suite
      >
        open={open}
        onClose={() => setOpen(false)}
        title="创建评测套件"
        mutation={(values) =>
          api.createSuite(projectId, { ...values, config: parseObject(values.config) })
        }
      >
        {(form) => (
          <>
            <Form.Item name="name" label="套件名称" rules={[{ required: true, whitespace: true }]}>
              <Input />
            </Form.Item>
            <Form.Item name="datasetId" label="数据集" rules={[{ required: true }]}>
              <ResourceSelect
                kind="datasets"
                onChange={() => form.setFieldValue('datasetVersionId', undefined)}
              />
            </Form.Item>
            <Form.Item noStyle shouldUpdate={(prev, next) => prev.datasetId !== next.datasetId}>
              {({ getFieldValue }) => (
                <Form.Item
                  name="datasetVersionId"
                  label="已发布的评测数据版本"
                  rules={[{ required: true }]}
                  extra="仅可选择含 Eval 或 Gold 分区的已发布版本。"
                >
                  <ResourceSelect
                    key={getFieldValue('datasetId')}
                    kind="versions"
                    datasetId={getFieldValue('datasetId')}
                    evalOnly
                  />
                </Form.Item>
              )}
            </Form.Item>
            <Form.Item name="evaluatorIds" label="评判器" rules={[{ required: true }]}>
              <ResourceSelect kind="plugins" pluginKind="EVALUATOR" mode="multiple" />
            </Form.Item>
            <JsonField label="评判器参数与裁判配置" />
            <Alert
              type="info"
              message="套件创建后不可修改。调整数据版本、评判器或裁判配置时请创建新套件。"
              showIcon
            />
          </>
        )}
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
