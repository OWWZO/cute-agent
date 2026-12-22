import { toast } from "sonner";

/**
 * toast 治理：错误给重试、删除给撤销、重复合并。
 * 成功且结果可见的动作（重命名、复制就近反馈）不再弹成功 toast；
 * 置顶这类行会立刻重排、原位置消失的动作给即时 toast（见 Home）。
 *
 * 重复合并：同文案错误共用 sonner id，后到的一条原地替换前一条
 * （刷新时长与重试动作），连点/重试风暴不再堆一摞相同 toast。
 * 删除撤销不合并：每条撤销对应不同对象，合并会吞掉前一条的撤销入口。
 */

/** 同文案错误的合并 id。文案即身份：不同错误不互相吞。 */
export function toastErrorId(message: string): string {
  return `cute-error:${message}`;
}

/** 错误 toast 带「重试」动作且不自动消失太快，用户能自己决定何时重试/关闭。 */
export function toastErrorWithRetry(message: string, onRetry: () => void) {
  toast.error(message, {
    id: toastErrorId(message),
    duration: 8000,
    action: {
      label: "重试",
      onClick: onRetry,
    },
  });
}

/**
 * 无可重试动作的错误（复制失败、校验提示、全局请求错误）：
 * 同文案合并成一条，不再每次触发都新堆一条。
 */
export function toastErrorOnce(message: string) {
  toast.error(message, { id: toastErrorId(message) });
}

/**
 * 即时成功反馈合并：调用方给稳定 id（如 `pin:<sessionId>`），
 * 快速连点置顶/取消只留最新一条，不堆叠。
 */
export function toastSuccessOnce(id: string, message: string) {
  toast.success(message, { id, duration: 2000 });
}

/**
 * 删除成功 toast 带 5s「撤销」。调用方负责撤销语义：
 * 撤销窗口内不发删除请求，窗口结束才真删（会话/技能/MCP/模型等）。
 */
export function toastDeletedWithUndo(message: string, onUndo: () => void) {
  toast(message, {
    duration: 5000,
    action: {
      label: "撤销",
      onClick: onUndo,
    },
  });
}
