// 热点交互收口：请求失效、返回位置、smooth 偏好、Sheet 跟手参数。
// 计划 docs/plans/active/2026-12-30-frontend-motion-and-interaction-plan.md 第 7、8 节。
import { prefersReducedMotion } from "@/lib/motion";

/** 一次请求的票据：signal 传给 fetch，isCurrent 校验完成回调是否还属于当前查询。 */
export interface RequestTicket {
  readonly signal: AbortSignal;
  readonly id: number;
}

/**
 * 请求失效门：新查询使旧首屏/刷新/翻页请求失效。
 * 能取消的直接 abort；无法取消的完成回调（成功/错误/finally）用 isCurrent/finish 校验，
 * 旧 finally 不得清掉新请求的 loading。
 */
export class RequestGate {
  private controller: AbortController | null = null;
  private currentId = 0;

  begin(): RequestTicket {
    this.controller?.abort();
    const controller = new AbortController();
    this.controller = controller;
    this.currentId += 1;
    return { signal: controller.signal, id: this.currentId };
  }

  isCurrent(ticket: RequestTicket): boolean {
    return ticket.id === this.currentId && !ticket.signal.aborted;
  }

  /** 当前请求收尾返回 true；过期请求收尾返回 false 且不影响当前请求。 */
  finish(ticket: RequestTicket): boolean {
    if (ticket.id !== this.currentId) return false;
    this.controller = null;
    this.currentId += 1;
    return true;
  }

  invalidate(): void {
    this.controller?.abort();
    this.controller = null;
    this.currentId += 1;
  }
}

/* ---------------- 返回恢复位置（按历史条目 key，不缓存整页 DOM） ---------------- */

const scrollPositions = new Map<string, number>();

export function rememberScrollPosition(key: string, y: number): void {
  if (!key) return;
  scrollPositions.set(key, Math.max(0, y));
  // 只留最近若干条历史，避免长会话无限增长。
  if (scrollPositions.size > 50) {
    const oldest = scrollPositions.keys().next().value;
    if (oldest !== undefined) scrollPositions.delete(oldest);
  }
}

export function peekScrollPosition(key: string): number | null {
  return scrollPositions.get(key) ?? null;
}

export function clearScrollPositions(): void {
  scrollPositions.clear();
}

/* ---------------- smooth 收口：JS 主动 smooth 必须服从减弱动态 ---------------- */

export function preferredScrollBehavior(): ScrollBehavior {
  return prefersReducedMotion() ? "auto" : "smooth";
}

export function scrollWindowToTop(): void {
  window.scrollTo({ top: 0, behavior: preferredScrollBehavior() });
}

/* ---------------- Sheet 跟手 ---------------- */

/**
 * 下拉在有效行程内 1:1 跟随手指（elastic bottom=1），
 * 上拖越过原位只给小阻尼；松手阈值仍由 Sheet 的距离/末速判据决定。
 */
export const sheetDragElastic = { top: 0.12, bottom: 1 } as const;
