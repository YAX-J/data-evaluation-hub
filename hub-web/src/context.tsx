import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from './services/api';
import { ApiError, clearPendingOperations } from './services/http';
import type { Permission, Project } from './services/contracts';

function useWorkspaceState() {
  const queryClient = useQueryClient();
  const [projectId, setProjectId] = useState(() => {
    try {
      return localStorage.getItem('hub:project') || '';
    } catch {
      return '';
    }
  });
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
  const project =
    projects.data?.items.find((item) => item.id === projectId) ||
    (selected?.id === projectId ? selected : undefined);

  function switchProject(value: string) {
    const target = projects.data?.items.find((item) => item.id === value);
    if (!target) {
      return;
    }
    void queryClient.cancelQueries({ queryKey: ['project'] });
    queryClient.removeQueries({ queryKey: ['project'] });
    setSelected(target);
    setProjectId(value);
    try {
      localStorage.setItem('hub:project', value);
    } catch {
      // 浏览器存储不可用时，仍保留当前会话中的项目选择。
    }
  }

  useEffect(() => {
    if (!projects.data) {
      return;
    }
    const current = projects.data.items.find((item) => item.id === projectId);
    if (current) {
      setSelected(current);
    } else if (!projectSearch && projectPage === 1 && !selected) {
      const first = projects.data.items[0];
      setProjectId(first?.id || '');
      setSelected(first);
    }
  }, [projects.data, projectId, projectSearch, projectPage, selected]);

  useEffect(() => {
    const unauthorized = () => {
      clearPendingOperations();
      void queryClient.cancelQueries({ queryKey: ['project'] });
      queryClient.removeQueries({ queryKey: ['project'] });
      queryClient.removeQueries({ queryKey: ['projects'] });
      queryClient.setQueryData(['session'], null);
      setSelected(undefined);
      setProjectId('');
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
  options?: { enabled?: boolean; poll?: boolean },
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
    // 暂未开放或已无权限的能力停止轮询，避免持续请求同一个 403/404。
    refetchInterval: (query) =>
      options?.poll &&
      !(query.state.error instanceof ApiError && [403, 404].includes(query.state.error.status))
        ? 5000
        : false,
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
