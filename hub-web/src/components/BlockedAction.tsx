import { Popover } from 'antd';
import type { ReactNode } from 'react';

/** 禁用条件：ok 为 true 表示该条件已满足，text 为面向用户的原因文案。 */
export type BlockReason = { ok: boolean; text: string };

/**
 * 禁用操作的可解释包装。
 *
 * 设计原因：此前按钮被禁用没有任何提示，用户只能反复点击猜测原因；
 * 禁用按钮本身不可聚焦，键盘与移动端连 `title` 都拿不到。这里用可聚焦的
 * span 承接 hover / focus，把「还差什么」以 Popover 展示，同时保证
 * 按钮仍是真正的 disabled，不改变权限判定。
 */
export function BlockedAction({
  disabled,
  reasons = [],
  children,
}: {
  disabled: boolean;
  reasons?: BlockReason[];
  children: ReactNode;
}) {
  if (!disabled) {
    return <>{children}</>;
  }
  const unsatisfied = reasons.filter((reason) => !reason.ok);
  const satisfied = reasons.length - unsatisfied.length;
  const content = (
    <div className="blocked-action-panel">
      {unsatisfied.length ? (
        <ul>
          {unsatisfied.map((reason) => (
            <li key={reason.text}>{reason.text}</li>
          ))}
        </ul>
      ) : (
        <p>当前条件下不可操作，请检查权限或资源状态。</p>
      )}
      {satisfied > 0 && <p className="muted">已满足 {satisfied} 项前置条件</p>}
    </div>
  );
  return (
    <Popover trigger={['hover', 'focus']} content={content} placement="top">
      <span
        className="blocked-action"
        tabIndex={0}
        role="group"
        aria-label={`操作不可用：${unsatisfied.map((reason) => reason.text).join('；') || '当前条件不满足'}`}
      >
        {children}
      </span>
    </Popover>
  );
}
