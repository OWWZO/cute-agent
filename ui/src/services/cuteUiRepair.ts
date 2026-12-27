import { DEVICE_ID } from '@/lib/deviceId';
import { fnv1a } from '@/lib/cuteui/hash';
import { getAccessToken } from '@/stores/auth';
import { resolveServiceBaseUrl } from '@/utils/origin';

export type CuteUiRepairStatus =
  | 'intent_ok'
  | 'intent_empty'
  | 'disabled'
  | 'error';

export interface CuteUiRepairDiagnostic {
  blockId?: string;
  phase: 'compile' | 'validate' | 'runtime';
  errorType: string;
  line?: number;
  column?: number;
  message: string;
  snippet?: string;
  expected?: string;
  sourceHash?: string;
}

export interface CuteUiRepairBlock {
  searchText: string;
  replaceText: string;
}

export interface CuteUiRepairResponse {
  status: CuteUiRepairStatus;
  blocks: CuteUiRepairBlock[];
  model?: string;
  message?: string;
}

const REPAIR_PATH = '/api/agent/cuteui/repair';
const INTENTS_PATH = `${REPAIR_PATH}/intents`;
const REPAIR_TIMEOUT_MS = 70_000;
// 补丁重放只在原回复确定无效时查询；查询本身不能把历史界面卡在准备态。
const INTENTS_TIMEOUT_MS = 5_000;
const MAX_CONCURRENT_REPAIRS = 2;
const MAX_REPAIR_DIAGNOSTICS = 32;

const inFlightRepairs = new Map<string, Promise<CuteUiRepairResponse>>();
const repairQueue: Array<() => void> = [];
let activeRepairs = 0;

function authHeaders(): Record<string, string> {
  const token = getAccessToken();
  return {
    'Content-Type': 'application/json',
    'X-Device-Id': DEVICE_ID,
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
  };
}

function resolveBaseUrl(): string {
  const configured = typeof SERVICE_BASE_URL === 'string' ? SERVICE_BASE_URL : '';
  return resolveServiceBaseUrl(configured);
}

function errorResponse(message: string): CuteUiRepairResponse {
  return { status: 'error', blocks: [], message };
}

function enqueueRepair(
  task: () => Promise<CuteUiRepairResponse>,
): Promise<CuteUiRepairResponse> {
  return new Promise((resolve, reject) => {
    const start = () => {
      activeRepairs += 1;
      void task()
        .then(resolve, reject)
        .finally(() => {
          activeRepairs -= 1;
          repairQueue.shift()?.();
        });
    };
    if (activeRepairs < MAX_CONCURRENT_REPAIRS) start();
    else repairQueue.push(start);
  });
}

function repairKey(
  source: string,
  diagnostics: CuteUiRepairDiagnostic[],
  feedback?: string,
): string {
  return [
    fnv1a(source),
    fnv1a(JSON.stringify(diagnostics)),
    fnv1a(feedback ?? ''),
  ].join(':');
}

function compactDiagnostics(
  diagnostics: CuteUiRepairDiagnostic[],
): CuteUiRepairDiagnostic[] {
  const seen = new Set<string>();
  const compact: CuteUiRepairDiagnostic[] = [];
  for (const diagnostic of diagnostics) {
    const key = `${diagnostic.phase}\0${diagnostic.errorType}\0${diagnostic.message}`;
    if (seen.has(key)) continue;
    seen.add(key);
    compact.push(diagnostic);
    if (compact.length === MAX_REPAIR_DIAGNOSTICS) break;
  }
  return compact;
}

function waitForRepair(
  promise: Promise<CuteUiRepairResponse>,
  signal?: AbortSignal,
): Promise<CuteUiRepairResponse> {
  if (!signal) return promise;
  if (signal.aborted) return Promise.resolve(errorResponse('修复请求已取消'));
  return new Promise((resolve) => {
    const onAbort = () => resolve(errorResponse('修复请求已取消'));
    signal.addEventListener('abort', onAbort, { once: true });
    void promise.then(
      (response) => {
        signal.removeEventListener('abort', onAbort);
        resolve(response);
      },
      (error) => {
        signal.removeEventListener('abort', onAbort);
        resolve(errorResponse(error instanceof Error ? error.message : String(error)));
      },
    );
  });
}

