import { describe, expect, it } from "vitest";
import {
  formatToolStreamChip,
  resolveToolStreamPreview,
} from "./toolStreamPreview";

describe("toolStreamPreview", () => {
  it("streams write content from incomplete JSON", () => {
    const raw =
      '{"path":"demo.py","content":"print(1)\\nprint(2)\\nfor i in range(3):\\n    print(i';
    const preview = resolveToolStreamPreview("write", raw);
    expect(preview.header).toBe("demo.py");
    expect(preview.hasStructuredBody).toBe(true);
    expect(preview.body).toContain("print(1)");
    expect(preview.body).toContain("for i in range(3)");
  });

  it("streams edit new_string body", () => {
    const raw = '{"path":"a.ts","old_string":"x","new_string":"const a = 1;\\nconst b = 2';
    const preview = resolveToolStreamPreview("edit", raw);
    expect(preview.header).toBe("a.ts");
    expect(preview.body).toContain("const a = 1");
  });

  it("streams bash/code body", () => {
    const bash = resolveToolStreamPreview(
      "bash",
      '{"command":"npm run build -- --watch'
    );
    expect(bash.body).toContain("npm run build");

    const code = resolveToolStreamPreview(
      "code_execute",
      '{"code":"def f():\\n    return 1'
    );
    expect(code.body).toContain("def f()");
  });

  it("falls back to raw JSON when body field not started", () => {
    const preview = resolveToolStreamPreview("write", '{"path":"only.ts"');
    expect(preview.header).toBe("only.ts");
    expect(preview.hasStructuredBody).toBe(false);
    expect(preview.body).toContain('"path"');
  });

  it("stream chip 只报状态不报字数（chars 去意义化）", () => {
    expect(formatToolStreamChip("", "")).toBe("生成参数…");
    expect(formatToolStreamChip("a".repeat(120), "")).toBe("参数生成中…");
    expect(formatToolStreamChip("a".repeat(2048), "")).toBe("参数生成中…");
  });
});
