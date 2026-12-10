import { describe, expect, it } from "vitest";

import { isRendererReloadNavigation } from "./rendererNavigation";

describe("isRendererReloadNavigation", () => {
  it("reload 返回 true", () => {
    expect(isRendererReloadNavigation([{ type: "reload" }])).toBe(true);
  });

  it("navigate / back_forward 与新标签页都不算刷新", () => {
    expect(isRendererReloadNavigation([{ type: "navigate" }])).toBe(false);
    expect(isRendererReloadNavigation([{ type: "back_forward" }])).toBe(false);
    expect(isRendererReloadNavigation([])).toBe(false);
  });
});
