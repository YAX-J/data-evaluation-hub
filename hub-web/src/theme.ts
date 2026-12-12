/**
 * 可视化配色常量：与 `src/styles.css` 中 `:root` 的视觉令牌保持同值。
 *
 * 约定：
 * 1. TSX/TS 中不再出现字面量色值，统一引用本模块；CSS 中统一引用 var(--...)。
 * 2. 两处修改必须同步（改这里就改 styles.css 的 :root），否则图表与正文会出现色差。
 * 3. 文本色三级均满足 WCAG AA 4.5:1，图表坐标轴标签使用 `textTertiary` 而不是更浅的灰。
 */
export const colors = {
  brand: '#244bc5',
  brandHover: '#4169dd',
  brandWeak: '#edf2ff',
  brandBorder: '#dde6fc',
  brandInk: '#4d659c',
  /** 画布连线、节点描边等图形元素的中性蓝，对应 --brand-canvas。 */
  brandCanvas: '#90a5d1',
  textPrimary: '#26334b',
  textSecondary: '#4f5e75',
  textTertiary: '#636f83',
  surface: '#ffffff',
  /** 页面底色，对应 styles.css 的 --bg-canvas。 */
  bgCanvas: '#f4f6fa',
  surfaceMuted: '#f8f9fc',
  surfaceSunken: '#fafbfe',
  surfaceHighlight: '#f6f8ff',
  border: '#e4e9f2',
  borderSubtle: '#edf0f5',
  success: '#3a9b79',
  warning: '#be8b4b',
  danger: '#cf1322',
} as const;

/**
 * 图表多序列配色：按顺序取用，保证同一页面内不同序列可区分。
 * 颜色是分类用途（不承担语义），因此保留独立色相，不并入品牌/状态令牌。
 */
export const chartPalette = [
  '#244bc5',
  '#d78962',
  '#20a779',
  '#d97706',
  '#8b5cf6',
  '#0891b2',
  '#e05252',
  '#64748b',
] as const;

/** ECharts 坐标轴与分割线：与页面边框、文本令牌同值，避免图表自成一套灰。 */
export const chartAxisColors = {
  line: colors.border,
  label: colors.textTertiary,
  splitLine: colors.borderSubtle,
} as const;
