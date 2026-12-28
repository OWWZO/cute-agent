import type { ReactNode } from "react";
import { Pencil, Pin, Star, Trash2 } from "lucide-react";

import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import type { ConversationSessionItem } from "@/services/agentConversation";

type ConversationSessionActionMenuProps = {
  session: ConversationSessionItem;
  canManageFeatured: boolean;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onManageFeatured: (session: ConversationSessionItem) => void;
  onRename: (session: ConversationSessionItem) => void;
  onPin: (session: ConversationSessionItem) => void;
  onDelete: (session: ConversationSessionItem) => void;
  /** 触发按钮（侧栏行内的 … 按钮），由 DropdownMenuTrigger asChild 接管。 */
  children: ReactNode;
};

const FEATURE_ACTION_LABEL = "设为精品";
const RENAME_ACTION_LABEL = "重命名";
const PIN_ACTION_LABEL = "置顶";
const UNPIN_ACTION_LABEL = "取消置顶";
const DELETE_ACTION_LABEL = "删除";

/**
 * 会话行操作菜单。走 Radix DropdownMenu（Portal + 碰撞翻转）：
 * 列表靠底部的行菜单向上展开，不再被侧栏滚动容器裁切。
 */
export default function ConversationSessionActionMenu(
  props: ConversationSessionActionMenuProps
) {
  const {
    session,
    canManageFeatured,
    open,
    onOpenChange,
    onManageFeatured,
    onRename,
    onPin,
    onDelete,
    children,
  } = props;
  const featuredDisabledReason = session.bindingId
    ? "QQ 会话不能设为精品"
    : "请先让该会话至少产生一轮内容，再设为精品";

  return (
    <DropdownMenu open={open} onOpenChange={onOpenChange}>
      <DropdownMenuTrigger asChild>{children}</DropdownMenuTrigger>
      <DropdownMenuContent
        align="end"
        className="w-44 [transition-duration:var(--duration-quick)] [transition-timing-function:var(--ease-pop)]"
        // Portal 内容在 React 树上仍是行内子节点：点击不能冒泡成行选中。
        onClick={(event) => event.stopPropagation()}
      >
        <DropdownMenuItem
          disabled={!canManageFeatured}
          onSelect={() => onManageFeatured(session)}
        >
          <Star className="h-3.5 w-3.5" />
          <span className="flex min-w-0 flex-col">
            <span>{FEATURE_ACTION_LABEL}</span>
            {!canManageFeatured ? (
              // 禁用原因写进菜单项副文案：disabled 项 pointer-events-none，
              // 原生 title 永远悬不出来，原因必须直接可见。
              <span className="text-ui-sm leading-tight text-chat-text-soft">
                {featuredDisabledReason}
              </span>
            ) : null}
          </span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onRename(session)}>
          <Pencil className="h-3.5 w-3.5" />
          <span>{RENAME_ACTION_LABEL}</span>
        </DropdownMenuItem>
        <DropdownMenuItem onSelect={() => onPin(session)}>
          <Pin className="h-3.5 w-3.5" />
          <span>{session.pinnedAt ? UNPIN_ACTION_LABEL : PIN_ACTION_LABEL}</span>
        </DropdownMenuItem>
        <DropdownMenuItem
          variant="destructive"
          onSelect={() => onDelete(session)}
        >
          <Trash2 className="h-3.5 w-3.5" />
          <span>{DELETE_ACTION_LABEL}</span>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
