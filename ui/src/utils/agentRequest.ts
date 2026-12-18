import { normalizeFileUrlForBrowser } from "@/utils/fileUrl";

/**
 * Agent SSE 请求体适配器。
 *
 * <p>该模块把页面输入和附件引用转换为 Cute 后端契约，集中处理协作模式
 * 标识和浏览器可访问 URL，避免组件层重复维护协议字段。</p>
 */
export type AgentSessionFile = {
  slot?: number
  kind?: "image" | "file"
  fileName: string
  ossUrl?: string
  domainUrl?: string
  fileSize?: number
  fileType?: string
  resourceKey?: string
  mimeType?: string | null
  originFileName?: string
  relativePath?: string
}

type BuildAgentStreamRequestInput = {
  sessionId: string
  requestId: string
  /** 客户端幂等命令 ID；ACK 丢失后用它和 requestId 对账。 */
  commandId?: string
  message: string
  collaborationMode: "normal" | "cluster"
  agentKey?: string | null
  files?: CHAT.TFile[]
  /** modelId 或上游 modelName */
  model?: string
  thinking?: boolean
  thinkingEffort?: string
  /** 本轮强制进入 plan mode */
  forcePlanMode?: boolean
}

const resolvePreviewUrl = (file: CHAT.TFile) =>
  normalizeFileUrlForBrowser(file.previewUrl || file.url || file.downloadUrl || "")

const resolveDownloadUrl = (file: CHAT.TFile) =>
  normalizeFileUrlForBrowser(file.downloadUrl || file.previewUrl || file.url || "")

/**
 * 把当前轮上传附件转换为后端可直接消费的 sessionFiles 结构。
 */
export const mapSessionFiles = (files?: CHAT.TFile[]): AgentSessionFile[] => {
  if (!files?.length) {
    return []
  }

  return files
    .filter((file): file is CHAT.TFile => Boolean(file?.name))
    .map((file) => ({
      fileName: file.name,
      slot: file.slot,
      kind: file.assetKind,
      ossUrl: resolveDownloadUrl(file),
      domainUrl: resolvePreviewUrl(file),
      fileSize: file.size,
      fileType: file.type,
      resourceKey: file.resourceKey,
      mimeType: file.mimeType,
      originFileName: file.originFileName,
      relativePath: file.relativePath,
    }))
}

/**
 * 统一组装 Cute SSE 请求，避免协议细节散落在组件里。
 */
export const buildAgentStreamRequest = ({
  sessionId,
  requestId,
  commandId,
  message,
  collaborationMode,
  agentKey,
  files,
  model,
  thinking,
  thinkingEffort,
  forcePlanMode,
}: BuildAgentStreamRequestInput) => {
  const sessionFiles = mapSessionFiles(files)
  const modelRef = model?.trim()
  const effort = thinkingEffort?.trim()
  const normalizedAgentKey = agentKey?.trim()

  return {
    sessionId,
    requestId,
    ...(commandId?.trim() ? { commandId: commandId.trim() } : {}),
    query: message,
    collaborationMode,
    ...(collaborationMode === "normal" && normalizedAgentKey
      ? { agentKey: normalizedAgentKey }
      : {}),
    ...(sessionFiles.length ? { sessionFiles } : {}),
    ...(modelRef ? { model: modelRef } : {}),
    ...(thinking !== undefined ? { thinking } : {}),
    ...(thinking && effort ? { thinkingEffort: effort } : {}),
    ...(forcePlanMode ? { forcePlanMode: true } : {}),
  }
}
