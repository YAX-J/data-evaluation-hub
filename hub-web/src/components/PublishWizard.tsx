import { useState } from 'react';
import {
  Alert,
  App,
  Button,
  Checkbox,
  Descriptions,
  Form,
  Input,
  Modal,
  Radio,
  Select,
  Tag,
} from 'antd';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace, errorMessage } from '../context';
import { Wizard, type WizardItem } from './Wizard';
import { StatusTag } from './common';
import { formatNumber } from '../lib/pipeline';
import { complianceLabels } from '../lib/labels';
import type { DatasetVersion } from '../services/contracts';

type ReviewValues = {
  privacyPassed: boolean;
  privacyEvidence: 'OPERATOR_REDACTION' | 'MANUAL_ATTESTATION';
  noSensitiveFieldsConfirmed?: boolean;
  leakagePassed: boolean;
  reason: string;
};

/** 由版本真实状态推导向导起点：未导入 → 扫描 → 复核 → 发布，不能跳过前置步骤。 */
function deriveStep(version: DatasetVersion) {
  if (!version.importComplete) {
    return 0;
  }
  if (version.leakageStatus !== 'PASSED') {
    return 1;
  }
  if (version.privacyStatus !== 'PASSED' || !version.privacyEvidence) {
    return 2;
  }
  return 3;
}

/**
 * 数据发布向导：导入 → 防泄漏扫描 → 人工复核 → 发布。
 *
 * 设计原因：此前这四步分散在导入弹窗、行内按钮与两个确认框里，第二次进入的人
 * 只看到「发布」是灰的，不知道该补哪一步。向导把当前卡点与可执行动作放在一处，
 * 但所有结论（扫描结果、复核、发布）仍由服务端校验与落库。
 */
