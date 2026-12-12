import { useEffect, useMemo, useRef, useState } from 'react';
import { Input, Modal, Tag, type InputRef } from 'antd';
import { useNavigate } from 'react-router-dom';
import { Search } from 'lucide-react';
import { api } from '../services/api';
import { useProjectQuery, useWorkspace } from '../context';
import { matchNavItems } from '../lib/commands';

type Row = { key: string; label: string; group: string; hint: string; to: string };

/**
 * 全局命令面板：Cmd/Ctrl+K 打开，支持页面跳转与当前项目内的资源搜索。
 *
 * 资源结果只调用现有列表接口（关键词参数 + 前 5 条），不建离线索引、不跨项目；
 * 页面导航即使接口失败也保持可用。
 */
export function CommandPalette({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const navigate = useNavigate();
  const { ready } = useWorkspace();
  const [query, setQuery] = useState('');
  const [debounced, setDebounced] = useState('');
  const [active, setActive] = useState(0);
  const inputRef = useRef<InputRef>(null);
  const lastFocus = useRef<HTMLElement | null>(null);

  // 全局快捷键常驻注册，不依赖面板是否已打开。
  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        onOpenChange(true);
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [onOpenChange]);

  useEffect(() => {
    if (!open) {
      return;
    }
    lastFocus.current = document.activeElement as HTMLElement;
    setQuery('');
    setDebounced('');
    setActive(0);
    const timer = window.setTimeout(() => inputRef.current?.focus(), 60);
    return () => window.clearTimeout(timer);
  }, [open]);

  useEffect(() => {
    const timer = window.setTimeout(() => setDebounced(query.trim()), 300);
    return () => window.clearTimeout(timer);
  }, [query]);

  const enabled = open && ready && debounced.length > 0;
  const datasets = useProjectQuery(
    ['cmd-datasets', debounced],
    (p, signal) => api.datasets(p, 1, debounced, signal, 5),
    { enabled },
  );
  const suts = useProjectQuery(
    ['cmd-suts', debounced],
    (p, signal) => api.suts(p, 1, debounced, signal, 5),
    { enabled },
  );
  const suites = useProjectQuery(
    ['cmd-suites', debounced],
    (p, signal) => api.suites(p, 1, debounced, signal, 5),
    { enabled },
  );
  const tasks = useProjectQuery(
    ['cmd-evaluations', debounced],
    (p, signal) => api.tasks(p, 1, debounced, signal, 5),
    { enabled },
  );

  const navItems = useMemo(() => matchNavItems(debounced), [debounced]);
  const rows = useMemo<Row[]>(() => {
    const list: Row[] = navItems.map((item) => ({
      key: `nav:${item.to}`,
      label: item.label,
      group: '页面',
      hint: '跳转',
      to: item.to,
    }));
    if (!debounced) {
      return list;
    }
    (datasets.data?.items ?? []).forEach((item) =>
      list.push({
        key: `dataset:${item.id}`,
        label: item.name,
        group: '数据资产',
        hint: '数据集',
        to: `/datasets/${encodeURIComponent(item.id)}`,
      }),
    );
    (tasks.data?.items ?? []).forEach((item) =>
      list.push({
        key: `task:${item.id}`,
        label: item.name,
        group: '评测任务',
        hint: '任务',
        to: `/evaluations/${encodeURIComponent(item.id)}`,
      }),
    );
    (suts.data?.items ?? []).forEach((item) =>
      list.push({
        key: `sut:${item.id}`,
        label: `${item.name} / ${item.version}`,
        group: '被测对象',
        hint: '服务版本',
        to: `/suts/${encodeURIComponent(item.id)}`,
      }),
    );
    (suites.data?.items ?? []).forEach((item) =>
      list.push({
        key: `suite:${item.id}`,
        label: item.name,
        group: '评测套件',
        hint: '套件',
        to: `/suites/${encodeURIComponent(item.id)}`,
      }),
    );
    return list;
  }, [navItems, debounced, datasets.data, tasks.data, suts.data, suites.data]);

  const searchFailed = [datasets, tasks, suts, suites].some((item) => item.isError);
  const totalMore = [
    { base: '/datasets', total: datasets.data?.total ?? 0, label: '数据资产' },
    { base: '/evaluations', total: tasks.data?.total ?? 0, label: '评测任务' },
    { base: '/suts', total: suts.data?.total ?? 0, label: '被测对象' },
    { base: '/suites', total: suites.data?.total ?? 0, label: '评测套件' },
  ].filter((item) => item.total > 5);

  const choose = (row: Row) => {
    navigate(row.to);
    onOpenChange(false);
  };

  return (
    <Modal
      open={open}
      footer={null}
      closable={false}
      width={620}
      destroyOnHidden
      onCancel={() => onOpenChange(false)}
      afterClose={() => lastFocus.current?.focus()}
      styles={{ body: { padding: 0 } }}
    >
      <div className="command-palette">
        <div className="command-input">
          <Search size={16} aria-hidden="true" />
          <Input
            ref={inputRef}
            variant="borderless"
            placeholder="搜索页面、数据集、评测任务、被测对象、套件…"
            aria-label="全局搜索"
            value={query}
            onChange={(event) => {
              setQuery(event.target.value);
              setActive(0);
            }}
            onKeyDown={(event) => {
              if (event.key === 'ArrowDown') {
                event.preventDefault();
                setActive((value) => Math.min(value + 1, rows.length - 1));
              } else if (event.key === 'ArrowUp') {
                event.preventDefault();
                setActive((value) => Math.max(value - 1, 0));
              } else if (event.key === 'Enter') {
                event.preventDefault();
                const row = rows[active];
                if (row) {
                  choose(row);
                }
              } else if (event.key === 'Escape') {
                onOpenChange(false);
              }
            }}
          />
          <kbd>Esc</kbd>
        </div>
        <div className="command-results" role="listbox" aria-label="搜索结果">
          {rows.length === 0 && (
            <p className="command-empty">
              {debounced
                ? '没有匹配的页面或资源'
                : '输入关键词搜索；支持页面名称与别名（如「榜单」「门禁」）'}
            </p>
          )}
          {rows.map((row, index) => (
            <button
              type="button"
              key={row.key}
              role="option"
              aria-selected={index === active}
              className={index === active ? 'command-row active' : 'command-row'}
              onMouseEnter={() => setActive(index)}
              onClick={() => choose(row)}
            >
              <span>{row.label}</span>
              <span className="command-row-meta">
                <Tag>{row.group}</Tag>
                {row.hint}
              </span>
            </button>
          ))}
          {searchFailed && <p className="command-error">搜索服务暂不可用，页面导航仍可使用。</p>}
          {debounced && totalMore.length > 0 && (
            <div className="command-more">
              {totalMore.map((item) => (
                <button
                  type="button"
                  key={item.base}
                  onClick={() => {
                    navigate(`${item.base}?q=${encodeURIComponent(debounced)}`);
                    onOpenChange(false);
                  }}
                >
                  在{item.label}中查看全部 {item.total} 条
                </button>
              ))}
            </div>
          )}
        </div>
      </div>
    </Modal>
  );
}
