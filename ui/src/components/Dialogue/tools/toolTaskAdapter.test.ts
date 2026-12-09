import { describe, expect, it } from "vitest";
import { resolveTaskToolStatus, resolveToolKey } from "./toolTaskAdapter";

function tool(partial: Partial<CHAT.Task>): CHAT.Task {
  return {
    messageType: "tool_call",
    resultMap: {},
    ...partial,
  } as CHAT.Task;
}

describe("resolveToolKey", () => {
  it("子工具共享父 taskId 时仍按各自 toolCallId 隔离展开状态", () => {
    const first = tool({
      taskId: "parent-agent",
      id: "child-1",
      resultMap: { toolCallId: "call-1" },
    });
    const second = tool({
      taskId: "parent-agent",
      id: "child-2",
      resultMap: { toolCallId: "call-2" },
    });

    expect(resolveToolKey(first)).toBe("call-1");
    expect(resolveToolKey(second)).toBe("call-2");
  });
});

describe("resolveTaskToolStatus", () => {
  it.each(["timeout", "timed_out", "lost"])(
    "%s 是失败终态，不能显示成成功",
    (status) => {
      expect(
        resolveTaskToolStatus(
          tool({
            finish: true,
            isFinal: true,
            resultMap: { status, isFinal: true },
          })
        )
      ).toBe("error");
    }
  );

  it.each(["cancelled", "canceled", "stopped", "aborted", "suspended"])(
    "%s 是停止终态，必须显示成已停止而不是执行失败",
    (status) => {
      expect(
        resolveTaskToolStatus(
          tool({
            finish: true,
            isFinal: true,
            resultMap: {
              status,
              errorMsg: "父 run 已取消，连带停止",
              isFinal: true,
            },
          })
        )
      ).toBe("suspended");
    }
  );

  it("普通成功仍然是 ok", () => {
    expect(
      resolveTaskToolStatus(
        tool({
          finish: true,
          isFinal: true,
          resultMap: { status: "success", isFinal: true },
        })
      )
    ).toBe("ok");
  });

  it("外层已终态、内层残留 running 时仍按完成渲染", () => {
    expect(
      resolveTaskToolStatus(
        tool({
          resultMap: {
            status: "success",
            isFinal: true,
            resultMap: { status: "running" },
          },
        })
      )
    ).toBe("ok");
  });

  it("completed 也是终态，不再保留运行态扫光", () => {
    expect(
      resolveTaskToolStatus(
        tool({
          resultMap: { status: "completed" },
        })
      )
    ).toBe("ok");
  });

  it("subagent_end 后迟到的 running 不能把完成卡改回运行态", () => {
    expect(
      resolveTaskToolStatus(
        tool({
          messageType: "tool_result",
          resultMap: {
            toolName: "Agent",
            toolCallId: "agent-completed",
            status: "running",
            subAgentPhase: "completed",
            isFinal: true,
          },
          toolResult: {
            toolName: "Agent",
            toolResult: "status=running\nagentType=Explore\n",
          },
        })
      )
    ).toBe("ok");
  });

  it("后台派发回执仍是 running 时不能因工具 isFinal 提前收口", () => {
    expect(
      resolveTaskToolStatus(
        tool({
          messageType: "tool_result",
          resultMap: {
            toolName: "Agent",
            toolCallId: "agent-background",
            status: "success",
            isFinal: true,
            input: {
              run_in_background: true,
              description: "后台任务",
              prompt: "继续执行",
            },
          },
          toolResult: {
            toolName: "Agent",
            toolResult: "status=running\nagentType=Explore\n",
          },
        })
      )
    ).toBe("running");
  });
});
