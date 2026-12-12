import { describe, expect, it } from "vitest";

import { resolveMarkdownContent } from "./panelContent";
import { toPanelTaskModel } from "./panelTaskModel";

describe("resolveMarkdownContent", () => {
  const buildTask = (overrides?: Partial<CHAT.Task>): CHAT.Task =>
    ({
      taskId: "task-1",
      messageTime: "1710000000000",
      requestId: "req-1",
      messageId: "msg-1",
      finish: true,
      isFinal: true,
      id: "task-1",
      messageType: "code",
      ...overrides,
    }) as CHAT.Task;

  it("只有 code 时用无语言标记的代码块，避免非 Python 内容被误高亮", () => {
    const markdown = resolveMarkdownContent(
      toPanelTaskModel(
        buildTask({ code: "console.log(1)" })
      )
    );

    expect(markdown).toBe("```\nconsole.log(1)\n```");
  });

  it("llm_reasoning 在顶层缺失时回退到 resultMap.reasoningContent", () => {
    const markdown = resolveMarkdownContent(
      toPanelTaskModel(
        buildTask({
          messageType: "llm_reasoning",
          reasoningContent: "先看日志",
        })
      )
    );

    expect(markdown).toBe("先看日志");
  });
});
