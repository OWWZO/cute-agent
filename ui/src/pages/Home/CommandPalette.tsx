import {
  memo,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { MessageSquare } from "lucide-react";
import { EmptyState } from "@/components/ui/empty-state";

import {
  Command,
  CommandDialog,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList,
  CommandSeparator,
  CommandShortcut,
} from "@/components/ui/command";
import type { ConversationSessionItem } from "@/services/agentConversation";

/**
 * 居中模态面板（背景变暗、毛玻璃材质，与键盘图标的命令面板同一语言）：
 * - commands 模式（⌘K / 键盘图标）：真实命令 + 会话搜索；
 * - sessions 模式（侧栏放大镜）：只搜会话，不再在侧栏里就地展开搜索栏，
 *   侧栏列表保持常态分组不被过滤顶动。
 * 两者共用同一条 onSearchSessions 链路。
 *
 * 高频开关降噪（问题 9）：进场去位移只极短淡入
 * （global.css .cute-command-dialog）；焦点显式记录/归还，
 * 不靠 Radix 焦点栈在连续打断时猜。
 *
 * 注意：不要给 CommandDialog 加 forceMount 保活。Radix modal
 * Content 只要挂载就把 body pointer-events 设为 none 并
 * hideOthers（DismissableLayer 只在卸载时恢复），关闭态保活
 * 会让整页鼠标点不了、滚不动（2026-12-25 实机实证）。
 * 关闭即卸载，列表每次打开重建（命令 + 最近会话，成本低）。
 */

export interface PaletteCommand {
  id: string;
  label: string;
  /** 额外匹配词（英文名、视图 key 等），不展示。 */
  keywords?: string;
  shortcut?: string;
  icon?: ReactNode;
  run: () => void;
}

export function filterPaletteCommands(
  commands: readonly PaletteCommand[],
  query: string
): PaletteCommand[] {
  const normalized = query.trim().toLowerCase();
  if (!normalized) return [...commands];
  return commands.filter((command) =>
    `${command.label} ${command.keywords ?? ""}`
      .toLowerCase()
      .includes(normalized)
  );
}

export interface CommandPaletteProps {
  /** commands=命令+会话；sessions=只搜会话（放大镜入口）。 */
  mode?: "commands" | "sessions";
  open: boolean;
  onOpenChange: (open: boolean) => void;
  commands: readonly PaletteCommand[];
  recentSessions: readonly ConversationSessionItem[];
  searchResults: readonly ConversationSessionItem[] | null;
  searchLoading: boolean;
  searchError?: string | null;
  /** 输入即搜；关闭时由调用方清空搜索词恢复常态列表。 */
  onSearchSessions: (query: string) => void;
  onRetrySearch?: () => void;
  onSelectSession: (session: ConversationSessionItem) => void;
  /** 空闲时预载组件壳（命令面板实例用）；弹窗内容关闭即卸载。 */
  preload?: boolean;
}

/** 列表项 memo：父级重渲染不逐项重建 DOM/图标。 */
const PaletteCommandItem = memo(function PaletteCommandItem({
  command,
  onSelect,
}: {
  command: PaletteCommand;
  onSelect: (command: PaletteCommand) => void;
}) {
  return (
    <CommandItem value={command.id} onSelect={() => onSelect(command)}>
      {command.icon}
      <span className="min-w-0 flex-1 truncate">{command.label}</span>
      <CommandShortcut>
        {command.shortcut ? `${command.shortcut} · ` : ""}命令
      </CommandShortcut>
    </CommandItem>
  );
});

const PaletteSessionItem = memo(function PaletteSessionItem({
  session,
  onSelect,
}: {
  session: ConversationSessionItem;
  onSelect: (session: ConversationSessionItem) => void;
}) {
  return (
    <CommandItem
      value={`session:${session.sessionId}`}
      onSelect={() => onSelect(session)}
    >
      <MessageSquare />
      <span className="min-w-0 flex-1 truncate">
        {session.title || "未命名会话"}
      </span>
      <CommandShortcut>
        {session.pinnedAt ? "置顶 · " : ""}会话
      </CommandShortcut>
    </CommandItem>
  );
});

export function CommandPalette(props: CommandPaletteProps) {
  const {
    mode = "commands",
    open,
    onOpenChange,
    commands,
    recentSessions,
    searchResults,
    searchLoading,
    searchError,
    onSearchSessions,
    onRetrySearch,
    onSelectSession,
    preload = false,
  } = props;
  const sessionsOnly = mode === "sessions";
  const [query, setQuery] = useState("");
  // 挂载门：未打开且未预载时连壳都不挂；打开后壳常驻，
  // 但 Dialog 内容关闭即卸载（见文件头 forceMount 警告）。
  const [mounted, setMounted] = useState(open);
  useEffect(() => {
    if (open) setMounted(true);
  }, [open]);
  useEffect(() => {
    if (!preload || mounted) return;
    let cancelled = false;
    const warm = () => {
      if (!cancelled) setMounted(true);
    };
    if (typeof window.requestIdleCallback === "function") {
      const idleId = window.requestIdleCallback(warm, { timeout: 2000 });
      return () => {
        cancelled = true;
        window.cancelIdleCallback(idleId);
      };
    }
    const timer = window.setTimeout(warm, 800);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [preload, mounted]);

  const searching = Boolean(query.trim());
  const visibleCommands = useMemo(
    () => (sessionsOnly ? [] : filterPaletteCommands(commands, query)),
    [sessionsOnly, commands, query]
  );
  const visibleSessions = useMemo(
    () =>
      searching
        ? (searchResults ?? [])
        : recentSessions.slice(0, sessionsOnly ? 12 : 8),
    [searching, searchResults, recentSessions, sessionsOnly]
  );
  const hasAnything = visibleCommands.length > 0 || visibleSessions.length > 0;
  // cmdk 选中值受控：重开时重置到首项，不停在上次的选中/滚动位置。
  const [value, setValue] = useState("");
  const firstValue =
    visibleCommands[0]?.id ??
    (visibleSessions[0] ? `session:${visibleSessions[0].sessionId}` : "");
  const firstValueRef = useRef(firstValue);
  firstValueRef.current = firstValue;

  const close = useCallback(() => {
    setQuery("");
    onOpenChange(false);
  }, [onOpenChange]);

  const handleSelectCommand = useCallback(
    (command: PaletteCommand) => {
      close();
      command.run();
    },
    [close]
  );
  const handleSelectSession = useCallback(
    (session: ConversationSessionItem) => {
      close();
      onSelectSession(session);
    },
    [close, onSelectSession]
  );

  // 显式焦点归还：打开前记录 activeElement（layout effect 先于
  // Radix 的 passive autofocus 执行，记录到的还是触发元素；
  // 连续打断重开时焦点在面板内，不覆盖最初的归还目标）。
  // 关闭后一帧归还；若命令已把焦点带去别处（新弹窗/输入框），不抢。
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const openRef = useRef(open);
  openRef.current = open;
  useLayoutEffect(() => {
    if (open) {
      const active = document.activeElement;
      if (
        active instanceof HTMLElement &&
        active !== document.body &&
        !active.closest(".cute-command-dialog")
      ) {
        returnFocusRef.current = active;
      }
      // 显式把焦点送进搜索框，
      // ↑↓/Enter/Esc 键盘路径每次都成立。
      setValue(firstValueRef.current);
      const frame = requestAnimationFrame(() => {
        if (!openRef.current) return;
        const dialog = document.querySelector(
          '.cute-command-dialog[data-state="open"]'
        );
        const list = dialog?.querySelector<HTMLElement>("[cmdk-list]");
        if (list) list.scrollTop = 0;
        const input = dialog?.querySelector<HTMLElement>("[cmdk-input]");
        if (input && document.activeElement !== input) {
          input.focus({ preventScroll: true });
        }
      });
      return () => cancelAnimationFrame(frame);
    }
    const target = returnFocusRef.current;
    if (!target) return;
    const frame = requestAnimationFrame(() => {
      if (openRef.current || !target.isConnected) return;
      const active = document.activeElement;
      const focusLost =
        !active ||
        active === document.body ||
        (active instanceof HTMLElement &&
          Boolean(active.closest(".cute-command-dialog")));
      if (focusLost) {
        target.focus({ preventScroll: true });
      }
    });
    return () => cancelAnimationFrame(frame);
  }, [open]);

  if (!mounted && !open) {
    return null;
  }

  return (
    <CommandDialog
      open={open}
      onOpenChange={(next) => {
        if (!next) setQuery("");
        onOpenChange(next);
      }}
      // 焦点归还由上面的显式记录承担，关掉 Radix 的自动归还，
      // 连续快速开关时两套栈不打架、最终落点确定。
      onCloseAutoFocus={(event) => event.preventDefault()}
      title={sessionsOnly ? "搜索会话" : "命令面板"}
      description={sessionsOnly ? "搜索并打开会话" : "搜索命令或会话"}
    >
      <Command
        shouldFilter={false}
        value={value}
        onValueChange={setValue}
        className="rounded-2xl!"
      >
        <CommandInput
          autoFocus
          value={query}
          onValueChange={(next) => {
            setQuery(next);
            onSearchSessions(next);
          }}
          placeholder={sessionsOnly ? "搜索会话…" : "搜索命令或会话…"}
          aria-label={sessionsOnly ? "搜索会话" : "搜索命令或会话"}
        />
        <CommandList>
          {visibleCommands.length > 0 ? (
            <CommandGroup heading="命令">
              {visibleCommands.map((command) => (
                <PaletteCommandItem
                  key={command.id}
                  command={command}
                  onSelect={handleSelectCommand}
                />
              ))}
            </CommandGroup>
          ) : null}
          {visibleCommands.length > 0 && visibleSessions.length > 0 ? (
            <CommandSeparator />
          ) : null}
          {visibleSessions.length > 0 ? (
            <CommandGroup heading={searching ? "搜索结果" : "最近会话"}>
              {visibleSessions.map((session) => (
                <PaletteSessionItem
                  key={session.sessionId}
                  session={session}
                  onSelect={handleSelectSession}
                />
              ))}
            </CommandGroup>
          ) : null}
          {!hasAnything ? (
            <div role="status" className="px-4 py-6 text-center">
              <EmptyState
                variant="menu"
                className="px-0 py-0 text-center text-ui-base"
                title={
                  searching && searchLoading
                    ? "搜索中…"
                    : searching && searchError
                      ? `搜索失败：${searchError}`
                      : searching
                        ? sessionsOnly
                          ? "没有匹配的会话"
                          : "没有匹配的命令或会话"
                        : "暂无会话"
                }
              />
              {searching && searchError && onRetrySearch ? (
                <button
                  type="button"
                  onClick={onRetrySearch}
                  className="mt-2 block w-full font-normal text-chat-accent"
                >
                  重试
                </button>
              ) : null}
            </div>
          ) : null}
        </CommandList>
        <div className="flex items-center gap-3 border-t border-border px-3 py-2 text-ui-sm text-muted-foreground">
          <span>↑↓ 选择</span>
          <span>Enter 打开</span>
          <span>Esc 关闭</span>
        </div>
      </Command>
    </CommandDialog>
  );
}
