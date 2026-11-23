import { describe, expect, it } from "vitest";

import { formatDurationCompact } from "./formatDuration";

describe("formatDurationCompact", () => {
  it("半小时以内保留毫秒与一位小数", () => {
    expect(formatDurationCompact(0)).toBe("0ms");
    expect(formatDurationCompact(99)).toBe("99ms");
    expect(formatDurationCompact(999)).toBe("999ms");
    expect(formatDurationCompact(1000)).toBe("1s");
    expect(formatDurationCompact(1500)).toBe("1.5s");
    expect(formatDurationCompact(9999)).toBe("10s");
  });

  it("10 秒以上取整，跨分钟用 m/s", () => {
    expect(formatDurationCompact(15_400)).toBe("15s");
    expect(formatDurationCompact(59_999)).toBe("1m 0s");
    expect(formatDurationCompact(60_000)).toBe("1m 0s");
    expect(formatDurationCompact(65_000)).toBe("1m 5s");
    expect(formatDurationCompact(3_600_000)).toBe("60m 0s");
  });

  it("非法输入返回空串", () => {
    expect(formatDurationCompact(undefined)).toBe("");
    expect(formatDurationCompact(null)).toBe("");
    expect(formatDurationCompact(Number.NaN)).toBe("");
    expect(formatDurationCompact(Number.POSITIVE_INFINITY)).toBe("");
    expect(formatDurationCompact(-1)).toBe("");
  });
});
