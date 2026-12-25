import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import { MoonSpinner } from "./MoonSpinner";

const MOON_FRAMES = ["🌑", "🌒", "🌓", "🌔", "🌕", "🌖", "🌗", "🌘"];

describe("MoonSpinner 月相等待", () => {
  it("渲染八帧月相 emoji 与无障碍标签", () => {
    const html = renderToStaticMarkup(
      <MoonSpinner label="正在等待回复…" />
    );

    for (const frame of MOON_FRAMES) {
      expect(html).toContain(frame);
    }
    expect(html).toContain("ui-moon");
    expect(html).toContain('aria-label="正在等待回复…"');
  });

  it("ChatView 两处等待位都在：首帧无轮次 + 运行中尾随轮次列表", () => {
    // 防再丢守卫：2026-12-24 动效批次 A-1（7c5c2e5e5）撤掉尾随那处、
    // 只剩首帧，运行中（已有轮次/工具行）月相消失，E2E 截图才发现。
    // 两分支互斥，同一时刻只渲染一处；改接线时同步更新本断言。
    const chatView = readFileSync(
      resolve(import.meta.dirname, "../ChatView/index.tsx"),
      "utf8"
    );

    expect(chatView.match(/<MoonSpinner label=/g) ?? []).toHaveLength(2);
    expect(
      chatView.match(/data-testid="moon-spinner-waiting"/g) ?? []
    ).toHaveLength(2);

    const listAt = chatView.indexOf("<VirtualizedTurnList");
    const trailingAt = chatView.lastIndexOf("<MoonSpinner label=");
    expect(listAt).toBeGreaterThan(-1);
    expect(trailingAt).toBeGreaterThan(listAt);
  });
});
