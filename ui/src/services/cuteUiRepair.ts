import { getDeviceId } from '@/services/agentConversation';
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
const REPAIR_TIMEOUT_MS = 30_000;
const INTENTS_TIMEOUT_MS = 15_000;

function authHeaders(): Record<string, string> {
  const token = getAccessToken();
  return {
    'Content-Type': 'application/json',
    'X-Device-Id': getDeviceId(),
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
  };
}

function resolveBaseUrl(): string {
  const configured = typeof SERVICE_BASE_URL === 'string' ? SERVICE_BASE_URL : '';
  return resolveServiceBaseUrl(configured);
}

/** 请求后端修复 JS 源码；失败返回 error，由界面降级而不是抛异常。 */
export async function repairCuteUiSource(
  source: string,
  diagnostics: CuteUiRepairDiagnostic[],
  options: { feedback?: string; signal?: AbortSignal } = {},
): Promise<CuteUiRepairResponse> {
  const controller = new AbortController();
  const abort = () => controller.abort(options.signal?.reason);
  if (options.signal?.aborted) abort();
  else options.signal?.addEventListener('abort', abort, { once: true });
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
        feedback: options.feedback ?? null,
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
      message:
        controller.signal.aborted && !options.signal?.aborted
          ? '修复请求超时'
          : error instanceof Error
            ? error.message
            : String(error),
    };
  } finally {
    clearTimeout(timer);
    options.signal?.removeEventListener('abort', abort);
  }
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
