// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { componentRegistry } from '../component-registry';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function setInputValue(input: HTMLInputElement, value: string) {
  const setter = Object.getOwnPropertyDescriptor(
    HTMLInputElement.prototype,
    'value',
  )?.set;
  setter?.call(input, value);
}

async function mount(node: ViewNode, onEvent = vi.fn<(id: string, event: JsonValue) => void>()) {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const root = createRoot(container);
  await act(async () => {
    root.render(<ViewTree node={node} onEvent={onEvent} />);
  });
  return {
    container,
    onEvent,
    async rerender(next: ViewNode) {
      await act(async () => {
        root.render(<ViewTree node={next} onEvent={onEvent} />);
      });
    },
    async unmount() {
      await act(async () => root.unmount());
    },
  };
}

afterEach(() => {
  document.body.innerHTML = '';
});

describe('interactive cute-ui components', () => {
  it('registers the interactive form and layout batch', () => {
    expect(componentRegistry.names()).toEqual(
      expect.arrayContaining([
        'FormControl',
        'RadioGroup',
        'CheckBoxGroup',
        'DatePicker',
        'Tabs',
        'Accordion',
        'Modal',
        'EditableTable',
      ]),
    );
  });

  it('renders only the selected tab panel', () => {
    const node: ViewNode = {
      tag: 'Tabs',
      props: { value: 'a', items: [{ value: 'a', label: '第一页' }, { value: 'b', label: '第二页' }] },
      children: [
        { tag: 'Text', props: {}, children: ['内容 A'] },
        { tag: 'Text', props: {}, children: ['内容 B'] },
      ],
    };
    const html = renderToStaticMarkup(<ViewTree node={node} />);
    expect(html).toContain('内容 A');
    expect(html).not.toContain('内容 B');
  });

  it('keeps the HtmlView veil until the iframe has loaded', async () => {
    const view = await mount({
      tag: 'HtmlView',
      props: { html: '<p>稳定显示</p>', title: '互动界面' },
      children: [],
    });

    expect(view.container.querySelector('.iui-html-view-loading')).not.toBeNull();
    const iframe = view.container.querySelector('iframe');
    expect(iframe).not.toBeNull();
    await act(async () => {
      iframe!.dispatchEvent(new Event('load'));
    });
    expect(view.container.querySelector('.iui-html-view-loading')).toBeNull();
    expect(view.container.querySelector('iframe')).toBe(iframe);

    await view.unmount();
  });

  it('reveals HtmlView after a timeout even if the load event is missed', async () => {
    vi.useFakeTimers();
    try {
      const view = await mount({
        tag: 'HtmlView',
        props: { html: '<p>兜底显示</p>' },
        children: [],
      });
      expect(view.container.querySelector('.iui-html-view-loading')).not.toBeNull();
      await act(async () => {
        vi.advanceTimersByTime(1600);
      });
      expect(view.container.querySelector('.iui-html-view-loading')).toBeNull();
      expect(view.container.querySelector('iframe')?.className).toContain('is-loaded');
      await view.unmount();
    } finally {
      vi.useRealTimers();
    }
  });

  it('sends the selected tab value back to the sandbox', async () => {
    const view = await mount({
      tag: 'Tabs',
      props: { value: 'a', items: [{ value: 'a', label: '第一页' }, { value: 'b', label: '第二页' }] },
      children: [
        { tag: 'Text', props: {}, children: ['A'] },
        { tag: 'Text', props: {}, children: ['B'] },
      ],
      handlers: { onChange: 'h:tabs:onChange' },
    });
    const second = [...view.container.querySelectorAll('button')].find(
      (button) => button.textContent === '第二页',
    );
    await act(async () => second?.click());
    expect(view.onEvent).toHaveBeenCalledWith('h:tabs:onChange', { value: 'b' });
    await view.unmount();
  });

  it('toggles multiple checkbox values', async () => {
    const view = await mount({
      tag: 'CheckBoxGroup',
      props: {
        value: ['a'],
        options: [
          { value: 'a', label: '甲' },
          { value: 'b', label: '乙' },
        ],
      },
      children: [],
      handlers: { onChange: 'h:check:onChange' },
    });
    const inputs = [...view.container.querySelectorAll<HTMLInputElement>('input')];
    await act(async () => inputs[1].click());
    expect(view.onEvent).toHaveBeenCalledWith('h:check:onChange', { values: ['a', 'b'] });
    await view.unmount();
  });

  it('keeps chip and card skins on the fixed single/multiple value contracts', async () => {
    const single = await mount({
      tag: 'RadioGroup',
      props: { value: 'a', options: ['a', 'b'], variant: 'chips' },
      children: [],
      handlers: { onChange: 'h:radio:onChange' },
    });
    expect(single.container.querySelector('.cute-chip-row')).not.toBeNull();
    await act(async () => {
      (single.container.querySelectorAll('button')[1] as HTMLButtonElement).click();
    });
    expect(single.onEvent).toHaveBeenCalledWith('h:radio:onChange', { value: 'b' });
    await single.unmount();

    const multiple = await mount({
      tag: 'CheckBoxGroup',
      props: { value: ['a'], options: ['a', 'b'], variant: 'cards' },
      children: [],
      handlers: { onChange: 'h:checkbox:onChange' },
    });
    expect(multiple.container.querySelector('.cute-option-grid')).not.toBeNull();
    await act(async () => {
      (multiple.container.querySelectorAll('button')[1] as HTMLButtonElement).click();
    });
    expect(multiple.onEvent).toHaveBeenCalledWith('h:checkbox:onChange', { values: ['a', 'b'] });
    await multiple.unmount();
  });

  it('renders a Wizard alias as Steps and keeps its zero-based event contract', async () => {
    const view = await mount({
      tag: 'Wizard',
      props: { items: ['填写', '确认'], current: 0 },
      children: [
        { tag: 'Text', props: {}, children: ['填写内容'] },
        { tag: 'Text', props: {}, children: ['确认内容'] },
      ],
      handlers: { onChange: 'h:wizard:onChange' },
    });
    expect(view.container.textContent).toContain('填写内容');
    expect(view.container.textContent).not.toContain('确认内容');
    await act(async () => {
      (view.container.querySelectorAll('button')[1] as HTMLButtonElement).click();
    });
    expect(view.onEvent).toHaveBeenCalledWith('h:wizard:onChange', { step: 1 });
    await view.unmount();
  });

  it('keeps wizard circle, title and details in separate layout slots', async () => {
    const view = await mount({
      tag: 'Steps',
      props: {
        current: 2,
        items: [
          { title: '填写基本信息', details: '姓名与联系方式都要填完整' },
          { title: '确认订单内容', details: '核对金额与收货地址无误' },
          { title: '完成支付', details: '支付成功后会发送确认短信到手机' },
        ],
      },
      children: [
        { tag: 'Text', props: {}, children: ['第一步面板'] },
        { tag: 'Text', props: {}, children: ['第二步面板'] },
        { tag: 'Text', props: {}, children: ['第三步面板'] },
      ],
      handlers: { onChange: 'h:steps:wizard-layout' },
    });
    const items = view.container.querySelectorAll('.cute-wizard-steps > li');
    expect(items).toHaveLength(3);
    // 已完成步圆圈里是对勾，当前步圆圈里是序号，标题不进圆圈
    expect(items[0].querySelector('.cute-wizard-step-index svg')).not.toBeNull();
    expect(items[1].querySelector('.cute-wizard-step-index')?.textContent).toBe('2');
    const title = items[1].querySelector('.cute-wizard-step-title');
    expect(title?.textContent).toBe('确认订单内容');
    expect(title?.closest('.cute-wizard-step-index')).toBeNull();
    expect(title?.closest('.cute-wizard-step-text')).not.toBeNull();
    expect(items[2].querySelector('.cute-wizard-step-details')?.textContent).toContain(
      '确认短信',
    );
    await view.unmount();
  });

  it('tolerates model-written Steps shapes instead of rendering an empty box', async () => {
    // steps + 字符串数组 + description + onChange 说明误入 details + 单句说明 child。
    const view = await mount({
      tag: 'Steps',
      props: {
        steps: [
          { label: '收集需求', description: '先问清目标' },
          { label: '执行', details: '状态由 Steps 的 onChange({ step }) 回传' },
          '验收',
        ],
        current: 2,
      },
      children: [{ tag: 'Text', props: {}, children: ['共三步，当前在执行'] }],
      handlers: { onChange: 'h:steps:onChange' },
    });
    expect(view.container.querySelectorAll('.cute-step')).toHaveLength(3);
    expect(view.container.textContent).toContain('收集需求');
    expect(view.container.textContent).toContain('先问清目标');
    expect(view.container.textContent).toContain('验收');
    expect(view.container.textContent).toContain('共三步，当前在执行');
    expect(view.container.textContent).not.toContain('onChange');
    await view.unmount();

    const strings = await mount({
      tag: 'Steps',
      props: { items: ['填写', '确认'], current: 0 },
      children: [],
      handlers: { onChange: 'h:steps:strings' },
    });
    expect(strings.container.querySelectorAll('.cute-step')).toHaveLength(2);
    expect(strings.container.textContent).toContain('填写');
    await strings.unmount();
  });
  it('emits updated editable table rows', async () => {
    const view = await mount({
      tag: 'EditableTable',
      props: {
        columns: [{ key: 'name', label: '名称', type: 'text' }],
        rows: [{ name: '旧值' }],
      },
      children: [],
      handlers: { onChange: 'h:table:onChange' },
    });
    const input = view.container.querySelector<HTMLInputElement>('input')!;
    await act(async () => {
      setInputValue(input, '新值');
      input.dispatchEvent(new InputEvent('input', { bubbles: true, data: '新值' }));
    });
    expect(view.onEvent).toHaveBeenCalledWith('h:table:onChange', {
      rows: [{ name: '新值' }],
    });
    await view.unmount();
  });

  it('closes an open modal from its close button', async () => {
    const view = await mount({
      tag: 'Modal',
      props: { title: '编辑资料', open: true },
      children: [{ tag: 'Text', props: {}, children: ['弹窗内容'] }],
      handlers: { onClose: 'h:modal:onClose' },
    });
    expect(view.container.textContent).toContain('编辑资料');
    await act(async () => view.container.querySelector<HTMLButtonElement>('button')?.click());
    expect(view.onEvent).toHaveBeenCalledWith('h:modal:onClose', {});
    await view.unmount();
  });

  it('sends the clicked table row back to the sandbox', async () => {
    const view = await mount({
      tag: 'Table',
      props: {
        columns: ['名称', '数量'],
        rows: [
          ['苹果', 3],
          ['香蕉', 5],
        ],
      },
      children: [],
      handlers: { onItemClick: 'h:table:onItemClick' },
    });
    const rows = view.container.querySelectorAll('tbody tr');
    await act(async () => (rows[1] as HTMLElement).click());
    expect(view.onEvent).toHaveBeenCalledWith('h:table:onItemClick', {
      index: 1,
      row: ['香蕉', 5],
    });
    await view.unmount();
  });
  it('renders disabled and icon options as unselectable in RadioGroup and Select', async () => {
    const view = await mount({
      tag: 'RadioGroup',
      props: {
        value: 'a',
        options: [
          { value: 'a', label: '甲', icon: 'star' },
          { value: 'b', label: '乙', disabled: true },
        ],
      },
      children: [],
      handlers: { onChange: 'h:radio:disabled' },
    });
    const inputs = [...view.container.querySelectorAll<HTMLInputElement>('input')];
    expect(inputs[1].disabled).toBe(true);
    await act(async () => inputs[1].click());
    expect(view.onEvent).not.toHaveBeenCalled();
    await view.unmount();

    const html = renderToStaticMarkup(
      <ViewTree
        node={{
          tag: 'Select',
          props: {
            value: 'a',
            options: [
              { value: 'a', label: '甲' },
              { value: 'b', label: '乙', disabled: true },
            ],
          },
          children: [],
        }}
      />,
    );
    expect(html).toContain('disabled=""');
  });

  it('uses defaultChecked and name in CheckBoxGroup and blocks disabled toggles', async () => {
    const view = await mount({
      tag: 'CheckBoxGroup',
      props: {
        options: [
          { value: 'a', label: '甲', name: 'alpha', defaultChecked: true },
          { value: 'b', label: '乙', name: 'beta' },
          { value: 'c', label: '丙', disabled: true },
        ],
      },
      children: [],
      handlers: { onChange: 'h:check:defaults' },
    });
    const inputs = [...view.container.querySelectorAll<HTMLInputElement>('input')];
    expect(inputs.map((input) => input.checked)).toEqual([true, false, false]);
    expect(inputs[0].name).toBe('alpha');
    expect(inputs[2].disabled).toBe(true);
    await act(async () => inputs[2].click());
    expect(view.onEvent).not.toHaveBeenCalled();
    await act(async () => inputs[1].click());
    expect(view.onEvent).toHaveBeenCalledWith('h:check:defaults', {
      values: ['a', 'b'],
      names: ['alpha', 'beta'],
    });
    await view.unmount();
  });

  it('keeps disabled and icon on Chips alias replay', async () => {
    const view = await mount({
      tag: 'Chips',
      props: {
        value: 'a',
        options: [
          { value: 'a', label: '甲', icon: 'star' },
          { value: 'b', label: '乙', disabled: true },
        ],
      },
      children: [],
      handlers: { onChange: 'h:chips:disabled' },
    });
    const buttons = [...view.container.querySelectorAll<HTMLButtonElement>('button')];
    expect(buttons[1].disabled).toBe(true);
    await act(async () => buttons[1].click());
    expect(view.onEvent).not.toHaveBeenCalled();
    await view.unmount();
  });
});
