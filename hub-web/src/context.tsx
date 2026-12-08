import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
  type SetStateAction,
} from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './services/api';
import { ApiError, clearPendingOperations } from './services/http';
import type { Permission, Project } from './services/contracts';

const PROJECT_STORAGE_KEY = 'hub:project';

/** 读取上次选择的项目 ID；浏览器存储不可用时返回空。 */
export function storedProjectId() {
  try {
    return localStorage.getItem(PROJECT_STORAGE_KEY) || '';
  } catch {
    return '';
  }
}

/** 持久化当前项目偏好，空值表示退出后不再恢复旧项目。 */
function rememberProject(projectId: string) {
  try {
    if (projectId) {
      localStorage.setItem(PROJECT_STORAGE_KEY, projectId);
    } else {
      localStorage.removeItem(PROJECT_STORAGE_KEY);
    }
  } catch {
    // 浏览器存储不可用时，仍保留当前会话中的项目选择。
  }
}

/** 登出或会话失效时清理当前项目偏好。 */
export function clearStoredProject() {
  rememberProject('');
}

function useWorkspaceState() {
  const queryClient = useQueryClient();
  const [projectId, setProjectIdState] = useState(storedProjectId);
  const projectIdRef = useRef(projectId);
  projectIdRef.current = projectId;
  const setProjectId = useCallback((value: SetStateAction<string>) => {
    const next = typeof value === 'function' ? value(projectIdRef.current) : value;
    setProjectIdState(next);
    rememberProject(next);
  }, []);
  const [projectPage, setProjectPage] = useState(1);
  const [projectSearch, setProjectSearch] = useState('');
  const session = useQuery({
    queryKey: ['session'],
    queryFn: async ({ signal }) => {
      try {
        return await api.me(signal);
      } catch (error) {
        if (error instanceof ApiError && error.status === 401) {
          return null;
        }
        throw error;
      }
    },
    retry: false,
    staleTime: 60_000,
  });
  const projects = useQuery({
    queryKey: ['projects', projectPage, projectSearch],
    queryFn: ({ signal }) => api.projects(projectPage, projectSearch, signal),
    enabled: !!session.data,
    retry: false,
  });
  const [selected, setSelected] = useState<Project>();
  const projectInPage = !!projects.data?.items.some((item) => item.id === projectId);
  // 项目数量超过一页时，已保存 ID 可能不在当前页；必须按 ID 单独查询，避免静默切回第一项。
  const savedProject = useQuery({
    queryKey: ['project-lookup', projectId],
    queryFn: ({ signal }) => api.project(projectId, signal),
    enabled:
      !!session.data && !!projectId && !!projects.data && !projects.isFetching && !projectInPage,
    retry: false,
  });
  const project =
    projects.data?.items.find((item) => item.id === projectId) ||
    (selected?.id === projectId ? selected : undefined) ||
    (savedProject.data?.id === projectId ? savedProject.data : undefined);

  function switchProject(value: string) {
    const target = projects.data?.items.find((item) => item.id === value);
    if (!target) {
      return;
    }
    void queryClient.cancelQueries({ queryKey: ['project'] });
    queryClient.removeQueries({ queryKey: ['project'] });
    setSelected(target);
    setProjectId(value);
  }

  useEffect(() => {
    if (!projects.data) {
      return;
    }
    const current = projects.data.items.find((item) => item.id === projectId);
    if (current) {
      setSelected(current);
      return;
    }
    if (projectSearch || projectPage !== 1) {
      return;
    }
    if (!projectId) {
      const first = projects.data.items[0];
      setProjectId(first?.id || '');
      setSelected(first);
      return;
    }
    if (savedProject.data?.id === projectId) {
      setSelected(savedProject.data);
      return;
    }
    // 已保存项目查询失败（归档、移出成员或不存在）时才回退到第一项，并清掉失效偏好。
    if (savedProject.isError) {
      clearStoredProject();
      const first = projects.data.items[0];
      setProjectIdState(first?.id || '');
      setSelected(first);
    }
  }, [
    projects.data,
    projectId,
    projectSearch,
    projectPage,
    savedProject.data,
    savedProject.isError,
    setProjectId,
  ]);

  useEffect(() => {
    const unauthorized = () => {
      clearPendingOperations();
      clearStoredProject();
      void queryClient.cancelQueries({ queryKey: ['project'] });
      queryClient.removeQueries({ queryKey: ['project'] });
      queryClient.removeQueries({ queryKey: ['projects'] });
      queryClient.setQueryData(['session'], null);
      setSelected(undefined);
      setProjectIdState('');
    };
    window.addEventListener('hub:unauthorized', unauthorized);
    return () => window.removeEventListener('hub:unauthorized', unauthorized);
  }, [queryClient]);

  const can = (permission: Permission) =>
    !!session.data &&
    (permission === 'PROJECT_CREATE' || permission === 'USER_MANAGE'
      ? session.data.permissions.includes(permission)
      : !!project?.permissions.includes(permission));
  const authenticated = session.isSuccess && !!session.data;
  const ready = authenticated && !!project;
  return {
    projectId: project?.id || '',
    project,
    session,
    projects,
    can,
    switchProject,
    ready,
    authenticated,
    projectPage,
    setProjectPage,
    projectSearch,
    setProjectSearch,
    setSelected,
    setProjectId,
  };
}

const WorkspaceContext = createContext<ReturnType<typeof useWorkspaceState> | null>(null);

export function WorkspaceProvider({ children }: { children: ReactNode }) {
  const value = useWorkspaceState();
  return <WorkspaceContext.Provider value={value}>{children}</WorkspaceContext.Provider>;
}

export function useWorkspace() {
  const value = useContext(WorkspaceContext);
  if (!value) {
    throw new Error('WorkspaceProvider is required');
  }
  return value;
}

export function useProjectQuery<T>(
  key: unknown[],
  fetcher: (project: string, signal: AbortSignal) => Promise<T>,
  options?: { enabled?: boolean; poll?: boolean; pollWhile?: (data: T | undefined) => boolean },
) {
  const { projectId, ready } = useWorkspace();
  return useQuery({
    queryKey: ['project', projectId, ...key],
    queryFn: ({ signal }) => {
      if (!ready || !projectId) {
        throw new ApiError('请先连接控制面并选择项目。', 0, 'PROJECT_REQUIRED');
      }
      return fetcher(projectId, signal);
    },
    enabled: ready && options?.enabled !== false,
    retry: false,
    // 暂未开放或已无权限的能力停止轮询，避免持续请求同一个 403/404；到达终态后也立即停止。
    refetchInterval: (query) => {
      if (!options?.poll) {
        return false;
      }
      if (query.state.error instanceof ApiError && [403, 404].includes(query.state.error.status)) {
        return false;
      }
      if (options.pollWhile && !options.pollWhile(query.state.data)) {
        return false;
      }
      return 5000;
    },
    refetchIntervalInBackground: false,
  });
}

export function errorMessage(error: unknown) {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（追踪编号：${error.traceId}）` : ''}`;
  }
  if (error instanceof Error) {
    return error.message;
  }
  return '操作失败，请稍后重试。';
}
