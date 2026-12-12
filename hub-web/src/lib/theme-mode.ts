/** 主题模式：手动选择 > 系统偏好 > 浅色。 */
export type ThemeMode = 'light' | 'dark' | 'system';

const STORAGE_KEY = 'hub:theme';

export const themeModes: Array<{ value: ThemeMode; label: string }> = [
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色' },
  { value: 'system', label: '跟随系统' },
];

/** 读取用户偏好；存储不可用时按「跟随系统」。 */
export function readThemeMode(): ThemeMode {
  try {
    const stored = localStorage.getItem(STORAGE_KEY);
    if (stored === 'light' || stored === 'dark' || stored === 'system') {
      return stored;
    }
  } catch {
    // 忽略存储异常，回退系统偏好。
  }
  return 'system';
}

/** 解析最终生效主题。 */
export function resolveTheme(mode: ThemeMode, systemDark: boolean): 'light' | 'dark' {
  if (mode === 'system') {
    return systemDark ? 'dark' : 'light';
  }
  return mode;
}

/** 写入偏好并同步 <html data-theme> 与浏览器主题色。 */
export function applyThemeMode(mode: ThemeMode) {
  const resolved = resolveTheme(mode, window.matchMedia('(prefers-color-scheme: dark)').matches);
  document.documentElement.dataset.theme = resolved;
  document
    .querySelector('meta[name="theme-color"]')
    ?.setAttribute('content', resolved === 'dark' ? '#141a24' : '#244bc5');
  try {
    localStorage.setItem(STORAGE_KEY, mode);
  } catch {
    // 存储不可用时只影响持久化。
  }
  return resolved;
}
