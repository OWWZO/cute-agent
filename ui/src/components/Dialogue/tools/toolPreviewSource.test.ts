import { describe, expect, it } from "vitest";

import type { ConversationRow, ToolCallPayload } from "@/conversation/protocol/rows";
import {
  toToolCardModel,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import { buildToolPreviewSource, parseReadStartLine } from "./toolPreviewSource";

type ToolRow = Extract<ConversationRow, { kind: "toolCall" }>;

function modelOf(payload: ToolCallPayload): ToolCardModel {
  const row: ToolRow = {
    protocolVersion: "3.0",
    rowId: "row-tool",
    entityId: "row-tool",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "toolCall",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-17T09:00:00Z",
    updatedAt: "2026-12-17T09:00:00Z",
    payload,
  };
  return toToolCardModel(row);
}

const backendPatch = [
  "--- a/src/a.ts",
  "+++ b/src/a.ts",
  "@@ -44,7 +44,7 @@",
  " 第44行",
  "-第47行",
  "+第47行-新",
  " 第50行",
  "",
].join("\n");

describe("buildToolPreviewSource", () => {
  it("edit 有 patch → patch source，且 path 用真实路径", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Edit",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/app/main.ts",
          old_string: "const a = 1;",
          new_string: "const a = 2;",
        }),
      })
    );

    expect(view).not.toBeNull();
    expect(view!.source.type).toBe("patch");
    expect(view!.source.path).toBe("src/app/main.ts");
    expect(view!.source.title).toBe("main.ts");
    expect(view!.path).toBe("src/app/main.ts");
  });

  it("点文件名 chip（intent=file）→ 整文件，而不是 diff", () => {
    const model = modelOf({
      toolName: "workspace_edit",
      status: "success",
      inputText: JSON.stringify({
        file_path: "src/app/main.ts",
        old_string: "const a = 1;",
        new_string: "const a = 2;",
      }),
    });

    const file = buildToolPreviewSource(model, undefined, "file");
    const detail = buildToolPreviewSource(model, undefined, "detail");

    expect(file!.source.type).toBe("file");
    expect(file!.path).toBe("src/app/main.ts");
    expect(detail!.source.type).toBe("patch");
  });

  it("write 无 patch → 展示入参里写入的正文（text source）", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Write",
        status: "success",
        inputText: JSON.stringify({ file_path: "src/new.ts", content: "hello" }),
      })
    );

    expect(view!.source.type).toBe("text");
    expect(view!.source.path).toBe("src/new.ts");
    expect(view!.source.title).toBe("new.ts");
    expect((view!.source as { content: string }).content).toBe("hello");
    expect((view!.source as { highlight?: string }).highlight).toBe("added");
  });

  it("write 连 content 都没有 → 退化为 file source", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Write",
        status: "success",
        inputText: JSON.stringify({ file_path: "src/new.ts" }),
      })
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/new.ts");
  });

  it("write 点文件名（intent=file）→ 文件 source，并带写入正文兜底", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Write",
        status: "success",
        inputText: JSON.stringify({ file_path: "src/new.ts", content: "hello" }),
      }),
      undefined,
      "file"
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/new.ts");
    expect(view!.fallbackContent).toBe("hello");
  });

  it("read 无正文 → file source，并带行号视图所需的 path", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Read",
        status: "success",
        inputText: JSON.stringify({ file_path: "src/app/main.ts" }),
      })
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/app/main.ts");
    expect(view!.source.title).toBe("main.ts");
  });

  it("read 点展开（intent=detail）→ 片段文本 + 真实起始行", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_read",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/a.ts",
          offset: 120,
          limit: 20,
        }),
        output: {
          text: "",
          display: {
            kind: "read",
            path: "src/a.ts",
            snippet: "line120\nline121",
          },
        },
      }),
      undefined,
      "detail"
    );

    expect(view!.source.type).toBe("text");
    expect((view!.source as { content: string }).content).toContain("line120");
    expect((view!.source as { highlight?: string }).highlight).toBe("read");
    expect(view!.startLine).toBe(120);
  });

  it("read 点文件名（intent=file）→ 整文件 source，并带兜底正文", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_read",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/a.ts",
          offset: 120,
          limit: 20,
        }),
        output: {
          text: "",
          display: { kind: "read", path: "src/a.ts", snippet: "line120" },
        },
      }),
      undefined,
      "file"
    );

    expect(view!.source.type).toBe("file");
    expect(view!.fallbackContent).toContain("line120");
  });

  it("read 结果路径优先于入参路径（后端回 agent 可见路径）", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_read",
        status: "success",
        inputText: JSON.stringify({ file_path: "/abs/weird/a.ts" }),
        output: {
          text: "",
          display: { kind: "read", path: "skills/demo/a.ts", snippet: "x" },
        },
      })
    );
    expect(view!.source.path).toBe("skills/demo/a.ts");
  });

  it("多文件 edit 点 chip 打开整文件，点展开打开该文件 diff", () => {
    const model = modelOf({
      toolName: "MultiEdit",
      status: "success",
      inputText: JSON.stringify({
        files: [
          { file_path: "src/a.ts", old_string: "a", new_string: "a!" },
          { file_path: "src/b.ts", old_string: "b", new_string: "b!" },
        ],
      }),
    });

    expect(buildToolPreviewSource(model, 1, "file")!.source.type).toBe("file");
    expect(buildToolPreviewSource(model, 1, "detail")!.source.type).toBe(
      "patch"
    );
  });

  it("read 未命中产物 → 给出降级原因（前端读不到任意绝对路径）", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Read",
        status: "success",
        inputText: JSON.stringify({ file_path: "D:/other/place/foo.ts" }),
      })
    );

    expect(view!.unavailableReason).toContain("该文件不在会话产物中，无法预览");
    expect(view!.unavailableReason).toContain("D:/other/place/foo.ts");
  });

  it("多文件 edit 按 fileIndex 各开各的 patch", () => {
    const model = modelOf({
      toolName: "MultiEdit",
      status: "success",
      inputText: JSON.stringify({
        files: [
          { file_path: "src/a.ts", old_string: "a", new_string: "a!" },
          { file_path: "src/b.ts", old_string: "b", new_string: "b!" },
        ],
      }),
    });

    const first = buildToolPreviewSource(model, 0);
    const second = buildToolPreviewSource(model, 1);

    expect(first!.source.type).toBe("patch");
    expect(second!.source.type).toBe("patch");
    expect(first!.source.path).toBe("src/a.ts");
    expect(second!.source.path).toBe("src/b.ts");
    expect(first!.source.title).toBe("a.ts");
    expect(second!.source.title).toBe("b.ts");
  });

  it("保留工具输出与状态，供面板做 patch 之外的兜底", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "Edit",
        status: "error",
        inputText: JSON.stringify({ file_path: "src/a.ts" }),
        output: { text: "boom" },
        error: { message: "boom" },
      })
    );

    expect(view!.status).toBe("error");
    expect(view!.output?.join("\n")).toContain("boom");
  });
});

