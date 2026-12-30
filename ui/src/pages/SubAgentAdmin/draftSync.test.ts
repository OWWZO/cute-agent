import { describe, expect, it } from "vitest";

import { shouldSyncDraft } from "./draftSync";

describe("shouldSyncDraft", () => {
  const baseDraft = {
    agentKey: "researcher",
    systemPrompt: "原始提示词",
  };

  it("切换选中项时同步服务端快照", () => {
    expect(shouldSyncDraft({ ...baseDraft, systemPrompt: "用户编辑" }, baseDraft, true)).toBe(true);
  });

  it("同一选中项刷新列表时不覆盖未保存编辑", () => {
    expect(shouldSyncDraft({ ...baseDraft, systemPrompt: "用户编辑" }, baseDraft, false)).toBe(
      false
    );
  });

  it("草稿未修改时允许服务端外部更新回填", () => {
    expect(shouldSyncDraft(baseDraft, baseDraft, false)).toBe(true);
  });
});

describe("section9 motion contracts", () => {
  it("子 Agent 保存防重复且刷新有守卫", async () => {
    const { readFileSync } = await import("node:fs");
    const { fileURLToPath } = await import("node:url");
    const src = readFileSync(fileURLToPath(new URL("./index.tsx", import.meta.url)), "utf8");
    expect(src).toContain("if (saving) return");
    expect(src).toContain("refreshSeqRef");
  });
});
