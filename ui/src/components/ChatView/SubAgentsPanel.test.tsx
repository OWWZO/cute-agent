import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { default as SubAgentsPanel } from "./SubAgentsPanel";
import {
  formatSubAgentElapsed,
  formatSubAgentRelativeTime,
  resolveSubAgentTimingLabel,
  type AgentsPanelVariant,
} from "./subAgentsModel";

function emptyChat(): CHAT.ChatItem {
  return {
    sessionId: "s1",
    requestId: "r1",
    query: "q",
    files: [],
    forceStop: false,
    loading: false,
    multiAgent: { tasks: [] },
    tasks: [],
  } as CHAT.ChatItem;
}

function chatWithAgent(
  messageType: string,
  resultMap: Record<string, unknown>
): CHAT.ChatItem {
  const chat = emptyChat();
  const task = {
    id: String(resultMap.messageId || resultMap.toolCallId || "m1"),
    taskId: "t1",
    messageId: String(resultMap.messageId || resultMap.toolCallId || "m1"),
    messageType,
    finish: resultMap.isFinal === true,
    isFinal: resultMap.isFinal === true,
    messageTime: "2026-01-01T00:00:00Z",
    requestId: "r1",
    ...resultMap,
  } as unknown as CHAT.Task;
  chat.multiAgent = { tasks: [[task as unknown as MESSAGE.Task]] };
  chat.tasks = [[task]];
  return chat;
}

/** 运行中的后台（run_in_background）子 Agent */
function chatWithBackgroundAgent(): CHAT.ChatItem {
  return chatWithAgent("tool_call", {
    toolName: "Agent",
    toolCallId: "tc-bg",
    messageId: "tc-bg",
    status: "running",
    input: {
      description: "编写主HTML页面",
      prompt: "scan",
      subagent_type: "code-executor",
      run_in_background: true,
    },
  });
}

/** 运行中的**同步**（前台）子 Agent —— 旧实现会被过滤掉，不在面板里出现 */
function chatWithForegroundAgent(): CHAT.ChatItem {
  return chatWithAgent("tool_call", {
    toolName: "Agent",
    toolCallId: "tc-fg",
    messageId: "tc-fg",
    status: "running",
    input: {
      description: "继续完善 HTML 页面",
      prompt: "scan",
      subagent_type: "general-purpose",
    },
  });
}

/** 已结束（completed）的同步子 Agent */
function chatWithEndedAgent(): CHAT.ChatItem {
  return chatWithAgent("tool_result", {
    toolName: "Agent",
    toolCallId: "tc-done",
    messageId: "tc-done",
    status: "success",
    isFinal: true,
    input: {
      description: "编写 HTML 草稿一",
      prompt: "write",
      subagent_type: "general-purpose",
    },
  });
}

describe("formatSubAgentElapsed", () => {
  it("秒级：已运行 X 秒，至少有 1 秒", () => {
    expect(formatSubAgentElapsed(0)).toBe("已运行 1 秒");
    expect(formatSubAgentElapsed(1500)).toBe("已运行 1 秒");
    expect(formatSubAgentElapsed(42_000)).toBe("已运行 42 秒");
  });

  it("分钟级：已运行 X 分 Y 秒（对齐 ZCode 文案）", () => {
    expect(formatSubAgentElapsed(61_000)).toBe("已运行 1 分 1 秒");
    expect(formatSubAgentElapsed(2 * 60_000 + 5_000)).toBe(
      "已运行 2 分 5 秒"
    );
  });
});

describe("resolveSubAgentTimingLabel", () => {
  it("运行中：按 now - startedAt 实时累计", () => {
    const item = { state: "run" as const, startedAtMs: 1_000, endedAtMs: undefined };
    expect(resolveSubAgentTimingLabel(item, 62_000)).toBe("已运行 1 分 1 秒");
    expect(resolveSubAgentTimingLabel(item, 122_000)).toBe("已运行 2 分 1 秒");
  });

  it("已结束：显示 startedAt → endedAt 的静态耗时，不随 now 增长", () => {
    const item = { state: "done" as const, startedAtMs: 1_000, endedAtMs: 62_000 };
    expect(resolveSubAgentTimingLabel(item, 62_000)).toBe("耗时 1 分 1 秒");
    expect(resolveSubAgentTimingLabel(item, 3_600_000)).toBe("耗时 1 分 1 秒");
  });

  it("已结束但缺少起止时间时不产出文案（不再拿 now 减结束时间凑数）", () => {
    expect(
      resolveSubAgentTimingLabel({ state: "done", endedAtMs: 62_000 }, 3_600_000)
    ).toBe("");
    expect(
      resolveSubAgentTimingLabel({ state: "fail", startedAtMs: 1_000 }, 3_600_000)
    ).toBe("");
  });
});

