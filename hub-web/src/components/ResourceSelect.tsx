import { useState } from 'react';
import { Button, Select, type SelectProps } from 'antd';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useWorkspace } from '../context';
import { api } from '../services/api';
import { ErrorPanel } from './common';

type Kind = 'datasets' | 'suts' | 'suites' | 'tasks' | 'plugins' | 'versions';

type Option = { value: string; label: string; disabled?: boolean };

export function ResourceSelect({
  kind,
  datasetId,
  suiteId,
  pluginKind,
  evalOnly = false,
  completedOnly = false,
  ...props
}: SelectProps & {
  kind: Kind;
  datasetId?: string;
  suiteId?: string;
  pluginKind?: 'OPERATOR' | 'EVALUATOR' | 'ADAPTER';
  evalOnly?: boolean;
  completedOnly?: boolean;
}) {
  const { projectId, ready } = useWorkspace();
  const [search, setSearch] = useState('');
  const query = useInfiniteQuery({
    queryKey: [
      'project',
      projectId,
      'select',
      kind,
      datasetId,
      suiteId,
      pluginKind,
      evalOnly,
      completedOnly,
      search,
    ],
    initialPageParam: 1,
    enabled: ready && (kind !== 'versions' || !!datasetId),
    retry: false,
    queryFn: async ({
      pageParam,
      signal,
    }): Promise<{ items: Option[]; total: number; page: number; pageSize: number }> => {
      switch (kind) {
        case 'datasets': {
          const result = await api.datasets(projectId, pageParam, search, signal);
          return {
            ...result,
            items: result.items.map((item) => ({ value: item.id, label: item.name })),
          };
        }
        case 'suts': {
          const result = await api.suts(projectId, pageParam, search, signal);
          return {
            ...result,
            items: result.items.map((item) => ({
              value: item.id,
              label: `${item.name} / ${item.version}`,
              disabled: item.status !== 'ACTIVE',
            })),
          };
        }
        case 'suites': {
          const result = await api.suites(projectId, pageParam, search, signal);
          return {
            ...result,
            items: result.items.map((item) => ({ value: item.id, label: item.name })),
          };
        }
        case 'tasks': {
          const result = await api.tasks(projectId, pageParam, search, signal);
          return {
            ...result,
            items: result.items.map((item) => ({
              value: item.id,
              label: item.name,
              disabled:
                (completedOnly && item.status !== 'SUCCEEDED') ||
                (!!suiteId && item.suiteId !== suiteId),
            })),
          };
        }
        case 'plugins': {
          const result = await api.plugins(projectId, pageParam, search, signal);
          return {
            ...result,
            items: result.items
              .filter((item) => !pluginKind || item.kind === pluginKind)
              .map((item) => ({
                value: item.id,
                label: `${item.name} / ${item.version}`,
                disabled: item.status !== 'ACTIVE',
              })),
          };
        }
        case 'versions': {
          const result = await api.versions(projectId, datasetId!, pageParam, signal);
          return {
            ...result,
            items: result.items.map((item) => ({
              value: item.id,
              label: `${item.version} · ${item.sampleCount} 条样本`,
              disabled:
                item.status !== 'PUBLISHED' ||
                (evalOnly && item.splits.EVAL + item.splits.GOLD === 0),
            })),
          };
        }
      }
    },
    getNextPageParam: (last) =>
      last.page * last.pageSize < last.total ? last.page + 1 : undefined,
  });
  const options = query.data?.pages.flatMap((page) => page.items) || [];
  const resolveEmptyText = () => {
    if (query.isError) {
      return '加载失败，请重试';
    } else if (query.isFetching) {
      return '正在加载…';
    } else {
      return '暂无可选记录';
    }
  };

  return (
    <div>
      <Select
        {...props}
        showSearch={kind !== 'versions'}
        onSearch={setSearch}
        filterOption={false}
        options={options}
        loading={query.isFetching}
        disabled={props.disabled || !ready || (kind === 'versions' && !datasetId)}
        style={{ width: '100%', ...props.style }}
        placeholder={props.placeholder || '请选择'}
        notFoundContent={resolveEmptyText()}
        popupRender={(menu) => (
          <>
            {menu}
            {query.hasNextPage && (
              <Button
                block
                type="text"
                onMouseDown={(e) => e.preventDefault()}
                loading={query.isFetchingNextPage}
                onClick={() => void query.fetchNextPage()}
              >
                加载更多
              </Button>
            )}
          </>
        )}
      />
      {query.isError && <ErrorPanel error={query.error} retry={query.refetch} />}
    </div>
  );
}
