import api from "./index";
import type { CatalogMcpCreatePayload } from "./catalog";

export type McpRecord = CatalogMcpCreatePayload & {
  id?: number;
};

export type McpPromptArgument = {
  name: string;
  description?: string;
  required?: boolean;
};

export type McpPromptInfo = {
  mcpId: string;
  serverKey: string;
  name: string;
  title?: string;
  description?: string;
  arguments?: McpPromptArgument[];
};

export type McpPromptResult = {
  mcpId: string;
  promptName: string;
  description?: string;
  messagesJson: string;
};

export type McpRuntimeStatus = {
  mcpId: string;
  state: "ACTIVE" | "INACTIVE" | "COOLDOWN" | "UNKNOWN";
  negotiatedProtocol?: string;
  capabilities?: string[];
  missingRequiredCapabilities?: string[];
  reasonCode?: string;
  reason?: string;
  cooldownRetryAt?: string;
};

const BASE = "/api/v1/admin/ai-client-tool-mcp";
const RUNTIME_BASE = "/api/v1/admin/mcp";

export const mcpAdminApi = {
  list: () =>
    api.get<McpRecord[]>(`${BASE}/query-all`) as unknown as Promise<McpRecord[]>,

  create: (payload: McpRecord) =>
    api.post<boolean>(`${BASE}/create`, payload) as unknown as Promise<boolean>,

  update: (payload: McpRecord) =>
    api.put<boolean>(
      `${BASE}/update-by-mcp-id`,
      payload
    ) as unknown as Promise<boolean>,

  remove: (mcpId: string) =>
    api.delete<boolean>(
      `${BASE}/delete-by-mcp-id/${encodeURIComponent(mcpId)}`
    ) as unknown as Promise<boolean>,

  listPrompts: (mcpId: string) =>
    api.get<McpPromptInfo[]>(
      `${RUNTIME_BASE}/${encodeURIComponent(mcpId)}/prompts`
    ) as unknown as Promise<McpPromptInfo[]>,

  getPrompt: (mcpId: string, name: string, args: Record<string, unknown>) =>
    api.post<McpPromptResult>(
      `${RUNTIME_BASE}/${encodeURIComponent(mcpId)}/prompts/get`,
      { name, arguments: args }
    ) as unknown as Promise<McpPromptResult>,

  completePromptArgument: (
    mcpId: string,
    promptName: string,
    argumentName: string,
    value: string
  ) =>
    api.post<{ values: string[]; total?: number; hasMore?: boolean }>(
      `${RUNTIME_BASE}/${encodeURIComponent(mcpId)}/completions`,
      { promptName, argumentName, value }
    ) as unknown as Promise<{
      values: string[];
      total?: number;
      hasMore?: boolean;
    }>,

  runtimeStatus: (mcpId: string) =>
    api.get<McpRuntimeStatus>(
      `${RUNTIME_BASE}/${encodeURIComponent(mcpId)}/runtime-status`
    ) as unknown as Promise<McpRuntimeStatus>,
};
