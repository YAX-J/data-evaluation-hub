import { useEffect, useRef, useState, type ReactNode } from 'react';
import {
  Alert,
  App,
  Button,
  Form,
  Input,
  Modal,
  Result,
  Skeleton,
  Table,
  Tag,
  type TableProps,
  type FormInstance,
} from 'antd';
import { useMutation, useQueryClient, type UseQueryResult } from '@tanstack/react-query';
import { Database, Plus, RefreshCw, Search } from 'lucide-react';
import type { EChartsOption } from 'echarts';
import { useWorkspace, errorMessage, errorDetail } from '../context';
import { BlockedAction, type BlockReason } from './BlockedAction';
import type { Page, Status, Permission } from '../services/contracts';
import { formatNumber } from '../lib/pipeline';
import { statusMeta } from '../lib/labels';
import { parseJsonObjectSafe } from '../lib/json';
import { JsonEditor } from './JsonEditor';
import { PAGE_SIZE_OPTIONS, useListQuery } from '../lib/listState';

export function PageHeader({
  title,
  description,
  action,
}: {
  title: string;
  description: string;
  action?: ReactNode;
}) {
  return (
    <div className="page-heading">
      <div>
        <h1>{title}</h1>
        <p>{description}</p>
      </div>
      <div className="page-actions">{action}</div>
    </div>
  );
}

export function StatusTag({ status }: { status: Status }) {
  const meta = statusMeta[status];
  return <Tag color={meta.color}>{meta.label}</Tag>;
}

export function ErrorPanel({
  error,
  retry,
  title = '数据加载失败',
}: {
  error: unknown;
  retry?: () => unknown;
  /** 保存等写操作使用「保存失败」，避免把写失败说成加载失败。 */
  title?: string;
}) {
  return (
    <Alert
      className="error-panel"
      showIcon
      type="error"
      message={title}
      description={
        <div>
          <p>{errorMessage(error)}</p>
          <details className="error-detail">
            <summary>技术详情</summary>
            <pre>{errorDetail(error)}</pre>
          </details>
        </div>
      }
      action={
        retry && (
          <Button size="small" onClick={() => retry()}>
            重新加载
          </Button>
        )
      }
    />
  );
}

export function QueryState<T>({
  query,
  children,
  empty = false,
  emptyText = '暂无数据',
  action,
}: {
  query: UseQueryResult<T>;
  children: (data: T) => ReactNode;
  empty?: boolean;
  emptyText?: string;
  action?: ReactNode;
}) {
  const { ready } = useWorkspace();
  if (!ready) {
    return (
      <EmptyState
        title="选择项目后开始工作"
        description="连接控制面并选择有权限的项目，查看该空间的数据与任务。"
      />
    );
  }
  if (query.isPending) {
    return <Skeleton active paragraph={{ rows: 5 }} className="panel" />;
  }
  if (query.isError) {
    return <ErrorPanel error={query.error} retry={query.refetch} />;
  }
  if (empty) {
    return <EmptyState title={emptyText} action={action} />;
  }
  return children(query.data);
}

export function EmptyState({
  title,
  description,
  action,
  compact = false,
}: {
  title: string;
  description?: string;
  action?: ReactNode;
  /** 表格内空态使用紧凑版，避免一屏只剩留白。 */
  compact?: boolean;
}) {
  return (
    <div className={`empty-state${compact ? ' empty-state--compact' : ''}`}>
      <div className="empty-icon">
        <Database size={27} strokeWidth={1.4} />
      </div>
      <h3>{title}</h3>
      {description && <p>{description}</p>}
      {action}
    </div>
  );
}

export function PermissionButton({
  permission,
  blockedReasons,
  ...props
}: React.ComponentProps<typeof Button> & {
  permission: Permission;
  /** 除权限之外的其他禁用原因，统一进入可解释气泡。 */
  blockedReasons?: BlockReason[];
}) {
  const { can, ready } = useWorkspace();
  const missingPermission = !can(permission);
  const reasons: BlockReason[] = [
    ...(missingPermission ? [{ ok: false, text: '当前账号没有此操作权限' }] : []),
    ...(blockedReasons ?? []),
  ];
  const blocked = props.disabled || !ready || missingPermission;
  const button = (
    <Button
      {...props}
      disabled={blocked}
      title={missingPermission ? '当前账号没有此操作权限' : undefined}
    />
  );
  if (!blocked) {
    return button;
  }
  return (
    <BlockedAction disabled reasons={reasons}>
      {button}
    </BlockedAction>
  );
}

export function useListState() {
  // 兼容既有调用：内部改为 URL 驱动，返回、刷新与分享链接都能还原筛选。
  return useListQuery();
}

