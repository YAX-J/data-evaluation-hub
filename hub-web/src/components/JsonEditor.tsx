import { useMemo, useState } from 'react';
import { Button, Input, Segmented, Space, Typography } from 'antd';
import { AlignLeft, Plus, Trash2 } from 'lucide-react';
import { formatJsonText, parseJsonObjectSafe } from '../lib/json';

type Mode = 'form' | 'json';

/** 判断值是否可用「键值对」表达；嵌套对象与数组要求用高级 JSON。 */
function isScalar(value: unknown) {
  return value === null || ['string', 'number', 'boolean'].includes(typeof value);
}

/** 把结构化条目写回 JSON 文本；空键忽略，重复键以后者为准。 */
function serializeEntries(entries: Array<{ key: string; value: string }>) {
  const record: Record<string, unknown> = {};
  for (const entry of entries) {
    const key = entry.key.trim();
    if (!key) {
      continue;
    }
    const raw = entry.value.trim();
    if (!raw) {
      record[key] = '';
      continue;
    }
    try {
      record[key] = JSON.parse(raw);
    } catch {
      record[key] = raw;
    }
  }
  return JSON.stringify(record, null, 2);
}

/**
 * 双模 JSON 编辑器：默认「字段表单」降低手写 JSON 的门槛，高级 JSON 保留完整能力。
 *
 * 设计原因：注册被测对象、创建套件等高频表单此前要求用户直接写 JSON，
 * 没有示例、没有格式化、报错是英文；这里把标量字段拆成键值对，
 * 嵌套结构退化为高级模式，解析错误统一翻译成中文并给出行号。
 *
 * 用法：作为 antd Form.Item 的子控件（受控 value/onChange，值仍为 JSON 字符串）。
 */
export function JsonEditor({
  value = '{}',
  onChange,
  disabled,
  rows = 6,
  label = '参数配置',
}: {
  value?: string;
  onChange?: (value: string) => void;
  disabled?: boolean;
  rows?: number;
  label?: string;
}) {
  const [mode, setMode] = useState<Mode>('form');
  const [formatError, setFormatError] = useState<string>();
  const parsed = useMemo(() => parseJsonObjectSafe(value), [value]);

  const entries = useMemo(() => {
    if (!parsed.ok) {
      return [];
    }
    return Object.entries(parsed.value).map(([key, item]) => ({
      key,
      value: typeof item === 'string' ? JSON.stringify(item) : JSON.stringify(item) || 'null',
      nested: !isScalar(item),
    }));
  }, [parsed]);

  const update = (next: Array<{ key: string; value: string }>) => {
    onChange?.(serializeEntries(next));
  };

  const structured = mode === 'form' && parsed.ok && entries.every((entry) => !entry.nested);

  return (
    <div className="json-editor">
      <div className="json-editor-toolbar">
        <Segmented
          size="small"
          value={mode}
          onChange={(next) => setMode(next as Mode)}
          options={[
            { label: '字段表单', value: 'form' },
            { label: '高级 JSON', value: 'json' },
          ]}
          disabled={disabled}
        />
        {mode === 'json' && (
          <Button
            size="small"
            icon={<AlignLeft size={14} />}
            disabled={disabled}
            onClick={() => {
              const result = formatJsonText(value);
              if (result.error) {
                setFormatError(result.error);
                return;
              }
              setFormatError(undefined);
              onChange?.(result.text);
            }}
          >
            格式化
          </Button>
        )}
      </div>
      {mode === 'form' && (
        <>
          {!parsed.ok && (
            <Typography.Text type="warning" className="json-editor-hint">
              当前内容不是合法 JSON：{parsed.error}。切换到「高级 JSON」修正。
            </Typography.Text>
          )}
          {parsed.ok && entries.some((entry) => entry.nested) && (
            <Typography.Text type="secondary" className="json-editor-hint">
              存在嵌套对象或数组，请切换到「高级 JSON」编辑。
            </Typography.Text>
          )}
          {structured && (
            <Space direction="vertical" style={{ width: '100%' }}>
              {entries.map((entry, index) => (
                <div className="json-editor-row" key={`${entry.key}-${index}`}>
                  <Input
                    aria-label={`${label}字段名 ${index + 1}`}
                    value={entry.key}
                    disabled={disabled}
                    placeholder="字段名"
                    onChange={(event) => {
                      const next = [...entries];
                      next[index] = { ...next[index], key: event.target.value };
                      update(next);
                    }}
                  />
                  <Input
                    aria-label={`${label}字段值 ${entry.key || index + 1}`}
                    value={entry.value}
                    disabled={disabled}
                    placeholder="值，例如 0.8 / true / 文本"
                    onChange={(event) => {
                      const next = [...entries];
                      next[index] = { ...next[index], value: event.target.value };
                      update(next);
                    }}
                  />
                  <Button
                    type="text"
                    aria-label={`删除字段 ${entry.key || index + 1}`}
                    disabled={disabled}
                    icon={<Trash2 size={15} />}
                    onClick={() => update(entries.filter((_, item) => item !== index))}
                  />
                </div>
              ))}
              <Button
                type="dashed"
                block
                icon={<Plus size={15} />}
                disabled={disabled}
                onClick={() => update([...entries, { key: '', value: '' }])}
              >
                添加字段
              </Button>
              {!entries.length && (
                <Typography.Text type="secondary" className="json-editor-hint">
                  还没有字段。可直接添加，或切换到「高级 JSON」粘贴配置。
                </Typography.Text>
              )}
            </Space>
          )}
        </>
      )}
      {mode === 'json' && (
        <>
          <Input.TextArea
            value={value}
            disabled={disabled}
            rows={rows}
            spellCheck={false}
            className="code-input"
            aria-label={`${label} JSON`}
            onChange={(event) => {
              setFormatError(undefined);
              onChange?.(event.target.value);
            }}
          />
          {formatError && (
            <Typography.Text type="danger" className="json-editor-hint">
              {formatError}
            </Typography.Text>
          )}
        </>
      )}
      {mode === 'form' && entries.length > 0 && (
        <Typography.Text type="secondary" className="json-editor-hint">
          值支持 JSON 字面量：文本请用引号（"示例"），布尔用 true/false，数字直接填写。
        </Typography.Text>
      )}
    </div>
  );
}
