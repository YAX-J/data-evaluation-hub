import { Component, lazy, Suspense, useEffect, useState, type ReactNode } from 'react';
import {
  Alert,
  App as AntApp,
  Avatar,
  Button,
  ConfigProvider,
  Drawer,
  Dropdown,
  Form,
  Input,
  Modal,
  Select,
  Skeleton,
  Tooltip,
} from 'antd';
import zhCN from 'antd/locale/zh_CN';
import { BrowserRouter, NavLink, Route, Routes, useLocation, Link } from 'react-router-dom';
import {
  QueryClient,
  QueryClientProvider,
  useMutation,
  useQueryClient,
} from '@tanstack/react-query';
import {
  Activity,
  Blocks,
  BookOpen,
  Bot,
  ChevronDown,
  Database,
  FileText,
  FlaskConical,
  GitBranch,
  LayoutDashboard,
  LogIn,
  LogOut,
  Menu,
  PanelLeftClose,
  Settings,
  ShieldCheck,
  Trophy,
  Users,
  Workflow,
  X,
} from 'lucide-react';
import { WorkspaceProvider, errorMessage, clearStoredProject, useWorkspace } from './context';
import { API_BASE, clearPendingOperations } from './services/http';
import { api } from './services/api';
import { replaceSession } from './services/session';
import { CreateModal, NameFields, NotFound } from './components/common';

const Overview = lazy(() => import('./pages/Overview'));

const Datasets = lazy(() => import('./pages/Datasets'));

const DatasetDetail = lazy(() => import('./pages/DatasetDetail'));

const Pipelines = lazy(() => import('./pages/Pipelines'));

const PipelineEditor = lazy(() => import('./pages/PipelineEditor'));

const Suts = lazy(() => import('./pages/Suts'));

const Suites = lazy(() => import('./pages/Suites'));

const Evaluations = lazy(() => import('./pages/Evaluations'));

const EvaluationDetail = lazy(() => import('./pages/EvaluationDetail'));

const Reports = lazy(() => import('./pages/Reports'));

const Leaderboard = lazy(() => import('./pages/Leaderboard'));

const Arena = lazy(() => import('./pages/Arena'));

const Gates = lazy(() => import('./pages/Gates'));

const Plugins = lazy(() => import('./pages/Plugins'));

const Credentials = lazy(() => import('./pages/Credentials'));

const SettingsPage = lazy(() => import('./pages/Settings'));

const groups = [
  {
    title: '工作空间',
    items: [
      { to: '/', label: '项目概览', icon: LayoutDashboard },
      { to: '/datasets', label: '数据资产', icon: Database },
      { to: '/pipelines', label: '加工流水线', icon: Workflow },
    ],
  },
  {
    title: '评测中心',
    items: [
      { to: '/suts', label: '被测对象', icon: Bot },
      { to: '/suites', label: '评测套件', icon: Blocks },
      { to: '/evaluations', label: '评测任务', icon: FlaskConical },
      { to: '/reports', label: '报告汇总', icon: FileText },
      { to: '/leaderboard', label: '效果榜单', icon: Trophy },
      { to: '/arena', label: '人工盲测', icon: Users },
      { to: '/gates', label: '质量门禁', icon: ShieldCheck },
    ],
  },
  {
    title: '管理',
    items: [
      { to: '/plugins', label: '插件中心', icon: GitBranch },
      { to: '/credentials', label: '凭证托管', icon: ShieldCheck },
      { to: '/settings', label: '空间设置', icon: Settings },
    ],
  },
];

function Navigation({ onNavigate }: { onNavigate?: () => void }) {
  return (
    <nav aria-label="主导航">
      {groups.map((group) => (
        <div className="nav-group" key={group.title}>
          <div className="nav-label">{group.title}</div>
          {group.items.map((item) => (
            <NavLink
              key={item.to}
              to={item.to}
              end={item.to === '/'}
              onClick={onNavigate}
              className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}
            >
              <item.icon size={19} strokeWidth={1.7} />
              <span>{item.label}</span>
            </NavLink>
          ))}
        </div>
      ))}
    </nav>
  );
}

function LoginDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const client = useQueryClient();
  const { message } = AntApp.useApp();
  const [form] = Form.useForm();
  const mutation = useMutation({
    mutationFn: api.login,
    onSuccess: async (session) => {
      clearPendingOperations();
      await replaceSession(client, session);
      void client.invalidateQueries({ queryKey: ['projects'] });
      form.resetFields();
      onClose();
      void message.success('登录成功');
    },
  });
  return (
    <Modal
      title="登录数据·评测中心"
      open={open}
      footer={null}
      onCancel={() => {
        if (!mutation.isPending) {
          form.resetFields();
          mutation.reset();
          onClose();
        }
      }}
      maskClosable={!mutation.isPending}
    >
      <p className="muted">使用组织账号访问已授权的项目空间。</p>
      {mutation.isError && <Alert type="error" showIcon message={errorMessage(mutation.error)} />}
      <Form
        form={form}
        layout="vertical"
        onFinish={(values) => mutation.mutate(values)}
        disabled={mutation.isPending}
      >
        <Form.Item name="username" label="账号" rules={[{ required: true, whitespace: true }]}>
          <Input autoComplete="username" />
        </Form.Item>
        <Form.Item name="password" label="密码" rules={[{ required: true }]}>
          <Input.Password autoComplete="current-password" />
        </Form.Item>
        <Button type="primary" htmlType="submit" block loading={mutation.isPending}>
          登录
        </Button>
      </Form>
    </Modal>
  );
}

