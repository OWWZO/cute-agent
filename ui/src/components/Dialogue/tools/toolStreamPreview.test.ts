import { describe, expect, it } from "vitest";
import {
  clampToolStreamChipMetric,
  countToolStreamBodyLines,
  formatToolStreamChipMetric,
  resolveToolStreamBody,
  resolveToolStreamChipMetric,
  resolveToolStreamPreview,
  resolveToolStreamTailWindow,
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

  it("chip 按解码正文数行：多行报行数，末尾换行不虚报", () => {
    const body = Array.from({ length: 128 }, (_, i) => `line ${i + 1}`).join("\n");
    expect(countToolStreamBodyLines(body)).toBe(128);
    expect(countToolStreamBodyLines(`${body}\n`)).toBe(128);
    expect(countToolStreamBodyLines("a\r\nb")).toBe(2);
    expect(resolveToolStreamChipMetric("write", "{}", body)).toEqual({
      kind: "lines",
      value: 128,
    });
    expect(
      formatToolStreamChipMetric({ kind: "lines", value: 128 })
    ).toBe("已生成 128 行");
  });

  it("chip 回退：正文型工具首行也报行，单行命令报字，无正文按参数长报字", () => {
    expect(resolveToolStreamChipMetric("write", "{}", "const a = 1;")).toEqual({
      kind: "lines",
      value: 1,
    });
    expect(resolveToolStreamChipMetric("bash", "{}", "npm run build")).toEqual({
      kind: "chars",
      value: 13,
    });
    expect(
      resolveToolStreamChipMetric("write", '{"path":"only.ts"', "")
    ).toEqual({ kind: "chars", value: 17 });
    expect(resolveToolStreamChipMetric("write", "", "")).toEqual({
      kind: "pending",
      value: 0,
    });
    expect(formatToolStreamChipMetric({ kind: "pending", value: 0 })).toBe(
      "生成参数…"
    );
  });
  it("chip 后端计数：窗口正文冻结时行数仍长到 2000", () => {
    // 头+尾窗口解出的正文只有头尾两段，行数远小于真实值；
    // 后端 inputLineCount 是未截断口径，必须压过窗口行数。
    const windowBody = "same line\n...[truncated]same line";
    expect(
      resolveToolStreamChipMetric("workspace_write", "x".repeat(4096), windowBody, {
        inputLength: 24038,
        inputBodyLength: 20000,
        inputLineCount: 2000,
      })
    ).toEqual({ kind: "lines", value: 2000 });
    // 单行正文报字数时认后端正文长，不被窗口长度封顶。
    expect(
      resolveToolStreamChipMetric("bash", "x".repeat(4096), "echo hi", {
        inputLength: 9000,
        inputBodyLength: 8000,
        inputLineCount: 1,
      })
    ).toEqual({ kind: "chars", value: 8000 });
    // 正文还没抽到时按未截断参数总长报字，不按窗口长。
    expect(
      resolveToolStreamChipMetric("write", "x".repeat(4096), "", {
        inputLength: 24038,
        inputBodyLength: 0,
        inputLineCount: 0,
      })
    ).toEqual({ kind: "chars", value: 24038 });
  });

  it("chip 计数只增不减：同单位钳制，换单位重置", () => {
    const at128 = { kind: "lines", value: 128 } as const;
    expect(
      clampToolStreamChipMetric(at128, { kind: "lines", value: 120 })
    ).toEqual(at128);
    expect(
      clampToolStreamChipMetric(at128, { kind: "lines", value: 150 })
    ).toEqual({ kind: "lines", value: 150 });
    // 字 → 行是换口径，不拿 900 字压住 2 行
    expect(
      clampToolStreamChipMetric(
        { kind: "chars", value: 900 },
        { kind: "lines", value: 2 }
      )
    ).toEqual({ kind: "lines", value: 2 });
    expect(clampToolStreamChipMetric(null, at128)).toEqual(at128);
  });

  it("预览喂解码后正文：转义换行与引号还原，不带 JSON 外壳", () => {
    const raw =
      '{"path":"demo.py","content":"print(\\"hi\\")\\nprint(2)';
    const body = resolveToolStreamBody("write", raw);
    expect(body).toBe('print("hi")\nprint(2)');
    expect(body).not.toContain("\\n");
    expect(body).not.toContain('"content"');
  });
  it("尾部窗口：150 行全文渲染，250 行只留最后 200 行并报省略数", () => {
    const make = (n: number) =>
      Array.from({ length: n }, (_, i) => `line ${i + 1}`).join("\n");
    const within = resolveToolStreamTailWindow(make(150));
    expect(within.omittedLineCount).toBe(0);
    expect(within.startLineIndex).toBe(0);
    expect(within.lines).toHaveLength(150);
    expect(within.lines[149]).toBe("line 150");

    const windowed = resolveToolStreamTailWindow(make(250));
    expect(windowed.omittedLineCount).toBe(50);
    expect(windowed.startLineIndex).toBe(50);
    expect(windowed.lines).toHaveLength(200);
    expect(windowed.lines[0]).toBe("line 51");
    expect(windowed.lines[199]).toBe("line 250");
  });

  it("尾部窗口：空文本与 CRLF 不炸，窗口下限为 1 行", () => {
    expect(resolveToolStreamTailWindow("")).toEqual({
      lines: [""],
      omittedLineCount: 0,
      startLineIndex: 0,
    });
    expect(resolveToolStreamTailWindow("a\r\nb\r\nc", 2)).toEqual({
      lines: ["b", "c"],
      omittedLineCount: 1,
      startLineIndex: 1,
    });
    expect(resolveToolStreamTailWindow("a\nb", 0).lines).toEqual(["b"]);
  });
});