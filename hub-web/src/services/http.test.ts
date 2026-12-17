import { afterEach, describe, expect, it, vi } from 'vitest';
import { z } from 'zod';
import {
  ApiError,
  clearPendingOperations,
  json,
  parseRetryAfter,
  projectPath,
  request,
  search,
} from './http';

afterEach(() => {
  clearPendingOperations();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const setup = () => {
  vi.stubGlobal('document', { cookie: 'XSRF-TOKEN=encoded%20csrf' });
  vi.stubGlobal('window', new EventTarget());
};

describe('real API request boundary', () => {
  it('HTTP 页面没有 randomUUID 时登录仍会发出带幂等键的请求', async () => {
    setup();
    const getRandomValues = globalThis.crypto.getRandomValues.bind(globalThis.crypto);
    vi.stubGlobal('crypto', { getRandomValues });
    const fetcher = vi.fn().mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetcher);
    await request('/auth/login', z.void(), json({ username: 'tester' }));
    const [url, options] = fetcher.mock.calls[0];
    expect(url).toContain('/auth/login');
    expect(options.method).toBe('POST');
    expect(new Headers(options.headers).get('Idempotency-Key')).toMatch(
      /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/,
    );
  });
  it('encodes project IDs and search terms without permitting path injection', () => {
    expect(projectPath('a/b', '/datasets')).toBe('/projects/a%2Fb/datasets');
    expect(search({ query: 'A&B', page: 2, empty: undefined })).toBe('?query=A%26B&page=2');
  });
  it('sends same-origin cookies, JSON and CSRF headers for writes', async () => {
    setup();
    const fetcher = vi.fn().mockResolvedValue(new Response('{"id":"saved"}', { status: 200 }));
    vi.stubGlobal('fetch', fetcher);
    await request('/projects', z.object({ id: z.string() }), json({ name: 'input' }));
    const options = fetcher.mock.calls[0][1] as RequestInit;
    expect(options.credentials).toBe('same-origin');
    expect(new Headers(options.headers).get('X-XSRF-TOKEN')).toBe('encoded csrf');
    expect(new Headers(options.headers).get('Content-Type')).toBe('application/json');
    expect(new Headers(options.headers).get('Idempotency-Key')).toMatch(/^[0-9a-f-]{36}$/);
  });
  it('does not set JSON Content-Type for multipart file uploads', async () => {
    setup();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 204 })));
    const body = new FormData();
    body.set('version', 'input');
    await request('/imports', z.void(), { method: 'POST', body });
    const options = vi.mocked(fetch).mock.calls[0][1]!;
    expect(new Headers(options.headers).has('Content-Type')).toBe(false);
    expect(new Headers(options.headers).has('Idempotency-Key')).toBe(true);
  });
  it('adds distinct keys to ordinary writes without caching secret request bodies', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);
    for (const key of ['first', 'second']) {
      await expect(
        request('/projects/p/credentials', z.void(), {
          ...json({ secret: 'test-only-secret' }),
          headers: { 'Idempotency-Key': key },
        }),
      ).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    }
    const keys = fetcher.mock.calls.map((call) =>
      new Headers(call[1].headers).get('Idempotency-Key'),
    );
    expect(keys).toEqual(['first', 'second']);
    fetcher.mockResolvedValue(new Response(null, { status: 204 }));
    await request('/projects', z.void(), { method: 'DELETE' });
    await request('/projects', z.void(), { method: 'PATCH' });
    const first = new Headers(fetcher.mock.calls[2][1].headers);
    const second = new Headers(fetcher.mock.calls[3][1].headers);
    expect(first.get('Idempotency-Key')).not.toBe(second.get('Idempotency-Key'));
    await request('/projects', z.void());
    expect(new Headers(fetcher.mock.calls[4][1].headers).has('Idempotency-Key')).toBe(false);
  });
  it('preserves caller keys for different multipart inputs after a lost response', async () => {
    setup();
    const fetcher = vi.fn().mockRejectedValue(new TypeError('lost response'));
    vi.stubGlobal('fetch', fetcher);
    for (const key of ['upload-one', 'upload-two', 'upload-one']) {
      const body = new FormData();
      body.set('file', new Blob([key]));
      await expect(
        request('/projects/p/datasets/d/imports', z.unknown(), {
          method: 'POST',
          body,
          headers: { 'Idempotency-Key': key },
        }),
      ).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    }
    expect(
      fetcher.mock.calls.map((call) => new Headers(call[1].headers).get('Idempotency-Key')),
    ).toEqual(['upload-one', 'upload-two', 'upload-one']);
  });
  it('rejects HTML fallback and malformed success payloads rather than manufacturing records', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response('<html>frontend fallback</html>')),
    );
    await expect(request('/projects', z.array(z.object({ id: z.string() })))).rejects.toMatchObject(
      { code: 'INVALID_RESPONSE' },
    );
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{"items":"wrong"}')));
    await expect(
      request('/projects', z.object({ items: z.array(z.unknown()) })),
    ).rejects.toBeInstanceOf(ApiError);
  });
  it('preserves permission error codes and trace IDs', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response('{"code":"FORBIDDEN","message":"no permission","traceId":"trace"}', {
          status: 403,
        }),
      ),
    );
    await expect(request('/private', z.unknown())).rejects.toMatchObject({
      status: 403,
      code: 'FORBIDDEN',
      traceId: 'trace',
    });
  });
  it('parses Retry-After seconds and HTTP dates, falling back on invalid values', () => {
    expect(parseRetryAfter('7')).toBe(7);
    expect(parseRetryAfter('0')).toBe(0);
    expect(
      parseRetryAfter('Wed, 21 Oct 2015 07:28:00 GMT', Date.parse('Wed, 21 Oct 2015 07:27:55 GMT')),
    ).toBe(5);
    expect(parseRetryAfter('not-a-date')).toBeUndefined();
    expect(parseRetryAfter(null)).toBeUndefined();
  });
  it('asks the caller to back off with the parsed Retry-After seconds on 429', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response('{"code":"RATE_LIMITED","message":"请求过于频繁"}', {
          status: 429,
          headers: { 'Retry-After': '7' },
        }),
      ),
    );
    await expect(request('/evaluations', z.unknown())).rejects.toMatchObject({
      status: 429,
      code: 'RATE_LIMITED',
      message: '请求过于频繁（请在 7 秒后重试）',
    });
  });
  it('uses the generic rate-limit hint when Retry-After is missing or invalid', async () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue(
          new Response('{}', { status: 429, headers: { 'Retry-After': 'later' } }),
        ),
    );
    await expect(request('/evaluations', z.unknown())).rejects.toMatchObject({
      status: 429,
      message: '请求过于频繁，请稍后重试。',
    });
  });
  it('still reports retry seconds when a 429 response has no JSON body', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        new Response('<html>gateway error</html>', {
          status: 429,
          headers: { 'Retry-After': '3' },
        }),
      ),
    );
    await expect(request('/evaluations', z.unknown())).rejects.toMatchObject({
      status: 429,
      message: '请求过于频繁，请在 3 秒后重试。',
    });
  });
  it('broadcasts authentication expiration and requires reauthentication', async () => {
    setup();
    const handler = vi.fn();
    window.addEventListener('hub:unauthorized', handler);
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 401 })));
    await expect(request('/auth/me', z.unknown())).rejects.toMatchObject({ status: 401 });
    expect(handler).toHaveBeenCalledOnce();
  });
  it('reports network failures, and never converts them into empty successful data', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('network')));
    await expect(request('/projects', z.array(z.unknown()))).rejects.toMatchObject({
      code: 'NETWORK_ERROR',
      status: 0,
    });
  });
  it('propagates caller cancellation without replacing it with a connection failure', async () => {
    const controller = new AbortController();
    controller.abort();
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(controller.signal.reason));
    await expect(request('/projects', z.unknown(), { signal: controller.signal })).rejects.toBe(
      controller.signal.reason,
    );
  });
  it('accepts 204 only when the contract expects no response body', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 204 })));
    await expect(request('/logout', z.void())).resolves.toBeUndefined();
    await expect(request('/projects', z.object({ id: z.string() }))).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
  });
  it('reuses an idempotency key after a lost response and starts a new key after success', async () => {
    setup();
    const fetcher = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('lost response'))
      .mockResolvedValue(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetcher);
    const submit = (key: string) =>
      request('/run', z.void(), {
        ...json({ input: 'same' }),
        headers: { 'Idempotency-Key': key },
      });
    await expect(submit('first')).rejects.toMatchObject({ code: 'NETWORK_ERROR' });
    await submit('second');
    await submit('third');
    const keys = fetcher.mock.calls.map((call) =>
      new Headers(call[1].headers).get('Idempotency-Key'),
    );
    expect(keys).toEqual(['first', 'first', 'third']);
  });
});
