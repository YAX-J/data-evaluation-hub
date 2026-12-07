import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { StatusTag } from './common';
import { statusSchema } from '../services/contracts';

describe('共享审批状态展示', () => {
  it('审批通过或拒绝后可以渲染标签，避免详情页崩溃', () => {
    expect(renderToStaticMarkup(<StatusTag status="APPROVED" />)).toContain('已批准');
    expect(renderToStaticMarkup(<StatusTag status="REJECTED" />)).toContain('已拒绝');
  });

  it('所有声明的状态都具有可渲染的标签', () => {
    for (const status of statusSchema.options) {
      expect(renderToStaticMarkup(<StatusTag status={status} />)).toContain('</span>');
    }
  });
});
