import { useEffect, useState } from 'react';
import {
  Alert,
  App,
  Button,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Select,
  Switch,
  Tag,
} from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { z } from 'zod';
import { api } from '../services/api';
import * as c from '../services/contracts';
import { API_BASE } from '../services/http';
import { RegistrationInvitations } from '../components/RegistrationInvitations';
import { errorMessage, useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ErrorPanel,
  NameFields,
  PageHeader,
  PermissionButton,
  plusIcon,
} from '../components/common';
import { useDangerAction } from '../components/DangerAction';

import { projectRoleLabels } from '../lib/labels';

/** 角色下拉选项统一取自文案字典，避免与面包屑、成员表出现两套叫法。 */
const roles = (Object.keys(projectRoleLabels) as Array<keyof typeof projectRoleLabels>).map(
  (value) => ({ value, label: projectRoleLabels[value] }),
);

/** 项目治理页面，所有操作权限与并发约束仍由服务端执行。 */
export default function Settings() {
  const workspace = useWorkspace();
  const { project, projectId, authenticated, can, session } = workspace;
  const client = useQueryClient();
  const { message } = App.useApp();
  const [page, setPage] = useState(1);
  const [auditPage, setAuditPage] = useState(1);
  const [open, setOpen] = useState(false);
  const [edit, setEdit] = useState(false);
  const [quotaOpen, setQuotaOpen] = useState(false);
  const [userOpen, setUserOpen] = useState(false);
  const [roleMember, setRoleMember] = useState<z.infer<typeof c.memberSchema>>();
  /** 批量移除选中的成员 ID。 */
  const [selectedMembers, setSelectedMembers] = useState<string[]>([]);
  useEffect(() => {
    setPage(1);
    setAuditPage(1);
    setOpen(false);
    setEdit(false);
    setQuotaOpen(false);
    setRoleMember(undefined);
    setSelectedMembers([]);
  }, [projectId]);
  const health = useQuery({
    queryKey: ['health'],
    queryFn: ({ signal }) => api.health(signal),
    retry: false,
    enabled: authenticated,
  });
  const members = useProjectQuery(['members', page], (p, signal) => api.members(p, page, signal));
  const quota = useProjectQuery(['quota'], api.quota);
  const audits = useQuery({
    queryKey: ['project', projectId, 'audits', auditPage],
    queryFn: ({ signal }) => api.audits(projectId, auditPage, signal),
    enabled: authenticated && !!projectId && can('PROJECT_MANAGE'),
    retry: false,
  });
  // 固定每次请求的项目，切换项目后旧响应不能清空当前选择。
  const action = useMutation({
    mutationFn: async (
      input:
        { kind: 'remove'; subject: string; project: string } | { kind: 'archive'; project: string },
    ) => {
      if (input.kind === 'archive') {
        await api.archiveProject(input.project);
      } else {
        await api.removeMember(input.project, input.subject);
      }
      return input;
    },
    onSuccess: (input) => {
      void client.invalidateQueries({ queryKey: ['project', input.project] });
      void client.invalidateQueries({ queryKey: ['projects'] });
      if (input.kind === 'archive') {
        client.removeQueries({ queryKey: ['project', input.project] });
        workspace.setProjectId((current) => (current === input.project ? '' : current));
      }
      void message.success(input.kind === 'archive' ? '项目已归档' : '成员已移除');
    },
  });
  const danger = useDangerAction();

  async function batchRemove() {
    const results = await Promise.allSettled(
      selectedMembers.map((id) => api.removeMember(projectId, id)),
    );
    const failed = results.filter((item) => item.status === 'rejected');
    setSelectedMembers([]);
    void client.invalidateQueries({ queryKey: ['project', projectId] });
    if (failed.length) {
      const first = failed[0] as PromiseRejectedResult;
      throw new Error(
        `已移除 ${results.length - failed.length} 人，${failed.length} 人失败：${errorMessage(first.reason)}`,
      );
    }
    void message.success(`已移除 ${results.length} 名成员`);
  }
  return (
    <>
      <PageHeader title="空间设置" description="管理项目资料、成员权限、资源配额和操作审计。" />
      <section className="panel">
        <div className="section-heading">
          <h2>服务连接</h2>
          <Button onClick={() => void health.refetch()} loading={health.isFetching}>
            检查连接
          </Button>
        </div>
        <Descriptions
          items={[
            { key: 'api', label: 'API 地址', children: <code>{API_BASE}</code> },
            { key: 'version', label: '服务版本', children: health.data?.version || '未获取' },
            { key: 'auth', label: '认证方式', children: '本地账号 / 同源会话 / CSRF' },
          ]}
        />
        {health.isError && <ErrorPanel error={health.error} retry={health.refetch} />}
        {health.data?.components.map((item) => (
          <Tag key={item.name} color={item.status === 'UP' ? 'green' : 'red'}>
            {item.name}: {item.status}
          </Tag>
        ))}
      </section>
      <section className="panel">
        <div className="section-heading">
          <h2>当前项目</h2>
          <PermissionButton permission="PROJECT_MANAGE" onClick={() => setEdit(true)}>
            编辑资料
          </PermissionButton>
        </div>
        <Descriptions
          items={[
            { key: 'name', label: '项目名称', children: project?.name || '尚未选择' },
            { key: 'id', label: '项目 ID', children: projectId || '—' },
            {
              key: 'role',
              label: '当前角色',
              children: roles.find((r) => r.value === project?.role)?.label || '—',
            },
            { key: 'description', label: '项目说明', children: project?.description || '—' },
          ]}
        />
        <PermissionButton
          danger
          permission="PROJECT_MANAGE"
          loading={action.isPending}
          onClick={() =>
            danger({
              title: '归档项目？',
              impact:
                '归档后项目立即停止业务访问，成员无法再进入；历史资产与审计保留。该操作不可撤销。存在未结算任务时服务端会拒绝归档。',
              okText: '归档项目',
              onConfirm: () => action.mutateAsync({ kind: 'archive', project: projectId }),
            })
          }
        >
          归档项目
        </PermissionButton>
      </section>
      <section className="panel">
        <div className="section-heading">
          <h2>资源配额</h2>
          <PermissionButton
            permission="PROJECT_MANAGE"
            disabled={!quota.data}
            onClick={() => setQuotaOpen(true)}
          >
            调整上限
          </PermissionButton>
        </div>
        {quota.isError && <ErrorPanel error={quota.error} retry={quota.refetch} />}
        {quota.data && (
          <Descriptions
            items={[
              {
                key: 'storage',
                label: '存储（已用 / 预占 / 上限，字节）',
                children: `${quota.data.storageUsedBytes} / ${quota.data.storageReservedBytes} / ${quota.data.storageLimitBytes}`,
              },
              {
                key: 'tokens',
                label: `Token（${quota.data.month} UTC）`,
                children: `${quota.data.monthlyTokensUsed} / ${quota.data.monthlyTokensReserved} / ${quota.data.monthlyTokenLimit}`,
              },
            ]}
          />
        )}
      </section>
      <section className="panel">
        <div className="section-heading">
          <h2>项目成员</h2>
          <div className="inline-actions">
            {selectedMembers.length > 0 && (
              <PermissionButton
                permission="PROJECT_MANAGE"
                danger
                onClick={() =>
                  danger({
                    title: `移除选中的 ${selectedMembers.length} 名成员？`,
                    impact:
                      '这些成员会立即失去本项目访问权限；他们的历史操作与审计记录保留。此操作不可批量撤销，需要时可再次添加。',
                    okText: '移除成员',
                    onConfirm: batchRemove,
                  })
                }
              >
                移除选中（{selectedMembers.length}）
              </PermissionButton>
            )}
            <PermissionButton
              permission="PROJECT_MANAGE"
              icon={plusIcon}
              onClick={() => setOpen(true)}
            >
              添加成员
            </PermissionButton>
          </div>
        </div>
        <DataTable
          query={members}
          page={page}
          setPage={setPage}
          rowSelection={{
            selectedRowKeys: selectedMembers,
            onChange: (keys) => setSelectedMembers(keys as string[]),
          }}
          columns={[
            { title: '姓名', dataIndex: 'name' },
            { title: '邮箱', dataIndex: 'email' },
            {
              title: '角色',
              dataIndex: 'role',
              render: (value) => <Tag>{roles.find((r) => r.value === value)?.label || value}</Tag>,
            },
            {
              title: '操作',
              render: (_, member) => (
                <div>
                  <PermissionButton
                    permission="PROJECT_MANAGE"
                    type="link"
                    onClick={() => setRoleMember(member)}
                  >
                    修改角色
                  </PermissionButton>
                  <PermissionButton
                    permission="PROJECT_MANAGE"
                    danger
                    type="link"
                    disabled={action.isPending}
                    onClick={() =>
                      danger({
                        title: `移除成员「${member.name}」？`,
                        impact:
                          '移除后该成员立即失去本项目访问权限；TA 的历史操作与审计记录保留，重新加入需由管理员再次添加。',
                        okText: '移除成员',
                        onConfirm: () =>
                          action.mutateAsync({
                            kind: 'remove',
                            subject: member.id,
                            project: projectId,
                          }),
                      })
                    }
                  >
                    移除
                  </PermissionButton>
                </div>
              ),
            },
          ]}
        />
      </section>
      {can('PROJECT_MANAGE') && (
        <section className="panel">
          <div className="section-heading">
            <h2>操作审计</h2>
          </div>
          <DataTable
            query={audits}
            page={auditPage}
            setPage={setAuditPage}
            columns={[
              { title: '操作', dataIndex: 'action' },
              { title: '主体', dataIndex: 'subjectId' },
              { title: '资源', dataIndex: 'resourceId' },
              { title: '时间', dataIndex: 'createdAt' },
            ]}
          />
        </section>
      )}
      {session.data?.permissions.includes('USER_MANAGE') && (
        <section className="panel">
          <div className="section-heading">
            <h2>组织账号</h2>
            <div className="inline-actions">
              <RegistrationInvitations />
              <Button onClick={() => setUserOpen(true)}>创建账号</Button>
            </div>
          </div>
          <p className="muted">
            创建账号后，再按邮箱添加到指定项目。组织账号管理权不会自动获得其他项目的访问权。
          </p>
        </section>
      )}
      <CreateModal<z.infer<typeof c.memberWriteSchema>, Awaited<ReturnType<typeof api.invite>>>
        key={projectId + '-member'}
        open={open}
        onClose={() => setOpen(false)}
        title="添加项目成员"
        initialValues={{ role: 'VIEWER' }}
        mutation={(values) => api.invite(projectId, values.email, values.role)}
        submitText="添加"
      >
        <Alert type="info" message="填写已有组织账号邮箱，尚无账号时请联系组织账号管理员创建。" />
        <Form.Item
          name="email"
          label="组织账号邮箱"
          rules={[{ required: true }, { type: 'email' }]}
        >
          <Input autoComplete="email" />
        </Form.Item>
        <Form.Item name="role" label="项目角色" rules={[{ required: true }]}>
          <Select options={roles} />
        </Form.Item>
      </CreateModal>
      <CreateModal<
        z.infer<typeof c.memberRoleWriteSchema>,
        Awaited<ReturnType<typeof api.changeMemberRole>>
      >
        key={projectId + roleMember?.id + roleMember?.role}
        open={!!roleMember}
        onClose={() => setRoleMember(undefined)}
        title="修改成员角色"
        initialValues={{ role: roleMember?.role }}
        submitText="保存"
        mutation={(values) => api.changeMemberRole(projectId, roleMember!.id, values.role)}
      >
        <Form.Item name="role" label="项目角色" rules={[{ required: true }]}>
          <Select options={roles} />
        </Form.Item>
        <p className="muted">最后一个有效项目管理员不能被降级或移除。</p>
      </CreateModal>
      <CreateModal<
        z.infer<typeof c.createProjectSchema>,
        Awaited<ReturnType<typeof api.updateProject>>
      >
        key={projectId + '-edit'}
        open={edit}
        onClose={() => setEdit(false)}
        title="编辑项目资料"
        initialValues={{ name: project?.name, description: project?.description }}
        submitText="保存"
        mutation={(values) => api.updateProject(projectId, values)}
      >
        <NameFields />
      </CreateModal>
      <CreateModal<z.infer<typeof c.quotaWriteSchema>, Awaited<ReturnType<typeof api.updateQuota>>>
        key={
          projectId +
          '-quota-' +
          quota.data?.storageLimitBytes +
          '-' +
          quota.data?.monthlyTokenLimit
        }
        open={quotaOpen}
        onClose={() => setQuotaOpen(false)}
        title="调整资源上限"
        initialValues={quota.data}
        submitText="保存"
        mutation={(values) => api.updateQuota(projectId, values)}
      >
        <Form.Item name="storageLimitBytes" label="存储上限（字节）" rules={[{ required: true }]}>
          <InputNumber
            min={0}
            max={Number.MAX_SAFE_INTEGER}
            precision={0}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <Form.Item name="monthlyTokenLimit" label="月度 Token 上限" rules={[{ required: true }]}>
          <InputNumber
            min={0}
            max={Number.MAX_SAFE_INTEGER}
            precision={0}
            style={{ width: '100%' }}
          />
        </Form.Item>
        <p className="muted">零表示不允许新增消耗。上限不能低于已用与预占之和。</p>
      </CreateModal>
      <CreateModal<z.infer<typeof c.createUserSchema>, Awaited<ReturnType<typeof api.createUser>>>
        open={userOpen}
        onClose={() => setUserOpen(false)}
        title="创建组织账号"
        initialValues={{ projectCreator: false }}
        mutation={api.createUser}
      >
        <Form.Item
          name="username"
          label="登录名"
          rules={[
            { required: true },
            { pattern: /^[A-Za-z0-9_.@-]{3,100}$/, message: '使用 3–100 位字母、数字或 _.@-' },
          ]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="name"
          label="姓名"
          rules={[{ required: true, whitespace: true, max: 100 }]}
        >
          <Input />
        </Form.Item>
        <Form.Item name="email" label="邮箱" rules={[{ required: true, type: 'email' }]}>
          <Input />
        </Form.Item>
        <Form.Item name="password" label="初始密码" rules={[{ required: true, min: 12, max: 72 }]}>
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item name="projectCreator" label="允许创建项目" valuePropName="checked">
          <Switch />
        </Form.Item>
      </CreateModal>
    </>
  );
}
