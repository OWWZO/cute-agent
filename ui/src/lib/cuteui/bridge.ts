import { dispatchGenUiAction } from '@/components/genui/genUiActionBus';
import type { JsonValue, SandboxAction } from './protocol';

const MAX_PAYLOAD_BYTES = 8 * 1024;
const MAX_ACTIONS_PER_GESTURE = 8;

export interface CuteUiActionContext {
  gestureId: string;
  sessionId?: string;
  messageId?: string;
}

export type CuteUiActionOutcome =
  | { ok: true; action: SandboxAction['action'] }
  | { ok: false; reason: string };

function byteLength(value: string): number {
  return new TextEncoder().encode(value).length;
}

function cleanText(value: string): string {
  let cleaned = '';
  for (const character of value) {
    const code = character.charCodeAt(0);
    if (code === 9 || code === 10 || code === 13 || (code >= 32 && code !== 127)) {
      cleaned += character;
    }
  }
  return cleaned.trim();
}

function safeHttpUrl(value: string): string | null {
  try {
    const url = new URL(value.trim());
    return url.protocol === 'http:' || url.protocol === 'https:' ? url.toString() : null;
  } catch {
    return null;
  }
}

function hasPayload(value: JsonValue | undefined): boolean {
  if (typeof value !== 'string') return false;
  return byteLength(value) <= MAX_PAYLOAD_BYTES;
}

/**
 * 宿主动作只接受由真实用户事件携带的 gestureId。
 * 自动执行入口没有 gestureId，因此模型在渲染阶段调用 toAssistant 等函数不会生效。
 */
export async function dispatchCuteUiActions(
  actions: SandboxAction[],
  context: CuteUiActionContext,
): Promise<CuteUiActionOutcome[]> {
  if (!context.gestureId.trim()) {
    return actions.map((action) => ({
      ok: false as const,
      reason: `${action.action}: 缺少用户手势`,
    }));
  }

  const outcomes: CuteUiActionOutcome[] = [];
  for (const action of actions.slice(0, MAX_ACTIONS_PER_GESTURE)) {
    const payload = action.payload;
    if (!hasPayload(payload)) {
      outcomes.push({ ok: false, reason: `${action.action}: payload 无效或超过 8KB` });
      continue;
    }
    const text = payload as string;

    if (action.action === 'toAssistant') {
      const content = cleanText(text);
      if (!content) {
        outcomes.push({ ok: false, reason: 'toAssistant: 内容为空' });
        continue;
      }
      const result = await dispatchGenUiAction(
        { type: 'send_message', payload: { content: `来自智能界面：\n${content}` } },
        {
          sessionId: context.sessionId,
          messageId: context.messageId,
          actionId: context.gestureId,
        },
      );
      outcomes.push(
        result.ok
          ? { ok: true, action: action.action }
          : { ok: false, reason: 'toAssistant: 发送失败' },
      );
      continue;
    }

    if (action.action === 'openUrl') {
      const url = safeHttpUrl(text);
      if (!url) {
        outcomes.push({ ok: false, reason: 'openUrl: 仅允许 http/https' });
        continue;
      }
      const result = await dispatchGenUiAction(
        { type: 'open_url', payload: { url, external: true } },
        { actionId: context.gestureId },
      );
      outcomes.push(
        result.ok
          ? { ok: true, action: action.action }
          : { ok: false, reason: 'openUrl: 打开失败' },
      );
      continue;
    }

    const copyText = cleanText(text);
    if (!copyText || !navigator.clipboard?.writeText) {
      outcomes.push({ ok: false, reason: 'copy: 剪贴板不可用或内容为空' });
      continue;
    }
    try {
      await navigator.clipboard.writeText(copyText);
      outcomes.push({ ok: true, action: action.action });
    } catch {
      outcomes.push({ ok: false, reason: 'copy: 复制失败' });
    }
  }
  return outcomes;
}
