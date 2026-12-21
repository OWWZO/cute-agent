import { describe, expect, it } from "vitest";

import { matchProviderId, PROVIDER_PRESETS } from "./meta";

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
