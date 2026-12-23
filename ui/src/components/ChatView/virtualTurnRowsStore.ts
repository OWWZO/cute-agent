import type { VirtualTurnPosition } from "./VirtualizedTurnList";

/**
 * 虚拟行位置的外部 store。
 *
 * 位置上报的唯一消费者是导航轨；把状态放在 ChatView 根部会让滚动时
 * 每次位置变化都重渲染整个 ChatView（流式/滚动帧预算的大头）。
 * 放进外部 store 后只有订阅的导航轨包装组件重渲染，
 * 且位置集合没变时等值守卫直接吞掉通知。
 */
export interface VirtualTurnRowsStore {
  getSnapshot: () => readonly VirtualTurnPosition[];
  subscribe: (listener: () => void) => () => void;
  set: (rows: readonly VirtualTurnPosition[]) => void;
}

const EMPTY_ROWS: readonly VirtualTurnPosition[] = [];

function sameRows(
  a: readonly VirtualTurnPosition[],
  b: readonly VirtualTurnPosition[]
): boolean {
  if (a === b) {
    return true;
  }
  if (a.length !== b.length) {
    return false;
  }
  for (let i = 0; i < a.length; i += 1) {
    if (
      a[i].index !== b[i].index ||
      a[i].start !== b[i].start ||
      a[i].size !== b[i].size
    ) {
      return false;
    }
  }
  return true;
}

export function createVirtualTurnRowsStore(): VirtualTurnRowsStore {
  let rows: readonly VirtualTurnPosition[] = EMPTY_ROWS;
  const listeners = new Set<() => void>();
  return {
    getSnapshot: () => rows,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    set: (next) => {
      if (sameRows(rows, next)) {
        return;
      }
      rows = next;
      for (const listener of listeners) {
        listener();
      }
    },
  };
}
