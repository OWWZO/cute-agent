import { describe, expect, it } from "vitest";
import {
  ackStatusOf,
  isHitlNoopAck,
  isSettledAckStatus,
} from "./agentIngressProtocol";

describe("agentIngressProtocol ack status", () => {
  it("优先取服务端统一 status", () => {
    expect(ackStatusOf({ status: "duplicate", accepted: true })).toBe("duplicate");
    expect(ackStatusOf({ status: "stale", accepted: false })).toBe("stale");
    expect(ackStatusOf({ status: "noop", accepted: true })).toBe("noop");
  });

  it("旧服务端不下发 status 时按 duplicate/mode/accepted 兜底", () => {
    expect(ackStatusOf({ duplicate: true, accepted: true })).toBe("duplicate");
    expect(ackStatusOf({ mode: "inject_failed", accepted: false })).toBe("failed");
    expect(ackStatusOf({ mode: "queued", accepted: true })).toBe("accepted");
    expect(ackStatusOf({ accepted: false })).toBe("rejected");
    expect(ackStatusOf(null)).toBeNull();
    expect(ackStatusOf({})).toBeNull();
  });

  it("duplicate/noop/stale 已终局，乐观命令回收不重试", () => {
    expect(isSettledAckStatus("accepted")).toBe(true);
    expect(isSettledAckStatus("duplicate")).toBe(true);
    expect(isSettledAckStatus("noop")).toBe(true);
    expect(isSettledAckStatus("stale")).toBe(true);
    expect(isSettledAckStatus("rejected")).toBe(false);
    expect(isSettledAckStatus("failed")).toBe(false);
    expect(isSettledAckStatus(null)).toBe(false);
  });

  it("HITL noop 识别先到先得的晚到回包", () => {
    expect(isHitlNoopAck({ ackStatus: "noop" })).toBe(true);
    expect(isHitlNoopAck({ ackStatus: "accepted" })).toBe(false);
    expect(isHitlNoopAck({})).toBe(false);
    expect(isHitlNoopAck(null)).toBe(false);
  });
});
