import { Alert, Button, Steps, type FormInstance } from 'antd';
import type { ReactNode } from 'react';
import { errorMessage } from '../context';

export type WizardItem = {
  key: string;
  title: string;
  description?: string;
  /** 进入下一步前需要校验的字段；最后一步提交时由 Form 全量校验。 */
  fields?: string[];
  /** 当前步因前置条件未满足而不能继续（如扫描未通过）。 */
  nextDisabled?: boolean;
  nextHint?: string;
};

/**
 * 通用分步向导：步骤头 + 当前步内容 + 上一步/下一步/提交。
 *
 * 设计原因：核心任务（发布版本、发起评测）此前都塞在一个长弹窗里，
 * 用户看不到进度、无法回看、缺前置条件时只能提交后报错。向导把校验前移到每一步，
 * 但服务端仍是最终裁决者，前端校验通过不代表一定成功。
 *
 * 用法：放在 antd Form 内部，传入同一个 form 实例；`children` 渲染当前步内容。
 */
export function Wizard<T extends object>({
  items,
  step,
  setStep,
  form,
  children,
  finishText = '完成',
  submitting,
  error,
  onFinish,
  onLeave,
  onBeforeNext,
  finishDisabled,
}: {
  items: WizardItem[];
  step: number;
  setStep: (step: number) => void;
  form: FormInstance<T>;
  children: ReactNode;
  finishText?: string;
  submitting?: boolean;
  error?: unknown;
  onFinish: () => void;
  /** 关闭向导（弹窗取消）回调，由调用方决定是否二次确认。 */
  onLeave?: () => void;
  /** 进入下一步前的业务动作（如先保存复核），返回 false 阻止前进。 */
  onBeforeNext?: (step: number) => Promise<boolean>;
  /** 最后一步提交前置条件不满足时禁用提交。 */
  finishDisabled?: boolean;
}) {
  const last = step === items.length - 1;
  const current = items[step];

  const goNext = async () => {
    const fields = current.fields;
    if (fields?.length) {
      try {
        await form.validateFields(fields);
      } catch {
        return;
      }
    }
    if (onBeforeNext) {
      const proceed = await onBeforeNext(step);
      if (!proceed) {
        return;
      }
    }
    setStep(step + 1);
  };

  return (
    <div className="wizard">
      <Steps
        size="small"
        current={step}
        items={items.map((item) => ({ title: item.title, description: item.description }))}
      />
      <div className="wizard-body">{children}</div>
      {error != null && (
        <Alert type="error" showIcon message="提交失败" description={errorMessage(error)} />
      )}
      {current.nextDisabled && current.nextHint && (
        <Alert type="warning" showIcon message={current.nextHint} />
      )}
      <div className="wizard-footer">
        <div>
          {onLeave && (
            <Button disabled={submitting} onClick={onLeave}>
              取消
            </Button>
          )}
        </div>
        <div className="inline-actions">
          <Button disabled={step === 0 || submitting} onClick={() => setStep(step - 1)}>
            上一步
          </Button>
          {last ? (
            <Button
              type="primary"
              loading={submitting}
              disabled={finishDisabled}
              onClick={onFinish}
            >
              {finishText}
            </Button>
          ) : (
            <Button
              type="primary"
              disabled={current.nextDisabled || submitting}
              onClick={() => void goNext()}
            >
              下一步
            </Button>
          )}
        </div>
      </div>
    </div>
  );
}
