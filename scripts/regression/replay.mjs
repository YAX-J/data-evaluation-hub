import { createServer } from 'node:http';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { once } from 'node:events';
import { check, digest } from './monitor.mjs';
import { stellarSamples } from './retrieval.mjs';

// 两端必须来自同一份归档，并对齐原题和正例。允许归档只覆盖黄金集的一个明确子集。
export function archivedPair(dataset, archive, strategies) {
  const depth = Math.max(...archive.ks);
  const candidates = stellarSamples(dataset, depth);
  check(strategies.length === 2 && strategies[0] !== strategies[1], '需要两个独立策略');
  const sides = strategies.map(strategy => {
    const summary = archive.perStrategy[strategy];
    check(summary && !summary.errorCount, '归档缺失或存在模型调用错误');
    const rows = archive.cases.filter(row => row.strategy === strategy && row.caseType === 'answerable');
    const rankings = new Map();
    for (const row of rows) {
      const sample = candidates.find(item => item.id === row.caseId);
      check(sample && sample.prompt === row.question && !rankings.has(sample.prompt) &&
        Array.isArray(row.relevantPosts) && row.relevantPosts.length === Object.keys(sample.reference).length &&
        new Set(row.relevantPosts).size === row.relevantPosts.length &&
        row.relevantPosts.every(key => Object.hasOwn(sample.reference, key)) &&
        Array.isArray(row.retrievedPosts) && row.retrievedPosts.every(Number.isSafeInteger),
      '归档题面、标注或排名不符');
      rankings.set(sample.prompt, row.retrievedPosts);
    }
    check(rankings.size > 0 && rankings.size === summary.answerableCases, '归档正例数不符');
    return rankings;
  });
  const samples = candidates.filter(sample => sides.every(side => side.has(sample.prompt)));
  check(sides.every(side => side.size === samples.length), '两侧题集不一致');
  return { samples, sides, depth };
}

// 只对回环上的固定路径提供离线回放，未知题面直接报错，禁止返回相关性标注。
export function replayServer(respond) {
  return createServer(async (req, res) => {
    try {
      check(req.method === 'POST', '请求方式无效');
      let text = '';
      req.setEncoding('utf8');
      for await (const chunk of req) {
        text += chunk;
        check(text.length <= 32768, '请求过大');
      }
      const result = respond(req.url, JSON.parse(text));
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(result));
    } catch {
      res.writeHead(400).end();
    }
  });
}

export function stellarResponse(pair, path, request) {
  const side = ['/baseline', '/candidate'].indexOf(path);
  const ids = pair.sides[side]?.get(request.question);
  check(ids && request.topK === pair.depth && Object.keys(request).length === 2, '未知回放请求');
  return { retrievedPosts: ids };
}

// 人工构造的两个搜索版本，分别覆盖次序变化、漏召回、空结果与重复文章。
const myblog = new Map([
  ['索引', [[12, 9], [9, 12]]],
  ['事务隔离', [[15], []]],
  ['缓存', [[22, 9], [22, 22, 9]]],
  ['分页', [[7, 33], [33]]],
]);

export function blogResponse(side, path, request) {
  const ranked = myblog.get(request.keyword)?.[side];
  check(path === '/post/search' && ranked && request.size === 5 && Object.keys(request).length === 2,
    '未知搜索请求');
  return { code: 200, message: '受控回放', data: {
    list: ranked.map(postId => ({ postId, title: '示例文章' })), page: 1, size: 5, total: ranked.length,
  } };
}

async function serve([mode, dataset, archive, directory, left = 'sparse', right = 'hybrid']) {
  const servers = [];
  try {
    if (mode === 'myblog') {
      for (const side of [0, 1]) {
        const server = replayServer((path, request) => blogResponse(side, path, request));
        servers.push(server);
        await once(server.listen(55903 + side, '127.0.0.1'), 'listening');
      }
      console.log('myblog 受控回放已启动，端口 55903、55904');
      return;
    }
    check(mode === 'stellar', '未知回放类型');
    const source = JSON.parse(await readFile(dataset, 'utf8'));
    const result = JSON.parse(await readFile(archive, 'utf8'));
    const pair = archivedPair(source, result, [left, right]);
    const server = replayServer((path, request) => stellarResponse(pair, path, request));
    servers.push(server);
    await once(server.listen(55905, '127.0.0.1'), 'listening');
    await mkdir(directory, { recursive: true });
    const template = JSON.parse(await readFile(new URL('template.json', import.meta.url)));
    template.name = '星笺检索归档回放';
    template.corpus = digest([source, result.corpusSource, result.corpusPosts, result.corpusChunks]);
    template.k = Math.min(5, pair.depth);
    template.cutoffs = { 'hub.metric.mrr-at-k': pair.depth };
    for (const [index, name] of ['baseline', 'candidate'].entries()) {
      template[name] = { endpoint: 'http://127.0.0.1:55905/' + name,
        build: digest([result, [left, right][index]]) };
    }
    await writeFile(join(directory, 'retrieval.jsonl'),
      pair.samples.map(row => JSON.stringify(row)).join('\n') + '\n', { flag: 'wx' });
    await writeFile(join(directory, 'stellar.local.json'), JSON.stringify(template, null, 2) + '\n', { flag: 'wx' });
    console.log(JSON.stringify({ mode: 'archive', samples: pair.samples.length, port: 55905 }));
  } catch {
    for (const server of servers) server.close();
    console.error('回放未启动，请核对端口、空输出目录、两侧策略和归档。');
    process.exitCode = 2;
  }
}

if (import.meta.main) await serve(process.argv.slice(2));
