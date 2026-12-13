import { Component, lazy, Suspense, useEffect, useState, type ReactNode } from 'react';
import {
  Alert,
  App as AntApp,
  Avatar,
  Button,
  ConfigProvider,
  Drawer,
  Dropdown,
  Select,
  Skeleton,
  Tooltip,
  theme as antdTheme,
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
  BookOpen,
  ChevronDown,
  LogOut,
  Menu,
  Moon,
  PanelLeftClose,
  Search,
  Sun,
  X,
} from 'lucide-react';
import {
  BreadcrumbProvider,
  WorkspaceProvider,
  errorMessage,
  clearStoredProject,
  useBreadcrumbEntity,
  useWorkspace,
} from './context';
import { projectRoleLabels } from './lib/labels';
import { API_BASE, clearPendingOperations } from './services/http';
import { api } from './services/api';
import { replaceSession } from './services/session';
import { CreateModal, NameFields, NotFound } from './components/common';
import { LoginScreen } from './components/LoginScreen';
import { TaskCenter } from './components/TaskCenter';
import { CommandPalette } from './components/CommandPalette';
import { navGroups } from './lib/nav';
import { prefetchRoute } from './lib/prefetch';
import {
  applyThemeMode,
  readThemeMode,
  resolveTheme,
  themeModes,
  type ThemeMode,
} from './lib/theme-mode';
import { colors } from './theme';

const Overview = lazy(() => import('./pages/Overview'));

const Datasets = lazy(() => import('./pages/Datasets'));

const DatasetDetail = lazy(() => import('./pages/DatasetDetail'));

const Pipelines = lazy(() => import('./pages/Pipelines'));

const PipelineEditor = lazy(() => import('./pages/PipelineEditor'));

const Suts = lazy(() => import('./pages/Suts'));

const SutDetail = lazy(() => import('./pages/SutDetail'));

const Suites = lazy(() => import('./pages/Suites'));

const SuiteDetail = lazy(() => import('./pages/SuiteDetail'));

const Evaluations = lazy(() => import('./pages/Evaluations'));

const EvaluationDetail = lazy(() => import('./pages/EvaluationDetail'));

const Reports = lazy(() => import('./pages/Reports'));

const Leaderboard = lazy(() => import('./pages/Leaderboard'));

const Arena = lazy(() => import('./pages/Arena'));

const Gates = lazy(() => import('./pages/Gates'));

const Plugins = lazy(() => import('./pages/Plugins'));

const Credentials = lazy(() => import('./pages/Credentials'));

const SettingsPage = lazy(() => import('./pages/Settings'));

const groups = navGroups;

export function Navigation({
  onNavigate,
  collapsed = false,
}: {
  onNavigate?: () => void;
  collapsed?: boolean;
}) {
  return (
    <nav aria-label="主导航">
      {groups.map((group) => (
        <div className="nav-group" key={group.title}>
          <div className="nav-label">{group.title}</div>
          {group.items.map((item) => (
            <Tooltip key={item.to} title={collapsed ? item.label : undefined} placement="right">
              <NavLink
                to={item.to}
                end={item.to === '/'}
                onClick={onNavigate}
                aria-label={item.label}
                onMouseEnter={() => prefetchRoute(item.to)}
                onFocus={() => prefetchRoute(item.to)}
                className={({ isActive }) => `nav-item${isActive ? ' active' : ''}`}
              >
                <item.icon size={19} strokeWidth={1.7} />
                <span className="nav-text">{item.label}</span>
              </NavLink>
            </Tooltip>
          ))}
        </div>
      ))}
    </nav>
  );
}

