/** 模型接入页展示元数据 */

export type ProviderId = "openai" | "deepseek" | "moonshot" | "custom";

export type ProviderPreset = {
  id: ProviderId;
  label: string;
  baseUrl: string;
  completionsPath: string;
  keyHint: string;
};

/** 常用厂商预设：选中后自动填 baseUrl / path，key 仍手填 */
const DEFAULT_COMPLETIONS_PATH = "/chat/completions";

export const PROVIDER_PRESETS: ProviderPreset[] = [
  {
    id: "openai",
    label: "OpenAI",
    baseUrl: "https://api.openai.com/v1",
    completionsPath: DEFAULT_COMPLETIONS_PATH,
    keyHint: "platform.openai.com → API keys",
  },
  {
    id: "deepseek",
    label: "DeepSeek",
    baseUrl: "https://api.deepseek.com/v1",
    completionsPath: DEFAULT_COMPLETIONS_PATH,
    keyHint: "platform.deepseek.com",
  },
  {
    id: "moonshot",
    label: "Kimi / Moonshot",
    baseUrl: "https://api.moonshot.cn/v1",
    completionsPath: DEFAULT_COMPLETIONS_PATH,
    keyHint: "platform.moonshot.cn",
  },
  {
    id: "custom",
    label: "自定义",
    baseUrl: "",
    completionsPath: DEFAULT_COMPLETIONS_PATH,
    keyHint: "手填 Base URL 与 Key",
  },
];

export function matchProviderId(baseUrl?: string): ProviderId {
  const u = (baseUrl || "").trim().toLowerCase();
  if (!u) return "custom";
  const hit = PROVIDER_PRESETS.find(
    (p) => p.baseUrl && u.startsWith(p.baseUrl.toLowerCase())
  );
  return hit?.id ?? "custom";
}

/**
 * test_model 是联调/验收留下的脏数据：同一标识刷出十几条一模一样的卡。
 * 真实落库形状是 modelId=test_model_<nanoTime 时间戳>、modelName=gpt-4o-mini
 * （DAO 测试每跑一次刷一条），只精确匹配 "test_model" 永远命中不了。
 * 展示层只保留第一条（可选中编辑/删除，删掉后刷新会露出下一条），
 * 其余折叠计数；不删库、不动其他同名配置（modelId 本就允许重复）。
 */
const TEST_MODEL_RE = /^test_model(?:_\d+)?$/i;

export function collapseTestModelDuplicates<
  T extends { modelId?: string; modelName?: string },
>(models: T[]): { visible: T[]; hiddenCount: number } {
  const isTestModel = (m: T) =>
    TEST_MODEL_RE.test(m.modelId?.trim() ?? "") ||
    TEST_MODEL_RE.test(m.modelName?.trim() ?? "");
  let keptTestModel = false;
  let hiddenCount = 0;
  const visible = models.filter((m) => {
    if (!isTestModel(m)) return true;
    if (keptTestModel) {
      hiddenCount += 1;
      return false;
    }
    keptTestModel = true;
    return true;
  });
  return { visible, hiddenCount };
}

/**
 * modelUsage 是用途标记不是「默认模型」开关：库里普通模型混着
 * default/缺省的（schema 默认）/默认/默认模型/空，全不挂徽标；
 * 只有备用与自定义用途才标例外情况。
 */
const ORDINARY_MODEL_USAGE = new Set([
  "default",
  "缺省的",
  "缺省",
  "默认",
  "默认模型",
]);

export function modelUsageBadgeLabel(modelUsage?: string): string | null {
  const normalized = (modelUsage ?? "").trim();
  const lower = normalized.toLowerCase();
  if (!normalized || ORDINARY_MODEL_USAGE.has(lower)) return null;
  if (["fallback", "backup", "备用", "备用模型"].includes(lower)) return "备用";
  return normalized;
}
