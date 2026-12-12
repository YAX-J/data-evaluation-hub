import { useState } from 'react';
import { Button, Form, Modal, Select, Tag } from 'antd';
import { SharedDatasetMarket } from './DatasetGovernance';
import { Link } from 'react-router-dom';
import { Database } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ListToolbar,
  NameFields,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { formatDate, formatNumber } from '../lib/pipeline';
import { modalityLabels, visibilityLabels } from '../lib/labels';
import { ListPage } from '../components/templates';
import { type Dataset, createDatasetSchema } from '../services/contracts';
import type { z } from 'zod';

/** 模态中文名与值为同一字典，避免表格、表单出现两套映射。 */
const modalityNames = modalityLabels;
const visibilityNames = visibilityLabels;

export default function Datasets() {
  const { projectId, can } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['datasets', list.page, list.query, list.pageSize], (p, signal) =>
    api.datasets(p, list.page, list.query, signal, list.pageSize),
  );
  const [open, setOpen] = useState(false);
  const [market, setMarket] = useState(false);
  return (
    <>
      <ListPage
        title="数据资产"
        description="统一管理多模态数据，让每一份样本都有来源、版本与边界。"
        primaryAction={
          <PermissionButton
            permission="DATASET_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            注册数据集
          </PermissionButton>
        }
        secondaryActions={<Button onClick={() => setMarket(true)}>共享市场</Button>}
        note={
          <div className="domain-note">
            <Database size={19} />
            <span>数据版本一经发布即不可变。清洗、合成与难例回流均生成新版本，并记录父血缘。</span>
            <Tag>不可变快照</Tag>
          </div>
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
        <DataTable<Dataset>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="暂无数据集，注册后可导入真实数据。"
          emptyDescription="注册后可上传 JSONL / CSV / Parquet，经复核与扫描后发布首个不可变版本。"
          emptyAction={
            can('DATASET_WRITE') ? (
              <PermissionButton
                permission="DATASET_WRITE"
                type="primary"
                icon={plusIcon}
                onClick={() => setOpen(true)}
              >
                注册数据集
              </PermissionButton>
            ) : (
              <span className="muted">需要数据写入权限，请联系项目管理员。</span>
            )
          }
          columns={[
            {
              title: '数据集名称',
              dataIndex: 'name',
              render: (name, row) => (
                <div className="entity-name">
                  <span className="entity-icon">
                    <Database size={18} />
                  </span>
                  <div>
                    <Link to={`/datasets/${encodeURIComponent(row.id)}`}>{name}</Link>
                    <small>{row.description || '暂无描述'}</small>
                  </div>
                </div>
              ),
            },
            {
              title: '模态',
              dataIndex: 'modality',
              render: (value: Dataset['modality']) => <Tag>{modalityNames[value]}</Tag>,
            },
            {
              title: '最新版本',
              dataIndex: 'latestVersion',
              render: (value) =>
                value ? <code>{value}</code> : <span className="muted">尚未导入</span>,
            },
            { title: '样本量', dataIndex: 'sampleCount', align: 'right', render: formatNumber },
            {
              title: '可见范围',
              dataIndex: 'visibility',
              render: (value: Dataset['visibility']) => visibilityNames[value],
            },
            { title: '更新时间', dataIndex: 'updatedAt', render: formatDate },
            {
              title: '操作',
              render: (_, row) => (
                <Link to={`/datasets/${encodeURIComponent(row.id)}`}>查看版本</Link>
              ),
            },
          ]}
        />
      </ListPage>
      <Modal
        open={market}
        title="共享市场"
        onCancel={() => setMarket(false)}
        width={1100}
        footer={null}
        destroyOnHidden
      >
        {market && <SharedDatasetMarket key={projectId} />}
      </Modal>
      <CreateModal<z.infer<typeof createDatasetSchema>, Dataset>
        open={open}
        onClose={() => setOpen(false)}
        title="注册数据集"
        initialValues={{ modality: 'TEXT' }}
        mutation={(values) => api.createDataset(projectId, values)}
      >
        <NameFields />
        <Form.Item name="modality" label="数据模态" rules={[{ required: true }]}>
          <Select
            options={Object.entries(modalityNames).map(([value, label]) => ({ value, label }))}
          />
        </Form.Item>
        <p className="form-hint">新数据集默认项目私有。跨项目共享需要服务端完成脱敏检查与审批。</p>
      </CreateModal>
    </>
  );
}
