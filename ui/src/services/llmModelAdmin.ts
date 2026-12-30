import api from "./index";

/**
 * 模型接入管理 API（对齐后端 AiClientApi / AiClientModel Admin）。
 * 写库后后端 LlmModelCatalog 会 invalidate，下一请求即可热切换。
 */

export interface LlmApiRecord {
  id?: number;
  apiId: string;
  baseUrl: string;
  apiKey?: string;
  /** chat_completions | responses；旧配置缺省时按 responses 处理 */
  apiMode?: "chat_completions" | "responses";
  completionsPath?: string;
  responsesPath?: string;
  embeddingsPath?: string;
  status?: number;
}

export type ResponsesProbeStatus =
  | "NOT_REQUIRED"
  | "NOT_CHECKED"
  | "PASSED"
  | "FAILED";

export type McpClientScope = "SHARED" | "PER_REQUEST" | "CUSTOM";
export type McpCapability = "TOOLS" | "RESOURCES" | "PROMPTS" | "COMPLETIONS";

export interface LlmModelRecord {
  id?: number;
  modelId: string;
  apiId: string;
  modelName: string;
  modelType?: string;
  modelUsage?: string;
  /** 0/1 是否支持深度思考 */
  supportsThinking?: number;
  /** 0/1 是否支持图片输入 */
  supportsImage?: number;
  /** 上下文窗口 token */
  contextWindow?: number | null;
  /** Responses 模型级探测状态 */
  responsesProbeStatus?: ResponsesProbeStatus;
  responsesProbeAt?: string;
  responsesProbeError?: string | null;
  status?: number;
}

export interface LlmModelUpsertPayload {
  /** 配置行主键；更新时使用，新增时为空 */
  id?: number;
  /** 模型引用标识，可与上游模型名相同且允许重复 */
  modelId: string;
  /** 上游模型名（发给厂商的 model） */
  modelName: string;
  baseUrl: string;
  apiKey: string;
  apiMode?: "chat_completions" | "responses";
  completionsPath?: string;
  responsesPath?: string;
  embeddingsPath?: string;
  modelType?: string;
  modelUsage?: string;
  supportsThinking?: number;
  supportsImage?: number;
  contextWindow?: number | null;
  status?: number;
  /** 复用已有 apiId；空则用 api-{modelId}，冲突时自动生成新 ID */
  apiId?: string;
}

type LlmModelWritePayload = Omit<LlmModelUpsertPayload, "baseUrl" | "apiKey">;

export function isFallbackModelUsage(value?: string) {
  const normalized = value?.trim().toLowerCase();
  return (
    normalized === "fallback" ||
    normalized === "backup" ||
    normalized === "备用" ||
    normalized === "备用模型"
  );
}

const API_BASE = "/api/v1/admin/ai-client-api";
const MODEL_BASE = "/api/v1/admin/ai-client-model";

/**
 * 本服务的唯一调用方是模型管理页，它对每个失败都自己 toast 一次。
 * 这里全部 silent 关掉 request 拦截器的全局 toast，否则同一次失败
 * 弹两条（拦截器一条 + 页面 catch 一条）。
 */
const SILENT = { silent: true } as const;

/** 测试/探测限时：超时抛错让页面退出「测试中」态，不无限占位。 */
export function withTimeout<T>(promise: Promise<T>, ms: number, label: string): Promise<T> {
  return Promise.race([
    promise,
    new Promise<never>((_, reject) =>
      setTimeout(() => reject(new Error(`${label}超时（${Math.round(ms / 1000)} 秒），请重试`)), ms)
    ),
  ]);
}

/** 后端 update 对「记录不存在」回的明确文案；只有它才允许 fallback create。 */
export function isNotFoundError(error: unknown): boolean {
  const message = error instanceof Error ? error.message : String(error ?? "");
  return /未找到|不存在|not found/i.test(message);
}

