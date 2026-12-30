import { describe, expect, it } from "vitest";

import { collapseTestModelDuplicates, matchProviderId, modelUsageBadgeLabel, PROVIDER_PRESETS } from "./meta";

describe("matchProviderId", () => {
  it("按 Base URL 前缀匹配已知服务商预设", () => {
    expect(matchProviderId("https://api.openai.com/v1")).toBe("openai");
    expect(matchProviderId("https://api.deepseek.com/v1")).toBe("deepseek");
    expect(matchProviderId("https://api.moonshot.cn/v1")).toBe("moonshot");
    // 带尾部路径/大小写差异仍命中同一预设
    expect(matchProviderId("HTTPS://API.OPENAI.COM/v1/chat")).toBe("openai");
    expect(matchProviderId("  https://api.deepseek.com/v1  ")).toBe("deepseek");
  });

  it("空地址与未知代理地址回退自定义（可手填）", () => {
    expect(matchProviderId()).toBe("custom");
    expect(matchProviderId("")).toBe("custom");
    expect(matchProviderId("   ")).toBe("custom");
    expect(matchProviderId("https://proxy.example.com/v1")).toBe("custom");
    // 只是域名里包含厂商名不算命中，避免把代理地址误锁成预设只读
    expect(matchProviderId("https://api.openai.com.evil.example/v1")).toBe(
      "custom"
    );
  });
});

describe("PROVIDER_PRESETS", () => {
  it("每个预设都有 completions 路径，自定义预设不预填 Base URL", () => {
    for (const preset of PROVIDER_PRESETS) {
      expect(preset.completionsPath).toBe("/chat/completions");
      expect(preset.label.length).toBeGreaterThan(0);
    }
    const custom = PROVIDER_PRESETS.find((preset) => preset.id === "custom");
    expect(custom?.baseUrl).toBe("");
    // 预设 id 不重复，表单 select 的 value 才能一一对应
    expect(new Set(PROVIDER_PRESETS.map((preset) => preset.id)).size).toBe(
      PROVIDER_PRESETS.length
    );
  });
});

describe("collapseTestModelDuplicates", () => {
  it("test_model 脏数据只展示一条并报告折叠数，不动其他同名配置", () => {
    const models = [
      { id: 1, modelId: "test_model", modelName: "test_model" },
      { id: 2, modelId: "test_model", modelName: "test_model" },
      { id: 3, modelId: " TEST_MODEL ", modelName: "other" },
      { id: 4, modelId: "gpt-x", modelName: "gpt-x" },
      { id: 5, modelId: "gpt-x", modelName: "gpt-x" },
    ];
    const result = collapseTestModelDuplicates(models);
    expect(result.visible.map((m) => m.id)).toEqual([1, 4, 5]);
    expect(result.hiddenCount).toBe(2);
  });
  it("真实脏数据形状 test_model_<时间戳> 也折叠，只留一条", () => {
    const models = [
      { id: 1, modelId: "gpt-6-luna", modelName: "gpt-6-luna" },
      ...Array.from({ length: 8 }, (_, i) => ({
        id: 10 + i,
        modelId: `test_model_${22213131057200 + i}`,
        modelName: "gpt-4o-mini",
      })),
      { id: 99, modelId: "gpt-4o-mini", modelName: "gpt-4o-mini" },
    ];
    const result = collapseTestModelDuplicates(models);
    expect(result.visible.map((m) => m.id)).toEqual([1, 10, 99]);
    expect(result.hiddenCount).toBe(7);
  });
  it("没有 test_model 时原样返回", () => {
    const models = [{ id: 1, modelId: "a", modelName: "a" }];
    expect(collapseTestModelDuplicates(models)).toEqual({ visible: models, hiddenCount: 0 });
  });
});

describe("modelUsageBadgeLabel", () => {
  it("普通模型缺省用途不挂默认徽标，备用与自定义才标", () => {
    for (const usage of [undefined, "", "default", " DEFAULT ", "缺省的", "缺省", "默认", "默认模型", " 默认 "]) {
      expect(modelUsageBadgeLabel(usage)).toBeNull();
    }
    for (const usage of ["fallback", "backup", "备用", "备用模型"]) {
      expect(modelUsageBadgeLabel(usage)).toBe("备用");
    }
    expect(modelUsageBadgeLabel("chat")).toBe("chat");
  });
});
