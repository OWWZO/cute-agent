import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";

/**
 * 全局快捷键最小集的唯一定义：判定、说明弹窗共用一份清单，
 * 避免「能按的和写的不一致」。作用域是 Home（侧栏挂载期间）。
 */

export type GlobalShortcutAction = "palette" | "new-chat" | "shortcuts";

export const KEYBOARD_SHORTCUTS: Array<{
  keys: string;
  action: string;
}> = [
  { keys: "⌘K / Ctrl+K", action: "打开命令面板（新建 / 切视图 / 搜会话）" },
  { keys: "⌘⇧O / Ctrl+Shift+O", action: "新建任务" },
  { keys: "⌘/ / Ctrl+/", action: "打开本快捷键说明" },
  { keys: "?", action: "打开本快捷键说明（不在输入框中时）" },
  { keys: "Enter", action: "发送消息" },
  { keys: "Shift+Enter", action: "输入栏内换行" },
  { keys: "Esc", action: "关闭面板 / 抽屉 / 弹窗" },
  { keys: "← → ↑ ↓", action: "标签页、文件树等列表内移动" },
];

export function isEditableTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  return (
    target.isContentEditable ||
    ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName)
  );
}

/**
 * 判定一次 keydown 是否命中全局快捷键。组合键在输入框里也生效
 * （⌘K 搜会话、⌘⇧O 新建都是编辑中途的高频动作）；裸 "?" 只在
 * 非编辑区生效，避免打字时误开说明。
 */
export function resolveGlobalShortcut(event: {
  key: string;
  metaKey: boolean;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
  target?: EventTarget | null;
}): GlobalShortcutAction | null {
  const mod = event.metaKey || event.ctrlKey;
  const key = event.key.toLowerCase();
  if (mod && !event.altKey) {
    if (key === "k" && !event.shiftKey) return "palette";
    if (key === "o" && event.shiftKey) return "new-chat";
    if (key === "/") return "shortcuts";
    return null;
  }
  if (event.key === "?" && !isEditableTarget(event.target ?? null)) {
    return "shortcuts";
  }
  return null;
}

export function KeyboardShortcutsDialog(props: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  return (
    <Dialog open={props.open} onOpenChange={props.onOpenChange}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>键盘快捷键</DialogTitle>
          <DialogDescription>
            常用动作不用离开键盘；Esc 关闭本说明。
          </DialogDescription>
        </DialogHeader>
        <ul className="divide-y divide-border">
          {KEYBOARD_SHORTCUTS.map((shortcut) => (
            <li
              key={shortcut.keys}
              className="flex items-center justify-between gap-4 py-2"
            >
              <span className="text-ui-base text-foreground">
                {shortcut.action}
              </span>
              <kbd className="shrink-0 rounded-sm bg-fill-2 px-1.5 py-0.5 font-mono text-ui-sm text-foreground-subtle">
                {shortcut.keys}
              </kbd>
            </li>
          ))}
        </ul>
      </DialogContent>
    </Dialog>
  );
}
