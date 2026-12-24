import { describe, expect, it } from "vitest";

import {
  ASSISTANT_RUNNING_PREVIEW,
  DEFAULT_MAX_PREVIEW_CHARS,
  TICK_ACTIVE_RATIO,
  TICK_FALLOFF_ROWS,
  TICK_RAIL_PAD_PX,
  TICK_REST_RATIO,
  TICK_ROW_HEIGHT_PX,
  buildNavigatorItems,
  buildPreviewText,
  resolvePointerRow,
  resolveTickScale,
  resolveTurnJumpMode,
} from "./conversationNavigator";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import type { ConversationRow } from "@/conversation/protocol/rows";

function row(overrides: Partial<ConversationRow>): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row-1",
    entityId: "row-1",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "run-1",
    kind: "userInput",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-17T09:00:00Z",
    updatedAt: "2026-12-17T09:00:00Z",
    payload: {},
    ...overrides,
  } as ConversationRow;
}

function createTurn(
  options: {
    turnId?: string;
    query?: string;
    response?: string;
    loading?: boolean;
  } = {}
): TurnRenderUnit {
  const turnId = options.turnId ?? "run-1";
  const status = options.loading ? "RUNNING" : "COMPLETED";
  const finalRowId = `${turnId}:final`;
  const header = row({
    rowId: `${turnId}:header`,
    entityId: `${turnId}:header`,
    turnId,
    kind: "turnHeader",
    status,
    orderKey: 0,
    payload: {
      state: status,
      status,
      closed: !options.loading,
      conclusionRowId: options.response ? finalRowId : null,
    },
  });
  const userInput = row({
    rowId: `${turnId}:user`,
    entityId: `${turnId}:user`,
    turnId,
    orderKey: 1,
    payload: { text: options.query ?? "" },
  });
  const rows = [header, userInput];
  if (options.response) {
    rows.push(
      row({
        rowId: finalRowId,
        entityId: finalRowId,
        turnId,
        kind: "assistantText",
        status: "COMPLETED",
        orderKey: 2,
        payload: { text: options.response, phase: "final" },
      })
    );
  }
  return {
    key: turnId,
    turnId,
    runId: turnId,
    header,
    userInput,
    rows,
    runStatus: status,
    status,
    outcome: options.loading ? "running" : "success",
  };
}

describe("buildPreviewText", () => {
  it("最多两段", () => {
    const text = "第一段\n\n第二段\n\n第三段";
    expect(buildPreviewText([text], { fallback: "空" })).toBe("第一段\n第二段");
  });

  it("超过 220 字符用 ... 截断", () => {
    const long = "a".repeat(300);
    const result = buildPreviewText([long], { fallback: "空" });
    expect(result.length).toBe(DEFAULT_MAX_PREVIEW_CHARS);
    expect(result.endsWith("...")).toBe(true);
  });

  it("空内容走 fallback", () => {
    expect(buildPreviewText(["", "   "], { fallback: "兜底" })).toBe("兜底");
  });

  it("段落内换行压成空格", () => {
    expect(buildPreviewText(["第一行\n第二行"], { fallback: "空" })).toBe(
      "第一行 第二行"
    );
  });
});

describe("buildNavigatorItems", () => {
  it("跳过没有用户 query 的轮次", () => {
    const items = buildNavigatorItems([
      createTurn({ turnId: "a", query: "你好" }),
      createTurn({ turnId: "b", query: "   " }),
      createTurn({ turnId: "c", query: "再见" }),
    ]);
    expect(items.map((item) => item.requestId)).toEqual(["a", "c"]);
  });

  it("剥掉用户正文里的上下文尾块", () => {
    const query = [
      "帮我看看这段代码",
      "",
      "# Code comments:",
      "",
      "## Comment 1",
      "File: src/components/A.tsx",
      "Side: R",
      "Lines: 12-15",
      "Selected text:",
      "```",
      "const total = items.reduce(...)",
      "```",
      "Comment:",
      "这里没处理空数组",
    ].join("\n");
    const items = buildNavigatorItems([createTurn({ query })]);
    expect(items[0].userPreview).toBe("帮我看看这段代码");
  });

  it("助手回复三态：有正文 / 运行中 / 无正文", () => {
    const items = buildNavigatorItems([
      createTurn({ turnId: "a", query: "问题 A", response: "已经改好了" }),
      createTurn({ turnId: "b", query: "问题 B", loading: true }),
      createTurn({ turnId: "c", query: "问题 C" }),
    ]);
    expect(items[0].assistantPreview).toBe("已经改好了");
    expect(items[1].assistantPreview).toBe(ASSISTANT_RUNNING_PREVIEW);
    expect(items[2].assistantPreview).toBe("");
  });

  it("无 turnId 时用下标兜底 key", () => {
    const items = buildNavigatorItems([
      { ...createTurn({ query: "问题" }), turnId: "", runId: "" },
    ]);
    expect(items[0].key).toBe("turn-0");
  });

  it("超长回复只输出 220 字以内的预览", () => {
    const response = `${"很长的正文".repeat(2000)}\n\n第二段`;
    const items = buildNavigatorItems([
      createTurn({ query: "问题", response }),
    ]);

    expect(items[0].assistantPreview.length).toBeLessThanOrEqual(
      DEFAULT_MAX_PREVIEW_CHARS
    );
    expect(items[0].assistantPreview.endsWith("...")).toBe(true);
    expect(items[0].assistantPreview.startsWith("很长的正文")).toBe(true);
  });
});

