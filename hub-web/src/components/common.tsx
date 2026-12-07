import { useEffect, useRef, useState, type ReactNode } from 'react';
import {
  Alert,
  App,
  Button,
  Empty,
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
import { useWorkspace, errorMessage } from '../context';
import type { Page, Status, Permission } from '../services/contracts';
import { formatNumber } from '../lib/pipeline';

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

const statusNames: Record<Status, [string, string]> = {
  DRAFT: ['草稿', 'default'],
  PENDING: ['待处理', 'default'],
  QUEUED: ['排队中', 'gold'],
  RUNNING: ['运行中', 'processing'],
  PAUSED: ['已暂停', 'default'],
  SUCCEEDED: ['已完成', 'success'],
  FAILED: ['失败', 'error'],
  CANCELLED: ['已取消', 'default'],
  PUBLISHED: ['已发布', 'blue'],
  PASSED: ['通过', 'success'],
  BLOCKED: ['已阻断', 'error'],
  ACTIVE: ['可用', 'success'],
  DISABLED: ['已停用', 'default'],
  APPROVED: ['已批准', 'success'],
  REJECTED: ['已拒绝', 'error'],
};

export function StatusTag({ status }: { status: Status }) {
  const [label, color] = statusNames[status];
  return <Tag color={color}>{label}</Tag>;
}

export function ErrorPanel({ error, retry }: { error: unknown; retry?: () => unknown }) {
  return (
    <Alert
      className="error-panel"
      showIcon
      type="error"
      message="数据加载失败"
      description={errorMessage(error)}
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
}: {
  title: string;
  description?: string;
  action?: ReactNode;
}) {
  return (
    <div className="empty-state">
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
  ...props
}: React.ComponentProps<typeof Button> & { permission: Permission }) {
  const { can, ready } = useWorkspace();
  return (
    <Button
      {...props}
      disabled={props.disabled || !ready || !can(permission)}
      title={!can(permission) ? '当前账号没有此操作权限' : undefined}
    />
  );
}

export function useListState() {
  const [page, setPage] = useState(1);
  const [query, setQuery] = useState('');
  return {
    page,
    setPage,
    query,
    setQuery: (value: string) => {
      setPage(1);
      setQuery(value);
    },
  };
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
  return (
    <div className="list-toolbar">
      <div>
        {onSearch && (
          <Input.Search
            prefix={<Search size={16} />}
            placeholder="按名称搜索"
            allowClear
            value={input}
            onChange={(event) => {
              setInput(event.target.value);
              if (!event.target.value) {
                onSearch('');
              }
            }}
            onSearch={onSearch}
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
  emptyText = '暂无记录',
  rowKey = 'id',
  ...props
}: {
  query: UseQueryResult<Page<T>>;
  columns: TableProps<T>['columns'];
  page: number;
  setPage: (page: number) => void;
  emptyText?: string;
  rowKey?: TableProps<T>['rowKey'];
} & Omit<TableProps<T>, 'dataSource' | 'columns' | 'pagination'>) {
  return (
    <QueryState query={query}>
      {(data) => (
        <Table<T>
          {...props}
          rowKey={rowKey}
          columns={columns}
          dataSource={data.items}
          scroll={{ x: 'max-content' }}
          locale={{
            emptyText: <Empty description={emptyText} image={Empty.PRESENTED_IMAGE_SIMPLE} />,
          }}
          pagination={{
            current: page,
            pageSize: data.pageSize,
            total: data.total,
            onChange: setPage,
            showSizeChanger: false,
            showTotal: (total) => `共 ${formatNumber(total)} 条`,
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
}: {
  name?: string;
  label?: string;
}) {
  return (
    <Form.Item
      name={name}
      label={label}
      initialValue="{}"
      rules={[
        { required: true },
        {
          validator: async (_, value) => {
            const data: unknown = JSON.parse(value);
            if (!data || typeof data !== 'object' || Array.isArray(data)) {
              throw new Error('请输入有效 JSON 对象');
            }
          },
        },
      ]}
    >
      <Input.TextArea rows={5} spellCheck={false} className="code-input" />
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
      void message.success(`${submitText}成功`);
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
        {error !== undefined && <ErrorPanel error={error} />}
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
    let disposed = false;
    let instance: import('echarts').ECharts | undefined;
    const observer = new ResizeObserver(() => instance?.resize());
    if (ref.current) {
      observer.observe(ref.current);
    }
    void import('../lib/charts').then(({ echarts }) => {
      if (disposed || !ref.current) {
        return;
      }
      instance = echarts.init(ref.current);
      instance.setOption({
        ...option,
        animation: !window.matchMedia('(prefers-reduced-motion: reduce)').matches,
      });
    });
    return () => {
      disposed = true;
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
