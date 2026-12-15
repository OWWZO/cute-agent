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

  it("异步启动卡保持运行态与后台 chip，且不暴露文件产物字段", () => {
    const task = {
      id: "agent-async",
      messageId: "agent-async",
      messageType: "tool_result",
      toolName: "Agent",
      toolCallId: "call-agent-async",
      childSessionId: "sub_agent-async",
      status: "success",
      isFinal: true,
      input: {
        description: "后台扫描",
        prompt: "scan repo",
        subagent_type: "Explore",
        run_in_background: true,
      },
      toolResult: JSON.stringify({
        status: "async_launched",
        isAsync: true,
        agentId: "agent-async",
        agentType: "Explore",
        description: "后台扫描",
        backgroundTaskId: "agent-async",
        totalTokens: 32,
      }),
    } as unknown as CHAT.Task;
    const model = toAgentToolCardModel(toToolCardModelFromTask(task));
    if (!model) throw new Error("expected agent card model");

    expect(model.presentation.view.status).toBe("running");
    expect(model.presentation.view.runInBackground).toBe(true);
    expect(model.presentation.view.backgroundTaskId).toBe("agent-async");
    expect(model.presentation.view.totalTokens).toBe(32);

    const html = renderToStaticMarkup(
      <SubAgentToolCall
        model={model}
        previewRef={toolPreviewRefFromModel(model)}
        chat={{ sessionId: "s1", requestId: "r1" } as CHAT.ChatItem}
      />
    );

    expect(html).toContain("is-running");
    expect(html).toContain("后台");
    expect(html).not.toContain("outputFile");
    expect(html).not.toContain("output_file");
  });
});