describe("edit 的 patch 来源（后端 unified diff 优先）", () => {
  it("display 带 diff → 右侧直接用后端 patch（真实行号 + 上下文）", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_edit",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/a.ts",
          old_string: "第47行",
          new_string: "第47行-新",
        }),
        output: {
          text: "",
          display: {
            kind: "file_diff",
            path: "src/a.ts",
            additions: 1,
            deletions: 1,
            patch: backendPatch,
          },
        },
      })
    );

    expect(view!.source.type).toBe("patch");
    expect((view!.source as { patch?: string }).patch).toBe(backendPatch);
  });

  it("没有 display patch → 回退到前端 LCS 合成（裸 @@）", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_edit",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/a.ts",
          old_string: "const a = 1;",
          new_string: "const a = 2;",
        }),
      })
    );

    expect(view!.source.type).toBe("patch");
    const patch = (view!.source as { patch?: string }).patch || "";
    expect(patch).toContain("--- a/src/a.ts");
    expect(patch).toContain("@@\n");
    expect(patch).not.toBe(backendPatch);
  });

  it("display patch 是空壳（没有 @@）→ 同样回退 LCS", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_edit",
        status: "success",
        inputText: JSON.stringify({
          file_path: "src/a.ts",
          old_string: "const a = 1;",
          new_string: "const a = 2;",
        }),
        output: {
          text: "",
          display: { kind: "file_diff", path: "src/a.ts", patch: "" },
        },
      })
    );

    expect((view!.source as { patch?: string }).patch).toContain("@@\n");
  });
});

describe("read 片段", () => {
  it("结果里带 content 时语言按扩展名推断", () => {
    const view = buildToolPreviewSource(
      modelOf({
        toolName: "workspace_read",
        status: "success",
        inputText: JSON.stringify({ file_path: "a.py" }),
        output: {
          text: "",
          display: { kind: "read", path: "a.py", snippet: "print(1)" },
        },
      })
    );
    expect((view!.source as { language: string }).language).toBe("python");
  });

  it("从 offset 读起始行，缺省回到第 1 行，offset=0 保持 0", () => {
    expect(parseReadStartLine('{"offset":42}')).toBe(42);
    expect(parseReadStartLine('{"offset":0}')).toBe(0);
    expect(parseReadStartLine("{}")).toBe(1);
    expect(parseReadStartLine("not json")).toBe(1);
  });

  it("read 提示由 canonical display.notice 承载", () => {
    const notice = "该文件自上次读取后未变化，请复用之前的读取结果。";
    const model = modelOf({
      toolName: "workspace_read",
      status: "success",
      inputText: JSON.stringify({ file_path: "src/a.ts" }),
      output: {
        text: "",
        display: { kind: "read", path: "src/a.ts", notice },
      },
    });
    if (model.presentation.kind !== "read") {
      throw new Error("expected read model");
    }
    expect(model.presentation.notice).toBe(notice);
    expect(model.presentation.snippet).toBeNull();
  });
});