function Shell({
  themeMode,
  onThemeChange,
}: {
  themeMode: ThemeMode;
  onThemeChange: (mode: ThemeMode) => void;
}) {
  const workspace = useWorkspace();
  const { project, session, projects, projectId, can } = workspace;
  const client = useQueryClient();
  const { message } = AntApp.useApp();
  const [createProject, setCreateProject] = useState(false);
  const [mobile, setMobile] = useState(false);
  /** 全局命令面板开关。 */
  const [paletteOpen, setPaletteOpen] = useState(false);
  // 折叠状态持久化，避免每次刷新都弹回完整侧栏。
  const [collapsed, setCollapsed] = useState(() => {
    try {
      return localStorage.getItem('hub:rail') === 'collapsed';
    } catch {
      return false;
    }
  });
  const toggleCollapsed = () =>
    setCollapsed((value) => {
      const next = !value;
      try {
        localStorage.setItem('hub:rail', next ? 'collapsed' : 'expanded');
      } catch {
        // 浏览器存储不可用时只影响持久化，不影响本次折叠。
      }
      return next;
    });
  const location = useLocation();
  const breadcrumbEntity = useBreadcrumbEntity();
  const currentSection =
    groups
      .flatMap((group) => group.items)
      .find((item) => item.to !== '/' && location.pathname.startsWith(item.to))?.label ||
    '项目概览';
  useEffect(() => {
    // 路由切换回到页面顶部；仅查询参数变化（如切换 Tab）时保持当前位置。
    window.scrollTo({ top: 0, behavior: 'auto' });
  }, [location.pathname]);
  useEffect(() => {
    document.title = `${currentSection} · 数据评测中心`;
  }, [currentSection]);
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
  const projectOptions = projects.data?.items.map((p) => ({ value: p.id, label: p.name })) || [];
  if (project && !projectOptions.some((option) => option.value === project.id)) {
    projectOptions.unshift({ value: project.id, label: project.name });
  }
  const connectionProblem = session.isError || projects.isError;
  // 桌面侧栏按折叠态渲染；移动端抽屉始终显示完整文字，不受桌面折叠状态影响。
  const renderNav = (navCollapsed: boolean) => (
    <>
      <Link className="brand" to="/" aria-label="数据·评测中心 首页">
        <img src="/favicon.svg" alt="" />
        <div>
          数据·评测中心<small>Data & Evaluation Hub</small>
        </div>
      </Link>
      <Navigation onNavigate={() => setMobile(false)} collapsed={navCollapsed} />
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
      <aside className="sidebar">{renderNav(collapsed)}</aside>
      <Drawer
        className="mobile-nav"
        open={mobile}
        placement="left"
        width={250}
        closeIcon={<X size={20} />}
        onClose={() => setMobile(false)}
      >
        {renderNav(false)}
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
              onClick={toggleCollapsed}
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
            <Dropdown
              trigger={['click']}
              menu={{
                selectable: true,
                selectedKeys: [themeMode],
                items: themeModes.map((item) => ({ key: item.value, label: item.label })),
                onClick: ({ key }) => onThemeChange(key as ThemeMode),
              }}
            >
              <Button
                type="text"
                aria-label={`切换主题（当前：${
                  themeModes.find((item) => item.value === themeMode)?.label
                }）`}
                icon={
                  resolveTheme(
                    themeMode,
                    window.matchMedia('(prefers-color-scheme: dark)').matches,
                  ) === 'dark' ? (
                    <Moon size={17} />
                  ) : (
                    <Sun size={17} />
                  )
                }
              />
            </Dropdown>
            <Button
              type="text"
              className="command-trigger"
              icon={<Search size={17} />}
              aria-label="全局搜索（Ctrl+K）"
              onClick={() => setPaletteOpen(true)}
            >
              <span>搜索</span>
              <kbd>⌘K</kbd>
            </Button>
            <TaskCenter />
            <Tooltip title={API_BASE}>
              <span className={`connection-badge ${workspace.authenticated ? 'connected' : ''}`}>
                <span />
                {resolveConnectionStatus()}
              </span>
            </Tooltip>
            <Link className="help-link" to="/settings">
              <BookOpen size={17} />
              <span>空间设置</span>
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
                <Button
                  type="text"
                  className="user-button"
                  aria-label={`用户菜单，${session.data.name}`}
                >
                  <Avatar size={28} style={{ background: colors.brandWeak, color: colors.brand }}>
                    {session.data.name.slice(0, 1)}
                  </Avatar>
                  <span>{session.data.name}</span>
                  <ChevronDown size={13} />
                </Button>
              </Dropdown>
            ) : null}
          </div>
        </header>
        <main id="main-content" className="main-content">
          <div className="breadcrumb">
            <span>工作台</span>
            <span>/</span>
            <strong>{currentSection}</strong>
            {breadcrumbEntity && (
              <>
                <span>/</span>
                <strong className="breadcrumb-entity">{breadcrumbEntity}</strong>
              </>
            )}
            {project && <span className="project-role">{projectRoleLabels[project.role]}</span>}
          </div>
          {connectionProblem && (
            <Alert
              className="connection-alert"
              showIcon
              type="warning"
              message="控制面服务暂不可用"
              description={errorMessage(session.error || projects.error)}
              action={
                <Button
                  size="small"
                  onClick={() => void (session.isError ? session.refetch() : projects.refetch())}
                >
                  重试连接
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
                <Route path="/suts/:sutId" element={<SutDetail />} />
                <Route path="/suites" element={<Suites />} />
                <Route path="/suites/:suiteId" element={<SuiteDetail />} />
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
            <span>数据·评测中心 v0.1.0</span>
            <span>{import.meta.env.MODE === 'production' ? '生产环境' : '开发环境'}</span>
          </footer>
        </main>
      </div>
      <CommandPalette open={paletteOpen} onOpenChange={setPaletteOpen} />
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

/**
 * 认证闸门：未登录时整页显示登录页，登录后才挂载工作台。
 *
 * 这样未认证用户不会看到不可用的导航与空面板；会话过期由 `hub:unauthorized`
 * 清空会话，会自动回到这里。
 */
function AuthGate({
  themeMode,
  onThemeChange,
}: {
  themeMode: ThemeMode;
  onThemeChange: (mode: ThemeMode) => void;
}) {
  const { session } = useWorkspace();
  if (session.isPending) {
    return (
      <div className="login-splash" role="status">
        正在连接控制面…
      </div>
    );
  }
  if (!session.data) {
    return (
      <LoginScreen
        connectionError={session.isError ? session.error : undefined}
        onRetry={() => session.refetch()}
      />
    );
  }
  return (
    <BreadcrumbProvider>
      <Shell themeMode={themeMode} onThemeChange={onThemeChange} />
    </BreadcrumbProvider>
  );
}

export default function App() {
  const [mode, setMode] = useState<ThemeMode>(readThemeMode);
  const [systemDark, setSystemDark] = useState(
    () => window.matchMedia('(prefers-color-scheme: dark)').matches,
  );
  const dark = resolveTheme(mode, systemDark) === 'dark';
  useEffect(() => {
    applyThemeMode(mode);
  }, [mode, systemDark]);
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const handler = (event: MediaQueryListEvent) => setSystemDark(event.matches);
    media.addEventListener('change', handler);
    return () => media.removeEventListener('change', handler);
  }, []);
  return (
    <ErrorBoundary>
      <ConfigProvider
        locale={zhCN}
        theme={{
          algorithm: dark ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
          token: {
            colorPrimary: dark ? '#7d9bff' : colors.brand,
            colorInfo: dark ? '#7d9bff' : colors.brand,
            // 与 styles.css 的 --radius-md 对齐，避免 antd 控件与自绘卡片圆角不一致。
            borderRadius: 8,
            fontFamily: '"Segoe UI", "Microsoft YaHei", "PingFang SC", sans-serif',
            fontSize: 14,
            controlHeight: 36,
            colorText: dark ? '#e6ebf3' : colors.textPrimary,
            colorBgLayout: dark ? '#141a24' : colors.bgCanvas,
            // 显式给容器/浮层/边框设暗色值，避免浏览器强制深色把输入框染成暖色。
            colorBgContainer: dark ? '#161c26' : '#ffffff',
            colorBgElevated: dark ? '#1b222e' : '#ffffff',
            colorBorder: dark ? '#2c3646' : '#d6dce8',
          },
          components: {
            Table: {
              headerBg: dark ? '#202836' : colors.surfaceMuted,
              headerColor: dark ? '#aab6c8' : colors.textSecondary,
              rowHoverBg: dark ? '#232d3d' : colors.surfaceHighlight,
            },
            Button: { primaryShadow: 'none' },
          },
        }}
      >
        <AntApp>
          <QueryClientProvider client={client}>
            <BrowserRouter>
              <WorkspaceProvider>
                <AuthGate themeMode={mode} onThemeChange={setMode} />
              </WorkspaceProvider>
            </BrowserRouter>
          </QueryClientProvider>
        </AntApp>
      </ConfigProvider>
    </ErrorBoundary>
  );
}
