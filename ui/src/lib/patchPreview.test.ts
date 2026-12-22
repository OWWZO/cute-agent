import { describe, expect, it } from "vitest";
import {
  getLightweightDiffLineParts,
  getPatchPreviewLineContent,
  getPlainTextPatchPreview,
  getPlainTextPatchPreviewLines,
  parseLightweightDiffRows,
  parseTruncatedMarkerOmittedLineCount,
} from "./patchPreview";

const SINGLE_FILE_PATCH = [
  "--- a/src/a.ts",
  "+++ b/src/a.ts",
  "@@",
  " const keep = 1;",
  "-const a = 1;",
  "+const a = 2;",
].join("\n");

describe("patchPreview", () => {
  it("剥掉 --- / +++ / @@ 协议头，只保留 hunk 正文", () => {
    const lines = getPlainTextPatchPreviewLines(SINGLE_FILE_PATCH);

    expect(lines).toEqual([
      " const keep = 1;",
      "-const a = 1;",
      "+const a = 2;",
    ]);
  });

  it("按前缀把行分成 added / removed / context", () => {
    expect(getLightweightDiffLineParts("+x")).toEqual({
      content: "x",
      kind: "added",
      marker: "+",
      raw: "+x",
    });
    expect(getLightweightDiffLineParts("-x").kind).toBe("removed");
    expect(getLightweightDiffLineParts(" x").kind).toBe("context");
    // 无前缀的裸行（rename-only 的元信息）也算 context，但 marker 为空
    expect(getLightweightDiffLineParts("rename from a.ts").marker).toBe("");
  });

  it("正文里以 `++` / `--` 开头的行不会被当成协议头丢掉", () => {
    const patch = ["--- a/x.md", "+++ b/x.md", "@@", "+++ 这是正文", "--- 这也是正文"].join("\n");
    const lines = getPlainTextPatchPreviewLines(patch);

    expect(lines).toEqual(["+++ 这是正文", "--- 这也是正文"]);
    // 去掉一个前缀字符后才是真正的内容
    expect(getPatchPreviewLineContent(lines[0])).toBe("++ 这是正文");
  });

  it("没有 @@ 的 patch 退化为保留元信息行，而不是空白", () => {
    const patch = ["diff --git a/x b/x", "index 111..222 100644", "rename from x", "rename to y"].join(
      "\n"
    );

    expect(getPlainTextPatchPreviewLines(patch)).toEqual(["rename from x", "rename to y"]);
  });

  it("超过 800 行时中间插截断 marker，尾部保留", () => {
    const body = Array.from({ length: 1200 }, (_, index) => `+line ${index}`);
    const lines = getPlainTextPatchPreviewLines(["--- a/x", "+++ b/x", "@@", ...body].join("\n"));

    expect(lines).toHaveLength(800);
    const markerIndex = lines.findIndex((line) => parseTruncatedMarkerOmittedLineCount(line) !== null);
    expect(markerIndex).toBeGreaterThan(0);
    const omitted = parseTruncatedMarkerOmittedLineCount(lines[markerIndex]);
    expect(omitted).toBe(1200 - 799);
    // 尾部仍然保留最后一行
    expect(lines[lines.length - 1]).toBe("+line 1199");
  });

  it("空 patch 返回单个空行，调用方不必再分支", () => {
    expect(getPlainTextPatchPreviewLines("")).toEqual([""]);
    expect(parseTruncatedMarkerOmittedLineCount("+normal line")).toBeNull();
  });
});

describe("parseLightweightDiffRows", () => {
  it("普通行、+/- 行与截断标记解析为对应 kind", () => {
    const rows = parseLightweightDiffRows([" ctx", "+added", "-removed"]);

    expect(rows.map((row) => (row.kind === "line" ? row.parts.kind : row.kind))).toEqual([
      "context",
      "added",
      "removed",
    ]);
  });

  it("截断标记行单独成 omitted 行，其余行不受影响", () => {
    const body = Array.from({ length: 1200 }, (_, index) => `+line ${index}`);
    const lines = getPlainTextPatchPreviewLines(
      ["--- a/x", "+++ b/x", "@@", ...body].join("\n")
    );
    const rows = parseLightweightDiffRows(lines);

    expect(rows).toHaveLength(lines.length);
    const omitted = rows.find((row) => row.kind === "omitted");
    expect(omitted).toEqual({
      kind: "omitted",
      omittedLineCount: 1200 - 799,
    });
    // 除标记行外全部是 line 行
    expect(rows.filter((row) => row.kind === "line")).toHaveLength(lines.length - 1);
  });

  it("空行数组返回空结果", () => {
    expect(parseLightweightDiffRows([])).toEqual([]);
  });
});

