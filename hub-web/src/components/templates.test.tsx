import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { Button } from 'antd';
import { DetailPage, ListPage } from './templates';

describe('列表页模板', () => {
  it('渲染标题、说明、主动作与表格内容，主按钮在动作区', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ListPage
          title="数据资产"
          description="统一管理多模态数据。"
          primaryAction={<Button type="primary">注册数据集</Button>}
          toolbar={<span>工具栏</span>}
        >
          <span>表格占位</span>
        </ListPage>
      </MemoryRouter>,
    );
    expect(html).toContain('数据资产');
    expect(html).toContain('统一管理多模态数据。');
    expect(html).toContain('注册数据集');
    expect(html).toContain('工具栏');
    expect(html).toContain('表格占位');
    // 默认包裹一层 panel，保证列表页容器一致。
    expect(html).toContain('panel table-panel');
  });

  it('panel=false 时不再嵌套 panel，供自带 Tabs 的页面使用', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ListPage title="质量门禁" description="阈值与回归" panel={false}>
          <span>标签页</span>
        </ListPage>
      </MemoryRouter>,
    );
    expect(html).not.toContain('panel table-panel');
    expect(html).toContain('标签页');
  });
});

describe('详情页模板', () => {
  it('渲染返回链接、标题、元信息与内容', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <DetailPage
          back={{ to: '/datasets', label: '返回数据资产' }}
          title="知识库问答集"
          meta={[{ label: '可见性', value: '项目私有' }]}
        >
          <span>详情内容</span>
        </DetailPage>
      </MemoryRouter>,
    );
    expect(html).toContain('返回数据资产');
    expect(html).toContain('href="/datasets"');
    expect(html).toContain('知识库问答集');
    expect(html).toContain('可见性');
    expect(html).toContain('项目私有');
    expect(html).toContain('详情内容');
  });

  it('元信息为空时不渲染空容器', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <DetailPage title="评测任务" meta={[]}>
          <span>内容</span>
        </DetailPage>
      </MemoryRouter>,
    );
    expect(html).not.toContain('detail-meta');
  });
});
