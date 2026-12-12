import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { DangerImpact } from './DangerAction';

describe('危险操作影响面', () => {
  it('渲染为带警示图标的提示块，文案原样展示', () => {
    const html = renderToStaticMarkup(
      <DangerImpact>停用后，引用该插件的流水线将无法继续执行。</DangerImpact>,
    );
    expect(html).toContain('danger-impact');
    expect(html).toContain('停用后，引用该插件的流水线将无法继续执行。');
    // 图标对读屏隐藏，避免重复朗读。
    expect(html).toContain('aria-hidden="true"');
  });
});
