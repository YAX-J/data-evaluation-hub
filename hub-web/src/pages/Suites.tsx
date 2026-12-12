import { useState } from 'react';
import { Alert, Form, Input, Tag } from 'antd';
import { Link } from 'react-router-dom';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  JsonField,
  ListToolbar,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { ListPage } from '../components/templates';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate, parseObject } from '../lib/pipeline';
import type { Suite } from '../services/contracts';

export default function Suites() {
  const { projectId, can } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['suites', list.page, list.query, list.pageSize], (p, signal) =>
    api.suites(p, list.page, list.query, signal, list.pageSize),
  );
  const [open, setOpen] = useState(false);
  return (
    <>
      <ListPage
        title="评测套件"
        description="将固定数据版本与评判器组合为不可变的评测标准。"
        primaryAction={
          <PermissionButton
            permission="EVAL_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            创建评测套件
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
        <DataTable<Suite>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="暂无评测套件，先发布 Eval/Gold 数据版本并注册评判器。"
          emptyDescription="套件一经创建不可变；需要变更时请新建套件，并保留原始评测标准。"
          emptyAction={
            can('EVAL_WRITE') ? (
              <PermissionButton
                permission="EVAL_WRITE"
                type="primary"
                icon={plusIcon}
                onClick={() => setOpen(true)}
              >
                创建评测套件
              </PermissionButton>
            ) : (
              <span className="muted">需要评测写入权限，请联系项目管理员。</span>
            )
          }
          columns={[
            {
              title: '套件名称',
              dataIndex: 'name',
              render: (name, row) => (
                <Link to={`/suites/${encodeURIComponent(row.id)}`}>{name}</Link>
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
      </ListPage>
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
    </>
  );
}
