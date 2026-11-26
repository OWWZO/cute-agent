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
  resolveActiveItemIndex,
  resolveCurrentTurnIndex,
  resolveMarkWindow,
  resolvePointerRow,
  resolveTickCenter,
  resolveTickScale,
  toContainerY,
  type VirtualRowPosition,
} from "./conversationNavigator";

function createChat(overrides: Partial<CHAT.ChatItem> = {}): CHAT.ChatItem {
  return {
    sessionId: "session-1",
    requestId: "run-1",
    query: "问题",
    files: [],
    forceStop: false,
    multiAgent: { tasks: [] },
    loading: false,
    tasks: [],
    ...overrides,
  } as CHAT.ChatItem;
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
      createChat({ requestId: "a", query: "你好" }),
      createChat({ requestId: "b", query: "   " }),
      createChat({ requestId: "c", query: "再见" }),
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
    const items = buildNavigatorItems([createChat({ query })]);
    expect(items[0].userPreview).toBe("帮我看看这段代码");
  });

  it("助手回复三态：有正文 / 运行中 / 无正文", () => {
    const items = buildNavigatorItems([
      createChat({ requestId: "a", response: "已经改好了" }),
      createChat({ requestId: "b", loading: true }),
      createChat({ requestId: "c" }),
    ]);
    expect(items[0].assistantPreview).toBe("已经改好了");
    expect(items[1].assistantPreview).toBe(ASSISTANT_RUNNING_PREVIEW);
    expect(items[1].isRunning).toBe(true);
    expect(items[2].assistantPreview).toBe("");
  });

  it("无 requestId 时用下标兜底 key", () => {
    const items = buildNavigatorItems([createChat({ requestId: "" })]);
    expect(items[0].key).toBe("turn-0");
  });

  it("超长回复只输出 220 字以内的预览", () => {
    const response = `${"很长的正文".repeat(2000)}\n\n第二段`;
    const items = buildNavigatorItems([createChat({ response })]);

    expect(items[0].assistantPreview.length).toBeLessThanOrEqual(
      DEFAULT_MAX_PREVIEW_CHARS
    );
    expect(items[0].assistantPreview.endsWith("...")).toBe(true);
    expect(items[0].assistantPreview.startsWith("很长的正文")).toBe(true);
  });
});

describe("resolveMarkWindow", () => {
  it("短会话全部渲染", () => {
    expect(resolveMarkWindow(10, 3)).toEqual({ start: 0, end: 10 });
  });

  it("长会话围绕焦点开窗且不越界", () => {
    expect(resolveMarkWindow(500, 250)).toEqual({ start: 190, end: 310 });
    expect(resolveMarkWindow(500, 0)).toEqual({ start: 0, end: 120 });
    expect(resolveMarkWindow(500, 499)).toEqual({ start: 380, end: 500 });
  });
});

describe("resolveTickScale", () => {
  it("指针正对刻度：满长 1", () => {
    expect(resolveTickScale(3, 3, undefined)).toBe(1);
  });

  it("按余弦在小数行距上连续衰减", () => {
    // d = 1   → (1 + cos(π/3)) / 2 = 0.75 → 1/3 + 2/3 * 0.75 = 0.8333
    expect(resolveTickScale(4, 3, undefined)).toBeCloseTo(0.8333, 4);
    // d = 1.5 → (1 + cos(π/2)) / 2 = 0.5  → 1/3 + 2/3 * 0.5  = 0.6667
    expect(resolveTickScale(3, 1.5, undefined)).toBeCloseTo(0.6667, 4);
    // d = 3   → (1 + cos(π)) / 2 = 0     → 静息 1/3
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
    // 第 0 行中心 = pad + rowHeight / 2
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
    // 轨道向下滚一行，同一屏幕位置指向的刻度就后移一行。
    const scrolled = resolvePointerRow(clientY, 100, rowHeight, rowHeight);
    expect(scrolled - atTop).toBe(1);
  });
});

describe("resolveTickCenter", () => {
  it("首行中心含内边距", () => {
    expect(resolveTickCenter(0, TICK_ROW_HEIGHT_PX)).toBe(
      TICK_RAIL_PAD_PX + TICK_ROW_HEIGHT_PX / 2
    );
  });

  it("逐行等差", () => {
    const first = resolveTickCenter(2, 24);
    const second = resolveTickCenter(3, 24);
    expect(second - first).toBe(24);
  });
});

describe("toContainerY", () => {
  it("扣掉 scrollTop，是唯一的内容→容器换算", () => {
    expect(toContainerY(100, 30)).toBe(70);
    expect(toContainerY(20, 0)).toBe(20);
  });
});

describe("resolveActiveItemIndex", () => {
  it("取离顶部最近的锚点", () => {
    expect(resolveActiveItemIndex([120, 30, -10, 400])).toBe(2);
  });

  it("空数组返回 undefined", () => {
    expect(resolveActiveItemIndex([])).toBeUndefined();
  });

  it("忽略非有限值", () => {
    expect(resolveActiveItemIndex([Number.NaN, 50])).toBe(1);
  });
});

describe("resolveCurrentTurnIndex", () => {
  // 阅读线 = 视口顶 + 视口高 × 30%
  const rows: VirtualRowPosition[] = [
    { index: 3, start: 0, size: 100 },
    { index: 4, start: 100, size: 100 },
    { index: 5, start: 200, size: 100 },
    { index: 6, start: 300, size: 100 },
  ];

  it("取最后一个顶部越过阅读线的轮次", () => {
    // 视口 500，30% = 150 → 越过 150 的行是 start=100（index 4）
    expect(resolveCurrentTurnIndex(rows, 0, 500, 1000, 10)).toBe(4);
  });

  it("滚动后按偏移同步前移", () => {
    // 偏移 200，阅读线 = 200 + 150 = 350 → index 6
    expect(resolveCurrentTurnIndex(rows, 200, 500, 1000, 10)).toBe(6);
  });

  it("滚到底直接取最后一轮", () => {
    expect(resolveCurrentTurnIndex(rows, 500, 500, 1000, 10)).toBe(9);
  });

  it("阅读线在第一可见行之前时回退到前一行", () => {
    const laterRows: VirtualRowPosition[] = [{ index: 7, start: 600, size: 100 }];
    expect(resolveCurrentTurnIndex(laterRows, 0, 100, 1000, 10)).toBe(6);
  });

  it("边界：空会话 / 空行", () => {
    expect(resolveCurrentTurnIndex(rows, 0, 500, 1000, 0)).toBeUndefined();
    expect(resolveCurrentTurnIndex([], 0, 500, 1000, 4)).toBeUndefined();
  });
});

