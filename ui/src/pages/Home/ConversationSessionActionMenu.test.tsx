import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import type { ConversationSessionItem } from "@/services/agentConversation";

import ConversationSessionActionMenu from "./ConversationSessionActionMenu";

const session: ConversationSessionItem = {
  sessionId: "session-001",
  title: "调研会话",
  status: "SUCCESS",
  latestQueryText: "请整理一份总结",
  runCount: 1,
  finishedRunCount: 1,
  failedRunCount: 0,
  startedAt: "2026-07-06T10:00:00",
  lastActiveAt: "2026-07-06T11:00:00",
};

describe("ConversationSessionActionMenu", () => {
  it("以 Radix DropdownMenu 触发器渲染 … 按钮（Portal 菜单防裁切）", () => {
    const html = renderToStaticMarkup(
      <ConversationSessionActionMenu
        session={session}
        canManageFeatured={true}
        open={false}
        onOpenChange={() => {}}
        onDelete={() => {}}
        onManageFeatured={() => {}}
        onRename={() => {}}
        onPin={() => {}}
      >
        <button type="button" aria-label="会话操作">
          …
        </button>
      </ConversationSessionActionMenu>
    );

    expect(html).toContain('aria-label="会话操作"');
    expect(html).toContain('aria-haspopup="menu"');
    expect(html).toContain('aria-expanded="false"');
  });
});
