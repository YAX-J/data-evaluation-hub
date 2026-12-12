import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import type { FormInstance } from 'antd';
import { Wizard, type WizardItem } from './Wizard';

const items: WizardItem[] = [
  { key: 'suite', title: '选择套件', fields: ['name'] },
  { key: 'suts', title: '选择被测对象' },
  { key: 'params', title: '执行参数' },
  { key: 'confirm', title: '确认发起' },
];

/** 向导只调用 validateFields，测试用最小替身。 */
const form = { validateFields: vi.fn().mockResolvedValue({}) } as unknown as FormInstance<object>;

function render(step: number) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <Wizard
        items={items}
        step={step}
        setStep={() => undefined}
        form={form}
        finishText="发起评测"
        onFinish={() => undefined}
      >
        <span>当前步骤内容</span>
      </Wizard>
    </MemoryRouter>,
  );
}

describe('分步向导', () => {
  it('首步展示全部步骤标题与「下一步」，上一步禁用', () => {
    const html = render(0);
    for (const item of items) {
      expect(html).toContain(item.title);
    }
    expect(html).toContain('当前步骤内容');
    expect(html).toContain('下一步');
    expect(html).not.toContain('>发起评测<');
    // 第一步的「上一步」按钮应处于禁用态（antd 把文案包在 span 里）。
    expect(html).toMatch(/<button[^>]*disabled[^>]*><span>上一步<\/span><\/button>/);
  });

  it('最后一步改为提交按钮，且不再出现「下一步」', () => {
    const html = render(3);
    expect(html).toContain('发起评测');
    expect(html).not.toContain('>下一步<');
  });
});
