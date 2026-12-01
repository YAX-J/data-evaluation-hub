import { useState } from 'react';
import { Alert, Button, Descriptions, Form, Input, Select, Tag } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { Activity, Server } from 'lucide-react';
import { api } from '../services/api';
import { API_BASE } from '../services/http';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ErrorPanel,
  PageHeader,
  PermissionButton,
  plusIcon,
} from '../components/common';

export default function Settings() {
  const { project, projectId, authenticated } = useWorkspace();
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState(false);
  const health = useQuery({
    queryKey: ['health'],
    queryFn: ({ signal }) => api.health(signal),
    retry: false,
    enabled: authenticated,
  });
  const members = useProjectQuery(['members', page], (p, signal) => api.members(p, page, signal));
  return (
    <>
      <PageHeader title="空间设置" description="查看连接状态、项目边界与成员权限。" />
      <section className="panel">
        <div className="section-heading">
          <h2>
            <Server size={18} /> 控制面连接
          </h2>
          <Button onClick={() => void health.refetch()} loading={health.isFetching}>
            检查连接
          </Button>
        </div>
        <Descriptions
          column={{ xs: 1, sm: 2 }}
          items={[
            { key: 'api', label: 'API 地址', children: <code>{API_BASE}</code> },
            { key: 'version', label: '控制面版本', children: health.data?.version || '未获取' },
            { key: 'auth', label: '认证方式', children: '同源会话 Cookie / CSRF 校验' },
            {
              key: 'status',
              label: '服务状态',
              children: health.data ? (
                <Tag color={health.data.status === 'UP' ? 'green' : 'red'}>
                  {health.data.status}
                </Tag>
              ) : (
                '未连接'
              ),
            },
          ]}
        />
        {health.isError && <ErrorPanel error={health.error} retry={health.refetch} />}
        {health.data && (
          <div className="health-grid">
            {health.data.components.map((item) => (
              <div key={item.name}>
                <Activity size={17} />
                <strong>{item.name}</strong>
                <Tag
                  color={
                    item.status === 'UP' ? 'green' : item.status === 'DOWN' ? 'red' : 'default'
                  }
                >
                  {item.status}
                </Tag>
                {item.detail && <small>{item.detail}</small>}
              </div>
            ))}
          </div>
        )}
        <Alert
          type="info"
          showIcon
          message="连接配置"
          description="开发环境在 hub-web/.env.local 设置 HUB_API_PROXY_TARGET，启动后通过 /api 代理请求。生产环境由网关将 /api 转发到控制面，应用与 API 使用同源会话。"
        />
      </section>
      <section className="panel">
        <div className="section-heading">
          <h2>当前项目</h2>
          <Tag>项目隔离</Tag>
        </div>
        <Descriptions
          column={{ xs: 1, sm: 2 }}
          items={[
            { key: 'name', label: '项目名称', children: project?.name || '尚未选择' },
            { key: 'id', label: '项目 ID', children: projectId || '—' },
            { key: 'role', label: '当前角色', children: project?.role || '—' },
            { key: 'description', label: '项目描述', children: project?.description || '—' },
          ]}
        />
        <p className="form-hint">
          权限与项目归属由控制面在每次请求时校验。界面的操作可用性遵循服务端返回的权限。
        </p>
      </section>
      <section className="panel">
        <div className="section-heading">
          <h2>项目成员</h2>
          <PermissionButton
            permission="PROJECT_MANAGE"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            添加成员
          </PermissionButton>
        </div>
        <DataTable
          query={members}
          page={page}
          setPage={setPage}
          columns={[
            { title: '姓名', dataIndex: 'name' },
            { title: '邮箱', dataIndex: 'email' },
            { title: '角色', dataIndex: 'role', render: (value) => <Tag>{value}</Tag> },
          ]}
        />
      </section>
      <CreateModal<{ email: string; role: string }, Awaited<ReturnType<typeof api.invite>>>
        open={open}
        onClose={() => setOpen(false)}
        title="添加项目成员"
        initialValues={{ role: 'VIEWER' }}
        mutation={(values) => api.invite(projectId, values.email, values.role)}
      >
        <Form.Item
          name="email"
          label="组织成员邮箱"
          rules={[{ required: true }, { type: 'email' }]}
        >
          <Input autoComplete="email" />
        </Form.Item>
        <Form.Item name="role" label="项目角色" rules={[{ required: true }]}>
          <Select
            options={[
              { value: 'ADMIN', label: '管理员' },
              { value: 'EDITOR', label: '编辑者' },
              { value: 'VIEWER', label: '只读成员' },
            ]}
          />
        </Form.Item>
      </CreateModal>
    </>
  );
}
