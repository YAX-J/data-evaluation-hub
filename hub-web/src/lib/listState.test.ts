import { describe, expect, it } from 'vitest';
import { applyListPatch, parseListParams } from './listState';

describe('列表 URL 状态', () => {
  it('缺失参数时回退到第一页与默认页大小', () => {
    expect(parseListParams(new URLSearchParams())).toEqual({ page: 1, pageSize: 20, query: '' });
  });

  it('非法页码回退到第一页，而不是把 NaN 传给后端', () => {
    expect(parseListParams(new URLSearchParams('page=abc')).page).toBe(1);
    expect(parseListParams(new URLSearchParams('page=0')).page).toBe(1);
    expect(parseListParams(new URLSearchParams('page=-3')).page).toBe(1);
  });

  it('正常页码与允许的页大小被保留', () => {
    expect(parseListParams(new URLSearchParams('page=3&size=50&q=客服'))).toEqual({
      page: 3,
      pageSize: 50,
      query: '客服',
    });
  });

  it('未支持的页大小回退默认值，避免请求超出后端上限', () => {
    expect(parseListParams(new URLSearchParams('size=999')).pageSize).toBe(20);
    expect(parseListParams(new URLSearchParams('size=1')).pageSize).toBe(20);
  });

  it('清理分页与关键词时保留无关参数', () => {
    const next = applyListPatch(new URLSearchParams('page=4&q=基线&tab=report'), {
      page: null,
      q: null,
    });
    expect(next.toString()).toBe('tab=report');
  });

  it('写入关键词并重置页码后不会残留旧页码', () => {
    const next = applyListPatch(new URLSearchParams('page=4'), { q: '检索', page: null });
    expect(next.toString()).toBe('q=%E6%A3%80%E7%B4%A2');
  });
});
