import { toast } from "sonner";

/**
 * toast 治理：错误给重试、删除给撤销。
 * 成功且结果可见的动作（重命名、置顶、复制就近反馈）不再弹成功 toast。
 */

/** 错误 toast 带「重试」动作且不自动消失太快，用户能自己决定何时重试/关闭。 */
export function toastErrorWithRetry(message: string, onRetry: () => void) {
  toast.error(message, {
    duration: 8000,
    action: {
      label: "重试",
      onClick: onRetry,
    },
  });
}

/**
 * 删除成功 toast 带 5s「撤销」。调用方负责撤销语义：
 * 延迟真正删除（会话）或软删后重建（子 Agent 定义）。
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
