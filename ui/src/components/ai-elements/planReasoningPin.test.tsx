import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const read = (rel: string) =>
  readFileSync(resolve(import.meta.dirname, rel), "utf8");

describe("Plan/MCP/Reasoning 展开接 pinScroll（动效批3）", () => {
  it("三处手动 toggle 都钉标题，流式自动开合不钉", () => {
    const plan = read("./plan.tsx");
    expect(plan).toContain("usePinScrollOnToggle");
    expect(plan).toContain("pinScroll({ expanding: next })");
    expect(plan).toContain("ref={headRef}");

    const reasoning = read("./reasoning.tsx");
    expect(reasoning).toContain("usePinScrollOnToggle");
    expect(reasoning).toContain("pinScroll({ expanding: newOpen })");
    expect(reasoning).toContain("ref={headRef}");

    const mcp = read("../Dialogue/tools/McpToolCall.tsx");
    expect(mcp).toContain("usePinScrollOnToggle");
    expect(mcp).toContain("pinDetailsScroll({ expanding: next })");
    expect(mcp).toContain("ref={detailsHeadRef}");
  });

  it("计划步骤入场只首次，重开/重挂载不重播", () => {
    const planView = read("../PlanView/PlanView.tsx");
    expect(planView).toContain("seenStepKeysRef");
    expect(planView).toContain("firstEntrance ? fade.initial : false");
    const planSection = read("../Dialogue/PlanSection.tsx");
    expect(planSection).toContain("seenPlanStepKeys");
    expect(planSection).toContain("firstEntrance");
  });
});
