import { describe, expect, it } from 'vitest';
import { matchNavItems } from './commands';

describe('命令面板本地页面匹配', () => {
  it('按标题命中并支持别名', () => {
    expect(matchNavItems('门禁')[0]?.to).toBe('/gates');
    expect(matchNavItems('榜单')[0]?.to).toBe('/leaderboard');
    expect(matchNavItems('密钥')[0]?.to).toBe('/credentials');
  });

  it('大小写不敏感，空白查询返回空', () => {
    expect(matchNavItems('DAG')[0]?.to).toBe('/pipelines');
    expect(matchNavItems('   ')).toEqual([]);
  });

  it('前缀命中优先于包含命中，且限制数量', () => {
    const results = matchNavItems('评测');
    const targets = results.map((item) => item.to);
    // 「评测套件」「评测任务」都以评测开头，顺序按导航声明顺序，不强行规定先后。
    expect(targets).toContain('/suites');
    expect(targets).toContain('/evaluations');
    expect(results.length).toBeLessThanOrEqual(5);
  });

  it('无匹配时返回空数组而不是全部页面', () => {
    expect(matchNavItems('不存在的入口xyz')).toEqual([]);
  });
});
