import { useState } from 'react';
import { Button, Select, type SelectProps } from 'antd';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useWorkspace } from '../context';
import { api } from '../services/api';
import { ErrorPanel } from './common';

type Kind = 'datasets' | 'suts' | 'suites' | 'tasks' | 'plugins' | 'versions';

type Option = { value: string; label: string; disabled?: boolean; reason?: string };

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
              reason: item.status !== 'ACTIVE' ? '已停用，不能参与评测' : undefined,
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
            items: result.items.map((item) => {
              const wrongStatus = completedOnly && item.status !== 'SUCCEEDED';
              const wrongSuite = !!suiteId && item.suiteId !== suiteId;
              return {
                value: item.id,
                label: item.name,
                disabled: wrongStatus || wrongSuite,
                reason: wrongStatus
                  ? '仅可选择已完成的评测任务'
                  : wrongSuite
                    ? '该任务使用的套件与当前策略不一致'
                    : undefined,
              };
            }),
          };
        }
        case 'plugins': {
          // 后端插件列表暂不支持按类型过滤，这里先取较完整的首页再筛选，
          // 并在「加载更多」处提示用户继续查找，避免误以为确实没有。
          const result = await api.plugins(projectId, pageParam, search, signal, 100);
          return {
            ...result,
            items: result.items
              .filter((item) => !pluginKind || item.kind === pluginKind)
              .map((item) => ({
                value: item.id,
                label: `${item.name} / ${item.version}`,
                disabled: item.status !== 'ACTIVE',
                reason: item.status !== 'ACTIVE' ? '插件已停用' : undefined,
              })),
          };
        }
        case 'versions': {
          const result = await api.versions(projectId, datasetId!, pageParam, signal, search);
          return {
            ...result,
            items: result.items.map((item) => {
              const unpublished = item.status !== 'PUBLISHED';
              const noEvalSplit = evalOnly && item.splits.EVAL + item.splits.GOLD === 0;
              return {
                value: item.id,
                label: `${item.version} · ${item.sampleCount} 条样本`,
                disabled: unpublished || noEvalSplit,
                reason: unpublished
                  ? '版本尚未发布，发布后才能选用'
                  : noEvalSplit
                    ? '该版本没有评测分区样本（EVAL/GOLD）'
                    : undefined,
              };
            }),
          };
        }
      }
    },
    getNextPageParam: (last) =>
      last.page * last.pageSize < last.total ? last.page + 1 : undefined,
  });
  const options = query.data?.pages.flatMap((page) => page.items) || [];
  // 插件按类型在前端筛选：当前页可能全被过滤，需要提示继续加载而不是显示「暂无」。
  const filteredOut = kind === 'plugins' && !options.length && query.hasNextPage;
  const resolveEmptyText = () => {
    if (query.isError) {
      return '加载失败，请重试';
    } else if (query.isFetching) {
      return '正在加载…';
    } else if (filteredOut) {
      return '当前页未匹配，点「加载更多」继续查找';
    } else {
      return '暂无可选记录';
    }
  };

  return (
    <div>
      <Select
        {...props}
        showSearch
        onSearch={setSearch}
        filterOption={false}
        options={options}
        loading={query.isFetching}
        disabled={props.disabled || !ready || (kind === 'versions' && !datasetId)}
        style={{ width: '100%', ...props.style }}
        placeholder={props.placeholder || (kind === 'versions' ? '搜索版本号并选择' : '请选择')}
        notFoundContent={resolveEmptyText()}
        optionRender={(option) => {
          const data = option.data as Option;
          return (
            <div className="resource-option">
              <span>{data.label}</span>
              {data.disabled && data.reason && (
                <small className="resource-option-reason">{data.reason}</small>
              )}
            </div>
          );
        }}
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
