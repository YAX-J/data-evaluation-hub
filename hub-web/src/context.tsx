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

/** 面包屑实体名写入器：详情页挂载时写入当前对象名，卸载时清空。 */
const BreadcrumbSetterContext = createContext<((name?: string) => void) | null>(null);

/** 当前详情页实体名，供顶层面包屑展示。 */
const BreadcrumbEntityContext = createContext<string | undefined>(undefined);

export function WorkspaceProvider({ children }: { children: ReactNode }) {
  const value = useWorkspaceState();
  return <WorkspaceContext.Provider value={value}>{children}</WorkspaceContext.Provider>;
}

/**
 * 详情页用它把当前对象名登记到面包屑，避免页头只显示「数据资产」而不知在看哪个对象。
 *
 * @param name 实体名称；为空时不覆盖（查询尚未完成）。
 */
export function useBreadcrumbTitle(name?: string) {
  const setEntity = useContext(BreadcrumbSetterContext);
  useEffect(() => {
    if (!name) {
      return;
    }
    setEntity?.(name);
    return () => setEntity?.(undefined);
  }, [name, setEntity]);
}

/** 读取当前详情页实体名。 */
export function useBreadcrumbEntity() {
  return useContext(BreadcrumbEntityContext);
}

/** 面包屑实体名上下文提供者，需包在 Shell 外层。 */
export function BreadcrumbProvider({ children }: { children: ReactNode }) {
  const [entity, setEntity] = useState<string>();
  const setter = useCallback((name?: string) => setEntity(name), []);
  return (
    <BreadcrumbSetterContext.Provider value={setter}>
      <BreadcrumbEntityContext.Provider value={entity}>{children}</BreadcrumbEntityContext.Provider>
    </BreadcrumbSetterContext.Provider>
  );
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

/**
 * 面向用户的主提示：按 HTTP 状态给出可行动的中文说明，附错误码与追踪编号。
 *
 * 后端 message 可能是英文异常或机器码，统一收进 {@link errorDetail} 的技术详情，
 * 不再直接出现在主提示里。
 */
export function errorMessage(error: unknown) {
  if (error instanceof ApiError) {
    const title = resolveErrorTitle(error.status, error.code);
    const meta = [
      error.code && error.code !== 'HTTP_ERROR' ? `错误码 ${error.code}` : '',
      error.traceId ? `追踪编号 ${error.traceId}` : '',
    ]
      .filter(Boolean)
      .join(' · ');
    return meta ? `${title}（${meta}）` : title;
  }
  if (error instanceof Error) {
    return '操作未完成，请稍后重试。';
  }
  return '操作失败，请稍后重试。';
}

/** 技术详情：保留后端原文、错误码与追踪编号，供折叠区排查。 */
export function errorDetail(error: unknown) {
  if (error instanceof ApiError) {
    return [error.message, error.code, error.traceId ? `traceId=${error.traceId}` : '']
      .filter(Boolean)
      .join('\n');
  }
  if (error instanceof Error) {
    return error.message;
  }
  return String(error);
}

/** 按状态码选择用户语言，避免把实现细节抛给业务用户。 */
function resolveErrorTitle(status: number, code: string) {
  if (status === 409) {
    switch (code) {
      case 'EVALUATION_SPLIT_INVALID':
        return '请选择非空的 EVAL/GOLD 发布版本，不能包含 TRAIN 分区';
      case 'DATASET_VERSION_NOT_READY':
        return '请选择已完成导入、通过隐私审核并已发布的数据集版本';
      case 'LEAKAGE_SCAN_REQUIRED':
        return '防泄漏扫描未完成、未通过或已过期，请核对训练基线和扫描策略后重新扫描';
      case 'PRIVACY_EVIDENCE_REQUIRED':
        return '缺少隐私证据，请联系项目管理员补录隐私确认或发布新版本';
    }
  }
  switch (status) {
    case 0:
      return '无法连接控制面服务，请检查网络或后端服务';
    case 400:
      return '提交内容不合法，请检查后重试';
    case 401:
      return '登录状态已失效，请重新登录';
    case 403:
      return '没有执行此操作的权限';
    case 404:
      return '对象不存在或已不在当前项目';
    case 409:
      return '操作与当前状态冲突，可能已被他人修改';
    case 422:
      return '服务端校验未通过，请检查输入内容';
    case 429:
      return '请求过于频繁，请稍后重试';
    default:
      return '服务返回异常，请稍后重试';
  }
}
