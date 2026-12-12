import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { Navigation } from '../App';

/** 主导航全部条目，作为可访问名的断言基准。 */
const labels = [
  '项目概览',
  '数据资产',
  '加工流水线',
  '被测对象',
  '评测套件',
  '评测任务',
  '报告汇总',
  '效果榜单',
  '人工盲测',
  '质量门禁',
  '插件中心',
  '凭证托管',
  '空间设置',
];

function renderNavigation(collapsed: boolean) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <Navigation collapsed={collapsed} />
    </MemoryRouter>,
  );
}

describe('主导航可访问名', () => {
  it('展开态每个导航项都有 aria-label', () => {
    const html = renderNavigation(false);
    for (const label of labels) {
      expect(html).toContain(`aria-label="${label}"`);
    }
  });

  it('折叠态隐藏文字后仍保留可访问名，不出现无名图标链接', () => {
    const html = renderNavigation(true);
    for (const label of labels) {
      expect(html).toContain(`aria-label="${label}"`);
    }
    // 折叠只做视觉隐藏，文字仍在 DOM 中，读屏可读出名称。
    expect(html).toContain('nav-text');
    expect(html).toContain('项目概览');
  });
});
