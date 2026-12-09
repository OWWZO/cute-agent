import { describe, expect, it } from "vitest";
import { buildToolPreviewSource, extractReadNotice } from "./toolPreviewSource";

function toolTask(
  partial: Partial<CHAT.Task> & { resultMap?: Record<string, unknown> }
): CHAT.Task {
  return {
    id: "t1",
    messageId: "t1",
    messageType: "tool_result",
    messageTime: "1",
    requestId: "r1",
    finish: true,
    isFinal: true,
    resultMap: {
      status: "success",
      isFinal: true,
      ...(partial.resultMap || {}),
    },
    ...partial,
  } as CHAT.Task;
}

describe("buildToolPreviewSource", () => {
  it("edit 有 patch → patch source，且 path 用真实路径", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Edit",
          input: {
            path: "src/app/main.ts",
            old_string: "const a = 1;",
            new_string: "const a = 2;",
          },
        },
      })
    );

    expect(view).not.toBeNull();
    expect(view!.source.type).toBe("patch");
    expect(view!.source.path).toBe("src/app/main.ts");
    expect(view!.source.title).toBe("main.ts");
    expect(view!.path).toBe("src/app/main.ts");
  });

  it("点文件名 chip（intent=file）→ 整文件，而不是 diff", () => {
    const task = toolTask({
      resultMap: {
        toolName: "workspace_edit",
        input: {
          path: "src/app/main.ts",
          old_string: "const a = 1;",
          new_string: "const a = 2;",
        },
      },
    });

    const file = buildToolPreviewSource(task, undefined, "file");
    const detail = buildToolPreviewSource(task, undefined, "detail");

    expect(file!.source.type).toBe("file");
    expect(file!.path).toBe("src/app/main.ts");
    expect(detail!.source.type).toBe("patch");
  });

  it("write 无 patch → 展示入参里写入的正文（text source）", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Write",
          input: {
            path: "src/new.ts",
            content: "hello"
          },
        },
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
      toolTask({
        resultMap: {
          toolName: "Write",
          input: { path: "src/new.ts" }
        },
      })
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/new.ts");
  });

  it("write 点文件名（intent=file）→ 文件 source，并带写入正文兜底", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Write",
          input: {
            path: "src/new.ts",
            content: "hello",
          },
        },
      }),
      undefined,
      "file"
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/new.ts");
    expect(view!.fallbackContent).toBe("hello");
  });

  it("read → file source（不是 patch），并带行号视图所需的 path", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Read",
          input: { path: "src/app/main.ts" },
          toolResult: "1\tconst a = 1;",
        },
      })
    );

    expect(view!.source.type).toBe("file");
    expect(view!.source.path).toBe("src/app/main.ts");
    expect(view!.source.title).toBe("main.ts");
  });

  it("read 点展开（intent=detail）→ 片段文本 + 真实起始行", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "src/a.ts", start_line: 120, line_count: 20 },
          toolResult: JSON.stringify({
            type: "text",
            path: "src/a.ts",
            startLine: 120,
            endLine: 139,
            numLines: 20,
            content: "line120\nline121",
          }),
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
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "src/a.ts", start_line: 120, line_count: 20 },
          toolResult: JSON.stringify({
            type: "text",
            path: "src/a.ts",
            startLine: 120,
            endLine: 139,
            numLines: 20,
            content: "line120",
          }),
        },
      }),
      undefined,
      "file"
    );

    expect(view!.source.type).toBe("file");
    expect(view!.fallbackContent).toContain("line120");
  });

  it("多文件 edit 点 chip 打开整文件，点展开打开该文件 diff", () => {
    const task = toolTask({
      resultMap: {
        toolName: "MultiEdit",
        input: {
          files: [
            { path: "src/a.ts", old_string: "a", new_string: "a!" },
            { path: "src/b.ts", old_string: "b", new_string: "b!" },
          ],
        },
      },
    });

    expect(buildToolPreviewSource(task, 1, "file")!.source.type).toBe("file");
    expect(buildToolPreviewSource(task, 1, "detail")!.source.type).toBe("patch");
  });

  it("read 未命中产物 → 给出降级原因（决策点 B：前端读不到任意绝对路径）", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Read",
          input: { path: "D:/other/place/foo.ts" },
        },
      })
    );

    expect(view!.unavailableReason).toContain("该文件不在会话产物中，无法预览");
    expect(view!.unavailableReason).toContain("D:/other/place/foo.ts");
  });

  it("多文件 edit 按 fileIndex 各开各的 patch", () => {
    const task = toolTask({
      resultMap: {
        toolName: "MultiEdit",
        input: {
          files: [
            {
              path: "src/a.ts",
              old_string: "a",
              new_string: "a!"
            },
            {
              path: "src/b.ts",
              old_string: "b",
              new_string: "b!"
            },
          ],
        },
      },
    });

    const first = buildToolPreviewSource(task, 0);
    const second = buildToolPreviewSource(task, 1);

    expect(first!.source.type).toBe("patch");
    expect(second!.source.type).toBe("patch");
    expect(first!.source.path).toBe("src/a.ts");
    expect(second!.source.path).toBe("src/b.ts");
    expect(first!.source.title).toBe("a.ts");
    expect(second!.source.title).toBe("b.ts");
  });

  it("保留工具输出与状态，供面板做 patch 之外的兜底", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "Edit",
          status: "failed",
          input: { path: "src/a.ts" },
          errorMsg: "boom",
        },
      })
    );

    expect(view!.status).toBe("error");
    expect(view!.output?.join("\n")).toContain("boom");
  });
});

