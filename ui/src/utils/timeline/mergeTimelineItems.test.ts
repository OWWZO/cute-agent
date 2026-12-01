import { describe, expect, it } from "vitest";
import type { AgentTimelineItem } from "@/types/timeline";
import { mergeTimelineItems } from "./mergeTimelineItems";

function item(
  itemId: string,
  orderKey: number,
  overrides: Partial<AgentTimelineItem> = {}
): AgentTimelineItem {
  return {
    eventType: "item.completed",
    itemId,
    orderKey,
    seq: orderKey,
    kind: "TOOL_CALL",
    phase: "INTERMEDIATE",
    itemStatus: "COMPLETED",
    payload: {
      eventData: {
        messageId: itemId,
        messageType: "tool_call",
        resultMap: { result: itemId },
      } as unknown as MESSAGE.EventData,
    },
    ...overrides,
  };
}

describe("mergeTimelineItems", () => {
  it("保留账本历史并把实时新步骤追加在后面", () => {
    const merged = mergeTimelineItems(
      [item("tool:1", 1), item("tool:2", 2)],
      [item("tool:3", 3)]
    );

    expect(merged.map((entry) => entry.itemId)).toEqual([
      "tool:1",
      "tool:2",
      "tool:3",
    ]);
  });

  it("同一 itemId 的实时更新覆盖旧快照，不产生重复步骤", () => {
    const merged = mergeTimelineItems(
      [item("tool:1", 1, { itemStatus: "RUNNING" })],
      [item("tool:1", 1, {
        itemStatus: "COMPLETED",
        delta: "完成",
      })]
    );

    expect(merged).toHaveLength(1);
    expect(merged[0].itemStatus).toBe("COMPLETED");
    expect(merged[0].delta).toBe("完成");
  });

  it("重复合并同一份实时累计视图不会二次拼接正文", () => {
    const history = [item("llm:1", 1, {
      eventType: "item.delta",
      kind: "ASSISTANT_MESSAGE",
      itemStatus: "RUNNING",
      transient: false,
      delta: "完整正文",
    })];
    const live = [item("llm:1", 1, {
      eventType: "item.delta",
      kind: "ASSISTANT_MESSAGE",
      itemStatus: "RUNNING",
      transient: true,
      delta: "完整正文",
    })];

    const once = mergeTimelineItems(history, live);
    const twice = mergeTimelineItems(once, live);

    expect(once[0].delta).toBe("完整正文");
    expect(twice[0].delta).toBe("完整正文");
  });

  it("实时为空时不丢掉已经加载的历史", () => {
    const history = [item("tool:1", 1), item("tool:2", 2)];
    expect(mergeTimelineItems(history, [])).toEqual(history);
  });
});
