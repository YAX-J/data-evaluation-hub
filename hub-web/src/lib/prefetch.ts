/** 路由级预取：鼠标悬停/键盘聚焦导航项时提前加载对应页面分包。 */

const loaders: Record<string, () => Promise<unknown>> = {
  '/': () => import('../pages/Overview'),
  '/datasets': () => import('../pages/Datasets'),
  '/pipelines': () => import('../pages/Pipelines'),
  '/suts': () => import('../pages/Suts'),
  '/suites': () => import('../pages/Suites'),
  '/evaluations': () => import('../pages/Evaluations'),
  '/reports': () => import('../pages/Reports'),
  '/leaderboard': () => import('../pages/Leaderboard'),
  '/arena': () => import('../pages/Arena'),
  '/gates': () => import('../pages/Gates'),
  '/plugins': () => import('../pages/Plugins'),
  '/credentials': () => import('../pages/Credentials'),
  '/settings': () => import('../pages/Settings'),
};

const pending = new Set<string>();

/**
 * 预取页面分包；首屏不调用，仅在用户悬停/聚焦导航时触发。
 *
 * @param path 导航路径（与 `lib/nav.ts` 的 `to` 一致）。
 */
export function prefetchRoute(path: string) {
  const loader = loaders[path];
  if (!loader || pending.has(path)) {
    return;
  }
  // 省流/弱网下不预取，避免抢首屏带宽。
  const connection = (navigator as unknown as { connection?: { saveData?: boolean } }).connection;
  if (connection?.saveData) {
    return;
  }
  pending.add(path);
  void loader().catch(() => pending.delete(path));
}
