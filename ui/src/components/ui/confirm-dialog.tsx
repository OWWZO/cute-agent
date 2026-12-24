import { useSyncExternalStore } from "react";
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { SpinnerSlot } from "@/components/ui/spinner";

export interface ConfirmOptions {
  title: string;
  content?: string;
  okText?: string;
  cancelText?: string;
  /** 危险操作（删除等）用红色确认按钮。 */
  danger?: boolean;
  /**
   * 纯提示（替代 antd `modal.info`）：只渲染一个确认按钮，不出现「取消」。
   * 信息类提示给出「取消」会让人以为可以拒绝。
   */
  alertOnly?: boolean;
  onOk?: () => void | Promise<void>;
}

export interface ConfirmState extends ConfirmOptions {
  open: boolean;
  /** onOk 异步执行中：按钮禁用 + spinner，Esc/取消也不能关。 */
  pending: boolean;
  /** onOk 抛错时的框内报错；不为 null 时框保持打开可重试。 */
  error: string | null;
  /** 每次 confirm 递增，异步回调靠它确认自己没被新框替换。 */
  seq: number;
}

let state: ConfirmState | null = null;
let nextSeq = 0;
const listeners = new Set<() => void>();

function emit() {
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function getConfirmState(): ConfirmState | null {
  return state;
}

/**
 * 命令式确认框，替代 antd `Modal.confirm`。
 *
 * 调用点保持 `confirm({ title, content, okText, danger, onOk })` 的形状；
 * 真正的渲染交给根节点挂载的 `<ConfirmDialogHost />`。
 */
export function confirm(options: ConfirmOptions) {
  state = {
    ...options,
    open: true,
    pending: false,
    error: null,
    seq: ++nextSeq,
  };
  emit();
}

/**
 * 关闭但保留挂载（open=false）：Radix Presence 靠它播退出动画，
 * 直接卸载 state 会让动画一帧都播不出来。pending 期间拒绝关闭。
 */
export function closeConfirm() {
  if (!state || state.pending || !state.open) return;
  state = { ...state, open: false };
  emit();
}

/**
 * 执行 onOk：期间 pending 禁用按钮防重复提交；成功才关框，
 * 失败把错误留在框内（不先关再 toast，用户能改完重试）。
 */
export async function submitConfirm() {
  if (!state || state.pending || !state.open) return;
  const current = state;
  state = { ...current, pending: true, error: null };
  emit();
  try {
    await current.onOk?.();
  } catch (error) {
    // 执行期间若已被新的 confirm 替换，不要把错误写到新框上。
    if (state && state.seq === current.seq && state.pending) {
      state = {
        ...state,
        pending: false,
        error:
          error instanceof Error ? error.message : "操作失败，请稍后重试",
      };
      emit();
    }
    return;
  }
  if (state && state.seq === current.seq && state.pending) {
    state = { ...state, pending: false, open: false };
    emit();
  }
}

/**
 * 全局唯一的确认框宿主，挂在 Layout 里。
 *
 * `onOk` 支持异步：期间禁用确认/取消按钮并显示 spinner，
 * 失败在框内报错且不关框；关闭走 open=false 保留挂载播退出动画。
 */
export function ConfirmDialogHost() {
  const current = useSyncExternalStore(subscribe, getConfirmState, () => null);

  if (!current) return null;

  return (
    <AlertDialog
      open={current.open}
      onOpenChange={(open) => {
        if (!open) closeConfirm();
      }}
    >
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>{current.title}</AlertDialogTitle>
          {current.content ? (
            <AlertDialogDescription>{current.content}</AlertDialogDescription>
          ) : null}
        </AlertDialogHeader>
        {current.error ? (
          <p role="alert" className="text-ui-base text-destructive">
            {current.error}
          </p>
        ) : null}
        <AlertDialogFooter>
          {current.alertOnly ? null : (
            <AlertDialogCancel
              disabled={current.pending}
              onClick={(event) => {
                // 开合由 store 管，拦下 Radix 的自动关闭走 closeConfirm。
                event.preventDefault();
                closeConfirm();
              }}
            >
              {current.cancelText ?? "取消"}
            </AlertDialogCancel>
          )}
          <AlertDialogAction
            className="min-w-[88px]"
            variant={current.danger ? "destructive" : "default"}
            disabled={current.pending}
            aria-busy={current.pending || undefined}
            onClick={(event) => {
              event.preventDefault();
              void submitConfirm();
            }}
          >
            <SpinnerSlot pending={current.pending} />
            {current.okText ?? "确定"}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}
