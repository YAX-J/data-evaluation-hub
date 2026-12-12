import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { Button } from 'antd';
import { BlockedAction } from './BlockedAction';

describe('禁用操作的可解释包装', () => {
  it('未禁用时直接渲染子元素，不引入额外包装', () => {
    const html = renderToStaticMarkup(
      <BlockedAction disabled={false} reasons={[{ ok: false, text: '不应出现' }]}>
        <Button>发布</Button>
      </BlockedAction>,
    );
    expect(html).not.toContain('blocked-action');
    // antd 会在两个中文字符间插入空格，这里只断言按钮本身被渲染。
    expect(html).toContain('ant-btn');
  });

  it('禁用时把未满足项写进可访问名，键盘与读屏都能拿到原因', () => {
    const html = renderToStaticMarkup(
      <BlockedAction
        disabled
        reasons={[
          { ok: true, text: '已有权限' },
          { ok: false, text: '防泄漏扫描尚未通过' },
          { ok: false, text: '缺少隐私复核记录' },
        ]}
      >
        <Button disabled>发布</Button>
      </BlockedAction>,
    );
    expect(html).toContain('blocked-action');
    expect(html).toContain('tabindex="0"');
    expect(html).toContain('防泄漏扫描尚未通过');
    expect(html).toContain('缺少隐私复核记录');
    // 已满足的条件不进入原因列表，避免噪音。
    expect(html).not.toContain('操作不可用：已有权限');
  });

  it('没有提供原因时给出兜底说明，不出现静默置灰', () => {
    const html = renderToStaticMarkup(
      <BlockedAction disabled>
        <Button disabled>运行</Button>
      </BlockedAction>,
    );
    expect(html).toContain('当前条件不满足');
  });
});
