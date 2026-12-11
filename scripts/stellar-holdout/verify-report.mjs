import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const normalize = (text) => text.replaceAll(/\s/g, '');
const markdownCell = (text) => text.replaceAll('|', '\\|').replaceAll(/\r?\n/g, ' ');

async function readPredictions(state) {
  const endpoint = new URL(process.env.HUB_CLICKHOUSE_ENDPOINT);
  if (!['http:', 'https:'].includes(endpoint.protocol) ||
    !['127.0.0.1', 'localhost', '[::1]'].includes(endpoint.hostname) || endpoint.username || endpoint.password) {
    throw new Error('样本证据读取仅允许连接本机 ClickHouse');
  }
  endpoint.searchParams.set('param_project', state.projectId);
  endpoint.searchParams.set('param_target', state.sutId);
  endpoint.searchParams.set('param_version', state.versionId);
  const response = await fetch(endpoint, {
    method: 'POST', redirect: 'error', signal: AbortSignal.timeout(15_000),
    headers: {
      'X-ClickHouse-User': process.env.HUB_CLICKHOUSE_USERNAME,
      'X-ClickHouse-Key': process.env.HUB_CLICKHOUSE_PASSWORD,
      'X-ClickHouse-Database': process.env.HUB_CLICKHOUSE_DATABASE,
      'Content-Type': 'text/plain',
    },
    body: [
      'SELECT eval_task_id, sample_id, prediction_json, error_code FROM eval_sample_results FINAL',
      'WHERE project_id={project:String} AND target_id={target:String} AND dataset_version_id={version:String}',
      'ORDER BY sample_id FORMAT JSONEachRow',
    ].join('\n'),
  });
  if (!response.ok) throw new Error('读取本机 ClickHouse 明细失败：HTTP ' + response.status);
  return (await response.text()).split(/\r?\n/).filter(Boolean).map(JSON.parse);
}

function verifyCitations(sample, answer, anchors) {
  const parts = answer.answer.split(/ \[(\d+)\](?:\n\n|$)/);
  if (parts.length <= 1 || parts.at(-1)) throw new Error('正文缺少段落引用编号');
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

export async function exportResults({ cases, manifest, scores, directory, state, metric }) {
  const rows = await readPredictions(state);
  if (rows.length !== cases.length || new Set(rows.map((row) => row.sample_id)).size !== cases.length ||
    new Set(rows.map((row) => row.eval_task_id)).size !== 1) {
    throw new Error('实际推理明细未覆盖同一任务的全部 16 个样本');
  }
  await writeFile(join(directory, 'predictions.jsonl'), rows.map((row) => JSON.stringify(row)).join('\n') + '\n');
  const byId = new Map(rows.map((row) => [row.sample_id, row]));
  const scoreById = new Map(scores.items.filter((row) => row.sutId === state.sutId).map((row) => [row.sampleId, row]));
  const anchors = new Map();
  for (const binding of manifest.bindings) {
    for (const id of binding.caseIds) anchors.set(id, [...(anchors.get(id) ?? []), ...binding.quotes]);
  }
  const checks = [];
  for (const sample of cases) {
    const id = sample.caseId;
    const row = byId.get(id);
    const score = scoreById.get(id);
    const answerable = sample.expectedPostIds.length > 0;
    try {
      if (!row || row.error_code || score?.errorCode || score?.scores?.[metric] !== 1) throw new Error('Hub 结构评测未通过');
      const output = JSON.parse(row.prediction_json).output;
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
  if (passed !== cases.length) throw new Error('正文引用或结构验收未全部通过，已保存独立核验明细');
}
