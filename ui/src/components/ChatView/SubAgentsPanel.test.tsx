import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import {
  default as SubAgentsPanel,
  SubAgentsPanelBody,
} from "./SubAgentsPanel";
import {
  collectSubAgentRoster,
  mergeSubAgentProjection,
  type SubAgentProjection,
} from "@/utils/chat/subAgentRoster";
import {
  formatSubAgentElapsed,
  formatSubAgentRelativeTime,
  formatSubAgentTokens,
  resolveClusterTotals,
  resolveSubAgentsCountLabel,
  resolveSubAgentTimingLabel,
  subAgentSummaryFirstLine,
  type AgentsPanelVariant,
} from "./subAgentsModel";
import type { ConversationRow } from "@/conversation/protocol/rows";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";

type SubagentPayload = Extract<ConversationRow, { kind: "subagent" }>["payload"];

/** 把一条 subagent 行包成最小的 canonical 轮次。 */
function turnsWithAgent(payload: SubagentPayload): TurnRenderUnit[] {
  const row: ConversationRow = {
    protocolVersion: "3.0",
    rowId: `row-${payload.toolCallId}`,
    entityId: `row-${payload.toolCallId}`,
    sessionId: "s1",
    runId: "r1",
    turnId: "r1",
    kind: "subagent",
    status: payload.subAgentPhase === "completed" ? "COMPLETED" : "RUNNING",
    orderKey: 1,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:05:00Z",
    payload,
  };
  return [
    {
      key: "r1",
      turnId: "r1",
      runId: "r1",
      rows: [row],
      runStatus: row.status,
      status: row.status,
      outcome: row.status === "RUNNING" ? "running" : "success",
    },
  ];
}

/** 运行中的后台（run_in_background）子 Agent */
function backgroundAgentTurns(): TurnRenderUnit[] {
  return turnsWithAgent({
    toolCallId: "tc-bg",
    agentId: "agent-bg",
    childSessionId: "sub_bg",
    description: "编写主HTML页面",
    agentName: "code-executor",
    subAgentPhase: "async_launched",
    backgroundTaskId: "agent-bg",
  });
}

/** 运行中的**同步**（前台）子 Agent */
function foregroundAgentTurns(): TurnRenderUnit[] {
  return turnsWithAgent({
    toolCallId: "tc-fg",
    agentId: "agent-fg",
    childSessionId: "sub_fg",
    description: "继续完善 HTML 页面",
    agentName: "general-purpose",
    subAgentPhase: "running",
  });
}

/** 已结束（completed）的同步子 Agent */
function endedAgentTurns(): TurnRenderUnit[] {
  return turnsWithAgent({
    toolCallId: "tc-done",
    agentId: "agent-done",
    childSessionId: "sub_done",
    description: "编写 HTML 草稿一",
    agentName: "general-purpose",
    subAgentPhase: "completed",
  });
}

/**
 * Popover 内容走 Portal，SSR markup 里没有面板体；
 * 名册展示断言直接渲染面板体（条目仍经 canonical 名册推导）。
 */
