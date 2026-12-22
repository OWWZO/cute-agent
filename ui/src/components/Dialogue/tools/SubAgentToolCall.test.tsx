import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { toAgentToolCardModel, toToolCardModel } from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";
import { SubAgentToolCall } from "./SubAgentToolCall";

function subagentRow(payload: Record<string, unknown>) {
  return {
    protocolVersion: "1.0",
    rowId: "row-agent",
    entityId: "row-agent",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "subagent",
    status: "RUNNING",
    orderKey: 1,
    createdAt: "2026-12-17T09:00:00Z",
    updatedAt: "2026-12-17T09:00:00Z",
    payload,
  } as unknown as Parameters<typeof toToolCardModel>[0];
}

describe("SubAgentToolCall stable identity", () => {
  it("暴露稳定的派发卡测试标识和子会话身份", () => {
    const model = toAgentToolCardModel(
      toToolCardModel(
        subagentRow({
          toolCallId: "call-agent-1",
          agentId: "agent-1",
          childSessionId: "sub_agent-1",
          description: "research",
          agentName: "Explore",
          subAgentPhase: "running",
        })
      )
    );
    if (!model) throw new Error("expected agent card model");
    const html = renderToStaticMarkup(
      <SubAgentToolCall
        model={model}
        previewRef={toolPreviewRefFromModel(model)}
      />
    );

    expect(html).toContain('data-testid="agent-dispatch-card"');
    expect(html).toContain('data-agent-tool-call-id="call-agent-1"');
    expect(html).toContain('data-agent-child-session-id="sub_agent-1"');
  });

  it("异步启动卡保持运行态与后台 chip，且不暴露文件产物字段", () => {
    const model = toAgentToolCardModel(
      toToolCardModel(
        subagentRow({
          toolCallId: "call-agent-async",
          agentId: "agent-async",
          childSessionId: "sub_agent-async",
          description: "后台扫描",
          agentName: "Explore",
          subAgentPhase: "async_launched",
          backgroundTaskId: "agent-async",
          totalTokens: 32,
        })
      )
    );
    if (!model) throw new Error("expected agent card model");

    expect(model.presentation.view.status).toBe("running");
    expect(model.presentation.view.runInBackground).toBe(true);
    expect(model.presentation.view.backgroundTaskId).toBe("agent-async");
    expect(model.presentation.view.totalTokens).toBe(32);

    const html = renderToStaticMarkup(
      <SubAgentToolCall
        model={model}
        previewRef={toolPreviewRefFromModel(model)}
      />
    );

    expect(html).toContain("is-running");
    expect(html).toContain("后台");
    expect(html).not.toContain("outputFile");
    expect(html).not.toContain("output_file");
  });

  it("并行同名子 Agent 靠任务摘要+角度+短 ID 区分，不再三行相同", () => {
    const render = (agentId: string, angle: string) => {
      const model = toAgentToolCardModel(
        toToolCardModel(
          subagentRow({
            toolCallId: `call-${agentId}`,
            agentId,
            description: "审查前端",
            agentName: "Explore",
            subAgentPhase: "running",
            subAgentLiveText: "Calling bash…",
            input: { prompt: `角度：${angle}，审查前端细节` },
          })
        )
      );
      if (!model) throw new Error("expected agent card model");
      return renderToStaticMarkup(
        <SubAgentToolCall
          model={model}
          previewRef={toolPreviewRefFromModel(model)}
        />
      );
    };
    const a = render("agent-aaaa1111", "性能");
    const b = render("agent-bbbb2222", "无障碍");
    // 主文是任务摘要+角度，进度退次级；短 ID 不同
    expect(a).toContain("【性能】审查前端");
    expect(b).toContain("【无障碍】审查前端");
    expect(a).toContain("#1111");
    expect(b).toContain("#2222");
    expect(a).toContain("Calling bash…");
  });
});
