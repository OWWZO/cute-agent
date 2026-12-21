import type { ConversationRow } from "@/conversation/protocol/rows";
import { normalizeTaskFile } from "@/utils/taskArtifacts";

export type DeepSearchReportMatch = {
  rowId: string;
  fileName: string;
  file?: CHAT.TFile;
};

function reportNameFromToolPayload(payload: {
  input?: unknown;
  inputText?: string;
}): string {
  const input =
    payload.input && typeof payload.input === "object"
      ? (payload.input as Record<string, unknown>)
      : undefined;
  if (input) {
    const name = String(input.reportFileName || input.report_file_name || "").trim();
    if (name) {
      return name;
    }
  }
  const raw = String(payload.inputText || "").trim();
  if (!raw.startsWith("{")) {
    return "";
  }
  try {
    const parsed = JSON.parse(raw) as Record<string, unknown>;
    return String(parsed.reportFileName || parsed.report_file_name || "").trim();
  } catch {
    return "";
  }
}

function fileFromArtifactPayload(
  payload: {
    path?: string;
    title?: string;
    previewUrl?: string;
    downloadUrl?: string;
    size?: number;
    resourceKey?: string;
  },
  sessionId: string
): CHAT.TFile | null {
  const path = String(payload.path || "").trim();
  const name = String(payload.title || path).trim();
  if (!name && !path) {
    return null;
  }
  return normalizeTaskFile(
    {
      name,
      relativePath: path || name,
      previewUrl: payload.previewUrl,
      downloadUrl: payload.downloadUrl,
      fileSize: payload.size,
      resourceKey: payload.resourceKey,
    },
    { sessionId }
  );
}

/**
 * 解析当前会话的 DeepSearch 报告。
 *
 * <p>运行中工具行带 artifacts，可直接拿到预览地址；轮次完成后 summary 投影会
 * 隐藏执行轨迹（toolCall 行），因此还要识别带 {@code toolName=deep_search} 的
 * 产物行，并保留已见到的报告名从会话文件清单回退匹配，避免右侧停在空的
 * deep_search 任务 tab。</p>
 */
export function resolveDeepSearchReport(params: {
  rows: ConversationRow[];
  workspaceFiles: CHAT.TFile[];
  sessionId: string;
  rememberedName?: string;
}): DeepSearchReportMatch | undefined {
  const { rows, workspaceFiles, sessionId, rememberedName } = params;
  for (let index = rows.length - 1; index >= 0; index -= 1) {
    const row = rows[index];
    if (row.kind !== "toolCall") {
      continue;
    }
    const payload = row.payload;
    const isDeepSearch =
      payload.toolName === "deep_search" ||
      payload.output?.display?.kind === "deep_search";
    if (!isDeepSearch) {
      continue;
    }
    const requestedName = reportNameFromToolPayload(payload);
    const artifacts = (payload.artifacts || []) as Array<Record<string, unknown>>;
    const artifact =
      artifacts.find((file) => {
        const name = String(file.name || file.path || file.relativePath || "");
        return requestedName
          ? name === requestedName
          : name.toLowerCase().endsWith(".md");
      }) ||
      artifacts.find((file) =>
        String(file.name || file.relativePath || "")
          .toLowerCase()
          .endsWith(".md")
      ) ||
      artifacts.find((file) => !file.missing);
    const fileName =
      requestedName ||
      String(artifacts.find((file) => file.name)?.name || "").trim();
    const file = artifact
      ? normalizeTaskFile(artifact, { sessionId })
      : null;
    const previewable = file && !file.missing && file.url ? file : undefined;
    if (fileName || previewable) {
      return {
        rowId: row.rowId,
        fileName: fileName || previewable?.name || "",
        file: previewable,
      };
    }
  }

  for (let index = rows.length - 1; index >= 0; index -= 1) {
    const row = rows[index];
    if (row.kind !== "artifact" || row.payload?.fileListOnly) {
      continue;
    }
    const payload = row.payload;
    const name = String(payload.title || payload.path || "").trim();
    const isDeepSearchArtifact =
      payload.toolName === "deep_search" ||
      (Boolean(rememberedName) && name === rememberedName);
    if (!isDeepSearchArtifact) {
      continue;
    }
    const file = fileFromArtifactPayload(payload, sessionId);
    const previewable = file && !file.missing && file.url ? file : undefined;
    const fileName = name || previewable?.name || "";
    if (fileName || previewable) {
      return {
        rowId: String(row.parentRowId || row.rowId),
        fileName: fileName || previewable?.name || "",
        file: previewable,
      };
    }
  }

  const name = rememberedName?.trim();
  if (!name) {
    return undefined;
  }
  const workspaceFile = workspaceFiles.find(
    (candidate) =>
      candidate.name === name ||
      candidate.originFileName === name ||
      candidate.relativePath === name
  );
  if (!workspaceFile) {
    return undefined;
  }
  return {
    rowId: `workspace:${name}`,
    fileName: name,
    file: workspaceFile,
  };
}
