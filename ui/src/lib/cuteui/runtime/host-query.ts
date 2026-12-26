import type { JsonValue, SandboxQueryRequest } from '../protocol';

const MAX_URL_LENGTH = 2048;
const MAX_RESPONSE_BYTES = 1024 * 1024;
const MAX_ERROR_BYTES = 4096;
const MAX_CONCURRENT = 4;
const MIN_START_GAP_MS = 50;
const DEFAULT_TIMEOUT_MS = 10_000;
const MIN_TIMEOUT_MS = 500;
const MAX_TIMEOUT_MS = 30_000;
const CACHE_LIMIT = 32;
const SUCCESS_CACHE_TTL_MS = 60_000;
const ERROR_CACHE_TTL_MS = 10_000;

export type HostQueryOutcome =
  | {
      status: 'success';
      data: JsonValue;
      httpStatus: number;
    }
  | {
      status: 'error';
      error: string;
      httpStatus?: number;
    };

export interface HostQueryClientOptions {
  fetchImpl?: typeof fetch;
  now?: () => number;
  maxConcurrent?: number;
  minStartGapMs?: number;
}

interface NormalizedQuery {
  url: URL;
  responseType: 'json' | 'text';
  timeoutMs: number;
}

interface CacheEntry {
  outcome: HostQueryOutcome;
  storedAt: number;
}

interface Waiter {
  signal?: AbortSignal;
  resolve: (release: () => void) => void;
  reject: (error: unknown) => void;
  onAbort?: () => void;
}

function abortError(): Error {
  const error = new Error('请求已取消');
  error.name = 'AbortError';
  return error;
}

function isRecord(value: unknown): value is Record<string, JsonValue> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isPrivateHost(hostname: string): boolean {
  const host = hostname.toLowerCase().replace(/^\[|\]$/g, '');
  if (
    host === 'localhost' ||
    host.endsWith('.localhost') ||
    host.endsWith('.local') ||
    host.endsWith('.internal')
  ) {
    return true;
  }
  if (
    host === '::1' ||
    host === '::' ||
    host.startsWith('::ffff:') ||
    host.startsWith('fc') ||
    host.startsWith('fd')
  ) {
    return true;
  }
  if (host.startsWith('fe8') || host.startsWith('fe9') || host.startsWith('fea') || host.startsWith('feb')) {
    return true;
  }
  const match = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
  if (!match) return false;
  const octets = match.slice(1).map(Number);
  if (octets.some((octet) => octet > 255)) return true;
  const [first, second] = octets;
  return (
    first === 0 ||
    first === 10 ||
    first === 127 ||
    (first === 100 && second >= 64 && second <= 127) ||
    (first === 169 && second === 254) ||
    (first === 172 && second >= 16 && second <= 31) ||
    (first === 192 && second === 168)
  );
}

function normalizeRequest(request: SandboxQueryRequest): NormalizedQuery | HostQueryOutcome {
  const rawUrl = request.url.trim();
  if (!rawUrl || rawUrl.length > MAX_URL_LENGTH) {
    return { status: 'error', error: 'useQuery URL 为空或过长' };
  }
  let url: URL;
  try {
    url = new URL(rawUrl);
  } catch {
    return { status: 'error', error: 'useQuery URL 格式无效' };
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    return { status: 'error', error: 'useQuery 只允许 http/https URL' };
  }
  if (url.username || url.password) {
    return { status: 'error', error: 'useQuery URL 不允许携带用户名或密码' };
  }
  if (isPrivateHost(url.hostname)) {
    return { status: 'error', error: 'useQuery 只允许访问外部公网 URL' };
  }

  const options = isRecord(request.options) ? request.options : {};
  const responseType = options.responseType === 'text' ? 'text' : 'json';
  const rawTimeout = typeof options.timeoutMs === 'number' ? options.timeoutMs : DEFAULT_TIMEOUT_MS;
  const timeoutMs = Math.min(
    MAX_TIMEOUT_MS,
    Math.max(MIN_TIMEOUT_MS, Number.isFinite(rawTimeout) ? Math.floor(rawTimeout) : DEFAULT_TIMEOUT_MS),
  );
  return { url, responseType, timeoutMs };
}

async function readLimitedText(response: Response, maxBytes: number): Promise<string> {
  const declared = Number(response.headers.get('content-length'));
  if (Number.isFinite(declared) && declared > maxBytes) {
    throw new Error(`响应超过 ${Math.round(maxBytes / 1024)}KB 上限`);
  }
  if (!response.body) {
    const buffer = await response.arrayBuffer();
    if (buffer.byteLength > maxBytes) {
      throw new Error(`响应超过 ${Math.round(maxBytes / 1024)}KB 上限`);
    }
    return new TextDecoder().decode(buffer);
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let total = 0;
  let text = '';
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => undefined);
        throw new Error(`响应超过 ${Math.round(maxBytes / 1024)}KB 上限`);
      }
      text += decoder.decode(value, { stream: true });
    }
    return text + decoder.decode();
  } finally {
    reader.releaseLock();
  }
}

function errorMessage(error: unknown): string {
  if (error instanceof Error && error.message) return error.message;
  return String(error || '未知错误');
}

/**
 * useQuery 的宿主执行器：模型只声明 URL，网络、凭据、限流、超时、缓存和响应上限都由宿主控制。
 */
export class HostQueryClient {
  private readonly fetchImpl: typeof fetch;
  private readonly now: () => number;
  private readonly maxConcurrent: number;
  private readonly minStartGapMs: number;
  private readonly cache = new Map<string, CacheEntry>();
  private readonly waiters: Waiter[] = [];
  private active = 0;
  private nextStartAt = 0;
  private pumpTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(options: HostQueryClientOptions = {}) {
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.now = options.now ?? (() => Date.now());
    this.maxConcurrent = Math.max(1, options.maxConcurrent ?? MAX_CONCURRENT);
    this.minStartGapMs = Math.max(0, options.minStartGapMs ?? MIN_START_GAP_MS);
  }

