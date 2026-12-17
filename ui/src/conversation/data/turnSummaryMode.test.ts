import { afterEach, describe, expect, it, vi } from "vitest";

import { isTurnSummaryFirst } from "./turnSummaryMode";

describe("turn summary mode", () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it("defaults on and can be turned off explicitly", () => {
    expect(isTurnSummaryFirst()).toBe(true);
    vi.stubEnv("VITE_TURN_SUMMARY_FIRST", "0");
    expect(isTurnSummaryFirst()).toBe(false);
    vi.stubEnv("VITE_TURN_SUMMARY_FIRST", "1");
    expect(isTurnSummaryFirst()).toBe(true);
  });
});
