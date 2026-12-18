import { useRef, useState } from 'react';
import {
  Alert,
  App,
  Descriptions,
  Checkbox,
  Form,
  Input,
  InputNumber,
  Modal,
  Progress,
  Select,
} from 'antd';
import { Link, useNavigate } from 'react-router-dom';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import {
  DataTable,
  ListToolbar,
  PermissionButton,
  StatusTag,
  plusIcon,
  useListState,
} from '../components/common';
import { PollStatus } from '../components/PollStatus';
import { ListPage } from '../components/templates';
import { ResourceSelect } from '../components/ResourceSelect';
import { useDangerAction } from '../components/DangerAction';
import { Wizard, type WizardItem } from '../components/Wizard';
import { formatDate, formatNumber, isTerminalStatus } from '../lib/pipeline';
import { statusMeta } from '../lib/labels';
import { statusSchema, type EvalTask, type Status } from '../services/contracts';

/** 向导表单值；提交时再映射为后端 createTask 的参数。 */
type EvalForm = {
  name: string;
  suiteId: string;
  sutIds: string[];
  concurrency: number;
  samplingPercent: number;
  tokenBudget: number;
  repeatN?: number;
  performanceMode?: boolean;
  commitSha?: string;
};

const FORM_DEFAULTS: Partial<EvalForm> = {
  concurrency: 8,
  samplingPercent: 100,
  repeatN: 1,
  performanceMode: false,
};

