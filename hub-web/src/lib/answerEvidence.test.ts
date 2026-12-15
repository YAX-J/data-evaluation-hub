import { describe, expect, it } from 'vitest';
import { answerReviewSchema, evidenceSchema } from '../services/contracts';
import {
  assessment,
  citationIndex,
  paragraphs,
  citationMetric,
  structureMetric,
} from './answerEvidence';

const data = evidenceSchema.parse({
  sampleId: 'sample',
  prompt: '问题',
  expectedAnswer: '',
  refusals: [],
  absentTitles: [],
  sources: [],
  answer: '正文 [1]',
  doneReason: 'stop',
  citations: [],
  scores: {},
  reasons: {},
  errorCode: '',
  answerFingerprint: 'a'.repeat(64),
  reviews: [],
});

describe('单题问答证据', () => {
  it('保留换行、空段和异常编号，禁止编号回绕', () => {
    expect(paragraphs('首行\r\n\r\n末行\n\n')).toEqual(['首行', '末行', '']);
    expect(citationIndex('[2]', 2)).toBe(1);
    for (const marker of ['[0]', '[01]', '[3]', '[1234567890]', '[1][2]']) {
      expect(citationIndex(marker, 2)).toBe(-1);
    }
  });
  it('分别保留结构、证据和待复核状态，调用失败独立呈现', () => {
    const failed = { ...data, scores: { [structureMetric]: 0, [citationMetric]: 0 } };
    expect(assessment(failed)).toEqual(['结构错误', '证据不符', '待语义复核']);
    expect(assessment({ ...failed, errorCode: 'TIMEOUT' })).toEqual(['调用失败']);
    expect(assessment({ ...data, answer: '' })).toEqual(['结构错误']);
    expect(assessment({ ...data, scores: { [citationMetric]: 1 } })).toEqual(['待语义复核']);
  });
  it('空意见和无效指纹不可提交，拒答核查可明确选择否', () => {
    const review = {
      answerFingerprint: data.answerFingerprint,
      verdict: 'CORRECT',
      containsFacts: false,
      comment: '已核对',
    };
    expect(answerReviewSchema.parse(review)).toEqual(review);
    expect(answerReviewSchema.safeParse({ ...review, comment: ' ' }).success).toBe(false);
    expect(answerReviewSchema.safeParse({ ...review, answerFingerprint: '0' }).success).toBe(false);
  });
});
