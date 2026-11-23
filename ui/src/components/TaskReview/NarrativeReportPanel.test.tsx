import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import type { TaskReviewNarrative } from "@/services/taskReview";
import { NarrativeReportPanel } from "./NarrativeReportPanel";

const narrative = {
  schemaVersion: "1.0",
  status: "verified",
  headline: "报告标题",
  executiveSummary: ["结论一"],
  developerActions: [],
  markdown: "## 小节\n\n正文",
} as unknown as TaskReviewNarrative;

describe("NarrativeReportPanel report skin", () => {
  it("标题使用语义色，正文完全交给全局 markdown 皮肤", () => {
    const html = renderToStaticMarkup(
      <NarrativeReportPanel
        narrative={narrative}
        jobId="job-1"
        onOpenEvidence={vi.fn()}
      />
    );

    expect(html).toContain("text-display-sm");
    expect(html).toContain("var(--chat-surface)");
    expect(html).toContain("var(--color-success)");
    expect(html).not.toContain("[&_");
    expect(html).not.toContain("leading-7");
    expect(html).not.toMatch(/text-\[\d+px\]/);
    expect(html).not.toMatch(/\b(?:bg|text|ring)-(?:emerald|amber|red|blue)-/);
  });
});