describe("formatSubAgentRelativeTime", () => {
  const now = Date.parse("2026-01-01T12:00:00Z");

  it("按 ZCode 的四档给相对时间", () => {
    expect(formatSubAgentRelativeTime(now - 5_000, now)).toBe("刚刚");
    expect(formatSubAgentRelativeTime(now - 3 * 60_000, now)).toBe("3 分");
    expect(formatSubAgentRelativeTime(now - 2 * 3_600_000, now)).toBe("2 小时");
    expect(formatSubAgentRelativeTime(now - 3 * 86_400_000, now)).toBe("3 天");
  });

  it("没有时间戳时不产出文案", () => {
    expect(formatSubAgentRelativeTime(undefined, now)).toBe("");
  });

  it("时间戳或当前时间非有限值时不出文案（避免渲染 NaN 天）", () => {
    expect(formatSubAgentRelativeTime(Number.NaN, now)).toBe("");
    expect(formatSubAgentRelativeTime(now, Number.NaN)).toBe("");
    expect(formatSubAgentRelativeTime(now, Number.POSITIVE_INFINITY)).toBe("");
  });
});

describe("SubAgentsPanel", () => {
  it("没有子 Agent 时不渲染（pill / panel 都不出现）", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: emptyChat(),
        variant: "panel" as AgentsPanelVariant,
        onVariantChange: () => {},
      })
    );
    expect(html).toBe("");
  });

  it("mini 形态渲染胶囊：Bot 图标 + 「1 运行」", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithBackgroundAgent(),
        variant: "mini",
        onVariantChange: () => {},
      })
    );
    expect(html).toContain("sub-agents-pill");
    expect(html).toContain("1 运行");
    expect(html).not.toContain("sub-agents-panel");
  });

  it("panel 形态渲染面板：标题 + 运行中条目 + 已运行计时", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithBackgroundAgent(),
        variant: "panel",
        onVariantChange: () => {},
      })
    );
    expect(html).toContain("sub-agents-panel");
    expect(html).toContain("智能体");
    expect(html).toContain("1 运行");
    expect(html).toContain("编写主HTML页面");
    // startedAt 落在 2026-01-01，elapsed 一定进「分秒」分支
    expect(html).toContain("已运行");
    expect(html).toMatch(/已运行 \d+ 分 \d+ 秒/);
    expect(html).toContain("sub-agent-row");
  });

  it("同步（前台）子 Agent 同样进面板 —— 不再只收 run_in_background", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithForegroundAgent(),
        variant: "panel",
        onVariantChange: () => {},
      })
    );
    expect(html).toContain("sub-agents-panel");
    expect(html).toContain("1 运行");
    expect(html).toContain("继续完善 HTML 页面");
    expect(html).toContain("sub-agent-row");
  });

  it("已结束条目不再收进页脚，正文直接并列展示", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithEndedAgent(),
        variant: "panel",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
      })
    );
    expect(html).not.toContain("sub-agents-ended-row");
    expect(html).not.toContain("已结束");
    expect(html).toContain("sub-agent-row");
    expect(html).toContain("1 个智能体");
  });

  it("头部会话树按钮始终可直接打开右侧目录", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithEndedAgent(),
        variant: "mini",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
      })
    );
    expect(html).toContain("sub-agents-tree-button");
    expect(html).toContain("展开会话树");
    expect(html).not.toContain("智能体面板显示模式");
  });

  it("空名册仍保留会话树按钮，但不渲染智能体胶囊", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: emptyChat(),
        variant: "panel",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
      })
    );
    expect(html).toContain("sub-agents-tree-button");
    expect(html).not.toContain("sub-agents-pill");
    expect(html).not.toContain("sub-agents-panel");
  });

  it("服务端名册有运行中条目时，即使时间线没有派发行也能显示", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: emptyChat(),
        variant: "panel",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
        subagents: {
          revision: 1,
          childSessionIds: ["sub_1"],
          running: [
            {
              childSessionId: "sub_1",
              title: "后台扫描",
              subagentType: "Explore",
              status: "running",
              startedAt: "2026-12-14T10:00:00Z",
            },
          ],
          endedTotal: 0,
          degraded: false,
        },
      })
    );
    expect(html).toContain("sub-agents-pill");
    expect(html).toContain("1 运行");
    expect(html).toContain("后台扫描");
    expect(html).toContain("sub-agents-tree-button");
  });

  it("名册降级时显示提示与重试，不清空会话树按钮", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithBackgroundAgent(),
        variant: "panel",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
        onRetryRoster: () => {},
        subagents: {
          revision: 1,
          childSessionIds: ["sub_1"],
          running: [],
          endedTotal: 1,
          degraded: true,
        },
      })
    );
    expect(html).toContain("sub-agents-roster-degraded");
    expect(html).toContain("重试");
    expect(html).toContain("sub-agents-tree-button");
  });

  it("面板里的智能体并列展示，完成态变绿且没有已结束分组", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithEndedAgent(),
        variant: "panel",
        onVariantChange: () => {},
        onOpenDirectory: () => {},
      })
    );
    expect(html.match(/sub-agent-row/g)).toHaveLength(1);
    expect(html).toContain("status-success-text");
    expect(html).not.toContain("sub-agents-ended-row");
  });

  it("不移植停止按钮（与 ZCode 的有意差异）", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        chat: chatWithBackgroundAgent(),
        variant: "panel",
        onVariantChange: () => {},
      })
    );
    expect(html).not.toContain("停止");
  });
});