export const llmModelAdminApi = {
  listApis: () =>
    api.get<LlmApiRecord[]>(`${API_BASE}/query-all`, undefined, SILENT) as unknown as Promise<
      LlmApiRecord[]
    >,

  listEnabledApis: () =>
    api.get<LlmApiRecord[]>(`${API_BASE}/query-enabled`, undefined, SILENT) as unknown as Promise<
      LlmApiRecord[]
    >,

  listModels: () =>
    api.get<LlmModelRecord[]>(`${MODEL_BASE}/query-all`, undefined, SILENT) as unknown as Promise<
      LlmModelRecord[]
    >,

  listEnabledModels: () =>
    api.get<LlmModelRecord[]>(
      `${MODEL_BASE}/query-enabled`,
      undefined,
      SILENT
    ) as unknown as Promise<LlmModelRecord[]>,

  createApi: (payload: LlmApiRecord) =>
    api.post<boolean>(`${API_BASE}/create`, payload, SILENT) as unknown as Promise<boolean>,

  updateApi: (payload: LlmApiRecord) =>
    api.put<boolean>(
      `${API_BASE}/update-by-api-id`,
      payload,
      SILENT
    ) as unknown as Promise<boolean>,

  deleteApi: (apiId: string) =>
    api.delete<boolean>(
      `${API_BASE}/delete-by-api-id/${encodeURIComponent(apiId)}`,
      undefined,
      SILENT
    ) as unknown as Promise<boolean>,

  createModel: (payload: LlmModelWritePayload) =>
    api.post<boolean>(
      `${MODEL_BASE}/create`,
      payload,
      SILENT
    ) as unknown as Promise<boolean>,

  updateModel: (payload: LlmModelWritePayload) =>
    api.put<boolean>(
      `${MODEL_BASE}/update-by-id`,
      payload,
      SILENT
    ) as unknown as Promise<boolean>,

  deleteModel: (id: number) =>
    api.delete<boolean>(
      `${MODEL_BASE}/delete-by-id/${id}`,
      undefined,
      SILENT
    ) as unknown as Promise<boolean>,

  /** 真发一次极小请求测选中的具体模型配置 */
  testConnectionById: (id: number) =>
    withTimeout(
      api.post<{ ok: boolean; ms: number; message?: string }>(
        `${MODEL_BASE}/test-by-id/${id}`,
        undefined,
        SILENT
      ) as unknown as Promise<{ ok: boolean; ms: number; message?: string }>,
      30_000,
      "测试连接"
    ),

  probeResponsesById: (id: number) =>
    withTimeout(api.post<{
      modelId: string;
      apiId: string;
      status: ResponsesProbeStatus;
      probedAt: string;
      error: string | null;
      ok: boolean;
      ms: number;
      message?: string;
    }>(`${MODEL_BASE}/probe-responses-by-id/${id}`, undefined, SILENT) as unknown as Promise<{
      modelId: string;
      apiId: string;
      status: ResponsesProbeStatus;
      probedAt: string;
      error: string | null;
      ok: boolean;
      ms: number;
      message?: string;
    }>, 30_000, "Responses 探测"),

  /**
   * 一次提交：写 API 凭据 + 模型绑定。
   * 编辑时若 apiKey 含 • 或为空则先拉旧 API 保留原 key。
   */
  upsertBinding: async (
    payload: LlmModelUpsertPayload,
    options?: { isNew?: boolean; existingApiKey?: string }
  ) => {
    const requestedApiId = (payload.apiId || `api-${payload.modelId}`)
      .trim()
      .slice(0, 64);
    let apiId = requestedApiId;
    if (options?.isNew && !payload.apiId) {
      const existingApis = await llmModelAdminApi.listApis();
      if (existingApis.some((api) => api.apiId === apiId)) {
        const suffix = `-${Date.now().toString(36)}`;
        apiId = `${apiId.slice(0, Math.max(1, 64 - suffix.length))}${suffix}`;
      }
    }
    const keepKey =
      !payload.apiKey ||
      payload.apiKey.includes("•") ||
      payload.apiKey.includes("*");
    const apiKey = keepKey
      ? options?.existingApiKey || payload.apiKey
      : payload.apiKey;

    if (!apiKey?.trim()) {
      throw new Error("API Key 不能为空");
    }

    const apiBody: LlmApiRecord = {
      apiId,
      baseUrl: payload.baseUrl.trim(),
      apiKey: apiKey.trim(),
      apiMode: payload.apiMode ?? "responses",
      completionsPath: payload.completionsPath?.trim() || "/chat/completions",
      responsesPath: payload.responsesPath?.trim() || undefined,
      embeddingsPath: payload.embeddingsPath?.trim() || "/embeddings",
      status: 1,
    };

    const modelBody: LlmModelWritePayload = {
      id: payload.id,
      modelId: payload.modelId.trim(),
      apiId,
      modelName: payload.modelName.trim(),
      modelType: payload.modelType?.trim() || "openai",
      modelUsage: payload.modelUsage?.trim() || "default",
      supportsThinking: payload.supportsThinking ?? 0,
      supportsImage: payload.supportsImage ?? 0,
      contextWindow: payload.contextWindow ?? null,
      status: payload.status ?? 1,
    };

    if (options?.isNew) {
      await llmModelAdminApi.createApi(apiBody);
      await llmModelAdminApi.createModel(modelBody);
    } else {
      if (payload.id == null) {
        throw new Error("模型配置缺少记录 ID");
      }
      // 只对「记录不存在」fallback create：其它失败（重名、缺迁移、
      // 数据库连不上等）原样抛给页面报根因，不能吞掉再 create 一次
      // 把真因盖成「已存在」之类的二次错误。
      try {
        await llmModelAdminApi.updateApi(apiBody);
      } catch (error) {
        if (!isNotFoundError(error)) throw error;
        await llmModelAdminApi.createApi(apiBody);
      }
      try {
        await llmModelAdminApi.updateModel(modelBody);
      } catch (error) {
        if (!isNotFoundError(error)) throw error;
        await llmModelAdminApi.createModel(modelBody);
      }
    }
    return {
      apiId,
      modelId: modelBody.modelId,
    };
  },
};
