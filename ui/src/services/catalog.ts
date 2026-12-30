import api from "./index";
import { uploadFile } from "./homeTransfer";

export interface CatalogModelRecord {
  modelId: string;
  modelName: string;
  modelType?: string;
  modelUsage?: string;
  supportsThinking?: number;
  supportsImage?: number;
  contextWindow?: number | null;
  status?: number;
}

export interface CatalogSubAgentRecord {
  agentKey: string;
  displayName?: string;
  whenToUse: string;
  toolSummary?: string[];
  toolPolicyMode?: "inherit" | "custom";
  maxSteps?: number | null;
  status?: number;
}

export interface CatalogSkillRecord {
  name: string;
  description?: string | null;
  sourceSummary?: string | null;
  status?: number;
}

export interface CatalogMcpRecord {
  mcpId: string;
  mcpName: string;
  transportType: string;
  status?: number;
}

export interface CatalogCapabilitiesRecord {
  skills: CatalogSkillRecord[];
  mcps: CatalogMcpRecord[];
}

export interface CatalogModelCreatePayload {
  apiId?: string;
  baseUrl: string;
  apiKey: string;
  completionsPath?: string;
  embeddingsPath?: string;
  modelId: string;
  modelName: string;
  modelType?: string;
  modelUsage?: string;
  supportsThinking?: number;
  supportsImage?: number;
  contextWindow?: number | null;
  status?: number;
}

export interface CatalogSubAgentCreatePayload {
  agentKey: string;
  displayName?: string;
  whenToUse: string;
  systemPrompt: string;
  allowedTools?: string[];
  disallowedTools?: string[];
  toolPolicyMode?: "inherit" | "custom";
  deferredTools?: string[];
  maxSteps?: number | null;
  status?: number;
}

export interface CatalogMcpCreatePayload {
  mcpId: string;
  mcpName: string;
  transportType: string;
  transportConfig?: string;
  clientScope?: "SHARED" | "PER_REQUEST" | "CUSTOM";
  requiredCapabilities?: Array<"TOOLS" | "RESOURCES" | "PROMPTS" | "COMPLETIONS">;
  cooldownSeconds?: number;
  requestTimeout?: number;
  status?: number;
}

export interface CatalogSkillPackagePreview {
  name: string;
  description?: string | null;
  contentPreview?: string;
  extraFiles?: string[];
  nameTaken?: boolean;
}

export interface CatalogSkillCreatePayload {
  name?: string;
  description?: string;
  content: string;
}

const CATALOG_BASE = "/api/v1/catalog";

export const catalogApi = {
  listModels: () =>
    api.get<CatalogModelRecord[]>(
      `${CATALOG_BASE}/models`
    ) as unknown as Promise<CatalogModelRecord[]>,

  createModel: (payload: CatalogModelCreatePayload) =>
    api.post<boolean>(`${CATALOG_BASE}/models`, payload) as unknown as Promise<boolean>,

  listSubAgents: () =>
    api.get<CatalogSubAgentRecord[]>(
      `${CATALOG_BASE}/sub-agents`
    ) as unknown as Promise<CatalogSubAgentRecord[]>,

  createSubAgent: (payload: CatalogSubAgentCreatePayload) =>
    api.post<boolean>(`${CATALOG_BASE}/sub-agents`, payload) as unknown as Promise<boolean>,

  listCapabilities: () =>
    api.get<CatalogCapabilitiesRecord>(
      `${CATALOG_BASE}/capabilities`
    ) as unknown as Promise<CatalogCapabilitiesRecord>,

  createMcp: (payload: CatalogMcpCreatePayload) =>
    api.post<boolean>(`${CATALOG_BASE}/mcps`, payload) as unknown as Promise<boolean>,

  parseSkillPackage: async (
    file: File,
  ): Promise<CatalogSkillPackagePreview> => {
    // 与 skillAdmin 同走直连解析；后端不回 contentPreview/nameTaken，
    // nameTaken 用能力列表补判（普通用户同名拦截依赖它）。
    const { direct } = await uploadFile(file, "skill-parse");
    const name = direct.name || "";
    let nameTaken: boolean | undefined;
    try {
      const capabilities = (await api.get<CatalogCapabilitiesRecord>(
        `${CATALOG_BASE}/capabilities`,
      )) as unknown as CatalogCapabilitiesRecord;
      nameTaken = capabilities.skills.some((skill) => skill.name === name);
    } catch {
      nameTaken = undefined;
    }
    return {
      name,
      description: direct.description ?? null,
      extraFiles: direct.files,
      nameTaken,
    };
  },

  uploadSkill: async (file: File): Promise<CatalogSkillRecord> => {
    // 直连安装同名覆盖；普通用户入口的同名拦截靠预览 nameTaken。
    const result = await uploadFile(file, "skill");
    return {
      name: result.skillName || result.direct.name || "",
      description: result.direct.description ?? null,
    };
  },

  createSkill: (payload: CatalogSkillCreatePayload) =>
    api.post<CatalogSkillRecord>(
      `${CATALOG_BASE}/skills/create`,
      payload,
    ) as unknown as Promise<CatalogSkillRecord>,

  importSkill: (url: string) =>
    api.post<CatalogSkillRecord>(
      `${CATALOG_BASE}/skills/import-url`,
      { url },
    ) as unknown as Promise<CatalogSkillRecord>,
};
