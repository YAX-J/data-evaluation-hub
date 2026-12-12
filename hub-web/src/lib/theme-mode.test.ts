import { describe, expect, it } from 'vitest';
import { readThemeMode, resolveTheme } from './theme-mode';

describe('主题模式', () => {
  it('manual light/dark 直接生效', () => {
    expect(resolveTheme('light', true)).toBe('light');
    expect(resolveTheme('dark', false)).toBe('dark');
  });

  it('system 跟随系统偏好', () => {
    expect(resolveTheme('system', true)).toBe('dark');
    expect(resolveTheme('system', false)).toBe('light');
  });

  it('node 环境下无 localStorage 时回退跟随系统', () => {
    expect(readThemeMode()).toBe('system');
  });
});
