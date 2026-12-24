import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  loadCuteUiRepairIntents,
  repairCuteUiSource,
  saveCuteUiRepairIntents,
} from './cuteUiRepair';

describe('repairCuteUiSource', () => {
  const fetchMock = vi.fn();

  beforeEach(() => {
    vi.stubGlobal('fetch', fetchMock);
    fetchMock.mockReset();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('posts JS source and diagnostics to the isolated cute-ui endpoint', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      json: async () => ({
        status: 'intent_ok',
        blocks: [{ searchText: 'useEffect();', replaceText: '' }],
      }),
    });
    const diagnostics = [
      {
        phase: 'compile' as const,
        errorType: 'banned-api',
        line: 1,
        column: 1,
        message: '禁用 API: useEffect',
      },
    ];

    const result = await repairCuteUiSource('function Block(){ useEffect(); }', diagnostics);

    expect(result.status).toBe('intent_ok');
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toContain('/api/agent/cuteui/repair');
    expect(JSON.parse(init.body)).toEqual({
      source: 'function Block(){ useEffect(); }',
      diagnostics,
      feedback: null,
    });
  });

  it('degrades instead of throwing on network failure', async () => {
    fetchMock.mockRejectedValue(new Error('offline'));
    const result = await repairCuteUiSource('function Block(){}', []);
    expect(result.status).toBe('error');
    expect(result.message).toContain('offline');
  });

  it('saves accepted repair intents under the original program hash', async () => {
    fetchMock.mockResolvedValue({ ok: true, json: async () => ({ saved: true }) });

    const saved = await saveCuteUiRepairIntents(
      'session-1',
      'message-1',
      'a'.repeat(64),
      [{ searchText: 'old', replaceText: 'new' }],
      'model-1',
    );

    expect(saved).toBe(true);
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toContain('/api/agent/cuteui/repair/intents');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toMatchObject({
      sessionId: 'session-1',
      messageId: 'message-1',
      programHash: 'a'.repeat(64),
      model: 'model-1',
      blocks: [{ searchText: 'old', replaceText: 'new' }],
    });
  });

  it('loads saved repair intents for replay', async () => {
    fetchMock.mockResolvedValue({
      ok: true,
      json: async () => ({ blocks: [{ searchText: 'old', replaceText: 'new' }] }),
    });

    const blocks = await loadCuteUiRepairIntents(
      'session-1',
      'message-1',
      'a'.repeat(64),
    );

    expect(blocks).toEqual([{ searchText: 'old', replaceText: 'new' }]);
    expect(String(fetchMock.mock.calls[0][0])).toContain(
      '/api/agent/cuteui/repair/intents?sessionId=session-1',
    );
  });
});