export function ListToolbar({
  search,
  onSearch,
  onRefresh,
  refreshing,
  extra,
}: {
  search?: string;
  onSearch?: (value: string) => void;
  onRefresh: () => unknown;
  refreshing?: boolean;
  extra?: ReactNode;
}) {
  const [input, setInput] = useState(search || '');
  useEffect(() => setInput(search || ''), [search]);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  // 输入 300ms 后再筛选，避免每敲一个字都发一次请求；回车仍立即触发。
  const handleChange = (value: string) => {
    setInput(value);
    if (timer.current) {
      clearTimeout(timer.current);
    }
    if (!value) {
      onSearch?.('');
      return;
    }
    timer.current = setTimeout(() => onSearch?.(value), 300);
  };
  useEffect(
    () => () => {
      if (timer.current) {
        clearTimeout(timer.current);
      }
    },
    [],
  );
  return (
    <div className="list-toolbar">
      <div>
        {onSearch && (
          <Input.Search
            prefix={<Search size={16} />}
            placeholder="按名称搜索"
            aria-label="按名称搜索"
            allowClear
            value={input}
            onChange={(event) => handleChange(event.target.value)}
            onSearch={(value) => {
              if (timer.current) {
                clearTimeout(timer.current);
              }
              onSearch(value);
            }}
            className="search-field"
          />
        )}
        {extra}
      </div>
      <Button icon={<RefreshCw size={15} />} loading={refreshing} onClick={() => onRefresh()}>
        刷新
      </Button>
    </div>
  );
}

export function DataTable<T extends object>({
  query,
  columns,
  page,
  setPage,
  pageSize,
  setPageSize,
  emptyText = '暂无记录',
  emptyDescription,
  emptyAction,
  rowKey = 'id',
  ...props
}: {
  query: UseQueryResult<Page<T>>;
  columns: TableProps<T>['columns'];
  page: number;
  setPage: (page: number) => void;
  /** 不传时沿用服务端返回的页大小，并隐藏页大小切换。 */
  pageSize?: number;
  setPageSize?: (pageSize: number) => void;
  emptyText?: string;
  emptyDescription?: string;
  /** 空态主行动（新增、发起评测等），仅在有权限时由调用方传入。 */
  emptyAction?: ReactNode;
  rowKey?: TableProps<T>['rowKey'];
} & Omit<TableProps<T>, 'dataSource' | 'columns' | 'pagination'>) {
  const currentSize = pageSize ?? 20;
  const changePage = (nextPage: number, nextSize: number) => {
    if (setPageSize && nextSize !== currentSize) {
      setPageSize(nextSize);
      setPage(1);
    } else {
      setPage(nextPage);
    }
    // 翻页后回到列表顶部，避免停留在上一页的滚动位置。
    window.scrollTo({ top: 0, behavior: 'smooth' });
  };
  return (
    <QueryState query={query}>
      {(data) => (
        <Table<T>
          {...props}
          size="small"
          rowKey={rowKey}
          columns={columns}
          dataSource={data.items}
          scroll={{ x: 'max-content' }}
          locale={{
            emptyText: (
              <EmptyState
                title={emptyText}
                description={emptyDescription}
                action={emptyAction}
                compact
              />
            ),
          }}
          pagination={{
            current: page,
            pageSize: currentSize,
            total: data.total,
            pageSizeOptions: PAGE_SIZE_OPTIONS.map(String),
            showSizeChanger: !!setPageSize,
            showTotal: (total) => `共 ${formatNumber(total)} 条`,
            onChange: changePage,
          }}
        />
      )}
    </QueryState>
  );
}

export function JsonView({ value }: { value: unknown }) {
  return <pre className="json-view">{JSON.stringify(value, null, 2)}</pre>;
}

export function JsonField({
  name = 'config',
  label = '参数配置',
  required = true,
}: {
  name?: string;
  label?: string;
  /** 可选字段（如字段映射契约）允许留空。 */
  required?: boolean;
}) {
  return (
    <Form.Item
      name={name}
      label={label}
      initialValue={required ? '{}' : ''}
      rules={[
        {
          validator: async (_, value) => {
            const text = String(value ?? '');
            if (!text.trim() && !required) {
              return;
            }
            const parsed = parseJsonObjectSafe(text);
            if (!parsed.ok) {
              throw new Error(parsed.error);
            }
          },
        },
      ]}
    >
      <JsonEditor label={label} />
    </Form.Item>
  );
}

