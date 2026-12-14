import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const normalize = (text) => text.replaceAll(/\s/g, '');
const markdownCell = (text) => text.replaceAll('|', '\\|').replaceAll(/\r?\n/g, ' ');

// Hub 已将子任务限定到项目、父任务和指定 SUT，客户端再核对冻结版本与完整题号集合。
export function parseDetails(text, state, cases) {
  const pending = new Set(cases.map((item) => item.caseId));
  const rows = [];
  const observations = { actualSamples: 0, cacheHits: 0, unknown: 0 };
  for (const line of text.split(/\r?\n/)) {
    if (!line.trim()) continue;
    let row;
    try {
      row = JSON.parse(line);
    } catch {
      throw new Error('逐样本 JSONL 格式错误');
    }
    if (row?.sutId !== state.sutId || row.datasetVersionId !== state.versionId || row.split !== 'EVAL') {
      throw new Error('逐样本明细与 SUT、数据版本或分区不符');
    }
    if (!pending.delete(row.sampleId) || (row.prediction && (row.prediction.sampleId !== row.sampleId ||
      (state.sutVersion && row.prediction.sutVersion !== state.sutVersion)))) {
      throw new Error('逐样本明细含重复或不匹配的题号');
    }
    const hit = row.prediction?.reporting?.cacheHit;
    if (hit === 1 || hit === true) observations.cacheHits++;
    else if (hit === 0 || hit === false) observations.actualSamples++;
    else observations.unknown++;
    rows.push(row);
  }
  if (pending.size) throw new Error('逐样本明细缺少 ' + pending.size + ' 题，请稍后重导');
  if (state.performanceMode && (observations.cacheHits || observations.unknown)) {
    throw new Error('性能模式存在缓存命中或缺少调用观测');
  }
  return { rows, observations };
}

// 报告按断点累计的实际消耗汇总，命中缓存的预测仍可能保留旧用量或先前尝试的费用。
export function verifyUsage(rows, report) {
  let incompleteSamples = 0;
  let unmeteredSamples = 0;
  let inputTokens = 0;
  let outputTokens = 0;
  for (const { prediction } of rows) {
    const billing = prediction?.reporting;
    if (typeof prediction?.usageComplete !== 'boolean' || typeof billing?.sutUsageUnknown !== 'boolean') {
      throw new Error('缺少已配置的用量完整性标记');
    }
    if (!prediction.usageComplete) incompleteSamples++;
    if (billing.sutUsageUnknown) {
      unmeteredSamples++;
      continue;
    }
    for (const count of [billing.billedInputTokens, billing.billedOutputTokens]) {
      if (!Number.isSafeInteger(count) || count < 0) throw new Error('断点用量不是非负安全整数');
    }
    inputTokens += billing.billedInputTokens;
    outputTokens += billing.billedOutputTokens;
  }
  if (unmeteredSamples) {
    inputTokens = outputTokens = null;
  } else if (!Number.isSafeInteger(inputTokens) || !Number.isSafeInteger(outputTokens)) {
    throw new Error('任务用量超出安全整数范围');
  }
  if (report.usage?.inputTokens !== inputTokens || report.usage?.outputTokens !== outputTokens) {
    throw new Error('报告用量与逐题断点累计结果不一致');
  }
  return { inputTokens, outputTokens, incompleteSamples, unmeteredSamples };
}

function verifyCitations(sample, answer, anchors) {
  const parts = answer.answer.split(/ \[(\d+)\](?:\n\n|$)/);
  if (parts.length <= 1 || parts.at(-1)) {
    throw new Error(/\[\d+\]/.test(answer.answer)
      ? '正文引用格式不符，每段须以空格和 [编号] 结尾' : '正文缺少段落引用编号');
  }
  const references = [];
  for (let offset = 0; offset < parts.length - 1; offset += 2) {
    const quote = parts[offset];
    const index = Number(parts[offset + 1]);
    const excerpt = answer.citations[index - 1];
    if (!normalize(quote) || excerpt?.kind !== 'post' || !sample.expectedPostIds.includes(Number(excerpt.postId)) ||
      !normalize(excerpt.snippet).includes(normalize(quote))) {
      throw new Error('正文引用未指向包含该原句的预期文章片段');
    }
    references.push({ index, quote, postId: excerpt.postId, chunkIndex: excerpt.chunkIndex });
  }
  if (!anchors?.length || !anchors.every((anchor) => references.some(({ quote }) => normalize(quote).includes(normalize(anchor))))) {
    throw new Error('正文未覆盖冻结来源清单中的直接证据');
  }
  return references;
}

