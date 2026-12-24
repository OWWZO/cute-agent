import { useState, type ReactNode } from "react";
import { MessageSquare } from "lucide-react";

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
}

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
  } = props;
  const sessionsOnly = mode === "sessions";
  const [query, setQuery] = useState("");
  const searching = Boolean(query.trim());
  const visibleCommands = sessionsOnly
    ? []
    : filterPaletteCommands(commands, query);
  const visibleSessions = searching
    ? (searchResults ?? [])
    : recentSessions.slice(0, sessionsOnly ? 12 : 8);
  const hasAnything = visibleCommands.length > 0 || visibleSessions.length > 0;

  const close = () => {
    setQuery("");
    onOpenChange(false);
  };

  return (
    <CommandDialog
      open={open}
      onOpenChange={(next) => {
        if (!next) setQuery("");
        onOpenChange(next);
      }}
      title={sessionsOnly ? "搜索会话" : "命令面板"}
      description={sessionsOnly ? "搜索并打开会话" : "搜索命令或会话"}
    >
      <Command shouldFilter={false} className="rounded-[22px]!">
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
                <CommandItem
                  key={command.id}
                  value={command.id}
                  onSelect={() => {
                    close();
                    command.run();
                  }}
                >
                  {command.icon}
                  <span className="min-w-0 flex-1 truncate">
                    {command.label}
                  </span>
                  <CommandShortcut>
                    {command.shortcut ? `${command.shortcut} · ` : ""}命令
                  </CommandShortcut>
                </CommandItem>
              ))}
            </CommandGroup>
          ) : null}
          {visibleCommands.length > 0 && visibleSessions.length > 0 ? (
            <CommandSeparator />
          ) : null}
          {visibleSessions.length > 0 ? (
            <CommandGroup heading={searching ? "搜索结果" : "最近会话"}>
              {visibleSessions.map((session) => (
                <CommandItem
                  key={session.sessionId}
                  value={`session:${session.sessionId}`}
                  onSelect={() => {
                    close();
                    onSelectSession(session);
                  }}
                >
                  <MessageSquare />
                  <span className="min-w-0 flex-1 truncate">
                    {session.title || "未命名会话"}
                  </span>
                  <CommandShortcut>
                    {session.pinnedAt ? "置顶 · " : ""}会话
                  </CommandShortcut>
                </CommandItem>
              ))}
            </CommandGroup>
          ) : null}
          {!hasAnything ? (
            <div
              role="status"
              className="px-4 py-6 text-center text-ui-base text-muted-foreground"
            >
              {searching && searchLoading
                ? "搜索中…"
                : searching && searchError
                  ? `搜索失败：${searchError}`
                  : searching
                    ? sessionsOnly
                      ? "没有匹配的会话"
                      : "没有匹配的命令或会话"
                    : "暂无会话"}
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
