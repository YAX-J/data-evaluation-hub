import type { QueryClient } from '@tanstack/react-query';
import type { z } from 'zod';
import type { sessionSchema } from './contracts';

/** 切换身份时终止旧请求并清理业务数据，保留会话查询及其活动订阅。 */
export async function replaceSession(
  client: QueryClient,
  session: z.infer<typeof sessionSchema> | null,
) {
  await client.cancelQueries();
  // clear 会销毁会话观察者，随后 setQueryData 无法立即通知正在显示的页面。
  client.removeQueries({ predicate: (query) => query.queryKey[0] !== 'session' });
  client.setQueryData(['session'], session);
}