export default function Evaluations() {
  const { projectId, can } = useWorkspace();
  const client = useQueryClient();
  const navigate = useNavigate();
  const { message } = App.useApp();
  const list = useListState();
  const status = list.filterOf('status');
  const query = useProjectQuery(
    ['evaluations', list.page, list.query, list.pageSize, status],
    (p, signal) =>
      api.tasks(
        p,
        list.page,
        list.query,
        signal,
        list.pageSize,
        status ? (status as Status) : undefined,
      ),
    {
      poll: true,
      // 列表内全部任务到达终态后立即停止轮询。
      pollWhile: (page) => !page || page.items.some((task) => !isTerminalStatus(task.status)),
    },
  );
  // 套件与被测对象名称映射：后端列表暂不返回名称（BE-2），这里各拉一页做映射。
  const suiteOptions = useProjectQuery(['suite-options'], (p, signal) =>
    api.suites(p, 1, '', signal, 100),
  );
  const sutOptions = useProjectQuery(['sut-options'], (p, signal) =>
    api.suts(p, 1, '', signal, 100),
  );
  const suiteNames = new Map(suiteOptions.data?.items.map((item) => [item.id, item.name]));
  const sutNames = new Map(
    sutOptions.data?.items.map((item) => [item.id, `${item.name} / ${item.version}`]),
  );
  const nameOf = (map: Map<string, string | undefined>, id: string) =>
    map.get(id) ?? `…${id.slice(-6)}`;
  const [selected, setSelected] = useState<string[]>([]);
  const [open, setOpen] = useState(false);
  const [step, setStep] = useState(0);
  const [createError, setCreateError] = useState<unknown>();
  const [form] = Form.useForm<EvalForm>();
  /** 上一次成功发起的参数，支持「沿用上次参数再次发起」。 */
  const lastParams = useRef<EvalForm | undefined>(undefined);
  const danger = useDangerAction();

  // 步骤切换会卸载对应字段：这里由 Form.onValuesChange 同步到本地状态，保证后续步骤还能读到。
  const [suiteId, setSuiteId] = useState<string>();
  const [sutIds, setSutIds] = useState<string[]>([]);
  const [samplingPercent, setSamplingPercent] = useState(100);
  const [tokenBudget, setTokenBudget] = useState(0);
  const [repeatN, setRepeatN] = useState(1);
  const selectedSuite = useProjectQuery(
    ['suite', suiteId],
    (p, signal) => api.suite(p, suiteId!, signal),
    { enabled: !!suiteId },
  ).data;
  const suiteVersion = useProjectQuery(
    ['eval-suite-version', selectedSuite?.datasetId, selectedSuite?.datasetVersionId],
    (p, signal) =>
      api.version(p, selectedSuite!.datasetId, selectedSuite!.datasetVersionId, signal),
    { enabled: !!selectedSuite },
  );
  const versionDetail = suiteVersion.data;
  // 预估样本 = 套件版本样本数 × 抽样比例 × 被测版本数；只做算术，不臆造单价。
  const estimatedSamples = versionDetail
    ? Math.round(versionDetail.sampleCount * (samplingPercent / 100)) * Math.max(1, sutIds.length)
    : undefined;
  const quota = useProjectQuery(['quota'], api.quota);
  const remainingTokens = quota.data
    ? quota.data.monthlyTokenLimit - quota.data.monthlyTokensUsed - quota.data.monthlyTokensReserved
    : undefined;

  const steps: WizardItem[] = [
    { key: 'suite', title: '选择套件', description: '名称与评测标准', fields: ['name', 'suiteId'] },
    { key: 'suts', title: '选择被测对象', description: '参与评测的服务版本', fields: ['sutIds'] },
    {
      key: 'params',
      title: '执行参数',
      description: '并发、抽样与预算',
      fields: [
        'concurrency',
        'samplingPercent',
        'tokenBudget',
        'repeatN',
        'commitSha',
        'performanceMode',
      ],
    },
    { key: 'confirm', title: '确认发起', description: '核对后提交' },
  ];

  const openWizard = () => {
    const initial = lastParams.current ?? FORM_DEFAULTS;
    setStep(0);
    setCreateError(undefined);
    setSuiteId(initial.suiteId);
    setSutIds(initial.sutIds ?? []);
    setSamplingPercent(initial.samplingPercent ?? 100);
    setTokenBudget(initial.tokenBudget ?? 0);
    setRepeatN(initial.repeatN ?? 1);
    form.resetFields();
    form.setFieldsValue(initial);
    setOpen(true);
  };

  const create = useMutation({
    mutationFn: (values: EvalForm) =>
      api.createTask(projectId, {
        name: values.name,
        suiteId: values.suiteId,
        sutIds: values.sutIds,
        concurrency: values.concurrency,
        samplingRate: values.samplingPercent / 100,
        tokenBudget: values.tokenBudget,
        repeatN: values.repeatN && values.repeatN > 1 ? values.repeatN : undefined,
        performanceMode: values.performanceMode,
        commitSha: values.commitSha || undefined,
      }),
    onSuccess: (result, values) => {
      lastParams.current = values;
      void message.success('评测已发起，进度见任务详情');
      setOpen(false);
      void navigate(`/evaluations/${encodeURIComponent(result.id)}`);
    },
    onError: (error) => {
      setCreateError(error);
      void client.invalidateQueries({ queryKey: ['project', projectId, 'evaluations'] });
    },
  });

  async function batchCancel() {
    const results = await Promise.allSettled(
      selected.map((id) => api.taskAction(projectId, id, 'cancel')),
    );
    const failed = results.filter((item) => item.status === 'rejected');
    setSelected([]);
    void query.refetch();
    if (failed.length) {
      const first = failed[0] as PromiseRejectedResult;
      throw new Error(
        `已提交 ${results.length - failed.length} 个，${failed.length} 个失败：${errorMessage(first.reason)}`,
      );
    }
    void message.success(`已提交取消 ${results.length} 个任务`);
  }
  return (
    <>
      <ListPage
        title="评测任务"
        description="固定数据、套件与被测版本，运行一次可复现的质量评测。"
        primaryAction={
          <PermissionButton
            permission="EVAL_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={openWizard}
          >
            发起评测
          </PermissionButton>
        }
        secondaryActions={
          selected.length ? (
            <PermissionButton
              permission="EVAL_WRITE"
              danger
              onClick={() =>
                danger({
                  title: `取消选中的 ${selected.length} 个任务？`,
                  impact:
                    '已完成的样本结果会保留，未执行部分不再运行；取消后不可恢复，需要重新发起评测。',
                  okText: '取消任务',
                  onConfirm: batchCancel,
                })
              }
            >
              取消选中（{selected.length}）
            </PermissionButton>
          ) : undefined
        }
        toolbar={
          <ListToolbar
            search={list.query}
            onSearch={list.setQuery}
            onRefresh={query.refetch}
            refreshing={query.isFetching}
            extra={
              <>
                <Select
                  aria-label="按状态筛选评测任务"
                  allowClear
                  placeholder="全部状态"
                  style={{ width: 150 }}
                  value={status || undefined}
                  onChange={(value) => list.setFilter('status', value ?? '')}
                  options={statusSchema.options.map((item) => ({
                    value: item,
                    label: statusMeta[item].label,
                  }))}
                />
                <PollStatus
                  query={query}
                  active={!!query.data?.items.some((task) => !isTerminalStatus(task.status))}
                  label="评测任务"
                />
              </>
            }
          />
        }
      >
        <DataTable<EvalTask>
          query={query}
          page={list.page}
          setPage={list.setPage}
          pageSize={list.pageSize}
          setPageSize={list.setPageSize}
          rowSelection={{
            selectedRowKeys: selected,
            onChange: (keys) => setSelected(keys as string[]),
            // 终态任务不可取消，直接禁用勾选，避免批量操作必然失败。
            getCheckboxProps: (row) => ({
              disabled: !(row.cancellable ?? !isTerminalStatus(row.status)),
            }),
          }}
          emptyText="暂无评测任务，选择套件与被测对象发起首次评测。"
          emptyDescription="发起前请确认已有已发布的数据版本、可用的被测对象与评测套件。"
          emptyAction={
            can('EVAL_WRITE') ? (
              <PermissionButton
                permission="EVAL_WRITE"
                type="primary"
                icon={plusIcon}
                onClick={openWizard}
              >
                发起评测
              </PermissionButton>
            ) : (
              <span className="muted">需要评测写入权限，请联系项目管理员。</span>
            )
          }
          columns={[
            {
              title: '任务名称',
              dataIndex: 'name',
              render: (name, row) => (
                <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>{name}</Link>
              ),
            },
            { title: '状态', dataIndex: 'status', render: (value) => <StatusTag status={value} /> },
            {
              title: '评测套件',
              dataIndex: 'suiteId',
              render: (id: string) => nameOf(suiteNames, id),
            },
            {
              title: '被测对象',
              dataIndex: 'sutIds',
              render: (ids: string[]) => {
                const shown = ids
                  .slice(0, 2)
                  .map((id) => nameOf(sutNames, id))
                  .join('、');
                return ids.length > 2 ? `${shown} +${ids.length - 2}` : shown;
              },
            },
            {
              title: '执行进度',
              render: (_, row) => (
                <div style={{ minWidth: 150 }}>
                  <Progress
                    percent={row.progress}
                    status={row.status === 'FAILED' ? 'exception' : undefined}
                    size="small"
                  />
                  <small className="muted">
                    {formatNumber(row.completedSamples)} / {formatNumber(row.totalSamples)} 条
                  </small>
                </div>
              ),
            },
            { title: '创建时间', dataIndex: 'createdAt', render: formatDate },
            {
              title: '操作',
              render: (_, row) => (
                <Link to={`/evaluations/${encodeURIComponent(row.id)}`}>
                  {row.status === 'SUCCEEDED' ? '查看报告' : '查看任务'}
                </Link>
              ),
            },
          ]}
        />
      </ListPage>
      <Modal
        open={open}
        title="发起评测任务"
        width={760}
        footer={null}
        destroyOnHidden
        maskClosable={!create.isPending}
        onCancel={() => {
          if (!create.isPending) {
            setOpen(false);
          }
        }}
      >
        <Form<EvalForm>
          form={form}
          layout="vertical"
          initialValues={FORM_DEFAULTS}
          onValuesChange={(changed: Partial<EvalForm>) => {
            if ('suiteId' in changed) {
              setSuiteId(changed.suiteId);
            }
            if ('sutIds' in changed) {
              setSutIds(changed.sutIds ?? []);
            }
            if ('samplingPercent' in changed) {
              setSamplingPercent(changed.samplingPercent ?? 100);
            }
            if ('tokenBudget' in changed) {
              setTokenBudget(changed.tokenBudget ?? 0);
            }
            if ('repeatN' in changed) {
              setRepeatN(changed.repeatN ?? 1);
            }
          }}
          disabled={create.isPending}
        >
          <Wizard
            items={steps}
            step={step}
            setStep={setStep}
            form={form}
            submitting={create.isPending}
            error={createError}
            finishText="发起评测"
            // 前三步已逐步校验；确认页读取整个保留表单，包含已卸载步骤的值。
            onFinish={() => create.mutate(form.getFieldsValue(true) as EvalForm)}
            onLeave={() => setOpen(false)}
          >
            {step === 0 && (
              <>
                <Form.Item
                  name="name"
                  label="任务名称"
                  rules={[{ required: true, whitespace: true, max: 80 }]}
                >
                  <Input maxLength={80} />
                </Form.Item>
                <Form.Item name="suiteId" label="评测套件" rules={[{ required: true }]}>
                  <ResourceSelect kind="suites" />
                </Form.Item>
                {selectedSuite && (
                  <p className="form-hint">
                    数据版本 …{selectedSuite.datasetVersionId.slice(-6)}；
                    {versionDetail
                      ? `共 ${formatNumber(versionDetail.sampleCount)} 条样本`
                      : '正在读取样本数…'}
                  </p>
                )}
              </>
            )}
            {step === 1 && (
              <>
                <Form.Item
                  name="sutIds"
                  label="被测对象版本（可多选）"
                  rules={[{ required: true }]}
                >
                  <ResourceSelect kind="suts" mode="multiple" />
                </Form.Item>
                <Alert
                  type="info"
                  showIcon
                  message="未通过连通测试的服务版本仍可提交，但可能整批失败；建议先在被测对象详情页测试连接。"
                />
              </>
            )}
            {step === 2 && (
              <>
                <div className="form-columns">
                  <Form.Item name="concurrency" label="并发数" rules={[{ required: true }]}>
                    <InputNumber min={1} max={32} precision={0} style={{ width: '100%' }} />
                  </Form.Item>
                  <Form.Item
                    name="samplingPercent"
                    label="抽样比例（%）"
                    rules={[{ required: true }]}
                  >
                    <InputNumber min={1} max={100} precision={0} style={{ width: '100%' }} />
                  </Form.Item>
                </div>
                <div className="form-columns">
                  <Form.Item
                    name="tokenBudget"
                    label="每个被测版本的 Token 预算"
                    rules={[{ required: true }]}
                    extra="请输入正整数。预算耗尽后停止分发，已发出的请求按实际用量结算。"
                  >
                    <InputNumber min={1} precision={0} style={{ width: '100%' }} />
                  </Form.Item>
                  <Form.Item
                    name="repeatN"
                    label="每题重复采样次数（repeatN）"
                    extra=">1 时按独立槽位采样并汇总均值、标准差、pass@k 与 pass^k。"
                  >
                    <InputNumber min={1} max={10} precision={0} style={{ width: '100%' }} />
                  </Form.Item>
                </div>
                <Form.Item name="performanceMode" valuePropName="checked">
                  <Checkbox>性能验收（绕过预测缓存，工程指标门禁必选）</Checkbox>
                </Form.Item>
                <Form.Item
                  name="commitSha"
                  label="发布提交 SHA（普通评测可留空）"
                  dependencies={['samplingPercent']}
                  rules={[
                    {
                      pattern: /^([a-f0-9]{40}|[a-f0-9]{64})$/,
                      message: '请输入 40 或 64 位小写十六进制提交 SHA',
                    },
                    ({ getFieldValue }) => ({
                      validator: (_, value) =>
                        !value || getFieldValue('samplingPercent') === 100
                          ? Promise.resolve()
                          : Promise.reject(new Error('发布评测要求全量抽样')),
                    }),
                  ]}
                  extra="门禁候选须与所选 SUT 的登记版本一致，并使用 100% 样本。"
                >
                  <Input maxLength={64} />
                </Form.Item>
                <div className="wizard-estimate">
                  {estimatedSamples === undefined || !versionDetail ? (
                    <p>预计样本数：选择套件后按版本样本数与抽样比例计算。</p>
                  ) : (
                    <p>
                      预计样本 <strong>{formatNumber(estimatedSamples)}</strong> 条 = 版本样本{' '}
                      {formatNumber(versionDetail.sampleCount)} 条 × 抽样 {samplingPercent}% ×{' '}
                      {Math.max(1, sutIds.length)} 个被测版本。
                    </p>
                  )}
                  <p>Token 成本以实际执行为准；本页只展示预算上限与配额余量。</p>
                  {remainingTokens !== undefined && (
                    <p>
                      本月剩余 Token 额度：<strong>{formatNumber(remainingTokens)}</strong>
                      {tokenBudget > 0 &&
                        tokenBudget * Math.max(1, sutIds.length) > remainingTokens && (
                          <span className="estimate-warning">（预算合计可能超出剩余额度）</span>
                        )}
                    </p>
                  )}
                </div>
              </>
            )}
            {step === 3 && (
              <>
                <Descriptions
                  column={1}
                  size="small"
                  items={[
                    {
                      key: 'name',
                      label: '任务名称',
                      children: form.getFieldValue('name') || '—',
                    },
                    {
                      key: 'suite',
                      label: '评测套件',
                      children: nameOf(suiteNames, suiteId ?? ''),
                    },
                    {
                      key: 'suts',
                      label: '被测版本',
                      children: sutIds.map((id) => nameOf(sutNames, id)).join('、') || '—',
                    },
                    {
                      key: 'samples',
                      label: '预计样本',
                      children:
                        estimatedSamples === undefined
                          ? '以实际执行为准'
                          : `${formatNumber(estimatedSamples)} 条`,
                    },
                    {
                      key: 'mode',
                      label: '预测缓存',
                      children: form.getFieldValue('performanceMode') ? '绕过' : '允许复用',
                    },
                    {
                      key: 'commit',
                      label: '发布提交',
                      children: form.getFieldValue('commitSha') || '普通评测',
                    },
                    { key: 'sampling', label: '抽样比例', children: `${samplingPercent}%` },
                    { key: 'repeatN', label: '每题重复采样', children: `${repeatN} 次` },
                    {
                      key: 'budget',
                      label: '单版本 Token 预算',
                      children: formatNumber(tokenBudget),
                    },
                  ]}
                />
                <Alert
                  type="info"
                  showIcon
                  message="提交使用幂等键，重复点击不会重复创建任务；实际并发与预算受项目配额约束。"
                />
              </>
            )}
          </Wizard>
        </Form>
      </Modal>
    </>
  );
}