describe("edit 的 patch 来源（后端 unified diff 优先）", () => {
  /** 后端 WorkspaceEditTool 的返回：{path, replacements, charsBefore, charsAfter, diff} */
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

  const editResult = (extra: Record<string, unknown>) =>
    JSON.stringify({
      path: "src/a.ts",
      replacements: 1,
      charsBefore: 100,
      charsAfter: 100,
      ...extra,
    });

  it("结果带 diff → 右侧直接用后端 patch（真实行号 + 上下文）", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_edit",
          input: {
            path: "src/a.ts",
            old_string: "第47行",
            new_string: "第47行-新"
          },
          toolResult: editResult({ diff: backendPatch }),
        },
      })
    );

    expect(view!.source.type).toBe("patch");
    expect((view!.source as { patch?: string }).patch).toBe(backendPatch);
  });

  it("历史会话没有 diff 字段 → 回退到前端 LCS 合成（裸 @@）", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_edit",
          input: {
            path: "src/a.ts",
            old_string: "const a = 1;",
            new_string: "const a = 2;"
          },
          toolResult: editResult({}),
        },
      })
    );

    expect(view!.source.type).toBe("patch");
    const patch = (view!.source as { patch?: string }).patch || "";
    expect(patch).toContain("--- a/src/a.ts");
    expect(patch).toContain("@@\n");
    expect(patch).not.toBe(backendPatch);
  });

  it("diff 是空壳（没有 @@）→ 同样回退 LCS", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_edit",
          input: {
            path: "src/a.ts",
            old_string: "const a = 1;",
            new_string: "const a = 2;"
          },
          toolResult: editResult({ diff: "" }),
        },
      })
    );

    expect((view!.source as { patch?: string }).patch).toContain("@@\n");
  });
});

describe("workspace_read 结果自带正文（绕开产物 catalog）", () => {
  /** 后端 WorkspaceReadTool 的真实返回：{type:"text", path, startLine, content, ...} */
  const readResult = (path: string, content: string) =>
    JSON.stringify({
      type: "text",
      path,
      startLine: 1,
      endLine: 3,
      numLines: 3,
      totalLines: 3,
      content
    });

  it("结果里有 content → 产出 text source，不依赖产物清单", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "src/a.ts" },
          toolResult: readResult("src/a.ts", "const a = 1;\nconst b = 2;")
        },
      })
    );

    expect(view!.source.type).toBe("text");
    expect(view!.source.path).toBe("src/a.ts");
    expect(view!.source.title).toBe("a.ts");
    expect((view!.source as { content: string }).content).toContain("const a = 1;");
    expect(view!.unavailableReason).toBeUndefined();
  });

  it("结果路径优先于入参路径（后端回 agent 可见路径）", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "/abs/weird/a.ts" },
          toolResult: readResult("skills/demo/a.ts", "x")
        },
      })
    );
    expect(view!.source.path).toBe("skills/demo/a.ts");
  });

  it("file_unchanged 占位结果 → 回退到 file source 并给降级原因", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "src/a.ts" },
          toolResult: JSON.stringify({
            type: "file_unchanged",
            unchanged: true,
            path: "src/a.ts",
            startLine: 1,
            lineCount: 100
          })
        },
      })
    );

    expect(view!.source.type).toBe("file");
    expect(view!.unavailableReason).toContain("该文件不在会话产物中");
  });

  it("file_unchanged 有 message → 作为提示文案取出", () => {
    const notice = "该文件自上次读取后未变化，请复用之前的读取结果。";
    const task = toolTask({
      resultMap: {
        toolName: "workspace_read",
        input: { path: "src/a.ts" },
        toolResult: JSON.stringify({
          type: "file_unchanged",
          unchanged: true,
          path: "src/a.ts",
          message: notice,
        }),
      },
    });

    expect(extractReadNotice(task)).toBe(notice);
  });

  it("有正文时不产出提示（避免和片段重复展示）", () => {
    const task = toolTask({
      resultMap: {
        toolName: "workspace_read",
        input: { path: "src/a.ts" },
        toolResult: JSON.stringify({
          type: "text",
          path: "src/a.ts",
          startLine: 1,
          content: "hello",
          message: "不该被当成提示",
        }),
      },
    });

    expect(extractReadNotice(task)).toBeNull();
  });

  it("图片结果不产出提示（message 是给模型的技术说明）", () => {
    const task = toolTask({
      resultMap: {
        toolName: "workspace_read",
        input: { path: "a.png" },
        toolResult: JSON.stringify({
          type: "image",
          path: "a.png",
          mimeType: "image/png",
          size: 1024,
          message: "Image loaded as multimodal content; inspect the attached image media.",
        }),
      },
    });

    expect(extractReadNotice(task)).toBeNull();
  });

  it("超大图 soft-fail 的提示要展示给用户", () => {
    const message =
      "图片超过多模态读取上限（9000000 > 5000000 字节），未作为图片加载。";
    const task = toolTask({
      resultMap: {
        toolName: "workspace_read",
        input: { path: "shot.png" },
        toolResult: JSON.stringify({
          type: "image_too_large",
          path: "shot.png",
          size: 9000000,
          maxBytes: 5000000,
          message,
        }),
      },
    });

    expect(extractReadNotice(task)).toBe(message);
  });

  it("Read 失败时保留结构化错误原因", () => {
    const task = toolTask({
      resultMap: {
        toolName: "workspace_read",
        input: { path: "missing.ts" },
        status: "failed",
        errorMsg: "ENOENT: no such file",
      },
    });

    expect(extractReadNotice(task)).toBe("ENOENT: no such file");
  });

  it("结果里带 content 时语言按扩展名推断", () => {
    const view = buildToolPreviewSource(
      toolTask({
        resultMap: {
          toolName: "workspace_read",
          input: { path: "a.py" },
          toolResult: readResult("a.py", "print(1)")
        },
      })
    );
    expect((view!.source as { language: string }).language).toBe("python");
  });
});
