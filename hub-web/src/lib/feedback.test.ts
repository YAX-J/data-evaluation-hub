import { expect, it } from 'vitest';
import { canFeedback, feedbackLabel } from './feedback';
import type { Badcase } from '../services/contracts';

it('only unlocks a failed or cancelled import and waits for real publication and retest evidence', () => {
  const feedback: NonNullable<Badcase['feedback']> = {
    sampleId: 'sample',
    datasetId: 'dataset',
    versionId: 'version',
    version: 'v1',
    importTaskId: 'import',
    importStatus: 'RUNNING',
    versionStatus: 'DRAFT',
    retests: [],
  };
  const row = { feedbackDatasetVersionId: 'version', feedback };
  expect(canFeedback({ feedbackDatasetVersionId: null })).toBe(true);
  expect(canFeedback({ feedbackDatasetVersionId: 'legacy' })).toBe(false);
  expect(canFeedback(row)).toBe(false);
  expect(feedbackLabel(row)).toBe('导入中');
  for (const status of ['FAILED', 'CANCELLED'] as const) {
    feedback.importStatus = status;
    expect(canFeedback(row)).toBe(true);
  }
  feedback.importStatus = 'SUCCEEDED';
  expect(canFeedback(row)).toBe(false);
  expect(feedbackLabel(row)).toBe('待审核发布');
  feedback.versionStatus = 'PUBLISHED';
  expect(feedbackLabel(row)).toBe('已发布，待复评');
  feedback.retests.push({ taskId: 'retest', suiteId: 'new', sutId: 'candidate', score: 0.8 });
  expect(feedbackLabel(row)).toBe('已复评');
});