function Shell() {
  const workspace = useWorkspace();
  const { project, session, projects, projectId, can } = workspace;
  const client = useQueryClient();
  const { message } = AntApp.useApp();
  const [login, setLogin] = useState(false);
  const [createProject, setCreateProject] = useState(false);
  const [mobile, setMobile] = useState(false);
  const [collapsed, setCollapsed] = useState(false);
  const location = useLocation();
  useEffect(() => {
    const item = groups
      .flatMap((g) => g.items)
      .find((item) => item.to !== '/' && location.pathname.startsWith(item.to));
    document.title = `${item?.label || '项目概览'} · 数据评测中心`;
  }, [location.pathname]);
  const logout = useMutation({
    mutationFn: api.logout,
    onSuccess: async () => {
      clearPendingOperations();
      clearStoredProject();
      await replaceSession(client, null);
      workspace.setProjectId('');
      workspace.setSelected(undefined);
      void client.invalidateQueries({ queryKey: ['session'] });
    },
    onError: (error) => void message.error(errorMessage(error)),
  });
  const isUnauthorized =
    session.data === null ||
    (session.error && 'status' in session.error && session.error.status === 401);
  const projectOptions = projects.data?.items.map((p) => ({ value: p.id, label: p.name })) || [];
  if (project && !projectOptions.some((option) => option.value === project.id)) {
    projectOptions.unshift({ value: project.id, label: project.name });
  }
  const connectionProblem = session.isError || isUnauthorized || projects.isError;
  const nav = (
    <>
      <Link className="brand" to="/">
        <img src="/favicon.svg" alt="" />
        <div>
          数据·评测中心<small>Data & Evaluation Hub</small>
        </div>
      </Link>
      <Navigation onNavigate={() => setMobile(false)} />
      <div className="rail-footer">
        <span className="rail-symbol">
          <Activity size={17} />
        </span>
        <div>
          每次迭代，有据可循<small>数据驱动 · 持续评测</small>
        </div>
      </div>
    </>
  );
  const resolveConnectionStatus = () => {
    if (session.isPending) {
      return '连接中';
    } else if (workspace.authenticated) {
      return '已连接控制面';
    } else {
      return '控制面未连接';
    }
  };

  return (
    <div className={`workspace${collapsed ? ' rail-collapsed' : ''}`}>
      <a href="#main-content" className="skip-link">
        跳到主要内容
      </a>
      <aside className="sidebar">{nav}</aside>
      <Drawer
        className="mobile-nav"
        open={mobile}
        placement="left"
        width={250}
        closeIcon={<X size={20} />}
        onClose={() => setMobile(false)}
      >
        {nav}
      </Drawer>
      <div className="workspace-body">
        <header className="topbar">
          <div className="topbar-left">
            <Button
              className="mobile-toggle"
              type="text"
              aria-label="打开导航"
              icon={<Menu size={20} />}
              onClick={() => setMobile(true)}
            />
            <Button
              className="desktop-toggle"
              type="text"
              aria-label="收起或展开导航"
              icon={<PanelLeftClose size={18} />}
              onClick={() => setCollapsed((v) => !v)}
            />
            <span className="workspace-label">项目空间</span>
            <Select
              aria-label="当前项目空间"
              value={projectId || undefined}
              placeholder={session.isPending ? '正在连接…' : '选择项目空间'}
              options={projectOptions}
              loading={projects.isFetching}
              showSearch
              filterOption={false}
              onSearch={(value) => {
                workspace.setProjectPage(1);
                workspace.setProjectSearch(value);
              }}
              onChange={(value) => {
                workspace.switchProject(value);
              }}
              disabled={!session.data}
              style={{ minWidth: 180, maxWidth: 300 }}
              suffixIcon={<ChevronDown size={14} />}
              popupRender={(menu) => (
                <>
                  {menu}
                  {projects.data && projects.data.total > 100 && (
                    <div className="project-pagination">
                      <Button
                        size="small"
                        disabled={workspace.projectPage === 1}
                        onClick={() => workspace.setProjectPage((v) => v - 1)}
                      >
                        上一页
                      </Button>
                      <span>{workspace.projectPage}</span>
                      <Button
                        size="small"
                        disabled={workspace.projectPage * 100 >= projects.data.total}
                        onClick={() => workspace.setProjectPage((v) => v + 1)}
                      >
                        下一页
                      </Button>
                    </div>
                  )}
                  <Button
                    type="text"
                    block
                    disabled={!can('PROJECT_CREATE')}
                    onClick={() => setCreateProject(true)}
                  >
                    ＋ 新建项目空间
                  </Button>
                </>
              )}
            />
          </div>
          <div className="topbar-right">
            <Tooltip title={API_BASE}>
              <span className={`connection-badge ${workspace.authenticated ? 'connected' : ''}`}>
                <span />
                {resolveConnectionStatus()}
              </span>
            </Tooltip>
            <Link className="help-link" to="/settings">
              <BookOpen size={17} />
              <span>接入设置</span>
            </Link>
            {session.data ? (
              <Dropdown
                menu={{
                  items: [
                    {
                      key: 'logout',
                      icon: <LogOut size={15} />,
                      label: '退出登录',
                      disabled: logout.isPending,
                      onClick: () => logout.mutate(),
                    },
                  ],
                }}
              >
                <Button type="text" className="user-button">
                  <Avatar size={28} style={{ background: '#e7edff', color: '#244bc5' }}>
                    {session.data.name.slice(0, 1)}
                  </Avatar>
                  <span>{session.data.name}</span>
                  <ChevronDown size={13} />
                </Button>
              </Dropdown>
            ) : (
              <Button icon={<LogIn size={16} />} onClick={() => setLogin(true)}>
                登录
              </Button>
            )}
          </div>
        </header>
        <main id="main-content" className="main-content">
          <div className="breadcrumb">
            <span>工作台</span>
            <span>/</span>
            <strong>
              {groups
                .flatMap((g) => g.items)
                .find((item) => item.to !== '/' && location.pathname.startsWith(item.to))?.label ||
                '项目概览'}
            </strong>
            {project && <span className="project-role">{project.role}</span>}
          </div>
          {connectionProblem && (
            <Alert
              className="connection-alert"
              showIcon
              type={isUnauthorized ? 'info' : 'warning'}
              message={isUnauthorized ? '登录后访问项目空间' : '控制面服务暂不可用'}
              description={
                isUnauthorized
                  ? '请登录组织账号，系统将加载你有权限访问的项目。'
                  : errorMessage(session.error || projects.error)
              }
              action={
                <Button
                  size="small"
                  onClick={() =>
                    isUnauthorized
                      ? setLogin(true)
                      : void (session.isError ? session.refetch() : projects.refetch())
                  }
                >
                  {isUnauthorized ? '登录' : '重试连接'}
                </Button>
              }
            />
          )}
          {session.isSuccess &&
            projects.isSuccess &&
            projects.data.total === 0 &&
            !workspace.projectSearch && (
              <Alert
                showIcon
                type="info"
                className="connection-alert"
                message="暂无可访问的项目空间"
                description="新建项目空间，或联系管理员分配项目权限。"
                action={
                  <Button
                    size="small"
                    disabled={!can('PROJECT_CREATE')}
                    onClick={() => setCreateProject(true)}
                  >
                    新建项目
                  </Button>
                }
              />
            )}
          <div key={projectId || 'no-project'}>
            <Suspense fallback={<Skeleton active paragraph={{ rows: 8 }} />}>
              <Routes>
                <Route path="/" element={<Overview />} />
                <Route path="/datasets" element={<Datasets />} />
                <Route path="/datasets/:datasetId" element={<DatasetDetail />} />
                <Route path="/pipelines" element={<Pipelines />} />
                <Route path="/pipelines/new" element={<PipelineEditor />} />
                <Route path="/pipelines/:pipelineId" element={<PipelineEditor />} />
                <Route path="/suts" element={<Suts />} />
                <Route path="/suites" element={<Suites />} />
                <Route path="/evaluations" element={<Evaluations />} />
                <Route path="/evaluations/:taskId" element={<EvaluationDetail />} />
                <Route path="/reports" element={<Reports />} />
                <Route path="/leaderboard" element={<Leaderboard />} />
                <Route path="/arena" element={<Arena />} />
                <Route path="/gates" element={<Gates />} />
                <Route path="/plugins" element={<Plugins />} />
                <Route path="/credentials" element={<Credentials />} />
                <Route path="/settings" element={<SettingsPage />} />
                <Route path="*" element={<NotFound />} />
              </Routes>
            </Suspense>
          </div>
          <footer className="page-footer">
            <span>数据·评测中心</span>
            <span>数据资产 → 加工编排 → 自动评测 → 质量反馈</span>
          </footer>
        </main>
      </div>
      <LoginDialog open={login} onClose={() => setLogin(false)} />
      <CreateModal
        open={createProject}
        onClose={() => setCreateProject(false)}
        title="新建项目空间"
        mutation={api.createProject}
        onSuccess={(result) => {
          workspace.setSelected(result);
          workspace.setProjectId(result.id);
        }}
      >
        <NameFields />
      </CreateModal>
    </div>
  );
}

class ErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  render() {
    return this.state.failed ? (
      <div className="fatal-error">
        <h1>页面遇到问题</h1>
        <p>刷新页面重试；若问题持续，请联系管理员。</p>
        <Button onClick={() => window.location.reload()}>重新加载</Button>
      </div>
    ) : (
      this.props.children
    );
  }
}

const client = new QueryClient({
  defaultOptions: {
    queries: { staleTime: 15_000, retry: false, refetchOnWindowFocus: false },
    mutations: { retry: false },
  },
});

export default function App() {
  return (
    <ErrorBoundary>
      <ConfigProvider
        locale={zhCN}
        theme={{
          token: {
            colorPrimary: '#244bc5',
            colorInfo: '#244bc5',
            borderRadius: 7,
            fontFamily: '"Segoe UI", "Microsoft YaHei", "PingFang SC", sans-serif',
            fontSize: 14,
            controlHeight: 36,
            colorText: '#26334b',
            colorBgLayout: '#f4f6fa',
          },
          components: {
            Table: { headerBg: '#f8f9fc', headerColor: '#63718a', rowHoverBg: '#f6f8ff' },
            Button: { primaryShadow: 'none' },
          },
        }}
      >
        <AntApp>
          <QueryClientProvider client={client}>
            <BrowserRouter>
              <WorkspaceProvider>
                <Shell />
              </WorkspaceProvider>
            </BrowserRouter>
          </QueryClientProvider>
        </AntApp>
      </ConfigProvider>
    </ErrorBoundary>
  );
}
