import { describe, expect, it } from "vitest";

import type { CatalogModelRecord } from "@/services/catalog";
import {
  getEnabledCatalogModels,
  resolveInitialCatalogModel,
} from "./useComposerModelCatalog";

const model = (
  modelId: string,
  overrides: Partial<CatalogModelRecord> = {}
): CatalogModelRecord =>
  ({
    modelId,
    modelName: modelId,
    status: 1,
    ...overrides,
  }) as CatalogModelRecord;

describe("composer model catalog", () => {
  it("过滤停用模型并按 modelId 去重", () => {
    const enabled = getEnabledCatalogModels([
      model("a"),
      model("a", { modelName: "duplicate" }),
      model("b", { status: 0 }),
      model("c"),
    ]);

    expect(enabled.map((item) => item.modelId)).toEqual(["a", "c"]);
    expect(enabled[0].modelName).toBe("a");
  });

  it("会话库值优先于 sessionStorage", () => {
    expect(
      resolveInitialCatalogModel([model("a"), model("b")], "b", "a")
    ).toEqual({ model: "b", usedFallback: false });
  });

  it("会话库值失效时回退到 sessionStorage", () => {
    expect(
      resolveInitialCatalogModel([model("a"), model("b")], "gone", "b")
    ).toEqual({ model: "b", usedFallback: false });
  });

  it("都失效时回退到目录第一个并标记 fallback", () => {
    expect(
      resolveInitialCatalogModel([model("a"), model("b")], "gone", "also-gone")
    ).toEqual({ model: "a", usedFallback: true });
  });

  it("空目录返回空选择", () => {
    expect(resolveInitialCatalogModel([], null, "")).toEqual({
      model: "",
      usedFallback: true,
    });
  });
});
