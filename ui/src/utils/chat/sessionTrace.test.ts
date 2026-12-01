import { describe, expect, it } from "vitest";
import {
  countRenderableSessionTrace,
  hasRenderableSessionTrace,
} from "./sessionTrace";

function chatWithTasks(ids: string[]): CHAT.ChatItem {
  return {
    query: "任务",
    requestId: "req-1",
    sessionId: "session-1",
    tasks: [ids.map((id) => ({
      id,
      messageId: id,
      messageType: "tool_call",
      resultMap: {},
    }))],
    multiAgent: { tasks: [] },
    timeline: [],
  } as unknown as CHAT.ChatItem;
}

describe("countRenderableSessionTrace", () => {
  it("按任务身份统计，避免聊天和 multiAgent 重复计数", () => {
    const chat = chatWithTasks(["tool:1", "tool:2"]);
    chat.multiAgent.tasks = [[
      chat.tasks[0][0] as unknown as MESSAGE.Task,
    ]];

    expect(countRenderableSessionTrace(chat)).toBe(2);
  });

  it("空壳比有过程轨迹少，可用于阻止半截 canonical 覆盖", () => {
    const empty = chatWithTasks([]);
    const full = chatWithTasks(["tool:1", "tool:2", "tool:3"]);

    expect(hasRenderableSessionTrace(empty)).toBe(false);
    expect(hasRenderableSessionTrace(full)).toBe(true);
    expect(countRenderableSessionTrace(empty)).toBe(0);
    expect(countRenderableSessionTrace(full)).toBe(3);
  });

  it("父 Agent 卡下的子项也计入，父卡壳不能掩盖子轨迹丢失", () => {
    const chat = chatWithTasks([]);
    chat.tasks = [[{
      id: "agent-parent",
      messageId: "agent-parent",
      messageType: "tool_call",
      resultMap: {},
      children: [
        { id: "child-1", messageId: "child-1", messageType: "tool_call", resultMap: {} },
        { id: "child-2", messageId: "child-2", messageType: "tool_result", resultMap: {} },
        { id: "child-3", messageId: "child-3", messageType: "result", resultMap: {} },
      ],
    } as unknown as CHAT.Task]];

    expect(countRenderableSessionTrace(chat)).toBe(4);
  });
});
