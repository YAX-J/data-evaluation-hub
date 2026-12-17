import { afterEach, describe, expect, it, vi } from 'vitest';
import { randomUuid } from './uuid';

const v4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('randomUuid', () => {
  it('优先使用浏览器原生 UUID', () => {
    const randomUUID = vi.fn(() => 'e889e7c2-1529-405e-acc0-678cafe912b4');
    vi.stubGlobal('crypto', { randomUUID });
    expect(randomUuid()).toMatch(v4);
    expect(randomUUID).toHaveBeenCalledOnce();
  });

  it.each([0, 64, 128, 192, 255])('HTTP 环境保留随机位并设置版本和变体，输入 %i', (byte) => {
    const getRandomValues = vi.fn((bytes: Uint8Array) => bytes.fill(byte));
    vi.stubGlobal('crypto', { randomUUID: undefined, getRandomValues });
    const uuid = randomUuid();
    expect(uuid).toMatch(v4);
    expect(getRandomValues).toHaveBeenCalledOnce();
    if (byte === 255) {
      expect(uuid).toBe('ffffffff-ffff-4fff-bfff-ffffffffffff');
    }
  });

  it('缺少安全随机源时阻止写入', () => {
    vi.stubGlobal('crypto', undefined);
    expect(() => randomUuid()).toThrow('安全随机数');
  });
});