describe("hunk 头真实行号（双计数器）", () => {
  it("增行只推新行号、删行只推旧行号、上下文两边一起推", () => {
    const patch = [
      "--- a/src/a.ts",
      "+++ b/src/a.ts",
      "@@ -44,4 +47,4 @@ function demo() {",
      " const keep = 1;",
      "-const a = 1;",
      "+const a = 2;",
      " const tail = 3;",
    ].join("\n");

    const { lines, lineNumbers } = getPlainTextPatchPreview(patch);

    expect(lines).toHaveLength(4);
    expect(lineNumbers).toEqual([
      { oldLineNumber: 44, newLineNumber: 47 },
      { oldLineNumber: 45, newLineNumber: null },
      { oldLineNumber: null, newLineNumber: 48 },
      { oldLineNumber: 46, newLineNumber: 49 },
    ]);
  });

  it("多个 hunk 各自按头重置计数器，不接着上一 hunk 顺编", () => {
    const patch = [
      "--- a/x",
      "+++ b/x",
      "@@ -10,2 +10,2 @@",
      " a",
      "-b",
      "@@ -100,2 +101,3 @@",
      " c",
      "+d",
      " e",
    ].join("\n");

    expect(getPlainTextPatchPreview(patch).lineNumbers).toEqual([
      { oldLineNumber: 10, newLineNumber: 10 },
      { oldLineNumber: 11, newLineNumber: null },
      { oldLineNumber: 100, newLineNumber: 101 },
      { oldLineNumber: null, newLineNumber: 102 },
      { oldLineNumber: 101, newLineNumber: 103 },
    ]);
  });

  it("裸 @@ 简化 patch 行号未知给 null，不拿顺序号冒充真实行号", () => {
    const { lineNumbers } = getPlainTextPatchPreview(SINGLE_FILE_PATCH);

    expect(lineNumbers).toEqual([
      { oldLineNumber: null, newLineNumber: null },
      { oldLineNumber: null, newLineNumber: null },
      { oldLineNumber: null, newLineNumber: null },
    ]);
  });

  it("截断后尾部仍是真实行号，omitted 槽位为 null 且等长对齐", () => {
    const body = Array.from({ length: 1200 }, (_, index) => `+line ${index}`);
    const { lines, lineNumbers } = getPlainTextPatchPreview(
      ["--- a/x", "+++ b/x", "@@ -1,0 +500,1200 @@", ...body].join("\n")
    );

    expect(lineNumbers).toHaveLength(lines.length);
    expect(lineNumbers[0]).toEqual({ oldLineNumber: null, newLineNumber: 500 });
    const markerIndex = lines.findIndex(
      (line) => parseTruncatedMarkerOmittedLineCount(line) !== null
    );
    expect(lineNumbers[markerIndex]).toBeNull();
    expect(lineNumbers[lineNumbers.length - 1]).toEqual({
      oldLineNumber: null,
      newLineNumber: 500 + 1199,
    });
  });

  it("parseLightweightDiffRows 把对齐行号带到 row 上", () => {
    const { lines, lineNumbers } = getPlainTextPatchPreview(
      ["@@ -5,1 +9,1 @@", "-old", "+new"].join("\n")
    );
    const rows = parseLightweightDiffRows(lines, lineNumbers);

    expect(rows).toEqual([
      {
        kind: "line",
        parts: { content: "old", kind: "removed", marker: "-", raw: "-old" },
        lineNumbers: { oldLineNumber: 5, newLineNumber: null },
      },
      {
        kind: "line",
        parts: { content: "new", kind: "added", marker: "+", raw: "+new" },
        lineNumbers: { oldLineNumber: null, newLineNumber: 9 },
      },
    ]);
  });
});
