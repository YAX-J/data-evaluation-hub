import type { Pipeline } from '../services/contracts';

export function validateDag(
  nodes: Pipeline['nodes'],
  edges: Pipeline['edges'],
): string | undefined {
  if (!nodes.length) {
    return '请至少添加一个算子节点。';
  }
  const ids = new Set(nodes.map((node) => node.id));
  if (ids.size !== nodes.length) {
    return '节点 ID 不能重复。';
  }
  if (new Set(edges.map((edge) => edge.id)).size !== edges.length) {
    return '连接 ID 不能重复。';
  }
  const adjacency = new Map([...ids].map((id) => [id, [] as string[]]));
  const indegree = new Map([...ids].map((id) => [id, 0]));
  const pairs = new Set<string>();
  for (const edge of edges) {
    if (!ids.has(edge.source) || !ids.has(edge.target)) {
      return '连接引用了不存在的节点。';
    }
    const pair = JSON.stringify([edge.source, edge.target]);
    if (pairs.has(pair)) {
      return '两个节点之间存在重复连接。';
    }
    pairs.add(pair);
    adjacency.get(edge.source)!.push(edge.target);
    indegree.set(edge.target, indegree.get(edge.target)! + 1);
  }
  const queue = [...ids].filter((id) => indegree.get(id) === 0);
  let visited = 0;
  while (queue.length) {
    const current = queue.shift()!;
    visited++;
    for (const next of adjacency.get(current)!) {
      indegree.set(next, indegree.get(next)! - 1);
      if (indegree.get(next) === 0) {
        queue.push(next);
      }
    }
  }
  if (visited !== nodes.length) {
    return '流水线包含循环，请移除回路后保存。';
  }
  if (nodes.length > 1) {
    const connected = new Set([nodes[0].id]);
    let changed = true;
    while (changed) {
      changed = false;
      for (const edge of edges) {
        if (connected.has(edge.source) || connected.has(edge.target)) {
          const size = connected.size;
          connected.add(edge.source);
          connected.add(edge.target);
          if (connected.size > size) {
            changed = true;
          }
        }
      }
    }
    if (connected.size !== nodes.length) {
      return '存在未连接的节点，请将算子连成一条完整流水线。';
    }
  }
}

export const isRunning = (status?: string) =>
  !!status && ['PENDING', 'QUEUED', 'RUNNING'].includes(status);

/** 任务或流水线运行到达终态后不再轮询。 */
export const isTerminalStatus = (status?: string | null) =>
  !!status && ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(status);

export const formatNumber = (value: number | undefined | null) =>
  value == null ? '—' : new Intl.NumberFormat('zh-CN').format(value);

export const formatDate = (value?: string | null) =>
  value
    ? new Intl.DateTimeFormat('zh-CN', {
        dateStyle: 'medium',
        timeStyle: 'short',
        timeZone: 'Asia/Shanghai',
      }).format(new Date(value))
    : '—';

export function parseObject(value: string): Record<string, unknown> {
  const parsed: unknown = JSON.parse(value);
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('请输入 JSON 对象。');
  }
  return parsed as Record<string, unknown>;
}
