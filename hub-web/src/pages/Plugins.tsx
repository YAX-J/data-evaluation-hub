import { useState } from 'react';
import { Button, Modal, Tag } from 'antd';
import { Blocks } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery } from '../context';
import {
  DataTable,
  JsonView,
  ListToolbar,
  PageHeader,
  StatusTag,
  useListState,
} from '../components/common';
import type { Plugin } from '../services/contracts';

export default function Plugins() {
  const list = useListState();
  const query = useProjectQuery(['plugins', list.page, list.query], (p, signal) =>
    api.plugins(p, list.page, list.query, signal),
  );
  const [selected, setSelected] = useState<Plugin>();
  const names = { OPERATOR: '加工算子', EVALUATOR: '评判器', ADAPTER: '服务适配器' };
  return (
    <>
      <PageHeader
        title="插件中心"
        description="查看项目可用的加工算子、评判器与服务适配器，按契约扩展业务能力。"
      />
      <div className="domain-note">
        <Blocks size={19} />
        <span>
          插件由服务端注册和治理。自定义代码与动态脚本需要在资源受限、无外网的沙箱中运行。
        </span>
      </div>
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
          emptyText="暂无注册插件，请先在控制面安装并授权插件。"
          columns={[
            {
              title: '插件名称',
              dataIndex: 'name',
              render: (name, row) => (
                <div className="entity-name">
                  <span className="entity-icon violet">
                    <Blocks size={18} />
                  </span>
                  <div>
                    <strong>{name}</strong>
                    <small>{row.description}</small>
                  </div>
                </div>
              ),
            },
            {
              title: '类型',
              dataIndex: 'kind',
              render: (kind: Plugin['kind']) => <Tag>{names[kind]}</Tag>,
            },
            { title: '版本', dataIndex: 'version', render: (value) => <code>{value}</code> },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            {
              title: '配置契约',
              render: (_, row) => (
                <Button type="link" onClick={() => setSelected(row)}>
                  查看 Schema
                </Button>
              ),
            },
          ]}
        />
      </section>
      <Modal
        open={!!selected}
        title={`${selected?.name || ''} 配置契约`}
        width={750}
        footer={null}
        onCancel={() => setSelected(undefined)}
      >
        <JsonView value={selected?.configSchema} />
      </Modal>
    </>
  );
}