export async function exportResults({ cases, manifest, rows, directory, state, metric }) {
  const byId = new Map(rows.map((row) => [row.sampleId, row]));
  const items = rows.map(({ sampleId, sutId, scores, reasons, errorCode }) =>
    ({ sampleId, sutId, scores, reasons, errorCode }));
  await writeFile(join(directory, 'scores.json'), JSON.stringify({
    page: 1, pageSize: items.length, total: items.length, items,
  }, null, 2));
  await writeFile(join(directory, 'predictions.jsonl'), rows.map((row) => JSON.stringify(row)).join('\n') + '\n');
  const anchors = new Map();
  for (const binding of manifest.bindings) {
    for (const id of binding.caseIds) anchors.set(id, [...(anchors.get(id) ?? []), ...binding.quotes]);
  }
  const checks = [];
  for (const sample of cases) {
    const id = sample.caseId;
    const row = byId.get(id);
    const answerable = sample.expectedPostIds.length > 0;
    try {
      const citation = state.rule?.citation?.id;
      if (citation && row.scores?.[citation] !== 1) {
        throw new Error(row.scores?.[citation] === 0
          ? 'Hub 正文核验未通过，' + (row.reasons?.[citation] || '原因未提供') : 'Hub 正文评分缺失或无效');
      }
      if (row.errorCode || row.scores?.[metric] !== 1) throw new Error('Hub 结构评测未通过');
      const output = row.prediction?.output;
      if (!answerable) {
        if (output.doneReason !== 'refused' || output.evidenceSufficient !== false) throw new Error('应拒答题返回了作答状态');
        checks.push({ id, answerable, passed: true, references: [] });
        continue;
      }
      if (output.usage?.model !== state.chatModel || output.doneReason !== 'stop' || output.evidenceSufficient !== true) {
        throw new Error('实际模型或作答状态与本地配置不符');
      }
      checks.push({ id, answerable, passed: true, references: verifyCitations(sample, output, anchors.get(id)) });
    } catch (error) {
      checks.push({ id, answerable, passed: false, references: [], reason: error.message });
    }
  }
  const passed = checks.filter((item) => item.passed).length;
  const answerable = checks.filter((item) => item.answerable && item.passed).length;
  const referenceCount = checks.reduce((count, item) => count + item.references.length, 0);
  const summary = { taskId: state.evalId, completed: cases.length, passed, answerable, refused: passed - answerable, referenceCount, checks };
  await writeFile(join(directory, 'citations.json'), JSON.stringify(summary, null, 2) + '\n');
  const markdown = [
    '# 星笺 holdout_v3 正文引用验收', '',
    'Hub 任务 ' + state.evalId + '。生成模型 ' + state.chatModel + '，嵌入模型 ' + state.embeddingModel + '，使用内存检索。',
    '',
    '共执行 16 题，通过 ' + passed + '/16。直接证据通过 ' + answerable + '/8，应拒答 ' + (passed - answerable) +
      '/8，逐条核验正文引用 ' + referenceCount + ' 条。',
    '', '| 样本 | 证据或状态 | 引用 |', '| --- | --- | --- |',
  ];
  for (const check of checks) {
    if (!check.passed) markdown.push('| ' + check.id + ' | ' + markdownCell(check.reason) + ' | 失败 |');
    else if (!check.answerable) markdown.push('| ' + check.id + ' | 正确拒答 |  |');
    else for (const reference of check.references) {
      markdown.push('| ' + check.id + ' | ' + markdownCell(reference.quote) +
        ' | 编号 ' + reference.index + '，文章 ' + reference.postId + '，片段索引 ' + reference.chunkIndex + ' |');
    }
  }
  markdown.push('', '[Hub 报告](./report.md) · [样本评分](./scores.json) · [来源证明](./sources.json)');
  await writeFile(join(directory, 'citations.md'), markdown.join('\n') + '\n');
  console.log('验收通过 ' + passed + '/16，直接证据 ' + answerable + '/8，应拒答 ' + (passed - answerable) + '/8');
  return passed === cases.length;
}

// 比较接口按题号及输入哈希配对。只在每道题都有同口径评分时发布完整对比。
export async function exportComparison(diff, state, rows, directory, metric) {
  const baseline = state.baseline;
  if (baseline.evalId === state.evalId || diff.baselineSutId !== baseline.sutId ||
    diff.candidateSutId !== state.sutId || diff.metric !== metric ||
    diff.baselineOnly !== 0 || diff.candidateOnly !== 0 || diff.unscored !== 0 ||
    diff.total !== rows.length || diff.items.length !== rows.length) {
    throw new Error('基线与候选未完整配对，或存在未评分样本');
  }
  const expected = new Map(rows.map((row) => [row.sampleId, row.scores?.[metric]]));
  const counts = { improved: 0, unchanged: 0, regressed: 0 };
  const citation = state.rule?.citation?.id === metric;
  const file = citation ? 'citation-comparison' : 'comparison';
  const markdown = [
    citation ? '# 星笺正文引用评分对比' : '# 星笺结构评分对比', '',
    '基线任务 ' + baseline.evalId + '，候选任务 ' + state.evalId + '。',
    '套件 ' + state.suiteId + '，指标 ' + metric + '。正文引用另见 [核验明细](./citations.md)。', '',
    '| 题号 | 基线 | 候选 | 变化 |', '| --- | ---: | ---: | ---: |',
  ];
  for (const { sampleId, baselineScore, candidateScore, delta } of diff.items) {
    if (!Number.isFinite(baselineScore) || !Number.isFinite(candidateScore) ||
      candidateScore !== expected.get(sampleId) || !expected.delete(sampleId) ||
      delta !== candidateScore - baselineScore) {
      throw new Error('逐题对比存在重复、未知题号或评分不符');
    }
    counts[delta > 0 ? 'improved' : delta < 0 ? 'regressed' : 'unchanged']++;
    markdown.push('| ' + markdownCell(sampleId) + ' | ' + baselineScore + ' | ' + candidateScore + ' | ' + delta + ' |');
  }
  if (Object.keys(counts).some((key) => counts[key] !== diff[key])) throw new Error('对比汇总与逐题评分不一致');
  markdown.push('', '配对 ' + diff.total + ' 题，改善 ' + counts.improved + '，持平 ' + counts.unchanged +
    '，退化 ' + counts.regressed + '。');
  await writeFile(join(directory, file + '.json'), JSON.stringify({
    ...diff, baselineTaskId: baseline.evalId, candidateTaskId: state.evalId, suiteId: state.suiteId,
  }, null, 2) + '\n');
  await writeFile(join(directory, file + '.md'), markdown.join('\n') + '\n');
}
