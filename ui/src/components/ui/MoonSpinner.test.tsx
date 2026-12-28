import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { MoonSpinner } from "./MoonSpinner";

describe("MoonSpinner 月亮等待", () => {
  it("渲染 canvas 月球与无障碍标签，不再是 emoji 帧", () => {
    const html = renderToStaticMarkup(<MoonSpinner label="正在等待回复" />);
    expect(html).toContain("<canvas");
    expect(html).toContain('role="status"');
    expect(html).toContain('aria-label="正在等待回复"');
    expect(html).toContain('data-moon-state="waiting"');
    expect(html).not.toContain("ui-moon__frame");
  });

  it("五状态可达：done/error 写入标记", () => {
    expect(
      renderToStaticMarkup(<MoonSpinner label="完成" state="done" />)
    ).toContain('data-moon-state="done"');
    expect(
      renderToStaticMarkup(<MoonSpinner label="失败" state="error" />)
    ).toContain('data-moon-state="error"');
  });

  it("ChatView 只剩首帧等待位且传 thinking 转起来，尾部双球已撤", () => {
    const chatView = readFileSync(
      resolve(import.meta.dirname, "../ChatView/index.tsx"),
      "utf8"
    );
    expect(chatView.match(/<MoonSpinner label=/g) ?? []).toHaveLength(1);
    expect(chatView).toContain('state="thinking"');
    expect(
      chatView.match(/data-testid="moon-spinner-waiting"/g) ?? []
    ).toHaveLength(1);
    const listAt = chatView.indexOf("<VirtualizedTurnList");
    const spinnerAt = chatView.indexOf("<MoonSpinner label=");
    expect(listAt).toBeGreaterThan(-1);
    expect(spinnerAt).toBeLessThan(listAt);
  });
});
