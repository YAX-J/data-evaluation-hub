import { useCallback, useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useWorkspace } from '../context';

/** 页码参数名，与后端分页语义一致（从 1 开始）。 */
const PAGE_KEY = 'page';
/** 页大小参数名。 */
const SIZE_KEY = 'size';
/** 关键词参数名。 */
const QUERY_KEY = 'q';
/** 默认页大小，与后端默认值保持一致。 */
const DEFAULT_PAGE_SIZE = 20;
/** 允许的页大小选项，超出范围的参数回退默认值。 */
export const PAGE_SIZE_OPTIONS = [20, 50, 100];

export type ListParams = { page: number; pageSize: number; query: string };

/**
 * 解析 URL 查询参数为列表状态；非法页码或页大小回退到安全默认值。
 *
 * @param params 当前 URL 查询参数。
 * @returns 规范化的页码、页大小与关键词。
 */
export function parseListParams(params: URLSearchParams): ListParams {
  const rawPage = Number(params.get(PAGE_KEY));
  const page = Number.isFinite(rawPage) && rawPage >= 1 ? Math.floor(rawPage) : 1;
  const rawSize = Number(params.get(SIZE_KEY));
  return {
    page,
    pageSize: PAGE_SIZE_OPTIONS.includes(rawSize) ? rawSize : DEFAULT_PAGE_SIZE,
    query: params.get(QUERY_KEY) || '',
  };
}

/**
 * 在现有查询参数上打补丁：空值表示删除该参数，其余参数原样保留。
 *
 * @param params 现有查询参数。
 * @param values 需要写入或删除的参数。
 * @returns 新的查询参数对象，不修改入参。
 */
export function applyListPatch(
  params: URLSearchParams,
  values: Record<string, string | null>,
): URLSearchParams {
  const next = new URLSearchParams(params);
  for (const [key, value] of Object.entries(values)) {
    if (value === null || value === '') {
      next.delete(key);
    } else {
      next.set(key, value);
    }
  }
  return next;
}

/**
 * 列表查询状态：页码、页大小与关键词统一读写 URL 查询参数。
 *
 * 设计原因：此前状态存在组件内，翻页或搜索后进入详情再返回会全部丢失，
 * 也无法把筛选结果分享给同事。放到 URL 后，返回、刷新、新标签页都能还原。
 *
 * @returns 当前分页/关键词状态与更新方法；切换项目时自动清空旧项目筛选。
 */
export function useListQuery() {
  const [params, setParams] = useSearchParams();
  const { projectId } = useWorkspace();
  const { page, pageSize, query } = parseListParams(params);

  const patch = useCallback(
    (values: Record<string, string | null>) => {
      // 替换而不是压栈，避免每敲一个字都产生一条历史记录。
      setParams(applyListPatch(params, values), { replace: true });
    },
    [params, setParams],
  );

  const setPage = useCallback(
    (value: number) => {
      patch({ [PAGE_KEY]: value > 1 ? String(value) : null });
    },
    [patch],
  );

  const setPageSize = useCallback(
    (value: number) => {
      patch({
        [SIZE_KEY]: value === DEFAULT_PAGE_SIZE ? null : String(value),
        [PAGE_KEY]: null,
      });
    },
    [patch],
  );

  const setQuery = useCallback(
    (value: string) => {
      patch({ [QUERY_KEY]: value || null, [PAGE_KEY]: null });
    },
    [patch],
  );

  /** 读取任意筛选参数（如 status），未设置时返回空串。 */
  const filterOf = useCallback((key: string) => params.get(key) || '', [params]);

  /** 写入筛选参数并回到第一页，空值表示清除该筛选。 */
  const setFilter = useCallback(
    (key: string, value: string) => {
      patch({ [key]: value || null, [PAGE_KEY]: null });
    },
    [patch],
  );

  // 切换项目后旧项目的搜索词与页码在语义上失效，这里一次性清掉。
  const previousProject = useRef(projectId);
  useEffect(() => {
    if (previousProject.current === projectId) {
      return;
    }
    previousProject.current = projectId;
    patch({ [PAGE_KEY]: null, [SIZE_KEY]: null, [QUERY_KEY]: null, status: null });
  }, [projectId, patch]);

  return { page, pageSize, query, setPage, setPageSize, setQuery, filterOf, setFilter };
}
