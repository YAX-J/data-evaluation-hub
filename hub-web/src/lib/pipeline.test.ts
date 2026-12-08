import { describe, expect, it } from 'vitest';
import { isTerminalStatus, parseObject, validateDag } from './pipeline';
import type { Pipeline } from '../services/contracts';

const node = (id: string): Pipeline['nodes'][number] => ({
  id,
  pluginId: 'operator',
  label: id,
  position: { x: 0, y: 0 },
  config: {},
});

const edge = (source: string, target: string, id = `${source}-${target}`) => ({
  id,
  source,
  target,
});

describe('DAG integrity before persistence', () => {
  it('accepts a single operator and a branching acyclic pipeline', () => {
    expect(validateDag([node('a')], [])).toBeUndefined();
    expect(
      validateDag(['a', 'b', 'c', 'd'].map(node), [
        edge('a', 'b'),
        edge('a', 'c'),
        edge('b', 'd'),
        edge('c', 'd'),
      ]),
    ).toBeUndefined();
  });
  it('rejects empty pipelines, duplicate nodes and missing endpoints', () => {
    expect(validateDag([], [])).toContain('添加');
    expect(validateDag([node('a'), node('a')], [])).toContain('重复');
    expect(validateDag([node('a')], [edge('a', 'missing')])).toContain('不存在');
  });
  it('rejects self loops, multi node cycles and disconnected islands', () => {
    expect(validateDag([node('a')], [edge('a', 'a')])).toContain('循环');
    expect(
      validateDag(['a', 'b', 'c'].map(node), [edge('a', 'b'), edge('b', 'c'), edge('c', 'a')]),
    ).toContain('循环');
    expect(validateDag(['a', 'b', 'c'].map(node), [edge('a', 'b')])).toContain('未连接');
  });
  it('rejects duplicate edges and duplicate edge identifiers', () => {
    expect(validateDag(['a', 'b'].map(node), [edge('a', 'b'), edge('a', 'b', 'other')])).toContain(
      '重复连接',
    );
    expect(
      validateDag(['a', 'b', 'c'].map(node), [edge('a', 'b', 'same'), edge('b', 'c', 'same')]),
    ).toContain('ID');
  });
});

describe('operator configuration validation', () => {
  it('accepts objects and rejects arrays, null and malformed JSON', () => {
    expect(parseObject('{"threshold":0.8}')).toEqual({ threshold: 0.8 });
    for (const input of ['[]', 'null', '42', '{', '"text"']) {
      expect(() => parseObject(input)).toThrow();
    }
  });
});

describe('polling terminal states', () => {
  it('stops polling only for succeeded, failed or cancelled runs', () => {
    for (const status of ['SUCCEEDED', 'FAILED', 'CANCELLED']) {
      expect(isTerminalStatus(status)).toBe(true);
    }
    for (const status of ['QUEUED', 'RUNNING', 'PAUSED', 'PENDING', undefined, null]) {
      expect(isTerminalStatus(status)).toBe(false);
    }
  });
});
