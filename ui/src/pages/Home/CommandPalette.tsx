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
 * 命令面板（⌘K）：CommandDialog 此前是死代码，⌘K 只聚焦侧栏内联搜索。
 * 现在面板承载真实命令（新建任务 / 切视图 / 主题 / 快捷键说明）与会话
 * 搜索（复用侧栏同一条 onSearchSessions 链路）；侧栏内联搜索保留，
 * 点放大镜仍是原来的就地过滤，互不破坏。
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
  open: boolean;
  onOpenChange: (open: boolean) => void;
  commands: readonly PaletteCommand[];
  recentSessions: readonly ConversationSessionItem[];
  searchResults: readonly ConversationSessionItem[] | null;
  searchLoading: boolean;
  searchError?: string | null;
  /** 与侧栏内联搜索共用：输入即搜，关闭时由调用方恢复内联搜索词。 */
  onSearchSessions: (query: string) => void;
  onSelectSession: (session: ConversationSessionItem) => void;
}

export function CommandPalette(props: CommandPaletteProps) {
  const {
    open,
    onOpenChange,
    commands,
    recentSessions,
    searchResults,
    searchLoading,
    searchError,
    onSearchSessions,
    onSelectSession,
  } = props;
  const [query, setQuery] = useState("");
  const searching = Boolean(query.trim());
  const visibleCommands = filterPaletteCommands(commands, query);
  const visibleSessions = searching
    ? (searchResults ?? [])
    : recentSessions.slice(0, 8);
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
      title="命令面板"
      description="搜索命令或会话"
    >
      <Command shouldFilter={false} className="rounded-[22px]!">
        <CommandInput
          autoFocus
          value={query}
          onValueChange={(next) => {
            setQuery(next);
            onSearchSessions(next);
          }}
          placeholder="搜索命令或会话…"
          aria-label="搜索命令或会话"
        />
        <CommandList className="max-h-96">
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
                  {command.shortcut ? (
                    <CommandShortcut>{command.shortcut}</CommandShortcut>
                  ) : null}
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
                  {session.pinnedAt ? (
                    <CommandShortcut>置顶</CommandShortcut>
                  ) : null}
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
                    ? "没有匹配的命令或会话"
                    : "暂无会话"}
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
