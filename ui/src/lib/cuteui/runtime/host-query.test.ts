import { afterEach, describe, expect, it, vi } from 'vitest';
import type { SandboxQueryRequest } from '../protocol';
import { HostQueryClient } from './host-query';

function request(
  key: string,
  url = 'https://api.example.com/data',
  force = false,
): SandboxQueryRequest {
  return {
    key,
    url,
    options: { responseType: 'json' },
    force,
  };
}

afterEach(() => {
  vi.useRealTimers();
});

describe('HostQueryClient', () => {
  it('fetches an external URL without credentials and caches the outcome', async () => {
    const fetchImpl = vi.fn(async (_input: RequestInfo | URL, _init?: RequestInit) =>
      new Response(JSON.stringify({ value: 42 }), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      }),
    );
    const client = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });

    const first = await client.run(request('q1'));
    expect(first).toEqual({
      status: 'success',
      data: { value: 42 },
      httpStatus: 200,
    });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(fetchImpl.mock.calls[0][1]).toMatchObject({
      method: 'GET',
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      redirect: 'follow',
    });

    expect(await client.run(request('q1'))).toEqual(first);
    expect(fetchImpl).toHaveBeenCalledTimes(1);

    await client.run(request('q1', undefined, true));
    expect(fetchImpl).toHaveBeenCalledTimes(2);
  });

  it('rejects non-http, credential-bearing, and private-network URLs before fetch', async () => {
    const fetchImpl = vi.fn(async () => new Response('{}'));
    const client = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });

    for (const url of [
      'file:///etc/passwd',
      'javascript:alert(1)',
      'https://user:secret@example.com/data',
      'http://localhost:8080/data',
      'http://127.0.0.1/data',
      'http://192.168.1.2/data',
    ]) {
      const outcome = await client.run(request(url, url));
      expect(outcome.status).toBe('error');
    }
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('returns a structured error when the response exceeds the size limit', async () => {
    const fetchImpl = vi.fn(async () =>
      new Response('x', {
        status: 200,
        headers: { 'content-length': String(1024 * 1024 + 1) },
      }),
    );
    const client = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });
    const outcome = await client.run(request('large'));
    expect(outcome).toMatchObject({
      status: 'error',
      error: expect.stringContaining('响应超过'),
    });
  });

  it('times out an in-flight request', async () => {
    vi.useFakeTimers();
    const fetchImpl = vi.fn(
      (_input: RequestInfo | URL, init?: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init?.signal?.addEventListener(
            'abort',
            () => reject(Object.assign(new Error('aborted'), { name: 'AbortError' })),
            { once: true },
          );
        }),
    );
    const client = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });
    const pending = client.run({
      ...request('slow'),
      options: { responseType: 'json', timeoutMs: 500 },
    });
    await Promise.resolve();
    await Promise.resolve();
    await vi.advanceTimersByTimeAsync(500);
    expect(await pending).toMatchObject({
      status: 'error',
      error: expect.stringContaining('超时'),
    });
  });

  it('does not start an aborted request', async () => {
    const fetchImpl = vi.fn(async () => new Response('{}'));
    const client = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });
    const controller = new AbortController();
    controller.abort();
    expect(await client.run(request('cancelled'), controller.signal)).toEqual({
      status: 'error',
      error: '请求已取消',
    });
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('serializes starts by the concurrency and spacing limits', async () => {
    vi.useFakeTimers();
    const fetchImpl = vi.fn(async () => new Response(JSON.stringify({ ok: true })));
    const client = new HostQueryClient({
      fetchImpl,
      maxConcurrent: 1,
      minStartGapMs: 50,
    });
    const first = client.run(request('first'));
    const second = client.run(request('second'));
    await Promise.resolve();
    await Promise.resolve();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    await first;
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(50);
    await Promise.resolve();
    await Promise.resolve();
    expect(fetchImpl).toHaveBeenCalledTimes(2);
    await second;
  });
});
