import { describe, expect, it } from "vitest";
import { runDisplayStatus, sessionDisplayLabel } from "./sessionStatus";

describe("runDisplayStatus", () => {
  it("shows server restart explicitly", () => {
    expect(runDisplayStatus("STOPPED", "SERVER_RESTART")).toBe("服务重启中断");
  });

  it("shows successful runs as completed regardless of model STOP", () => {
    expect(runDisplayStatus("SUCCESS", null)).toBe("已完成");
  });

  it("distinguishes timeout stages", () => {
    expect(runDisplayStatus("TIMEOUT", null, "BEFORE_FIRST_TOKEN")).toBe("模型未响应");
    expect(runDisplayStatus("TIMEOUT", null, "AFTER_FIRST_TOKEN")).toBe("回复中断");
  });

  it("keeps the legacy session label helper", () => {
    expect(sessionDisplayLabel("STOPPED", "SERVER_RESTART")).toBe("服务重启中断");
  });
});
