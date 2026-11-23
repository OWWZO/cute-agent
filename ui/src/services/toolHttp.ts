/**
 * cute-tool 管理接口的共享传输层。
 *
 * 只收敛 MRAG / SOP 两个 service 里逐行相同的「地址归一、形状读取、错误文案、响应解析」，
 * 不接管业务码判定：MRAG 要求 `code === 200`，SOP 允许裸 `data`，策略留在各自 service。
 */
import { normalizeToolBaseUrlForBrowser } from "@/utils/fileUrl";

export function normalizeToolBaseUrl(toolBaseUrl: string): string {
  return normalizeToolBaseUrlForBrowser(toolBaseUrl || "");
}

export function toRecord(value: unknown): Record<string, unknown> {
  if (value && typeof value === "object") {
    return value as Record<string, unknown>;
  }
  return {};
}

export function resolveResponseMessage(
  rawResponse: unknown,
  fallbackMessage: string
): string {
  if (typeof rawResponse === "string" && rawResponse.trim()) {
    return rawResponse;
  }

  const record = toRecord(rawResponse);
  const message = record.message || record.detail || record.msg || record.info;
  if (typeof message === "string" && message.trim()) {
    return message;
  }
  return fallbackMessage;
}

/** 空响应体返回空串；调用方按各自协议决定是否归一为 `{}`。 */
export async function parseResponseBody(response: Response): Promise<unknown> {
  const rawText = await response.text();
  if (!rawText) {
    return "";
  }

  try {
    return JSON.parse(rawText) as Record<string, unknown>;
  } catch {
    return rawText;
  }
}

export async function postToolJson(
  toolBaseUrl: string,
  path: string,
  body: Record<string, unknown>
): Promise<{ response: Response; raw: unknown }> {
  const response = await fetch(`${normalizeToolBaseUrl(toolBaseUrl)}${path}`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(body),
  });
  const raw = await parseResponseBody(response);
  return { response, raw };
}
