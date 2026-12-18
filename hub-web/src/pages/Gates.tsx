import { useState } from 'react';
import {
  Alert,
  AutoComplete,
  Button,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Select,
  Switch,
  Tabs,
  Tag,
} from 'antd';
import { Link } from 'react-router-dom';
import { Plus, Trash2 } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ListToolbar,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { ListPage } from '../components/templates';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate } from '../lib/pipeline';
import type { Gate } from '../services/contracts';

// 与 docs/api/README.md 的部署配置样例保持一致；控制台只读展示，不提供伪造的绑定写入。
const ciConfigSample = `hub:
  gate:
    ci:
      report-base-url: https://hub.example.test
      bindings:
        release-gitlab:
          provider: gitlab
          project-id: <hub-project-id>
          policy-id: <hub-gate-policy-id>
          secret: \${HUB_RELEASE_GITLAB_WEBHOOK_KEY}
          gitlab-url: https://gitlab.example.test
          gitlab-project-id: "314"
          gitlab-token: \${HUB_RELEASE_GITLAB_COMMENT_TOKEN}
        release-jenkins:
          provider: jenkins
          project-id: <hub-project-id>
          policy-id: <hub-gate-policy-id>
          secret: \${HUB_RELEASE_JENKINS_WEBHOOK_KEY}
          jenkins-job-url: https://ci.example.test/job/release
          jenkins-user: hub-bot
          jenkins-token: \${HUB_RELEASE_JENKINS_COMMENT_TOKEN}`;

function GateTaskFields({ suiteId, baseline = false }: { suiteId?: string; baseline?: boolean }) {
  const form = Form.useFormInstance();
  const taskField = baseline ? 'baselineTaskId' : 'taskId';
  const sutField = baseline ? 'baselineSutId' : 'sutId';
  const taskId = Form.useWatch<string>(taskField, form);
  const task = useProjectQuery(
    ['evaluation', taskId],
    (project, signal) => api.task(project, taskId, signal),
    { enabled: !!taskId },
  );
  const choices = task.data?.sutIds || [];
  return (
    <>
      <Form.Item
        name={taskField}
        label={baseline ? '基线任务' : '待判定的评测任务'}
        rules={baseline ? [] : [{ required: true }]}
      >
        <ResourceSelect
          kind="tasks"
          completedOnly
          suiteId={suiteId}
          disabled={!suiteId}
          allowClear={baseline}
          onChange={() => form.setFieldValue(sutField, undefined)}
        />
      </Form.Item>
      {!baseline && task.data && (
        <Alert
          type={task.data.commitSha ? 'info' : 'warning'}
          message={
            task.data.commitSha
              ? '评测绑定提交 ' + task.data.commitSha
              : '该任务未绑定发布提交，请重新发起全量发布评测。'
          }
        />
      )}
      {choices.length > 1 && (
        <Form.Item
          name={sutField}
          label={baseline ? '基线被测版本' : '候选被测版本'}
          rules={[{ required: true }]}
        >
          <Select options={choices.map((id) => ({ label: id, value: id }))} />
        </Form.Item>
      )}
    </>
  );
}