export function PublishWizard({
  datasetId,
  version,
  open,
  onClose,
  onPublished,
}: {
  datasetId: string;
  version: DatasetVersion;
  open: boolean;
  onClose: () => void;
  onPublished: () => void;
}) {
  const { projectId } = useWorkspace();
  const { message } = App.useApp();
  const client = useQueryClient();
  const [step, setStep] = useState(() => deriveStep(version));
  const [reviewForm] = Form.useForm<ReviewValues>();

  // 打开期间实时读取版本状态，扫描/复核完成后立即反映到后续步骤。
  const versionQuery = useProjectQuery(
    ['publish-wizard-version', datasetId, version.id],
    (p, signal) => api.version(p, datasetId, version.id, signal),
    {
      enabled: open,
      poll: open,
      pollWhile: (snapshot) =>
        !snapshot || !snapshot.importComplete || snapshot.leakageStatus === 'PENDING',
    },
  );
  const live = versionQuery.data ?? version;

  const refresh = () => {
    void versionQuery.refetch();
    void client.invalidateQueries({ queryKey: ['project', projectId, 'versions', datasetId] });
  };

  const scan = useMutation({
    mutationFn: () => api.scanLeakage(projectId, datasetId, version.id),
    onSuccess: () => {
      void message.info('已提交防泄漏扫描，完成后状态会自动刷新');
      refresh();
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const review = useMutation({
    mutationFn: (values: ReviewValues) =>
      api.reviewVersion(projectId, datasetId, version.id, values),
    onSuccess: (_data, values) => {
      refresh();
      void message.success('复核结论已记录');
      if (values.privacyPassed && values.leakagePassed) {
        setStep(3);
      } else {
        void message.warning('复核结论为不通过：需重新导入或补充证据后才能发布');
      }
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const publish = useMutation({
    mutationFn: () => api.publishVersion(projectId, datasetId, version.id),
    onSuccess: () => {
      refresh();
      void message.success('版本已发布，样本内容不可再修改');
      onPublished();
      onClose();
    },
    onError: (error) => void message.error(errorMessage(error)),
  });

  const steps: WizardItem[] = [
    {
      key: 'import',
      title: '导入',
      nextDisabled: !live.importComplete,
      nextHint: '导入尚未完成，完成后才能进入扫描',
    },
    {
      key: 'scan',
      title: '扫描',
      nextDisabled: live.leakageStatus !== 'PASSED',
      nextHint: '防泄漏扫描未通过；扫描通过后才能进入人工复核',
    },
    { key: 'review', title: '复核' },
    { key: 'publish', title: '发布' },
  ];
  const canPublish =
    live.privacyStatus === 'PASSED' &&
    live.leakageStatus === 'PASSED' &&
    !!live.privacyEvidence &&
    live.status === 'DRAFT';

  return (
    <Modal
      open={open}
      title="发布版本向导"
      width={720}
      footer={null}
      destroyOnHidden
      onCancel={() => {
        if (!review.isPending && !publish.isPending) {
          onClose();
        }
      }}
    >
      <Form<ReviewValues>
        form={reviewForm}
        initialValues={{ privacyEvidence: 'MANUAL_ATTESTATION' }}
        layout="vertical"
        onFinish={(values) => review.mutate(values)}
        disabled={review.isPending || publish.isPending}
      >
        <Wizard
          items={steps}
          step={step}
          setStep={setStep}
          form={reviewForm}
          finishText="发布版本"
          submitting={review.isPending || publish.isPending}
          error={review.error ?? publish.error}
          finishDisabled={!canPublish}
          onLeave={onClose}
          onFinish={() => publish.mutate()}
          onBeforeNext={async (current) => {
            if (current !== 2) {
              return true;
            }
            // 复核结论先落库，成功后才进入发布步骤。
            try {
              const values = await reviewForm.validateFields();
              review.mutate(values);
            } catch {
              // 字段校验失败时留在当前步骤，错误由表单项展示。
            }
            return false;
          }}
        >
          {step === 0 && (
            <>
              <Descriptions
                size="small"
                column={{ xs: 1, sm: 2 }}
                items={[
                  {
                    key: 'status',
                    label: '版本状态',
                    children: <StatusTag status={live.status} />,
                  },
                  {
                    key: 'import',
                    label: '导入',
                    children: live.importComplete ? '已完成' : '进行中',
                  },
                  {
                    key: 'samples',
                    label: '样本量',
                    children: formatNumber(live.sampleCount),
                  },
                  {
                    key: 'splits',
                    label: '分区',
                    children: `TRAIN ${live.splits.TRAIN} · EVAL ${live.splits.EVAL} · GOLD ${live.splits.GOLD}`,
                  },
                ]}
              />
              {!live.importComplete && (
                <Alert
                  type="warning"
                  showIcon
                  message="导入尚未完成"
                  description="请等待导入任务完成，或回到版本列表查看导入进度/重新上传。"
                />
              )}
            </>
          )}
          {step === 1 && (
            <>
              <Descriptions
                size="small"
                column={{ xs: 1, sm: 2 }}
                items={[
                  {
                    key: 'privacy',
                    label: '隐私复核',
                    children: complianceLabels[live.privacyStatus],
                  },
                  {
                    key: 'leakage',
                    label: '防泄漏扫描',
                    children: (
                      <Tag
                        color={
                          live.leakageStatus === 'PASSED'
                            ? 'green'
                            : live.leakageStatus === 'FAILED'
                              ? 'red'
                              : 'gold'
                        }
                      >
                        {complianceLabels[live.leakageStatus]}
                      </Tag>
                    ),
                  },
                  {
                    key: 'evidence',
                    label: '隐私证据',
                    children: live.privacyEvidence ? '已具备' : '尚未记录',
                  },
                ]}
              />
              <Button
                onClick={() => scan.mutate()}
                loading={scan.isPending}
                disabled={live.status !== 'DRAFT'}
              >
                {live.leakageStatus === 'PENDING' ? '重新发起扫描' : '开始防泄漏扫描'}
              </Button>
              <p className="form-hint">
                扫描是异步任务：通过与项目内已发布训练集比对，污染率超阈值即失败；失败原因以扫描报告为准。
              </p>
            </>
          )}
          {step === 2 && (
            <>
              <Form.Item name="privacyPassed" label="隐私复核" rules={[{ required: true }]}>
                <Select
                  options={[
                    { value: true, label: '通过' },
                    { value: false, label: '不通过' },
                  ]}
                />
              </Form.Item>
              <Form.Item
                name="privacyEvidence"
                label="隐私证据类型"
                rules={[{ required: true }]}
                extra="自动脱敏证据必须由流水线中的 hub.privacy.redact 算子真实执行产生。"
              >
                <Radio.Group
                  options={[
                    { value: 'OPERATOR_REDACTION', label: '自动脱敏执行证据' },
                    { value: 'MANUAL_ATTESTATION', label: '人工确认无敏感字段' },
                  ]}
                />
              </Form.Item>
              <Form.Item
                noStyle
                shouldUpdate={(previous, next) => previous.privacyEvidence !== next.privacyEvidence}
              >
                {({ getFieldValue }) =>
                  getFieldValue('privacyEvidence') === 'MANUAL_ATTESTATION' ? (
                    <Form.Item
                      name="noSensitiveFieldsConfirmed"
                      valuePropName="checked"
                      rules={[
                        ({ getFieldValue: read }) => ({
                          validator: async (_: unknown, checked: boolean) => {
                            if (read('privacyPassed') === true && checked !== true) {
                              throw new Error(
                                '隐私复核通过时，人工确认必须勾选该版本不含 PII 敏感字段。',
                              );
                            }
                          },
                        }),
                      ]}
                    >
                      <Checkbox>我已逐条确认该版本不含 PII 敏感字段</Checkbox>
                    </Form.Item>
                  ) : null
                }
              </Form.Item>
              <Form.Item name="leakagePassed" label="防泄漏复核" rules={[{ required: true }]}>
                <Select
                  options={[
                    { value: true, label: '通过' },
                    { value: false, label: '不通过' },
                  ]}
                />
              </Form.Item>
              <Form.Item
                name="reason"
                label="复核依据"
                rules={[{ required: true, whitespace: true, max: 1000 }]}
              >
                <Input.TextArea rows={4} maxLength={1000} />
              </Form.Item>
            </>
          )}
          {step === 3 && (
            <>
              <Descriptions
                size="small"
                column={{ xs: 1, sm: 2 }}
                items={[
                  {
                    key: 'hash',
                    label: '内容哈希',
                    children: live.contentHash ? (
                      <code>{live.contentHash.slice(0, 16)}…</code>
                    ) : (
                      '—'
                    ),
                  },
                  { key: 'samples', label: '样本量', children: formatNumber(live.sampleCount) },
                  {
                    key: 'splits',
                    label: '分区',
                    children: `TRAIN ${live.splits.TRAIN} · EVAL ${live.splits.EVAL} · GOLD ${live.splits.GOLD}`,
                  },
                  {
                    key: 'privacy',
                    label: '隐私复核',
                    children: complianceLabels[live.privacyStatus],
                  },
                  {
                    key: 'leakage',
                    label: '防泄漏',
                    children: complianceLabels[live.leakageStatus],
                  },
                ]}
              />
              {!canPublish && (
                <Alert
                  type="warning"
                  showIcon
                  message="还不能发布"
                  description="需要隐私复核通过、防泄漏扫描通过并记录隐私证据；请回到对应步骤补齐。"
                  className="error-panel"
                />
              )}
              <Alert
                type="warning"
                showIcon
                message="发布后不可修改"
                description="发布生成不可变快照；后续清洗、合成或难例回流都会生成新版本并保留父血缘。"
              />
            </>
          )}
        </Wizard>
      </Form>
    </Modal>
  );
}
