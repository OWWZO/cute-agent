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
  it.each(["timeout", "timed_out", "cancelled", "canceled", "stopped"])(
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
});
