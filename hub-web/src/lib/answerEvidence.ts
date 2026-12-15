import type { AnswerEvidence } from '../services/contracts';

export const structureMetric = 'hub.metric.json-schema';
export const citationMetric = 'hub.metric.stellar-citation';

export const verdictLabels = {
  CORRECT: '语义正确',
  INCORRECT: '语义错误',
  UNSURE: '仍需复核',
};

/** 沿用正文引用评判器的分段方式，保留空段和无法解析的编号。 */
export function paragraphs(answer: string) {
  return answer.replace(/\r\n/g, '\n').split('\n\n');
}

/** 可点击的编号严格从 1 开始，禁止将异常编号映射到其他片段。 */
export function citationIndex(marker: string, count: number) {
  if (!/^\[[1-9]\d{0,8}\]$/.test(marker)) return -1;
  const index = Number(marker.slice(1, -1)) - 1;
  return index < count ? index : -1;
}

/** 自动检查和人工判断独立展示，调用失败时不推断拒答或语义结果。 */
export function assessment(data: AnswerEvidence) {
  if (data.errorCode) return ['调用失败'];
  const tags: string[] = [];
  const hasAnswer = !!data.answer.trim();
  if (!hasAnswer || data.scores[structureMetric] === 0) tags.push('结构错误');
  if (data.scores[citationMetric] === 0) tags.push('证据不符');
  if (hasAnswer) {
    const latest = data.reviews[0];
    tags.push(latest ? verdictLabels[latest.verdict] : '待语义复核');
  }
  return tags;
}