async function requestRepair(
  source: string,
  diagnostics: CuteUiRepairDiagnostic[],
  feedback?: string,
): Promise<CuteUiRepairResponse> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(new Error('timeout')), REPAIR_TIMEOUT_MS);

  try {
    const response = await fetch(`${resolveBaseUrl()}${REPAIR_PATH}`, {
      method: 'POST',
      credentials: 'include',
      headers: authHeaders(),
      signal: controller.signal,
      body: JSON.stringify({
        source,
        diagnostics,
        feedback: feedback ?? null,
      }),
    });
    if (!response.ok) {
      return { status: 'error', blocks: [], message: `HTTP ${response.status}` };
    }
    return (await response.json()) as CuteUiRepairResponse;
  } catch (error) {
    return {
      status: 'error',
      blocks: [],
      message: controller.signal.aborted
        ? '修复请求超时'
        : error instanceof Error
          ? error.message
          : String(error),
    };
  } finally {
    clearTimeout(timer);
  }
}

/** 请求后端修复 JS 源码；失败返回 error，由界面降级而不是抛异常。 */
export async function repairCuteUiSource(
  source: string,
  diagnostics: CuteUiRepairDiagnostic[],
  options: { feedback?: string; signal?: AbortSignal } = {},
): Promise<CuteUiRepairResponse> {
  if (options.signal?.aborted) return errorResponse('修复请求已取消');
  const compact = compactDiagnostics(diagnostics);
  const key = repairKey(source, compact, options.feedback);
  let shared = inFlightRepairs.get(key);
  if (!shared) {
    shared = enqueueRepair(() => requestRepair(source, compact, options.feedback));
    inFlightRepairs.set(key, shared);
    const cleanup = () => {
      if (inFlightRepairs.get(key) === shared) inFlightRepairs.delete(key);
    };
    void shared.then(cleanup, cleanup);
  }
  return waitForRepair(shared, options.signal);
}

async function intentRequest<T>(
  url: string,
  init: RequestInit,
  fallback: T,
  signal?: AbortSignal,
): Promise<T> {
  const controller = new AbortController();
  const abort = () => controller.abort(signal?.reason);
  if (signal?.aborted) abort();
  else signal?.addEventListener('abort', abort, { once: true });
  const timer = setTimeout(() => controller.abort(new Error('timeout')), INTENTS_TIMEOUT_MS);
  try {
    const response = await fetch(url, { ...init, signal: controller.signal });
    if (!response.ok) return fallback;
    return (await response.json()) as T;
  } catch {
    return fallback;
  } finally {
    clearTimeout(timer);
    signal?.removeEventListener('abort', abort);
  }
}

export async function saveCuteUiRepairIntents(
  sessionId: string,
  messageId: string,
  programHash: string,
  blocks: CuteUiRepairBlock[],
  model?: string,
  signal?: AbortSignal,
): Promise<boolean> {
  if (!sessionId || !messageId || !programHash || blocks.length === 0) return false;
  const result = await intentRequest(
    `${resolveBaseUrl()}${INTENTS_PATH}`,
    {
      method: 'POST',
      credentials: 'include',
      headers: authHeaders(),
      body: JSON.stringify({ sessionId, messageId, programHash, blocks, model: model ?? null }),
    },
    null,
    signal,
  );
  return result !== null;
}

export async function loadCuteUiRepairIntents(
  sessionId: string,
  messageId: string,
  programHash: string,
  signal?: AbortSignal,
): Promise<CuteUiRepairBlock[]> {
  if (!sessionId || !messageId || !programHash) return [];
  const query = new URLSearchParams({ sessionId, messageId, programHash });
  const result = await intentRequest<{ blocks?: CuteUiRepairBlock[] } | null>(
    `${resolveBaseUrl()}${INTENTS_PATH}?${query.toString()}`,
    { method: 'GET', credentials: 'include', headers: authHeaders() },
    null,
    signal,
  );
  return Array.isArray(result?.blocks) ? result.blocks : [];
}