function renderPanelBody({
  turns,
  subagents,
  onOpenDirectory,
  onRetryRoster,
  onStopItem,
  initialViewMode,
}: {
  turns?: TurnRenderUnit[];
  subagents?: SubAgentProjection;
  onOpenDirectory?: () => void;
  onRetryRoster?: () => void;
  onStopItem?: () => void;
  initialViewMode?: "list" | "cluster";
}): string {
  const items = mergeSubAgentProjection(
    collectSubAgentRoster(turns, "s1"),
    subagents,
    "s1"
  );
  return renderToStaticMarkup(
    createElement(SubAgentsPanelBody, {
      items,
      countLabel: resolveSubAgentsCountLabel(items),
      now: Date.now(),
      degraded: subagents?.degraded,
      onRetryRoster,
      onOpenItem: () => {},
      onStopItem,
      initialViewMode,
      onOpenDirectory,
      onClose: () => {},
    })
  );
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
        hostSessionId: "s1",
        variant: "panel" as AgentsPanelVariant,
        onVariantChange: () => {},
      })
    );
    expect(html).toBe("");
  });

  it("mini 形态渲染胶囊：Bot 图标 + 「1 运行」", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        hostSessionId: "s1",
        turns: backgroundAgentTurns(),
        variant: "mini",
        onVariantChange: () => {},
      })
    );
    expect(html).toContain("sub-agents-pill");
    expect(html).toContain("1 运行");
    expect(html).not.toContain("sub-agents-panel");
  });

  it("panel 形态渲染面板：标题 + 运行中条目 + 已运行计时", () => {
    // 触发器侧：Radix 给 aria-haspopup / aria-expanded，内容走 Portal
    const triggerHtml = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        hostSessionId: "s1",
        turns: backgroundAgentTurns(),
        variant: "panel",
        onVariantChange: () => {},
      })
    );
    expect(triggerHtml).toContain('aria-haspopup="dialog"');
    expect(triggerHtml).toContain('aria-expanded="true"');
    const html = renderPanelBody({ turns: backgroundAgentTurns() });
    expect(html).toContain("智能体");
    expect(html).toContain("1 运行");
    expect(html).toContain("编写主HTML页面");
    // startedAt 落在 2026-01-01，elapsed 一定进「分秒」分支
    expect(html).toContain("已运行");
    expect(html).toMatch(/已运行 \d+ 分 \d+ 秒/);
    expect(html).toContain("sub-agent-row");
  });

  it("同步（前台）子 Agent 同样进面板 —— 不再只收 run_in_background", () => {
    const html = renderPanelBody({ turns: foregroundAgentTurns() });
    expect(html).toContain("1 运行");
    expect(html).toContain("继续完善 HTML 页面");
    expect(html).toContain("sub-agent-row");
  });

  it("已结束条目不再收进页脚，正文直接并列展示", () => {
    const html = renderPanelBody({
      turns: endedAgentTurns(),
      onOpenDirectory: () => {},
    });
    expect(html).not.toContain("sub-agents-ended-row");
    expect(html).not.toContain("已结束");
    expect(html).toContain("sub-agent-row");
    expect(html).toContain("1 个智能体");
  });

  it("头部会话树按钮始终可直接打开右侧目录", () => {
    const html = renderToStaticMarkup(
      createElement(SubAgentsPanel, {
        hostSessionId: "s1",
        turns: endedAgentTurns(),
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
        hostSessionId: "s1",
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
        hostSessionId: "s1",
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
    expect(html).toContain("sub-agents-tree-button");
    const bodyHtml = renderPanelBody({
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
    });
    expect(bodyHtml).toContain("后台扫描");
  });

  it("名册降级时显示提示与重试，不清空会话树按钮", () => {
    const html = renderPanelBody({
      turns: backgroundAgentTurns(),
      onOpenDirectory: () => {},
      onRetryRoster: () => {},
      subagents: {
        revision: 1,
        childSessionIds: ["sub_1"],
        running: [],
        endedTotal: 1,
        degraded: true,
      },
    });
    expect(html).toContain("sub-agents-roster-degraded");
    expect(html).toContain("重试");
  });

  it("面板里的智能体并列展示，完成态变绿且没有已结束分组", () => {
    const html = renderPanelBody({
      turns: endedAgentTurns(),
      onOpenDirectory: () => {},
    });
    expect(html.match(/sub-agent-row/g)).toHaveLength(1);
    expect(html).toContain("status-success-text");
    expect(html).not.toContain("sub-agents-ended-row");
  });

  it("不移植停止按钮（与 ZCode 的有意差异）", () => {
    const html = renderPanelBody({ turns: backgroundAgentTurns() });
    expect(html).not.toContain("停止");
  });
});

describe("sub agent row details", () => {
  it("formats tokens only when a real usage value exists", () => {
    expect(formatSubAgentTokens(undefined)).toBe("");
    expect(formatSubAgentTokens(0)).toBe("");
    expect(formatSubAgentTokens(850)).toBe("850 token");
    expect(formatSubAgentTokens(12_340)).toBe("12.3k token");
    expect(formatSubAgentTokens(250_000)).toBe("250k token");
  });

  it("takes the first summary line without markdown markers", () => {
    expect(subAgentSummaryFirstLine("## 已完成扫描\n第二行")).toBe("已完成扫描");
    expect(subAgentSummaryFirstLine("")).toBe("");
    expect(subAgentSummaryFirstLine(undefined)).toBe("");
  });

  it("count label surfaces waiting and failed instead of hiding them", () => {
    expect(
      resolveSubAgentsCountLabel([
        { state: "run", attention: "waiting" },
        { state: "fail" },
        { state: "run" },
        { state: "done" },
      ])
    ).toBe("1 待处理 · 1 失败 · 1 运行");
    expect(resolveSubAgentsCountLabel([{ state: "done" }])).toBe("1 个智能体");
  });

  it("row shows state, summary first line, tokens and a stop button", () => {
    const html = renderPanelBody({
      turns: turnsWithAgent({
        toolCallId: "tc-detail",
        agentId: "agent-detail",
        childSessionId: "sub_detail",
        childRequestId: "req-detail",
        description: "扫描仓库",
        agentName: "general-purpose",
        subAgentPhase: "running",
        summary: "已扫完 40 个文件\n继续中",
        totalTokens: 12_340,
      }),
      onStopItem: () => {},
    });

    expect(html).toContain("运行中 · 已扫完 40 个文件");
    expect(html).toContain("12.3k token");
    expect(html).toContain("停止子 Agent：扫描仓库");
  });
});

describe("agent cluster view", () => {
  it("totals only count real reported tokens", () => {
    expect(
      resolveClusterTotals([
        { state: "run", totalTokens: 1000 },
        { state: "run", attention: "waiting" },
        { state: "fail", totalTokens: 500 },
        { state: "done" },
      ])
    ).toEqual({ running: 1, waiting: 1, failed: 1, done: 1, totalTokens: 1500 });
  });

  it("cluster mode renders cards with summary, state and totals", () => {
    const html = renderPanelBody({
      turns: turnsWithAgent({
        toolCallId: "tc-cluster",
        agentId: "agent-cluster",
        childSessionId: "sub_cluster",
        description: "扫描仓库",
        agentName: "general-purpose",
        subAgentPhase: "running",
        summary: "已扫完 40 个文件",
        totalTokens: 12_340,
      }),
      initialViewMode: "cluster",
      onStopItem: () => {},
    });
    expect(html).toContain("sub-agents-cluster");
    expect(html).toContain("sub-agent-cluster-card");
    expect(html).toContain("主 Agent 派发 1 个");
    expect(html).toContain("合计 12.3k token");
    expect(html).toContain("已扫完 40 个文件");
    expect(html).toContain("切换为列表视图");
  });
});