describe("resolveTickScale", () => {
  it("指针正对刻度：满长 1", () => {
    expect(resolveTickScale(3, 3, undefined)).toBe(1);
  });

  it("按余弦在小数行距上连续衰减", () => {
    expect(resolveTickScale(4, 3, undefined)).toBeCloseTo(0.8333, 4);
    expect(resolveTickScale(3, 1.5, undefined)).toBeCloseTo(0.6667, 4);
    expect(resolveTickScale(6, 3, undefined)).toBeCloseTo(TICK_REST_RATIO, 6);
  });

  it("超过衰减半径恒为静息值", () => {
    expect(resolveTickScale(9, 3, undefined)).toBeCloseTo(TICK_REST_RATIO, 6);
    expect(resolveTickScale(0, 100, undefined)).toBeCloseTo(TICK_REST_RATIO, 6);
    expect(TICK_FALLOFF_ROWS).toBe(3);
  });

  it("无指针时全部静息", () => {
    expect(resolveTickScale(0, undefined, undefined)).toBeCloseTo(
      TICK_REST_RATIO,
      6
    );
  });

  it("当前轮不低于 2/3，且不被更近的指针压下去", () => {
    expect(resolveTickScale(5, 9, 5)).toBeCloseTo(TICK_ACTIVE_RATIO, 6);
    expect(resolveTickScale(5, 5, 5)).toBe(1);
  });
});

describe("resolvePointerRow", () => {
  it("行中心对应整数行号", () => {
    const rowHeight = TICK_ROW_HEIGHT_PX;
    const railTop = 100;
    const clientY = railTop + TICK_RAIL_PAD_PX + rowHeight / 2;
    expect(resolvePointerRow(clientY, railTop, 0, rowHeight)).toBe(0);
    const second = railTop + TICK_RAIL_PAD_PX + rowHeight * 1.5;
    expect(resolvePointerRow(second, railTop, 0, rowHeight)).toBe(1);
  });

  it("行边界得到 .5", () => {
    const rowHeight = TICK_ROW_HEIGHT_PX;
    const clientY = 100 + TICK_RAIL_PAD_PX + rowHeight;
    expect(resolvePointerRow(clientY, 100, 0, rowHeight)).toBe(0.5);
  });

  it("scrollTop 参与内容坐标换算", () => {
    const rowHeight = TICK_ROW_HEIGHT_PX;
    const clientY = 100 + TICK_RAIL_PAD_PX + rowHeight * 1.5;
    const atTop = resolvePointerRow(clientY, 100, 0, rowHeight);
    const scrolled = resolvePointerRow(clientY, 100, rowHeight, rowHeight);
    expect(scrolled - atTop).toBe(1);
  });
});

describe("resolveTurnJumpMode（动效批6）", () => {
  it("1.5 屏内 smooth，超过瞬移淡入，reduced 一律瞬移", () => {
    expect(resolveTurnJumpMode({ distancePx: 900, viewportHeightPx: 800, reduceMotion: false })).toBe("smooth");
    expect(resolveTurnJumpMode({ distancePx: 1200, viewportHeightPx: 800, reduceMotion: false })).toBe("smooth");
    expect(resolveTurnJumpMode({ distancePx: -5000, viewportHeightPx: 800, reduceMotion: false })).toBe("instant-fade");
    expect(resolveTurnJumpMode({ distancePx: 100, viewportHeightPx: 800, reduceMotion: true })).toBe("instant-fade");
  });
});