export default function Gates() {
  const { projectId, can } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['gates', list.page, list.query, list.pageSize], (p, signal) =>
    api.gates(p, list.page, list.query, signal, list.pageSize),
  );
  const [resultPage, setResultPage] = useState(1);
  const results = useProjectQuery(['gate-results', resultPage], (p, signal) =>
    api.gateResults(p, resultPage, signal),
  );
  const [open, setOpen] = useState(false);
  const [editing, setEditing] = useState<Gate>();
  const [evaluate, setEvaluate] = useState<Gate>();
  /** 刚提交的判定记录，用于滚动定位与高亮。 */
  const [highlightResult, setHighlightResult] = useState<string>();
  const operators = { GTE: '≥', LTE: '≤', EQ: '=' };
  // 后端暂无指标清单接口（BE-3）：用最近判定记录里出现过的指标作为候选，仍允许手写。
  const metricCandidates = [
    ...new Set(
      (results.data?.items ?? []).flatMap((row) => row.ruleResults.map((rule) => rule.metric)),
    ),
  ].map((value) => ({ value }));
  return (
    <>
      <ListPage
        title="质量门禁"
        description="用明确的阈值与回归容忍度，为每次发布提供可追溯的判定。"
        panel={false}
        primaryAction={
          <PermissionButton
            permission="GATE_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => {
              setEditing(undefined);
              setOpen(true);
            }}
          >
            新建门禁策略
          </PermissionButton>
        }
      >
        <section className="panel">
          <Tabs
            items={[
              {
                key: 'policies',
                label: '门禁策略',
                children: (
                  <>
                    <ListToolbar
                      search={list.query}
                      onSearch={list.setQuery}
                      onRefresh={query.refetch}
                      refreshing={query.isFetching}
                    />
                    <DataTable<Gate>
                      query={query}
                      page={list.page}
                      setPage={list.setPage}
                      pageSize={list.pageSize}
                      setPageSize={list.setPageSize}
                      emptyText="暂无门禁策略，先明确评测标准与基线。"
                      emptyDescription="先创建评测套件并跑通一次基线评测，再配置阈值与回归容忍度。"
                      emptyAction={
                        can('GATE_WRITE') ? (
                          <PermissionButton
                            permission="GATE_WRITE"
                            type="primary"
                            icon={plusIcon}
                            onClick={() => setOpen(true)}
                          >
                            新建门禁策略
                          </PermissionButton>
                        ) : (
                          <span className="muted">需要门禁写入权限，请联系项目管理员。</span>
                        )
                      }
                      columns={[
                        { title: '策略名称', dataIndex: 'name' },
                        { title: '评测套件', dataIndex: 'suiteId' },
                        {
                          title: '判定规则',
                          dataIndex: 'rules',
                          render: (rules: Gate['rules']) => (
                            <div className="rule-tags">
                              {rules.map((rule, index) => (
                                <Tag key={index}>
                                  {rule.hardBlocker ? '安全红线 / ' : ''}
                                  {rule.metric} {operators[rule.operator]} {rule.threshold}
                                  {rule.maxRegression !== null
                                    ? ` / 回归 ≤ ${rule.maxRegression}`
                                    : ''}
                                  {rule.maxRegressionRatio !== null
                                    ? ` / 相对回归 ≤ ${rule.maxRegressionRatio}`
                                    : ''}
                                </Tag>
                              ))}
                            </div>
                          ),
                        },
                        {
                          title: '状态',
                          dataIndex: 'enabled',
                          render: (enabled) => (
                            <Tag color={enabled ? 'green' : 'default'}>
                              {enabled ? '已启用' : '已停用'}
                            </Tag>
                          ),
                        },
                        { title: '更新时间', dataIndex: 'updatedAt', render: formatDate },
                        {
                          title: '操作',
                          render: (_, row) => (
                            <>
                              <PermissionButton
                                permission="GATE_WRITE"
                                type="link"
                                onClick={() => {
                                  setEditing(row);
                                  setOpen(true);
                                }}
                              >
                                编辑
                              </PermissionButton>
                              <PermissionButton
                                permission="GATE_WRITE"
                                type="link"
                                disabled={!row.enabled}
                                onClick={() => setEvaluate(row)}
                              >
                                执行判定
                              </PermissionButton>
                            </>
                          ),
                        },
                      ]}
                    />
                  </>
                ),
              },
              {
                key: 'results',
                label: '判定记录',
                children: (
                  <>
                    <ListToolbar onRefresh={results.refetch} refreshing={results.isFetching} />
                    <DataTable
                      query={results}
                      page={resultPage}
                      setPage={setResultPage}
                      rowClassName={(row) => (row.id === highlightResult ? 'row-highlight' : '')}
                      expandable={{
                        expandedRowRender: (row) => (
                          <div>
                            <Descriptions
                              size="small"
                              column={{ xs: 1, sm: 2 }}
                              items={[
                                { key: 'sut', label: '候选版本', children: row.sutId || '未提供' },
                                {
                                  key: 'baseline',
                                  label: '基线任务',
                                  children: row.baselineTaskId || '未提供',
                                },
                                {
                                  key: 'commit',
                                  label: '提交 SHA',
                                  children: row.commitSha ? <code>{row.commitSha}</code> : '未提供',
                                },
                                {
                                  key: 'mr',
                                  label: '合并请求',
                                  children: row.mrId || '未提供',
                                },
                                {
                                  key: 'pipeline',
                                  label: '流水线地址',
                                  children: row.pipelineUrl ? (
                                    <a href={row.pipelineUrl} target="_blank" rel="noreferrer">
                                      查看流水线
                                    </a>
                                  ) : (
                                    '未提供'
                                  ),
                                },
                              ]}
                            />
                            {row.ruleResults.map((rule) => (
                              <div key={rule.ruleId}>
                                <Tag>{rule.status}</Tag> {rule.metric} · {rule.ruleId} · 当前{' '}
                                {rule.currentValue ?? '—'} / 基线 {rule.baselineValue ?? '—'}{' '}
                                {rule.pValue != null && ' · p = ' + rule.pValue.toPrecision(4)} ·{' '}
                                {rule.reason}
                              </div>
                            ))}
                            {!!row.badcaseSampleIds.length && (
                              <p>红线样本 {row.badcaseSampleIds.join('、')}</p>
                            )}
                          </div>
                        ),
                      }}
                      columns={[
                        { title: '策略 ID', dataIndex: 'policyId', ellipsis: true },
                        {
                          title: '评测任务',
                          dataIndex: 'taskId',
                          render: (taskId: string) => (
                            <Link to={`/evaluations/${encodeURIComponent(taskId)}`}>
                              …{taskId.slice(-6)}
                            </Link>
                          ),
                        },
                        {
                          title: '判定结果',
                          dataIndex: 'status',
                          render: (value) => {
                            const resolveGateColor = () => {
                              if (value === 'PASS') {
                                return 'green';
                              } else if (value === 'FAIL') {
                                return 'red';
                              } else {
                                return 'gold';
                              }
                            };

                            const resolveGateLabel = () => {
                              if (value === 'PASS') {
                                return '通过';
                              } else if (value === 'FAIL') {
                                return '阻断';
                              } else {
                                return '警告';
                              }
                            };

                            return <Tag color={resolveGateColor()}>{resolveGateLabel()}</Tag>;
                          },
                        },
                        {
                          title: '判定说明',
                          dataIndex: 'reasons',
                          render: (reasons) => reasons.join('；') || '—',
                        },
                        { title: '判定时间', dataIndex: 'evaluatedAt', render: formatDate },
                      ]}
                    />
                  </>
                ),
              },
              {
                key: 'ci',
                label: 'CI 接入',
                children: (
                  <>
                    <Alert
                      type="info"
                      showIcon
                      message="CI Webhook 绑定由部署侧配置，控制台只读展示"
                      description="绑定关系、签名密钥与回写凭证均由后端配置提供，页面不提供写入接口，避免伪造授权。"
                    />
                    <Descriptions
                      title="Webhook 入口"
                      size="small"
                      bordered
                      column={1}
                      className="ci-descriptions"
                      items={[
                        {
                          key: 'endpoint',
                          label: '请求路径',
                          children: (
                            <code>
                              POST /api/v1/projects/{'{projectId}'}/gates/{'{policyId}'}/webhooks/
                              {'{provider}'}/{'{bindingId}'}
                            </code>
                          ),
                        },
                        {
                          key: 'provider',
                          label: 'provider',
                          children: 'gitlab 或 jenkins，必须与绑定配置一致',
                        },
                        {
                          key: 'binding',
                          label: 'bindingId',
                          children: '部署配置 hub.gate.ci.bindings 中的键名',
                        },
                        {
                          key: 'policy',
                          label: '项目与策略',
                          children: '绑定配置固定 project-id 与 policy-id，不接受载荷覆盖。',
                        },
                      ]}
                    />
                    <Descriptions
                      title="后端已配置字段"
                      size="small"
                      bordered
                      column={{ xs: 1, sm: 2 }}
                      className="ci-descriptions"
                      items={[
                        {
                          key: 'reportBaseUrl',
                          label: 'report-base-url',
                          children: '回写 Markdown 中的 Hub 报告公开基地址',
                        },
                        {
                          key: 'secret',
                          label: 'secret',
                          children: <Tag>仅后端可见，不回显</Tag>,
                        },
                        {
                          key: 'gitlabUrl',
                          label: 'gitlab-url',
                          children: 'GitLab 固定服务基地址',
                        },
                        {
                          key: 'gitlabProjectId',
                          label: 'gitlab-project-id',
                          children: '固定数字项目标识，不接受载荷覆盖',
                        },
                        {
                          key: 'gitlabToken',
                          label: 'gitlab-token',
                          children: <Tag>评论回写凭证，仅后端可见</Tag>,
                        },
                        {
                          key: 'jenkinsJobUrl',
                          label: 'jenkins-job-url',
                          children: 'Jenkins 固定作业地址',
                        },
                        {
                          key: 'jenkinsUser',
                          label: 'jenkins-user',
                          children: 'Jenkins API 用户',
                        },
                        {
                          key: 'jenkinsToken',
                          label: 'jenkins-token',
                          children: <Tag>回写凭证，仅后端可见</Tag>,
                        },
                      ]}
                    />
                    <div className="section-heading">
                      <div>
                        <h3>部署配置样例</h3>
                        <p>来自 docs/api/README.md 的 CI Webhook 配置格式。</p>
                      </div>
                    </div>
                    <pre className="json-view">{ciConfigSample}</pre>
                    <Alert
                      type="warning"
                      showIcon
                      message="CI 请求头"
                      description={
                        <span>
                          GitLab：使用独立令牌时发送 X-Gitlab-Token 与稳定的 X-Gitlab-Event-UUID；
                          使用 whsec_ 签名时发送 webhook-id、webhook-timestamp、webhook-signature。
                          Jenkins：发送 X-Hub-Delivery、X-Hub-Timestamp、X-Hub-Signature（Unix
                          秒时间戳，HMAC-SHA256）。
                        </span>
                      }
                    />
                  </>
                ),
              },
            ]}
          />
        </section>
      </ListPage>
      <CreateModal<
        {
          name: string;
          suiteId: string;
          baselineMode?: Gate['baselineMode'];
          baselineTaskId?: string | null;
          baselineSutId?: string | null;
          baselineMissingBehavior: Gate['baselineMissingBehavior'];
          enabled: boolean;
          rules: Gate['rules'];
        },
        Gate
      >
        open={open}
        onClose={() => setOpen(false)}
        title={editing ? '编辑质量门禁策略' : '新建质量门禁策略'}
        submitText={editing ? '保存策略' : '创建'}
        width={760}
        initialValues={
          editing || {
            enabled: true,
            baselineMode: 'STATIC_TASK',
            baselineMissingBehavior: 'ABSOLUTE_ONLY_WITH_WARNING',
            rules: [
              {
                operator: 'GTE',
                maxRegression: null,
                maxRegressionRatio: null,
                hardBlocker: false,
              },
            ] as Gate['rules'],
          }
        }
        mutation={(values) => {
          const body = {
            ...values,
            baselineTaskId:
              values.baselineMode === 'LAST_PASSED_RELEASE' ? null : values.baselineTaskId || null,
            baselineSutId:
              values.baselineMode !== 'LAST_PASSED_RELEASE' && values.baselineTaskId
                ? values.baselineSutId || null
                : null,
            rules: values.rules.map((rule) => ({
              ...rule,
              sliceTag: rule.sliceTag?.trim() || null,
              maxRegression: rule.maxRegression ?? null,
              maxRegressionRatio: rule.maxRegressionRatio ?? null,
              hardBlocker: rule.hardBlocker ?? false,
            })),
          };
          return editing
            ? api.updateGate(projectId, editing.id, body)
            : api.createGate(projectId, body);
        }}
      >
        <Form.Item name="name" label="策略名称" rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item
          noStyle
          shouldUpdate={(previous, current) =>
            previous.suiteId !== current.suiteId || previous.baselineMode !== current.baselineMode
          }
        >
          {(form) => (
            <>
              <Form.Item name="suiteId" label="绑定评测套件" rules={[{ required: true }]}>
                <ResourceSelect
                  kind="suites"
                  disabled={!!editing}
                  onChange={() =>
                    form.setFieldsValue({ baselineTaskId: undefined, baselineSutId: undefined })
                  }
                />
              </Form.Item>
              <Form.Item name="baselineMode" label="基线来源">
                <Select
                  options={[
                    { value: 'STATIC_TASK', label: '固定评测任务' },
                    { value: 'LAST_PASSED_RELEASE', label: '同套件最近放行的全量发布评测' },
                  ]}
                />
              </Form.Item>
              {form.getFieldValue('baselineMode') !== 'LAST_PASSED_RELEASE' && (
                <GateTaskFields suiteId={form.getFieldValue('suiteId')} baseline />
              )}
            </>
          )}
        </Form.Item>
        <Form.Item name="baselineMissingBehavior" label="基线缺失时">
          <Select
            options={[
              {
                value: 'ABSOLUTE_ONLY_WITH_WARNING',
                label: '继续检查绝对阈值与安全红线，并给出警告',
              },
              { value: 'BLOCK', label: '阻断发布' },
            ]}
          />
        </Form.Item>
        <Form.List
          name="rules"
          rules={[
            {
              validator: async (_, value) => {
                if (!value?.length) {
                  throw new Error('至少配置一条规则');
                }
              },
            },
          ]}
        >
          {(fields, { add, remove }, { errors }) => (
            <>
              {fields.map((field, index) => (
                <div className="gate-rule-card" key={field.key}>
                  <div className="gate-rule-card-head">
                    <strong>规则 {index + 1}</strong>
                    <Button
                      type="text"
                      danger
                      aria-label={`删除规则 ${index + 1}`}
                      icon={<Trash2 size={16} />}
                      onClick={() => remove(field.name)}
                    />
                  </div>
                  <div className="gate-rule-fields">
                    <Form.Item
                      name={[field.name, 'metric']}
                      label="指标"
                      rules={[{ required: true, whitespace: true, message: '请选择或输入指标' }]}
                      extra="候选来自最近判定记录"
                    >
                      <AutoComplete
                        options={metricCandidates}
                        placeholder="如 faithfulness"
                        filterOption
                      />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'operator']}
                      label="比较符"
                      rules={[{ required: true }]}
                    >
                      <Select
                        options={Object.entries(operators).map(([value, label]) => ({
                          value,
                          label,
                        }))}
                      />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'threshold']}
                      label="阈值"
                      rules={[{ required: true }]}
                      extra="使用指标原始单位"
                    >
                      <InputNumber placeholder="如 0.86" style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item name={[field.name, 'sliceTag']} label="样本标签">
                      <Input maxLength={128} placeholder="留空检查全部样本" />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'requireStatisticalSignificance']}
                      label="非显著退化仅告警"
                      valuePropName="checked"
                      tooltip="适用于评分指标的回归限制。配对检验 p ≥ 0.05 时告警，绝对阈值仍生效。"
                    >
                      <Switch />
                    </Form.Item>
                    <Form.Item name={[field.name, 'maxRegression']} label="最大绝对回归">
                      <InputNumber placeholder="可选" min={0} style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item name={[field.name, 'maxRegressionRatio']} label="最大相对回归比">
                      <InputNumber
                        placeholder="可选，0~1"
                        min={0}
                        max={1}
                        step={0.01}
                        style={{ width: '100%' }}
                      />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'higherIsBetter']}
                      label="指标方向"
                      getValueProps={(value) => ({
                        value: value == null ? undefined : value ? 'higher' : 'lower',
                      })}
                      normalize={(value) => (value == null ? undefined : value === 'higher')}
                    >
                      <Select
                        placeholder="默认方向"
                        allowClear
                        options={[
                          { value: 'higher', label: '越高越好' },
                          { value: 'lower', label: '越低越好' },
                        ]}
                      />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'hardBlocker']}
                      label="安全红线"
                      valuePropName="checked"
                      extra="红线样本失败即阻断"
                    >
                      <Switch size="small" />
                    </Form.Item>
                  </div>
                </div>
              ))}
              <Form.ErrorList errors={errors} />
              <Button
                icon={<Plus size={15} />}
                onClick={() =>
                  add({
                    operator: 'GTE',
                    maxRegression: null,
                    maxRegressionRatio: null,
                    hardBlocker: false,
                  })
                }
              >
                添加规则
              </Button>
            </>
          )}
        </Form.List>
        <Form.Item name="enabled" label="启用策略" valuePropName="checked">
          <Switch />
        </Form.Item>
        <Alert
          type="info"
          showIcon
          message="阈值与绝对回归使用指标原始单位。安全红线要求全量评测。"
        />
      </CreateModal>
      <CreateModal<
        { taskId: string; sutId?: string; commitSha: string },
        Awaited<ReturnType<typeof api.runGate>>
      >
        open={!!evaluate}
        onClose={() => setEvaluate(undefined)}
        title={`执行门禁：${evaluate?.name || ''}`}
        submitText="提交判定"
        successMessage="判定已提交，结果生成后可在「判定记录」查看"
        onSuccess={(result) => {
          setResultPage(1);
          setHighlightResult(result.id);
          window.setTimeout(() => setHighlightResult(undefined), 5000);
        }}
        mutation={(values) =>
          api.runGate(projectId, evaluate!.id, values.taskId, values.commitSha, values.sutId)
        }
      >
        <GateTaskFields suiteId={evaluate?.suiteId} />
        <Form.Item
          name="commitSha"
          label="当前发布提交 SHA"
          rules={[
            {
              required: true,
              pattern: /^([a-f0-9]{40}|[a-f0-9]{64})$/,
              message: '请输入与全量发布评测一致的完整小写提交 SHA',
            },
          ]}
        >
          <Input maxLength={64} />
        </Form.Item>
        <Alert
          type="info"
          message="后端校验套件与策略是否匹配；任一安全红线样本失败即阻断，基线缺失按策略处理。"
        />
      </CreateModal>
    </>
  );
}
