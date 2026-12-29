import { DEVICE_ID } from "@/lib/deviceId";
import { uploadFile } from "./homeTransfer";
import { resolveServiceBaseUrl } from "@/utils/origin";
import { getAccessToken } from "@/stores/auth";

// 对话附件上传契约；返回的稳定资源引用会进入聊天附件和后续工具调用。
export type UploadedConversationFile = {
  name: string;
  url: string;
  type: string;
  size: number;
  previewUrl?: string;
  downloadUrl?: string;
  resourceKey?: string;
  mimeType?: string | null;
  originFileName?: string;
  relativePath?: string;
};

export const agentFileApi = {
  uploadConversationFile: async (
    sessionId: string,
    file: File
  ): Promise<UploadedConversationFile> => {
    // 旧 multipart 已下线：走直连三步，relativePath 即 Home 相对路径。
    const result = await uploadFile(file, "attachment", { sessionId });
    const homePath = result.homePath || "";
    return {
      name: result.name || file.name,
      url: result.previewUrl || result.downloadUrl || "",
      type: file.name.split(".").pop()?.toLowerCase() || "",
      size: result.size ?? file.size,
      previewUrl: result.previewUrl,
      downloadUrl: result.downloadUrl,
      resourceKey: homePath || undefined,
      mimeType: file.type || result.direct.mimeType || null,
      originFileName: file.name,
      relativePath: homePath,
    };
  },

  downloadWorkspaceArchive: async (sessionId: string): Promise<void> => {
    const base = resolveServiceBaseUrl(SERVICE_BASE_URL);
    const token = getAccessToken();
    const response = await fetch(
      `${base}/api/agent/workspace/${encodeURIComponent(sessionId)}/archive`,
      {
        credentials: "include",
        headers: {
          "X-Device-Id": DEVICE_ID,
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
      }
    );
    if (!response.ok) {
      if (response.status === 403) {
        throw new Error("无权下载该工作区");
      }
      throw new Error("工作区打包失败");
    }
    const blob = await response.blob();
    const objectUrl = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = objectUrl;
    link.download = `workspace-${sessionId}.zip`;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    URL.revokeObjectURL(objectUrl);
  },
};
