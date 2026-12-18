import { afterEach, describe, expect, it, vi } from 'vitest';
import { api } from './api';
import { clearPendingOperations } from './http';

afterEach(() => {
  clearPendingOperations();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const setup = () => {
  vi.stubGlobal('document', { cookie: '' });
  vi.stubGlobal('window', new EventTarget());
};

const submittedKeys = (fetcher: ReturnType<typeof vi.fn>) =>
  fetcher.mock.calls.map((call) => new Headers(call[1].headers).get('Idempotency-Key'));

describe('idempotency keys for business submissions', () => {
  it('reuses the same key when the same feedback submission is retried', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);
    const retry = () => api.feedback('project', 'task', ['sample-b', 'sample-a'], 'dataset');

    await expect(retry()).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    await expect(retry()).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    expect(submittedKeys(fetcher)).toEqual([expect.any(String), expect.any(String)]);
    expect(submittedKeys(fetcher)[0]).toBe(submittedKeys(fetcher)[1]);
  });
  it('uses a different key for a different feedback submission', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);

    await expect(api.feedback('project', 'task', ['sample-a'], 'dataset')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    await expect(api.feedback('project', 'task', ['sample-b'], 'dataset')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    const keys = submittedKeys(fetcher);
    expect(keys[0]).not.toBe(keys[1]);
  });
  it('reuses a gate evaluation key across retries and isolates different tasks', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);

    await expect(api.runGate('project', 'policy', 'task-a', 'sut')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    await expect(api.runGate('project', 'policy', 'task-a', 'sut')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    await expect(api.runGate('project', 'policy', 'task-b', 'sut')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    const keys = submittedKeys(fetcher);
    expect(keys[0]).toBe(keys[1]);
    expect(keys[0]).not.toBe(keys[2]);
  });
  it('sends explicit idempotency keys for feedback and gate evaluation', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);

    await expect(api.feedback('project', 'task', ['sample'], 'dataset')).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    await expect(api.runGate('project', 'policy', 'task', 'a'.repeat(40))).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
    for (const key of submittedKeys(fetcher)) {
      expect(key).toMatch(/^[0-9a-f-]{36}$/);
    }
  });
});

it('separates full rankings from a preview of the same suite', async () => {
  setup();
  const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
  vi.stubGlobal('fetch', fetcher);
  await expect(api.leaderboard('p', 1, '', 's')).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
  await expect(api.leaderboard('p', 1, '', 's', 'score', undefined, 5)).rejects.toMatchObject({
    code: 'NETWORK_ERROR',
  });
  expect(fetcher.mock.calls[0][0]).toContain('samplingPercent=100');
  expect(fetcher.mock.calls[1][0]).toContain('samplingPercent=5');
});

it('starts a new key after confirmed import failure and reuses it if the retry response is lost', async () => {
  setup();
  const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
  vi.stubGlobal('fetch', fetcher);
  for (const prior of [[], ['failed'], ['failed']]) {
    await expect(api.feedback('p', 'task', ['sample'], 'dataset', prior)).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
    });
  }
  const [original, retry, replay] = submittedKeys(fetcher);
  expect(original).not.toEqual(retry);
  expect(retry).toEqual(replay);
});

it('submits validated agent sandbox planning requests to the project SUT endpoint', async () => {
  setup();
  const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
  vi.stubGlobal('fetch', fetcher);
  await expect(
    api.planAgentSandbox('proj-1', {
      name: 'demo-agent',
      repoUrl: 'https://github.com/example/demo-agent.git',
      commitSha: 'a'.repeat(40),
      entryType: 'python-callable',
      entry: 'agent:solve',
      hostPort: 18090,
      upstreamUrl: 'http://host.docker.internal:11434/v1',
      model: 'qwen2.5:14b',
      maxCallsPerSample: 10,
      maxTokensPerSample: 16000,
      cpus: 2,
      memoryMb: 2048,
      sampleTimeoutSeconds: 120,
      ociRuntime: 'default',
    }),
  ).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
  expect(fetcher.mock.calls[0][0]).toContain('/projects/proj-1/suts/agent-sandbox/plan');
});
