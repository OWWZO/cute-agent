import { describe, expect, it } from "vitest";
import {
  buildContextMeterKinds,
  formatPercent,
  formatTokenCount,
  resolveContextMeterModel,
} from "./contextMeterModel";

describe("contextMeterModel", () => {
  it("按字符占比生成分项，并把 completion 放到 reply 项", () => {
    const usage = {
      max: 100_000,
      used: 1_200,
      promptTokens: 1_000,
      completionTokens: 200,
      breakdown: [
        { source: "messages", chars: 400, tokens: 400 },
        { source: "system_prompt", chars: 600, tokens: 600 },
      ],
    };

    const kinds = buildContextMeterKinds(usage);
    expect(kinds.map((kind) => kind.id)).toEqual(["chat", "sys"]);
    expect(kinds[0].percent).toBeCloseTo(0.4);
    expect(kinds[1].percent).toBeCloseTo(0.6);

    const model = resolveContextMeterModel(usage, null, false);
    expect(model.used).toBe(1_200);
    expect(model.kinds.map((kind) => kind.id)).toEqual(["chat", "sys", "reply"]);
    expect(model.kinds.find((kind) => kind.id === "reply")?.tokens).toBe(200);
    expect(model.kinds.reduce((sum, kind) => sum + kind.tokens, 0)).toBe(
      model.used
    );
    expect(model.kinds[0].percent).toBeCloseTo(400 / 1_200);
    expect(model.kinds[1].percent).toBeCloseTo(600 / 1_200);
    expect(model.kinds[2].percent).toBeCloseTo(200 / 1_200);
    expect(model.roomTokens).toBe(98_800);
  });

  it("把估算分项按实测 promptTokens 归一化，分项加 reply 等于 used", () => {
    const usage = {
      max: 1_000_000,
      used: 19_260,
      promptTokens: 19_240,
      completionTokens: 20,
      breakdown: [
        { source: "system_prompt", chars: 18_530, tokens: 7_219 },
        { source: "meta_user_context", chars: 53, tokens: 19 },
        { source: "skills", chars: 2_974, tokens: 1_059 },
        { source: "messages", chars: 16, tokens: 11 },
        { source: "system_tool_schemas", chars: 33_574, tokens: 8_442 },
      ],
    };

    const model = resolveContextMeterModel(usage, null, false);
    const inputTokens = model.kinds
      .filter((kind) => kind.id !== "reply")
      .reduce((sum, kind) => sum + kind.tokens, 0);
    const total = model.kinds.reduce((sum, kind) => sum + kind.tokens, 0);

    expect(inputTokens).toBe(19_240);
    expect(total).toBe(19_260);
    expect(total).toBe(model.used);
    expect(model.kinds.reduce((sum, kind) => sum + kind.percent, 0)).toBeCloseTo(
      1
    );
    expect(model.kinds.find((kind) => kind.id === "reply")?.percent).toBeCloseTo(
      20 / 19_260
    );
    expect(model.kinds.find((kind) => kind.id === "reply")?.name).toBe(
      "最终回复"
    );
    expect(model.kinds.find((kind) => kind.id === "other")?.name).toBe("环境");
  });

  it("把智能界面和长期记忆拆成独立分栏", () => {
    const usage = {
      max: 100_000,
      used: 1_000,
      promptTokens: 1_000,
      completionTokens: 0,
      breakdown: [
        { source: "system_prompt", chars: 100, tokens: 100 },
        { source: "openui_protocol", chars: 400, tokens: 400 },
        { source: "long_term_memory", chars: 300, tokens: 300 },
        { source: "skills", chars: 200, tokens: 200 },
      ],
    };

    const model = resolveContextMeterModel(usage, null, false);
    expect(model.kinds.map((kind) => kind.id)).toEqual([
      "sys",
      "openui",
      "ltm",
      "skills",
    ]);
    expect(model.kinds.map((kind) => kind.name)).toEqual([
      "系统提示词",
      "智能界面",
      "长期记忆",
      "技能",
    ]);
    expect(model.kinds.reduce((sum, kind) => sum + kind.tokens, 0)).toBe(1_000);
  });

  it("极小但非零的占比显示为 <0.1%，token 小于 1000 时显示整数", () => {
    expect(formatPercent(0)).toBe("0%");
    expect(formatPercent(0.0005)).toBe("<0.1%");
    expect(formatPercent(0.00104)).toBe("0.1%");
    expect(formatTokenCount(13)).toBe("13");
    expect(formatTokenCount(20)).toBe("20");
    expect(formatTokenCount(999)).toBe("999");
    expect(formatTokenCount(1_000)).toBe("1.0K");
    expect(formatTokenCount(19_260)).toBe("19.3K");
  });

  it("没有 breakdown 时不再伪造未分类", () => {
    const model = resolveContextMeterModel(
      {
        max: 100_000,
        used: 50_502,
        promptTokens: 50_046,
        completionTokens: 456,
        history: 1_000,
        tools: 300,
        sys: 200,
      },
      null,
      false
    );
    expect(model.used).toBe(50_502);
    expect(model.kinds).toEqual([]);
  });

  it("优先使用后端 used，而不是重新覆盖 promptTokens", () => {
    const model = resolveContextMeterModel(
      {
        max: 100_000,
        used: 50_502,
        promptTokens: 50_046,
        completionTokens: 456,
        breakdown: [{ source: "messages", chars: 10, tokens: 10 }],
      },
      null,
      false
    );
    expect(model.used).toBe(50_502);
  });

  it("压缩预览后分项合计仍等于 used", () => {
    const usage = {
      max: 100_000,
      used: 1_200,
      promptTokens: 1_000,
      completionTokens: 200,
      breakdown: [
        { source: "messages", chars: 400, tokens: 400 },
        { source: "system_prompt", chars: 600, tokens: 600 },
      ],
    };
    const model = resolveContextMeterModel(usage, null, true);
    expect(model.used).toBe(1_088);
    expect(model.kinds.reduce((sum, kind) => sum + kind.tokens, 0)).toBe(
      model.used
    );
  });
});
