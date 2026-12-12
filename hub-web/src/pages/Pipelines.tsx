import { useNavigate, Link } from 'react-router-dom';
import { Workflow } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  DataTable,
  ListToolbar,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { ListPage } from '../components/templates';
import { formatDate } from '../lib/pipeline';
import type { Pipeline } from '../services/contracts';

export default function Pipelines() {
  const { can } = useWorkspace();
  const list = useListState();
  const navigate = useNavigate();
  const query = useProjectQuery(['pipelines', list.page, list.query, list.pageSize], (p, signal) =>
    api.pipelines(p, list.page, list.query, signal, list.pageSize),
  );
  return (
    <>
      <ListPage
        title="加工流水线"
        description="编排清洗、脱敏与合成算子，将原始数据转化为可信资产。"
        primaryAction={
          <PermissionButton
            permission="PIPELINE_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => void navigate('/pipelines/new')}
          >
            新建流水线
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
        <DataTable<Pipeline>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          emptyText="还没有流水线，可从已注册的算子开始编排。"
          emptyDescription="编排算子并保存后即可运行，执行记录会保留每次输入输出与失败原因。"
          emptyAction={
            can('PIPELINE_WRITE') ? (
              <PermissionButton
                permission="PIPELINE_WRITE"
                type="primary"
                icon={plusIcon}
                onClick={() => void navigate('/pipelines/new')}
              >
                新建流水线
              </PermissionButton>
            ) : (
              <span className="muted">需要流水线写入权限，请联系项目管理员。</span>
            )
          }
          columns={[
            {
              title: '流水线名称',
              dataIndex: 'name',
              render: (name, row) => (
                <div className="entity-name">
                  <span className="entity-icon violet">
                    <Workflow size={18} />
                  </span>
                  <div>
                    <Link to={`/pipelines/${encodeURIComponent(row.id)}`}>{name}</Link>
                    <small>{row.description || '暂无描述'}</small>
                  </div>
                </div>
              ),
            },
            { title: '算子节点', render: (_, row) => row.nodes.length },
            { title: '连接数', render: (_, row) => row.edges.length },
            { title: '更新时间', dataIndex: 'updatedAt', render: formatDate },
            {
              title: '操作',
              render: (_, row) => (
                <Link to={`/pipelines/${encodeURIComponent(row.id)}`}>打开画布</Link>
              ),
            },
          ]}
        />
      </ListPage>
    </>
  );
}
