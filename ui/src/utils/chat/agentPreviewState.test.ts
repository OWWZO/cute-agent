import { describe, expect, it } from "vitest";

import { resolveAgentPreviewState } from "./agentPreviewState";

function state(overrides: Partial<Parameters<typeof resolveAgentPreviewState>[0]> = {}) {
  return resolveAgentPreviewState({
    enabled: true,
    childSessionId: "",
    status: "completed",
    hasTrace: false,
    traceLoading: false,
    rejectedDispatch: false,
    ...overrides,
  });
}

describe("resolveAgentPreviewState", () => {
  it("有身份有轨迹是 READY", () => {
    expect(state({ childSessionId: "sub_1", hasTrace: true })).toBe("READY");
  });

  it("运行中身份未到是 IDENTITY_PENDING", () => {
    expect(state({ status: "running" })).toBe("IDENTITY_PENDING");
  });

  it("终态且派发被拒绝是 NO_CHILD_SESSION", () => {
    expect(state({ rejectedDispatch: true })).toBe("NO_CHILD_SESSION");
  });

  it("终态应有子会话但缺身份是 IDENTITY_MISSING", () => {
    expect(state()).toBe("IDENTITY_MISSING");
  });

  it("有身份但没有轨迹是 NO_TRACE", () => {
    expect(state({ childSessionId: "sub_1" })).toBe("NO_TRACE");
  });
});
