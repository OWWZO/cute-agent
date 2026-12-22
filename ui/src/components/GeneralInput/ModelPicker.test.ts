import { describe, expect, it } from "vitest";
import {
  displayModelName,
  modelMenuSubtitle,
  selectedModelRadioValue,
} from "./ModelPicker";

describe("displayModelName", () => {
  it("剥掉分组/供应商前缀，保留模型本体", () => {
    expect(displayModelName("openai/gpt-5")).toBe("gpt-5");
    expect(displayModelName("[group] claude-sonnet")).toBe("claude-sonnet");
    expect(displayModelName("gpt-5")).toBe("gpt-5");
    expect(displayModelName("")).toBe("");
  });
});

describe("modelMenuSubtitle", () => {
  it("group/group 占位 id 不进副标题，只留上下文", () => {
    expect(
      modelMenuSubtitle({
        modelId: "group/group",
        modelName: "group/hy",
        contextWindow: 1_000_000,
      })
    ).toBe("1000k");
  });

  it("id 与标题重复时不重复展示，保留思考与上下文", () => {
    expect(
      modelMenuSubtitle({
        modelId: "gpt-6-luna",
        modelName: "gpt-6-luna",
        supportsThinking: 1,
        contextWindow: 1_000_000,
      })
    ).toBe("思考 · 1000k");
  });
});

describe("selectedModelRadioValue", () => {
  const models = [
    { modelId: "group/hy", modelName: "hy" },
    { modelId: "gpt-6-luna", modelName: "gpt-6-luna" },
  ];

  it("value 是 modelName 形态时归一到 modelId，选中勾才落得上", () => {
    expect(selectedModelRadioValue(models, "hy")).toBe("group/hy");
    expect(selectedModelRadioValue(models, "group/hy")).toBe("group/hy");
  });

  it("未命中目录时原样返回，不冒充第一项", () => {
    expect(selectedModelRadioValue(models, "unknown")).toBe("unknown");
  });
});
