import { describe, expect, it } from "vitest";

import { toPanelTaskModel } from "./panelTaskModel";

const buildTask = (overrides?: Record<string, unknown>): CHAT.Task =>
  ({
    taskId: "task-1",
    messageTime: "1710000000000",
    requestId: "req-1",
    messageId: "msg-1",
    id: "task-1",
    messageType: "tool_result",
    ...overrides,
  }) as unknown as CHAT.Task;

describe("toPanelTaskModel", () => {
  it("终态任务直接标记为已收口", () => {
    const model = toPanelTaskModel(
      buildTask({
        status: "success",
        isFinal: true,
      })
    );

    expect(model?.status).toBe("success");
    expect(model?.isSettled).toBe(true);
  });

  it("桌面控制直接给出 streamUrl / status，面板不用再读 resultMap", () => {
    const model = toPanelTaskModel(
      buildTask({
        messageType: "desktop_control",
        streamUrl: "https://example.com/stream",
        status: "pending",
      })
    );

    expect(model?.desktop).toEqual({
      streamUrl: "https://example.com/stream",
      status: "pending",
    });
  });

  it("知识引用列表摊平成面板搜索结果", () => {
    const model = toPanelTaskModel(
      buildTask({
        messageType: "knowledge",
        refList: [{ name: "文档", pageContent: "摘要", sourceUrl: "https://a" }],
      })
    );

    expect(model?.searchList).toEqual([
      { name: "文档", pageContent: "摘要", url: "https://a" },
    ]);
  });

  it("deep_search 的 extend 阶段先展示待检索子查询", () => {
    const model = toPanelTaskModel(
      buildTask({
        messageType: "deep_search",
        stage: { messageType: "extend" },
        searchResult: { query: ["杭州天气"] },
      })
    );

    expect(model?.deepSearchStage).toBe("extend");
    expect(model?.markdown).toContain("杭州天气");
  });
});
