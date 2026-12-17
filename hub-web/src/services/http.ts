import { randomUuid } from '../lib/uuid';
import { z } from 'zod';
import { errorSchema } from './contracts';

export class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
    public code: string,
    public traceId?: string,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

export const API_BASE = (import.meta.env.VITE_API_BASE_URL || '/api/v1').replace(/\/$/, '');

const TIMEOUT = 30_000;

const pendingOperations = new Map<string, { key: string; createdAt: number }>();

export function clearPendingOperations() {
  pendingOperations.clear();
}

function csrfToken(): string | undefined {
  const value = document.cookie
    .split('; ')
    .find((item) => item.startsWith('XSRF-TOKEN='))
    ?.slice(11);
  return value ? decodeURIComponent(value) : undefined;
}

/**
 * 解析 429 响应的 Retry-After 头，支持秒数与 HTTP 日期两种格式。
 *
 * @param value 响应头原文，缺失或非法时返回 undefined。
 * @param now 当前毫秒时间，便于确定性测试。
 * @returns 需要退避的秒数。
 */
export function parseRetryAfter(value: string | null, now = Date.now()): number | undefined {
  if (!value) {
    return undefined;
  }
  const text = value.trim();
  if (/^\d+$/.test(text)) {
    const seconds = Number(text);
    return Number.isFinite(seconds) ? Math.max(0, Math.ceil(seconds)) : undefined;
  }
  const timestamp = Date.parse(text);
  if (Number.isNaN(timestamp)) {
    return undefined;
  }
  return Math.max(0, Math.ceil((timestamp - now) / 1000));
}

export async function request<T>(
  path: string,
  schema: z.ZodType<T>,
  init: RequestInit = {},
  format: 'json' | 'blob' = 'json',
  attemptScope = '',
): Promise<T> {
  const headers = new Headers(init.headers);
  const explicitIdempotencyKey = headers.has('Idempotency-Key');
  headers.set('Accept', format === 'blob' ? '*/*' : 'application/json');
  if (init.body && !(init.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json');
  }
  if (init.method && !['GET', 'HEAD'].includes(init.method)) {
    if (!explicitIdempotencyKey) {
      headers.set('Idempotency-Key', randomUuid());
    }
    const token = csrfToken();
    if (token) {
      headers.set('X-XSRF-TOKEN', token);
    }
  }
  // 上次响应丢失时复用提交键；成功完成后，相同输入也可以使用新的提交键。
  // 只有显式声明幂等的调用才缓存重试键，普通写入及秘密请求不保留正文。
  const containsSecret = path.startsWith('/auth/') || /\/credentials(?:\/|$)/.test(path);
  const operation =
    explicitIdempotencyKey && !containsSecret && !(init.body instanceof FormData)
      ? `${init.method}:${path}:${attemptScope}:${String(init.body)}`
      : undefined;
  if (operation) {
    const previous = pendingOperations.get(operation);
    if (previous && Date.now() - previous.createdAt < 10 * 60_000) {
      headers.set('Idempotency-Key', previous.key);
    } else {
      if (pendingOperations.size >= 64) {
        pendingOperations.delete(pendingOperations.keys().next().value!);
      }
      pendingOperations.set(operation, {
        key: headers.get('Idempotency-Key')!,
        createdAt: Date.now(),
      });
    }
  }
  const signal = init.signal
    ? AbortSignal.any([init.signal, AbortSignal.timeout(TIMEOUT)])
    : AbortSignal.timeout(TIMEOUT);
  let response: Response;
  try {
    response = await fetch(`${API_BASE}${path}`, {
      ...init,
      headers,
      credentials: 'same-origin',
      signal,
    });
  } catch (error) {
    if (init.signal?.aborted) {
      throw error;
    }
    throw new ApiError(
      signal.aborted ? '请求超时，请稍后重试。' : '无法连接控制面服务，请检查后端服务与代理配置。',
      0,
      signal.aborted ? 'TIMEOUT' : 'NETWORK_ERROR',
    );
  }
  if (response.status === 401) {
    window.dispatchEvent(new Event('hub:unauthorized'));
  }
  if (
    operation &&
    response.status >= 400 &&
    response.status < 500 &&
    ![408, 429].includes(response.status)
  ) {
    pendingOperations.delete(operation);
  }
  if (response.status === 204) {
    const empty = schema.safeParse(undefined);
    if (empty.success) {
      if (operation) {
        pendingOperations.delete(operation);
      }
      return empty.data;
    }
    throw new ApiError('接口返回了空响应，请检查接口契约。', 204, 'INVALID_RESPONSE');
  }
  let payload: unknown;
  try {
    payload = format === 'blob' && response.ok ? await response.blob() : await response.json();
  } catch {
    const retryAfter =
      response.status === 429 ? parseRetryAfter(response.headers.get('Retry-After')) : undefined;
    const fallbackMessage = () => {
      if (response.status === 429) {
        return retryAfter !== undefined
          ? `请求过于频繁，请在 ${retryAfter} 秒后重试。`
          : '请求过于频繁，请稍后重试。';
      }
      return response.ok
        ? '接口返回的不是 JSON，请检查 API 地址与网关配置。'
        : `服务返回 HTTP ${response.status}，请检查后端服务。`;
    };
    throw new ApiError(fallbackMessage(), response.status, 'INVALID_RESPONSE');
  }
  if (!response.ok) {
    const parsed = errorSchema.safeParse(payload);
    const retryAfter =
      response.status === 429 ? parseRetryAfter(response.headers.get('Retry-After')) : undefined;
    const resolveFallbackMessage = () => {
      if (response.status === 401) {
        return '会话已过期，请重新登录。';
      } else if (response.status === 403) {
        return '没有访问此资源的权限。';
      } else if (response.status === 429 && retryAfter !== undefined) {
        return `请求过于频繁，请在 ${retryAfter} 秒后重试。`;
      } else if (response.status === 429) {
        return '请求过于频繁，请稍后重试。';
      } else {
        return `请求失败（HTTP ${response.status}）。`;
      }
    };

    const fallback = resolveFallbackMessage();
    let message = parsed.success ? parsed.data.message : fallback;
    if (response.status === 429 && retryAfter !== undefined && parsed.success) {
      message = `${message}（请在 ${retryAfter} 秒后重试）`;
    }
    throw new ApiError(
      message,
      response.status,
      parsed.success ? parsed.data.code : 'HTTP_ERROR',
      parsed.success ? parsed.data.traceId : undefined,
    );
  }
  const parsed = schema.safeParse(payload);
  if (!parsed.success) {
    throw new ApiError(
      '接口响应与约定的数据结构不一致，请联系平台管理员。',
      response.status,
      'INVALID_RESPONSE',
    );
  }
  if (operation) {
    pendingOperations.delete(operation);
  }
  return parsed.data;
}

export const json = (body: unknown, method = 'POST'): RequestInit => ({
  method,
  body: JSON.stringify(body),
});

export const segment = (value: string) => encodeURIComponent(value);

export const projectPath = (projectId: string, path: string) =>
  `/projects/${segment(projectId)}${path}`;

export function search(params: Record<string, string | number | undefined>) {
  const query = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== '') {
      query.set(key, String(value));
    }
  });
  return query.size ? `?${query}` : '';
}
