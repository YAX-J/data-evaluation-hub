import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Select, Switch, Tabs, Tag } from 'antd';
import { Plus, Trash2 } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import {
  CreateModal,
  DataTable,
  ListToolbar,
  PageHeader,
  PermissionButton,
  plusIcon,
  useListState,
} from '../components/common';
import { ResourceSelect } from '../components/ResourceSelect';
import { formatDate } from '../lib/pipeline';
import type { Gate } from '../services/contracts';

export default function Gates() {
  const { projectId } = useWorkspace();
  const list = useListState();
  const query = useProjectQuery(['gates', list.page, list.query], (p, signal) =>
    api.gates(p, list.page, list.query, signal),
  );
  const [resultPage, setResultPage] = useState(1);
  const results = useProjectQuery(['gate-results', resultPage], (p, signal) =>
    api.gateResults(p, resultPage, signal),
  );
  const [open, setOpen] = useState(false);
  const [evaluate, setEvaluate] = useState<Gate>();
  const operators = { GTE: '≥', LTE: '≤', EQ: '=' };
  return (
    <>
      <PageHeader
        title="质量门禁"
        description="用明确的阈值与回归容忍度，为每次发布提供可追溯的判定。"
        action={
          <PermissionButton
            permission="GATE_WRITE"
            type="primary"
            icon={plusIcon}
            onClick={() => setOpen(true)}
          >
            新建门禁策略
          </PermissionButton>
        }
      />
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
                    emptyText="暂无门禁策略，先明确评测标准与基线。"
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
                          <PermissionButton
                            permission="GATE_WRITE"
                            type="link"
                            disabled={!row.enabled}
                            onClick={() => setEvaluate(row)}
                          >
                            执行判定
                          </PermissionButton>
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
                    columns={[
                      { title: '策略 ID', dataIndex: 'policyId' },
                      { title: '评测任务', dataIndex: 'taskId' },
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
          ]}
        />
      </section>
      <CreateModal<
        {
          name: string;
          suiteId: string;
          baselineTaskId?: string;
          baselineMissingBehavior: Gate['baselineMissingBehavior'];
          enabled: boolean;
          rules: Gate['rules'];
        },
        Gate
      >
        open={open}
        onClose={() => setOpen(false)}
        title="新建质量门禁策略"
        width={760}
        initialValues={{
          enabled: true,
          baselineMissingBehavior: 'ABSOLUTE_ONLY_WITH_WARNING',
          rules: [
            { operator: 'GTE', maxRegression: null, maxRegressionRatio: null, hardBlocker: false },
          ] as Gate['rules'],
        }}
        mutation={(values) => {
          if (
            values.rules.some(
              (rule) => rule.maxRegression != null || rule.maxRegressionRatio != null,
            ) &&
            !values.baselineTaskId
          ) {
            throw new Error('配置回归容忍度时必须选择基线任务。');
          }
          return api.createGate(projectId, {
            ...values,
            baselineTaskId: values.baselineTaskId || null,
            rules: values.rules.map((rule) => ({
              ...rule,
              maxRegression: rule.maxRegression ?? null,
              maxRegressionRatio: rule.maxRegressionRatio ?? null,
              hardBlocker: rule.hardBlocker ?? false,
            })),
          });
        }}
      >
        <Form.Item name="name" label="策略名称" rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="suiteId" label="绑定评测套件" rules={[{ required: true }]}>
          <ResourceSelect kind="suites" />
        </Form.Item>
        <Form.Item
          name="baselineTaskId"
          label="基线任务"
          extra="按同套件、同指标口径比较；绝对回归量与阈值采用指标原始单位。"
        >
          <ResourceSelect kind="tasks" completedOnly allowClear />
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
              <div className="rule-heading">
                <span>指标 ID</span>
                <span>比较符</span>
                <span>阈值</span>
                <span>回归容忍度</span>
              </div>
              {fields.map((field) => (
                <div className="gate-rule" key={field.key}>
                  <Form.Item
                    name={[field.name, 'metric']}
                    rules={[{ required: true, whitespace: true }]}
                  >
                    <Input aria-label="指标 ID" />
                  </Form.Item>
                  <Form.Item name={[field.name, 'operator']} rules={[{ required: true }]}>
                    <Select
                      aria-label="比较符"
                      options={Object.entries(operators).map(([value, label]) => ({
                        value,
                        label,
                      }))}
                    />
                  </Form.Item>
                  <Form.Item name={[field.name, 'threshold']} rules={[{ required: true }]}>
                    <InputNumber aria-label="阈值" style={{ width: '100%' }} />
                  </Form.Item>
                  <div className="regression-fields">
                    <Form.Item name={[field.name, 'maxRegression']}>
                      <InputNumber
                        aria-label="最大绝对回归量"
                        placeholder="绝对量"
                        min={0}
                        style={{ width: '100%' }}
                      />
                    </Form.Item>
                    <Form.Item name={[field.name, 'maxRegressionRatio']}>
                      <InputNumber
                        aria-label="最大相对回归比"
                        placeholder="相对比例"
                        min={0}
                        style={{ width: '100%' }}
                      />
                    </Form.Item>
                    <Form.Item
                      name={[field.name, 'hardBlocker']}
                      valuePropName="checked"
                      label="安全红线"
                    >
                      <Switch size="small" />
                    </Form.Item>
                  </div>
                  <Button
                    type="text"
                    aria-label="删除规则"
                    icon={<Trash2 size={16} />}
                    onClick={() => remove(field.name)}
                  />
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
          message="判定由后端执行并记录审计。CI/CD 接入需后端提供鉴权、超时与失败阻断机制。"
        />
      </CreateModal>
      <CreateModal<{ taskId: string }, Awaited<ReturnType<typeof api.runGate>>>
        open={!!evaluate}
        onClose={() => setEvaluate(undefined)}
        title={`执行门禁：${evaluate?.name || ''}`}
        submitText="执行判定"
        mutation={(values) => api.runGate(projectId, evaluate!.id, values.taskId)}
      >
        <Form.Item name="taskId" label="待判定的评测任务" rules={[{ required: true }]}>
          <ResourceSelect kind="tasks" completedOnly />
        </Form.Item>
        <Alert
          type="info"
          message="后端校验套件与策略是否匹配；任一安全红线样本失败即阻断，基线缺失按策略处理。"
        />
      </CreateModal>
    </>
  );
}
