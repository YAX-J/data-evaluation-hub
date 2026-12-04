import { QueryClient, QueryObserver } from '@tanstack/react-query';
import { describe, expect, it } from 'vitest';
import { replaceSession } from './session';
import type { z } from 'zod';
import type { sessionSchema } from './contracts';

type Session = z.infer<typeof sessionSchema>;

const user: Session = {
  id: 'user',
  name: '联调账号',
  email: 'integration@example.test',
  permissions: ['PROJECT_CREATE'],
};

describe('身份切换与活动会话订阅', () => {
  it('登录和退出立即通知原观察者，并清除上个身份的项目数据', async () => {
    const client = new QueryClient();
    client.setQueryData(['session'], null);
    client.setQueryData(['project', 'private', 'members'], ['敏感业务数据']);
    const observer = new QueryObserver<Session | null>(client, {
      queryKey: ['session'],
      enabled: false,
    });
    const changes: Array<Session | null | undefined> = [];
    const unsubscribe = observer.subscribe((result) => changes.push(result.data));
    const originalQuery = client.getQueryCache().find({ queryKey: ['session'] });
    await replaceSession(client, user);
    expect(observer.getCurrentResult().data).toEqual(user);
    expect(changes).toContainEqual(user);
    expect(client.getQueryData(['project', 'private', 'members'])).toBeUndefined();
    await replaceSession(client, null);
    expect(observer.getCurrentResult().data).toBeNull();
    expect(changes.at(-1)).toBeNull();
    expect(client.getQueryCache().find({ queryKey: ['session'] })).toBe(originalQuery);
    unsubscribe();
    client.clear();
  });

  it('切换身份后旧会话请求的迟到响应不能覆盖新身份', async () => {
    const client = new QueryClient();
    let resolveOld!: (session: Session) => void;
    const oldRequest = client
      .fetchQuery({
        queryKey: ['session'],
        queryFn: () =>
          new Promise<Session>((resolve) => {
            resolveOld = resolve;
          }),
      })
      .catch(() => undefined);
    await replaceSession(client, user);
    resolveOld({ ...user, id: 'previous-user' });
    await oldRequest;
    expect(client.getQueryData(['session'])).toEqual(user);
    client.clear();
  });
});
