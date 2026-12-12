import type { Badcase } from '../services/contracts';

// 丢失回执时由控制面恢复状态。只有明确失败或取消，才能创建下一次尝试。
export function canFeedback(row: Pick<Badcase, 'feedback' | 'feedbackDatasetVersionId'>) {
  const progress = row.feedback;
  return progress
    ? ['FAILED', 'CANCELLED'].includes(progress.importStatus)
    : !row.feedbackDatasetVersionId;
}

export function feedbackLabel(row: Pick<Badcase, 'feedback' | 'feedbackDatasetVersionId'>) {
  const progress = row.feedback;
  if (!progress) {
    return row.feedbackDatasetVersionId ? '状态待核对' : '未回流';
  }
  switch (progress.importStatus) {
    case 'FAILED':
      return '导入失败，可重试';
    case 'CANCELLED':
      return '导入已取消，可重试';
    case 'PAUSED':
      return '导入已暂停';
    case 'SUCCEEDED':
      if (progress.versionStatus !== 'PUBLISHED') {
        return '待审核发布';
      }
      return progress.retests.length ? '已复评' : '已发布，待复评';
    default:
      return '导入中';
  }
}
