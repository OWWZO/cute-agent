// @vitest-environment jsdom

import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { JsonValue, ViewNode } from '@/lib/cuteui/protocol';
import { ViewTree } from './ViewTree';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function setInputValue(input: HTMLInputElement, value: string) {
  const setter = Object.getOwnPropertyDescriptor(
    HTMLInputElement.prototype,
    'value',
  )?.set;
  setter?.call(input, value);
}

function inputNode(value: string): ViewNode {
  return {
    tag: 'Input',
    props: { value, placeholder: '输入姓名' },
    children: [],
    handlers: { onChange: 'h:input:onChange' },
  };
}

afterEach(() => {
  document.body.innerHTML = '';
});

describe('ViewTree IME input', () => {
  it('keeps composing text and focus while the sandbox view rerenders', async () => {
    const onEvent = vi.fn<(handlerId: string, event: JsonValue) => void>();
    const container = document.createElement('div');
    document.body.appendChild(container);
    const root = createRoot(container);

    await act(async () => {
      root.render(<ViewTree node={inputNode('')} onEvent={onEvent} />);
    });
    const input = container.querySelector('input')!;
    input.focus();

    await act(async () => {
      input.dispatchEvent(
        new CompositionEvent('compositionstart', { bubbles: true, data: '' }),
      );
      setInputValue(input, 'ni');
      input.dispatchEvent(new InputEvent('input', { bubbles: true, data: 'ni' }));
    });

    expect(onEvent).not.toHaveBeenCalled();
    expect(input.value).toBe('ni');
    expect(document.activeElement).toBe(input);

    await act(async () => {
      root.render(<ViewTree node={inputNode('')} onEvent={onEvent} />);
    });
    expect(input.value).toBe('ni');
    expect(document.activeElement).toBe(input);

    await act(async () => {
      setInputValue(input, '你');
      input.dispatchEvent(
        new CompositionEvent('compositionend', { bubbles: true, data: '你' }),
      );
    });
    expect(onEvent).toHaveBeenCalledTimes(1);
    expect(onEvent).toHaveBeenLastCalledWith('h:input:onChange', { value: '你' });

    await act(async () => {
      root.render(<ViewTree node={inputNode('你')} onEvent={onEvent} />);
      setInputValue(input, '你好');
      input.dispatchEvent(new InputEvent('input', { bubbles: true, data: '你好' }));
    });
    expect(onEvent).toHaveBeenCalledTimes(2);
    expect(onEvent).toHaveBeenLastCalledWith('h:input:onChange', { value: '你好' });

    await act(async () => root.unmount());
  });
});
