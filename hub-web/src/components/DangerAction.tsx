import { useCallback } from 'react';
import { App } from 'antd';
import { AlertTriangle } from 'lucide-react';
import type { ReactNode } from 'react';
import { errorMessage } from '../context';

type DangerOptions = {
  title: string;
  /** 影响面：必须写清楚「会发生什么、什么不可恢复」。 */
  impact: ReactNode;
  okText: string;
  /** 真正的服务端操作；返回 Promise 时确认框自动显示 loading。 */
  onConfirm: () => Promise<unknown> | unknown;
};

/**
 * 危险操作统一入口：确认框 + 影响面 + 危险色按钮 + 执行中 loading + 失败就地保留。
 *
 * 设计原因：此前发布用 modal.confirm、取消评测用 Popconfirm，而取消执行、
 * 取消导入、停用插件、停用凭证完全没有确认；同类操作的按钮文案与顺序也不一致。
 * 这里统一为「Modal + 动词确认 + 危险色 + 影响面必填」，服务端仍是最终裁决者。
 */
export function useDangerAction() {
  const { modal, message } = App.useApp();
  return useCallback(
    ({ title, impact, okText, onConfirm }: DangerOptions) => {
      modal.confirm({
        title,
        content: <DangerImpact>{impact}</DangerImpact>,
        okText,
        cancelText: '取消',
        okButtonProps: { danger: true },
        closable: true,
        onOk: async () => {
          try {
            await onConfirm();
          } catch (error) {
            // 失败时弹窗保持打开并就地提示原因，用户可以直接重试或取消。
            void message.error(errorMessage(error));
            throw error;
          }
        },
      });
    },
    [modal, message],
  );
}

/** 确认框里的影响面展示块。 */
export function DangerImpact({ children }: { children: ReactNode }) {
  return (
    <div className="danger-impact">
      <AlertTriangle size={18} className="danger-impact-icon" aria-hidden="true" />
      <div>{children}</div>
    </div>
  );
}
