import type { ReactNode } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { App } from 'antd';
import { PageHeader } from './common';

/**
 * 列表页模板：统一页头、主/次按钮顺序、工具栏与表格容器。
 *
 * 设计原因：9 个列表页此前各自拼装 PageHeader + section.panel + ListToolbar，
 * 主按钮位置、说明文案长度、页脚位置各不相同，用户每进一页都要重新找「在哪新建」。
 */
export function ListPage({
  title,
  description,
  primaryAction,
  secondaryActions,
  note,
  toolbar,
  footer,
  panel = true,
  children,
}: {
  title: string;
  description: string;
  /** 页面主动作（新建/发起），固定排在按钮区最右。 */
  primaryAction?: ReactNode;
  /** 次要动作（共享市场等），排在主动作左侧。 */
  secondaryActions?: ReactNode;
  /** 页头与表格之间的提示条（领域约束说明等）。 */
  note?: ReactNode;
  toolbar?: ReactNode;
  footer?: ReactNode;
  /** Gates 等自带 Tabs 的页面传 false，避免嵌套两层 panel。 */
  panel?: boolean;
  children: ReactNode;
}) {
  const hasActions = !!primaryAction || !!secondaryActions;
  return (
    <>
      <PageHeader
        title={title}
        description={description}
        action={
          hasActions ? (
            <>
              {secondaryActions}
              {primaryAction}
            </>
          ) : undefined
        }
      />
      {note}
      {panel ? (
        <section className="panel table-panel">
          {toolbar}
          {children}
        </section>
      ) : (
        <>
          {toolbar}
          {children}
        </>
      )}
      {footer}
    </>
  );
}

/** 详情页返回链接配置；dirty 为 true 时先弹确认，避免静默丢失修改。 */
export type DetailBack = {
  to: string;
  label: string;
  dirty?: boolean;
  confirm?: { title: string; content: string; okText: string; cancelText: string };
};

/**
 * 详情页模板：统一「返回」位置、标题/状态、关键元信息与操作区。
 *
 * 设计原因：三个详情页的返回链接位置一致但行为不一致（流水线有离开确认、
 * 其余没有），页头也缺少对象状态与关键元信息，用户无法从顶部确认自己在看什么。
 */
export function DetailPage({
  back,
  title,
  description,
  status,
  meta,
  actions,
  children,
}: {
  back?: DetailBack;
  title: string;
  description?: string;
  status?: ReactNode;
  meta?: Array<{ label: string; value: ReactNode }>;
  actions?: ReactNode;
  children: ReactNode;
}) {
  const { modal } = App.useApp();
  const navigate = useNavigate();
  return (
    <>
      {back && (
        <Link
          to={back.to}
          className="back-link"
          onClick={(event) => {
            if (!back.dirty) {
              return;
            }
            event.preventDefault();
            const confirm = back.confirm;
            if (!confirm) {
              return;
            }
            modal.confirm({
              title: confirm.title,
              content: confirm.content,
              okText: confirm.okText,
              cancelText: confirm.cancelText,
              onOk: () => navigate(back.to),
            });
          }}
        >
          {back.label}
        </Link>
      )}
      <PageHeader
        title={title}
        description={description ?? ''}
        action={
          <>
            {status}
            {actions}
          </>
        }
      />
      {meta && meta.length > 0 && (
        <dl className="detail-meta">
          {meta.map((item) => (
            <div key={item.label}>
              <dt>{item.label}</dt>
              <dd>{item.value}</dd>
            </div>
          ))}
        </dl>
      )}
      {children}
    </>
  );
}
