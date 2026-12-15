import { describe, expect, it } from "vitest";
import {
  isAmbiguousSubmitStatus,
  isAgentGuidanceMode,
  isAgentHeldMode,
  shouldRetryInjectFailed,
  shouldRetryUnconfirmedSubmit,
} from "./agentIngressResult";

describe("agent ingress result", () => {
  it("guidance ACK 只表示已受理，不意味着占位可被删除", () => {
    const mode = "queued" as const;

    expect(isAgentGuidanceMode(mode)).toBe(true);
  });

  it("只把 injected/queued 当作已有 run 的指导", () => {
    expect(isAgentGuidanceMode("injected")).toBe(true);
    expect(isAgentGuidanceMode("queued")).toBe(true);
    expect(isAgentGuidanceMode("new_run")).toBe(false);
    expect(isAgentGuidanceMode("held")).toBe(false);
    expect(isAgentGuidanceMode(undefined)).toBe(false);
  });

  it("inject_failed 只允许复用 requestId 自动重试一次", () => {
    expect(
      shouldRetryInjectFailed({
        status: 503,
        mode: "inject_failed",
        retryable: true,
        retryCount: 0,
      })
    ).toBe(true);
    expect(
      shouldRetryInjectFailed({
        status: 503,
        mode: "inject_failed",
        retryable: true,
        retryCount: 1,
      })
    ).toBe(false);
  });

  it("held 不会被当作普通成功", () => {
    expect(isAgentHeldMode("held")).toBe(true);
    expect(isAgentHeldMode("queued")).toBe(false);
  });

  it("ACK 丢失（网络错误 / 5xx）允许复用 requestId 有界重发", () => {
    expect(shouldRetryUnconfirmedSubmit({ status: undefined, retryCount: 0 })).toBe(true);
    expect(shouldRetryUnconfirmedSubmit({ status: 500, retryCount: 0 })).toBe(true);
    expect(shouldRetryUnconfirmedSubmit({ status: 502, retryCount: 1 })).toBe(true);
    expect(shouldRetryUnconfirmedSubmit({ status: 500, retryCount: 2 })).toBe(false);
  });

  it("明确失败（4xx）与 inject_failed 不走通用重发", () => {
    expect(shouldRetryUnconfirmedSubmit({ status: 400, retryCount: 0 })).toBe(false);
    expect(shouldRetryUnconfirmedSubmit({ status: 409, retryCount: 0 })).toBe(false);
    expect(
      shouldRetryUnconfirmedSubmit({
        status: 503,
        mode: "inject_failed",
        retryCount: 0,
      })
    ).toBe(false);
  });

  it("只有「没有状态码 / 5xx」才算 ACK 结果未知", () => {
    expect(isAmbiguousSubmitStatus(undefined)).toBe(true);
    expect(isAmbiguousSubmitStatus(503)).toBe(true);
    expect(isAmbiguousSubmitStatus(409)).toBe(false);
    expect(isAmbiguousSubmitStatus(400)).toBe(false);
  });
});