export function CreateModal<T extends object, R>({
  open,
  onClose,
  title,
  mutation,
  children,
  initialValues,
  submitText = '创建',
  successMessage,
  onSuccess,
  width = 560,
}: {
  open: boolean;
  onClose: () => void;
  title: string;
  mutation: (values: T) => Promise<R>;
  children: ReactNode | ((form: FormInstance<T>) => ReactNode);
  initialValues?: Partial<T>;
  submitText?: string;
  /** 异步操作需要自定义成功文案时传入（如「判定已提交」）。 */
  successMessage?: string;
  onSuccess?: (result: R) => void;
  width?: number;
}) {
  const [form] = Form.useForm<T>();
  const { message } = App.useApp();
  const client = useQueryClient();
  const { projectId } = useWorkspace();
  const currentProject = useRef(projectId);
  currentProject.current = projectId;
  const [error, setError] = useState<unknown>();
  const latestInitialValues = useRef(initialValues);
  latestInitialValues.current = initialValues;
  useEffect(() => {
    if (!open) {
      return;
    }
    // 每次打开使用最新服务端快照；只在打开边界重置，后台刷新不会覆盖正在输入的内容。
    form.resetFields();
    form.setFieldsValue(
      (latestInitialValues.current || {}) as Parameters<FormInstance<T>['setFieldsValue']>[0],
    );
    setError(undefined);
  }, [open, form]);
  const operation = useMutation({
    mutationFn: mutation,
    onMutate: () => {
      setError(undefined);
      return { projectId };
    },
    onSuccess: (result, _, context) => {
      void client.invalidateQueries({ queryKey: ['project', context.projectId] });
      void client.invalidateQueries({ queryKey: ['projects'] });
      if (currentProject.current !== context.projectId) {
        return;
      }
      void message.success(successMessage ?? `${submitText}成功`);
      onSuccess?.(result);
      form.resetFields();
      onClose();
    },
    onError: setError,
  });
  return (
    <Modal
      open={open}
      title={title}
      onCancel={() => {
        if (!operation.isPending) {
          form.resetFields();
          setError(undefined);
          onClose();
        }
      }}
      onOk={() => form.submit()}
      okText={submitText}
      cancelText="取消"
      confirmLoading={operation.isPending}
      closable={!operation.isPending}
      maskClosable={!operation.isPending}
      destroyOnHidden
      width={width}
    >
      <Form<T>
        form={form}
        layout="vertical"
        initialValues={initialValues}
        onFinish={(values) => operation.mutate(values)}
        disabled={operation.isPending}
      >
        {error !== undefined && <ErrorPanel title="保存失败" error={error} />}
        {typeof children === 'function' ? children(form) : children}
      </Form>
    </Modal>
  );
}

export function NameFields() {
  return (
    <>
      <Form.Item
        name="name"
        label="名称"
        rules={[
          { required: true, whitespace: true, max: 80, message: '请输入名称（最多 80 个字符）' },
        ]}
      >
        <Input maxLength={80} />
      </Form.Item>
      <Form.Item name="description" label="描述" initialValue="" rules={[{ max: 1000 }]}>
        <Input.TextArea rows={3} maxLength={1000} showCount />
      </Form.Item>
    </>
  );
}

/** 暗色下覆盖坐标轴网格与标签颜色；图表色板由页面传入，不在此改。 */
function darkenAxis(value: any): any {
  const fix = (item: any): any =>
    item && typeof item === 'object'
      ? {
          ...item,
          axisLine: {
            ...item.axisLine,
            lineStyle: { ...item.axisLine?.lineStyle, color: '#2c3646' },
          },
          axisLabel: { ...item.axisLabel, color: '#8f9cb0' },
          splitLine: {
            ...item.splitLine,
            lineStyle: { ...item.splitLine?.lineStyle, color: '#242e3e' },
          },
        }
      : item;
  return Array.isArray(value) ? value.map(fix) : fix(value);
}

export function Chart({
  option,
  label,
  height = 300,
}: {
  option: EChartsOption;
  label: string;
  height?: number;
}) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const element = ref.current;
    if (!element) {
      return;
    }
    let disposed = false;
    let started = false;
    let instance: import('echarts').ECharts | undefined;
    // 图表进入视口后才加载 echarts：首屏不需要图表的页面不再下载 500KB+ 的图表包。
    const start = async () => {
      if (started) {
        return;
      }
      started = true;
      const { echarts } = await import('../lib/charts');
      if (disposed || !element) {
        return;
      }
      instance = echarts.init(element);
      const source = option as any;
      const dark = document.documentElement.dataset.theme === 'dark';
      instance.setOption({
        ...(dark
          ? {
              ...source,
              xAxis: darkenAxis(source.xAxis),
              yAxis: darkenAxis(source.yAxis),
              legend: { ...source.legend, textStyle: { color: '#aab6c8' } },
            }
          : option),
        animation: !window.matchMedia('(prefers-reduced-motion: reduce)').matches,
      });
      intersection.disconnect();
    };
    const intersection = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) {
          void start();
        }
      },
      { rootMargin: '200px' },
    );
    intersection.observe(element);
    const observer = new ResizeObserver(() => instance?.resize());
    observer.observe(element);
    return () => {
      disposed = true;
      intersection.disconnect();
      observer.disconnect();
      instance?.dispose();
    };
  }, [option]);
  return <div ref={ref} role="img" aria-label={label} style={{ height, width: '100%' }} />;
}

export function NotFound() {
  return (
    <Result
      status="404"
      title="页面不存在"
      subTitle="请从左侧导航打开工作台。"
      extra={<Button href="/">返回概览</Button>}
    />
  );
}

export const plusIcon = <Plus size={16} />;
