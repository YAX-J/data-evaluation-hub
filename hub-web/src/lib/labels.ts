import type { Dataset, ProjectRole, Status } from '../services/contracts';

/**
 * 界面文案字典：枚举到中文的唯一来源。
 *
 * 设计原因：此前同一枚举在不同页面各写一份映射（有的页面甚至直接显示英文枚举），
 * 同一概念还出现多种叫法。这里集中维护，页面只允许引用本模块。
 */

/** 状态标签与颜色，供 StatusTag 与表格复用。 */
export const statusMeta: Record<Status, { label: string; color: string }> = {
  DRAFT: { label: '草稿', color: 'default' },
  PENDING: { label: '待处理', color: 'default' },
  QUEUED: { label: '排队中', color: 'gold' },
  RUNNING: { label: '运行中', color: 'processing' },
  PAUSED: { label: '已暂停', color: 'default' },
  SUCCEEDED: { label: '已完成', color: 'success' },
  FAILED: { label: '失败', color: 'error' },
  CANCELLED: { label: '已取消', color: 'default' },
  PUBLISHED: { label: '已发布', color: 'blue' },
  PASSED: { label: '通过', color: 'success' },
  BLOCKED: { label: '已阻断', color: 'error' },
  ACTIVE: { label: '已登记', color: 'success' },
  DISABLED: { label: '已停用', color: 'default' },
  APPROVED: { label: '已批准', color: 'success' },
  REJECTED: { label: '已拒绝', color: 'error' },
};

/** 项目角色。 */
export const projectRoleLabels: Record<ProjectRole, string> = {
  PROJECT_ADMIN: '项目管理员',
  DEVELOPER: '开发者',
  EVALUATOR: '评测员',
  VIEWER: '只读成员',
};

/** 数据集可见范围。 */
export const visibilityLabels: Record<Dataset['visibility'], string> = {
  PRIVATE: '项目私有',
  SHARED: '受控共享',
  PUBLIC: '组织公开',
};

/** 数据模态。 */
export const modalityLabels: Record<Dataset['modality'], string> = {
  TEXT: '文本',
  CHAT: '对话',
  IMAGE: '图像',
  AUDIO: '音频',
  VIDEO: '视频',
  STRUCTURED: '结构化',
};

/** 隐私与防泄漏检查状态（后端返回大写枚举，界面不再直出）。 */
export const complianceLabels = {
  PENDING: '待复核',
  PASSED: '已通过',
  FAILED: '未通过',
} as const;

/** 任务类型：后端返回字符串，未登记的类型回退原文并加前缀说明。 */
export const taskTypeLabels: Record<string, string> = {
  EVALUATION: '评测任务',
  PIPELINE: '流水线执行',
  IMPORT: '数据导入',
  LEAKAGE_SCAN: '防泄漏扫描',
  ARENA: '盲测批次',
};

/** 盲测术语：页面、批次与创建入口叫法统一，避免三个「盲测」指不同事物。 */
export const arenaLabels = {
  page: '人工盲测',
  batch: '盲测批次',
  createBatch: '生成盲测批次',
} as const;

/**
 * 取字典文案，未登记的值回退原文而不是显示 undefined。
 *
 * @param map 文案字典。
 * @param value 后端返回值。
 * @returns 中文文案或原值。
 */
export function labelOf<T extends string>(
  map: Record<string, string>,
  value: T | null | undefined,
) {
  if (!value) {
    return '—';
  }
  return map[value] ?? value;
}
