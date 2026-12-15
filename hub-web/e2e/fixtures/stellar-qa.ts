import { createServer } from 'node:http';
import { once } from 'node:events';
import { z } from 'zod';

// 只使用独立构造的虚构资料。正常对照题用于识别整批误回流和漏配。
const question = '只根据《云杉观测站手册》，观测灯使用什么颜色？';
const unknown = '《云杉观测站手册》给出的月球基地面积是多少？';
const sentence = '观测灯使用琥珀色。';
const refusal = '文章里没有找到依据。';
const article = {
  kind: 'post',
  postId: 601,
  title: '云杉观测站手册',
  version: 'dev-1',
  chunkIndex: 0,
  snippet: sentence,
};

export const citationId = 'dev-citation';
export const refusalId = 'dev-refusal';
export const developmentSamples = [
  {
    id: citationId,
    prompt: question,
    topK: 5,
    gold: {
      answerable: true,
      expectedAnswer: sentence,
      sources: [{ kind: 'post', id: 601, version: 'dev-1', quotes: [sentence] }],
    },
  },
  {
    id: refusalId,
    prompt: unknown,
    topK: 5,
    gold: { answerable: false, sources: [], refusals: [refusal] },
  },
].map((row) => ({
  ...row,
  reference: {
    type: 'object',
    required: ['answer', 'doneReason', 'evidenceSufficient', 'citations'],
    properties: {
      answer: { type: 'string', minLength: 1 },
      doneReason: { const: row.gold.answerable ? 'stop' : 'refused' },
      evidenceSufficient: { const: row.gold.answerable },
      citations: { type: 'array' },
    },
  },
}));

const requestSchema = z.strictObject({ question: z.enum([question, unknown]), topK: z.literal(5) });

/** 仅替代被测端，真实 Hub 调用两个路径。退化端只改正文编号，保证结构仍通过。 */
export async function startStellarFixture(port: number) {
  const calls: string[] = [];
  const server = createServer(async (req, res) => {
    try {
      if (
        req.method !== 'POST' ||
        !['/stable/ai/qa', '/regressed/ai/qa'].includes(req.url ?? '') ||
        req.headers.authorization
      ) {
        res.writeHead(400).end();
        return;
      }
      const chunks: Buffer[] = [];
      for await (const chunk of req) chunks.push(chunk);
      // 若请求夹带 gold、reference 或其他样本字段，直接失败。
      const input = requestSchema.parse(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      const wrong = req.url === '/regressed/ai/qa';
      const answerable = input.question === question;
      calls.push((wrong ? 'regressed' : 'stable') + '/' + (answerable ? citationId : refusalId));
      const data = answerable
        ? {
            answer: sentence + (wrong ? ' [2]' : ' [1]'),
            doneReason: 'stop',
            evidenceSufficient: true,
            citations: [article],
          }
        : { answer: refusal, doneReason: 'refused', evidenceSufficient: false, citations: [] };
      res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify({ data }));
    } catch {
      res.writeHead(400).end();
    }
  });
  server.listen(port, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + port,
    calls,
    close: () =>
      new Promise<void>((resolve, reject) => {
        server.close((error) => (error ? reject(error) : resolve()));
        server.closeAllConnections();
      }),
  };
}