  clearCache(): void {
    this.cache.clear();
  }

  async run(request: SandboxQueryRequest, signal?: AbortSignal): Promise<HostQueryOutcome> {
    if (!request.force) {
      const cached = this.cache.get(request.key);
      const ttl =
        cached?.outcome.status === 'success'
          ? SUCCESS_CACHE_TTL_MS
          : ERROR_CACHE_TTL_MS;
      if (cached && this.now() - cached.storedAt < ttl) return cached.outcome;
    }

    const normalized = normalizeRequest(request);
    if ('status' in normalized) return normalized;

    let release: () => void;
    try {
      release = await this.acquire(signal);
    } catch (error) {
      return { status: 'error', error: errorMessage(error) };
    }

    let outcome: HostQueryOutcome;
    try {
      outcome = await this.execute(normalized, signal);
    } catch (error) {
      outcome = { status: 'error', error: errorMessage(error) };
    } finally {
      release();
    }

    if (!signal?.aborted && !(outcome.status === 'error' && outcome.error === '请求已取消')) {
      this.cache.delete(request.key);
      this.cache.set(request.key, { outcome, storedAt: this.now() });
      while (this.cache.size > CACHE_LIMIT) {
        const oldest = this.cache.keys().next().value as string | undefined;
        if (oldest === undefined) break;
        this.cache.delete(oldest);
      }
    }
    return outcome;
  }

  private async execute(
    query: NormalizedQuery,
    externalSignal?: AbortSignal,
  ): Promise<HostQueryOutcome> {
    const controller = new AbortController();
    let timedOut = false;
    const timeout = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, query.timeoutMs);
    const onAbort = () => controller.abort();
    if (externalSignal?.aborted) controller.abort();
    else externalSignal?.addEventListener('abort', onAbort, { once: true });

    try {
      const response = await this.fetchImpl(query.url.toString(), {
        method: 'GET',
        credentials: 'omit',
        referrerPolicy: 'no-referrer',
        redirect: 'follow',
        signal: controller.signal,
        headers: {
          Accept:
            query.responseType === 'json'
              ? 'application/json, text/plain;q=0.9'
              : 'text/plain, */*;q=0.5',
        },
      });
      if (response.url) {
        const finalUrl = new URL(response.url);
        if (
          (finalUrl.protocol !== 'http:' && finalUrl.protocol !== 'https:') ||
          isPrivateHost(finalUrl.hostname)
        ) {
          return { status: 'error', error: '重定向目标不是允许的外部 http/https URL' };
        }
      }
      if (!response.ok) {
        const detail = await readLimitedText(response, MAX_ERROR_BYTES)
          .then((text) => text.trim().replace(/\s+/g, ' ').slice(0, 180))
          .catch(() => '');
        return {
          status: 'error',
          error: `HTTP ${response.status}${detail ? `：${detail}` : ''}`,
          httpStatus: response.status,
        };
      }
      const text = await readLimitedText(response, MAX_RESPONSE_BYTES);
      if (query.responseType === 'text') {
        return { status: 'success', data: text, httpStatus: response.status };
      }
      try {
        return {
          status: 'success',
          data: JSON.parse(text) as JsonValue,
          httpStatus: response.status,
        };
      } catch {
        return { status: 'error', error: '响应不是合法 JSON', httpStatus: response.status };
      }
    } catch (error) {
      if (timedOut) {
        return {
          status: 'error',
          error: `请求超时（${Math.round(query.timeoutMs / 1000)} 秒）`,
        };
      }
      if (externalSignal?.aborted || controller.signal.aborted) {
        return { status: 'error', error: '请求已取消' };
      }
      return { status: 'error', error: `请求失败：${errorMessage(error)}` };
    } finally {
      clearTimeout(timeout);
      externalSignal?.removeEventListener('abort', onAbort);
    }
  }

  private acquire(signal?: AbortSignal): Promise<() => void> {
    if (signal?.aborted) return Promise.reject(abortError());
    return new Promise((resolve, reject) => {
      const waiter: Waiter = { signal, resolve, reject };
      if (signal) {
        waiter.onAbort = () => {
          const index = this.waiters.indexOf(waiter);
          if (index >= 0) this.waiters.splice(index, 1);
          reject(abortError());
          this.pump();
        };
        signal.addEventListener('abort', waiter.onAbort, { once: true });
      }
      this.waiters.push(waiter);
      this.pump();
    });
  }

  private pump(): void {
    if (this.pumpTimer) {
      clearTimeout(this.pumpTimer);
      this.pumpTimer = null;
    }
    while (this.waiters.length > 0 && this.active < this.maxConcurrent) {
      const wait = Math.max(0, this.nextStartAt - this.now());
      if (wait > 0) {
        this.pumpTimer = setTimeout(() => {
          this.pumpTimer = null;
          this.pump();
        }, wait);
        return;
      }
      const waiter = this.waiters.shift()!;
      if (waiter.signal?.aborted) {
        waiter.reject(abortError());
        continue;
      }
      if (waiter.signal && waiter.onAbort) {
        waiter.signal.removeEventListener('abort', waiter.onAbort);
      }
      this.active += 1;
      this.nextStartAt = this.now() + this.minStartGapMs;
      let released = false;
      waiter.resolve(() => {
        if (released) return;
        released = true;
        this.active = Math.max(0, this.active - 1);
        this.pump();
      });
    }
  }
}

export const hostQueryClient = new HostQueryClient();
