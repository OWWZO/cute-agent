import { describe, expect, it } from "vitest";
import { formatCompletedToolArguments } from "./ToolArgStreamPreview";

describe("formatCompletedToolArguments", () => {
  it("formats complete JSON for the final argument view", () => {
    expect(formatCompletedToolArguments('{"path":"a.ts","line":2}')).toBe(
      '{\n  "path": "a.ts",\n  "line": 2\n}'
    );
  });

  it("keeps partial or truncated JSON unchanged", () => {
    expect(formatCompletedToolArguments('{"path":"a.ts"')).toBe('{"path":"a.ts"');
    expect(formatCompletedToolArguments("raw prefix...")).toBe("raw prefix...");
  });
});
