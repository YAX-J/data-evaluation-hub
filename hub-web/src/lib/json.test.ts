import { describe, expect, it } from 'vitest';
import { formatJsonText, parseJsonObjectSafe } from './json';

describe('JSON 输入校验与中文化', () => {
  it('合法对象解析成功', () => {
    const result = parseJsonObjectSafe('{"threshold":0.8,"enabled":true}');
    expect(result.ok).toBe(true);
    if (result.ok) {
      expect(result.value).toEqual({ threshold: 0.8, enabled: true });
    }
  });

  it('数组与 null 都按「不是对象」拒绝', () => {
    expect(parseJsonObjectSafe('[1,2]')).toEqual({
      ok: false,
      error: '请输入 JSON 对象（以 { 开头、} 结尾）',
    });
    expect(parseJsonObjectSafe('null').ok).toBe(false);
  });

  it('空文本给出明确提示', () => {
    expect(parseJsonObjectSafe('   ')).toEqual({ ok: false, error: '请输入 JSON 配置对象' });
  });

  it('语法错误翻译为中文并尽量给出行号', () => {
    const result = parseJsonObjectSafe('{\n  "a": 1,\n  "b": 2,\n}');
    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.error).toContain('JSON 语法错误');
      expect(result.error).toMatch(/第 \d+ 行/);
      expect(result.error).not.toContain('Unexpected token');
    }
  });

  it('格式化成功返回缩进文本，失败时保留原文', () => {
    expect(formatJsonText('{"a":1}')).toEqual({ text: '{\n  "a": 1\n}' });
    const broken = formatJsonText('{oops}');
    expect(broken.text).toBe('{oops}');
    expect(broken.error).toBeTruthy();
  });
});
