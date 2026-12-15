export function localOrigin(value, scheme) {
  const url = new URL(value);
  if (!(url.protocol === scheme && ['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname) &&
    url.pathname === '/' && !url.username && !url.password && !url.search && !url.hash)) throw new Error('需要本机服务原点');
  return url.origin;
}

// 每次运行独立管理 Cookie 和 CSRF，凭证只发往校验过的本机 Hub。
export function hubClient(hub) {
  hub = localOrigin(hub, 'http:');
  const cookies = new Map();

  async function api(path, method = 'GET', body, idem) {
    const headers = {};
    if (cookies.size) headers.Cookie = [...cookies].map(([name, value]) => name + '=' + value).join('; ');
    if (cookies.has('XSRF-TOKEN') && method !== 'GET') headers['X-XSRF-TOKEN'] = cookies.get('XSRF-TOKEN');
    if (idem) headers['Idempotency-Key'] = idem;
    if (body !== undefined && !(body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(body);
    }
    const response = await fetch(hub + path, { method, headers, body, redirect: 'error', signal: AbortSignal.timeout(30_000) });
    for (const raw of response.headers.getSetCookie()) {
      const pair = raw.split(';', 1)[0];
      const equals = pair.indexOf('=');
      if (equals > 0) cookies.set(pair.slice(0, equals), pair.slice(equals + 1));
    }
    const result = await response.text();
    // NDJSON 需逐行解析，不能按单个 JSON 对象读取。
    const type = response.headers.get('content-type')?.split(';')[0];
    const value = result && (type === 'application/json' || type?.endsWith('+json')) ? JSON.parse(result) : result;
    if (!response.ok) {
      const code = typeof value?.code === 'string' && /^[A-Z_]+$/.test(value.code) ? ' ' + value.code : '';
      const error = new Error(method + ' ' + path + ' HTTP ' + response.status + code);
      error.status = response.status;
      throw error;
    }
    return value;
  }

  async function login() {
    try {
      await api('/api/v1/auth/me');
    } catch (error) {
      if (error.status !== 401) throw error;
    }
    try {
      await api('/api/v1/auth/login', 'POST', {
        username: process.env.HUB_USERNAME, password: process.env.HUB_PASSWORD,
      });
    } catch (error) {
      if (error.status !== 401) throw error;
      throw new Error('Hub 登录 HTTP 401，请核对 -HubOrigin 和 -MiddlewareEnv 是否对应同一部署及有效账号。');
    }
  }
  return { api, login };
}
