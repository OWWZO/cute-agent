import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import {
  toAgentToolCardModel,
  toToolCardModelFromTask,
} from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";
import { SubAgentToolCall } from "./SubAgentToolCall";

describe("SubAgentToolCall stable identity", () => {
  it("暴露稳定的派发卡测试标识和子会话身份", () => {
    const task = {
      id: "agent-1",
      messageId: "agent-1",
      messageType: "tool_call",
      toolName: "Agent",
      toolCallId: "call-agent-1",
      childSessionId: "sub_agent-1",
      status: "running",
      input: { prompt: "research", subagent_type: "Explore" },
    } as unknown as CHAT.Task;
    const model = toAgentToolCardModel(toToolCardModelFromTask(task));
    if (!model) throw new Error("expected agent card model");
    const html = renderToStaticMarkup(
      <SubAgentToolCall
        model={model}
        previewRef={toolPreviewRefFromModel(model)}
        chat={{ sessionId: "s1", requestId: "r1" } as CHAT.ChatItem}
      />
    );

    expect(html).toContain('data-testid="agent-dispatch-card"');
    expect(html).toContain('data-agent-tool-call-id="call-agent-1"');
    expect(html).toContain('data-agent-child-session-id="sub_agent-1"');
  });
});
