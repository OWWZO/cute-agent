// @vitest-environment jsdom

import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  registerGenUiActionAdapters,
  resetGenUiActionAdapters,
} from '@/components/genui/genUiActionBus';
import { dispatchCuteUiActions } from './bridge';

afterEach(() => {
  resetGenUiActionAdapters();
  vi.restoreAllMocks();
});

describe('dispatchCuteUiActions', () => {
  it('rejects host actions without a user gesture', async () => {
    const sendMessage = vi.fn();
    registerGenUiActionAdapters({ sendMessage });
    const outcomes = await dispatchCuteUiActions(
      [{ action: 'toAssistant', payload: '展开详情' }],
      { gestureId: '' },
    );
    expect(outcomes[0].ok).toBe(false);
    expect(sendMessage).not.toHaveBeenCalled();
  });

  it('marks toAssistant content as coming from the sandbox UI', async () => {
    const sendMessage = vi.fn();
    registerGenUiActionAdapters({ sendMessage });
    const outcomes = await dispatchCuteUiActions(
      [{ action: 'toAssistant', payload: '展开\u0000详情' }],
      { gestureId: 'g1', sessionId: 's1', messageId: 'm1' },
    );
    expect(outcomes).toEqual([{ ok: true, action: 'toAssistant' }]);
    expect(sendMessage).toHaveBeenCalledWith(
      { content: '来自智能界面：\n展开详情' },
      expect.objectContaining({ sessionId: 's1', messageId: 'm1', actionId: 'g1' }),
    );
  });

  it('only opens http and https URLs', async () => {
    const openUrl = vi.fn();
    registerGenUiActionAdapters({ openUrl });
    const outcomes = await dispatchCuteUiActions(
      [
        { action: 'openUrl', payload: 'javascript:alert(1)' },
        { action: 'openUrl', payload: 'https://example.com/a' },
      ],
      { gestureId: 'g2' },
    );
    expect(outcomes[0].ok).toBe(false);
    expect(outcomes[1].ok).toBe(true);
    expect(openUrl).toHaveBeenCalledTimes(1);
    expect(openUrl.mock.calls[0][0].url).toBe('https://example.com/a');
  });

  it('rejects an oversized payload before sending it', async () => {
    const sendMessage = vi.fn();
    registerGenUiActionAdapters({ sendMessage });
    const outcomes = await dispatchCuteUiActions(
      [{ action: 'toAssistant', payload: 'x'.repeat(8 * 1024 + 1) }],
      { gestureId: 'g3' },
    );
    expect(outcomes[0].ok).toBe(false);
    expect(sendMessage).not.toHaveBeenCalled();
  });

  it('copies text only for a user gesture', async () => {
    const writeText = vi.fn(async () => undefined);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    });
    const outcomes = await dispatchCuteUiActions(
      [{ action: 'copy', payload: '复制内容' }],
      { gestureId: 'g4' },
    );
    expect(outcomes).toEqual([{ ok: true, action: 'copy' }]);
    expect(writeText).toHaveBeenCalledWith('复制内容');
  });
});
