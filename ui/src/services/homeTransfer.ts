import request from "@/utils/request";

/**
 * Home 文件直连传输唯一封装（阶段3）：控制过 Java、字节直连 Python。
 *
 * 三步：apply 申请签名票 → 浏览器 PUT 直传 uploadUrl（票据在 URL 里，
 * 不带 Authorization）→ confirm 由 Java 核实哈希后标 ready。
 * purpose=skill-parse 直传即解析预览、不落正式位置，无 homePath 可核实，
 * 故不走 confirm，其 pending 记录由后端对账过期清理。
 */
export type HomeTransferPurpose =
  | "attachment"
  | "skill"
  | "skill-parse"
  | "avatar";

export type HomeTransferApplyResult = {
  fileId: string;
  homePath: string;
  uploadUrl: string;
  method?: string;
  maxBytes?: number;
};

/** Python 直传返回；字段随 purpose 不同（附件/技能安装/技能解析）。 */
export type HomeTransferDirectResult = {
  fileId?: string;
  purpose?: string;
  homePath?: string;
  path?: string;
  name?: string | null;
  size?: number | null;
  hash?: string;
  skillName?: string;
  mimeType?: string | null;
  description?: string | null;
  files?: string[];
  fileCount?: number;
  [key: string]: unknown;
};

export type HomeTransferConfirmResult = {
  fileId: string;
  purpose: string;
  sessionId?: string | null;
  name: string;
  homePath: string;
  size?: number | null;
  hash?: string | null;
  status: string;
  previewUrl?: string;
  downloadUrl?: string;
};

export type UploadFileResult = {
  fileId: string;
  purpose: HomeTransferPurpose;
  name?: string;
  homePath?: string;
  hash?: string;
  size?: number;
  skillName?: string;
  previewUrl?: string;
  downloadUrl?: string;
  direct: HomeTransferDirectResult;
  confirm?: HomeTransferConfirmResult;
};

function bodyMessage(body: unknown): string | undefined {
  if (!body || typeof body !== "object") {
    return undefined;
  }
  const record = body as Record<string, unknown>;
  for (const key of ["info", "message", "msg"]) {
    const value = record[key];
    if (typeof value === "string" && value.trim()) {
      return value;
    }
  }
  const detail = record.detail;
  if (typeof detail === "string" && detail.trim()) {
    return detail;
  }
  return bodyMessage(detail);
}

/** 任一步失败都抛带后端 info/message 的 Error，不吞原始业务文案。 */
function toUploadError(error: unknown, fallback: string): Error {
  const responseData = (error as { response?: { data?: unknown } })?.response
    ?.data;
  const message =
    bodyMessage(responseData) ||
    (error instanceof Error && error.message ? error.message : undefined);
  return new Error(message || fallback);
}

async function directUpload(
  uploadUrl: string,
  method: string,
  file: File
): Promise<HomeTransferDirectResult> {
  let response: Response;
  try {
    // 票据即凭证：不带 Authorization、不带 credentials。
    response = await fetch(uploadUrl, { method, body: file });
  } catch (error) {
    throw toUploadError(error, "文件直传失败，请稍后重试");
  }
  const text = await response.text().catch(() => "");
  let body: unknown;
  try {
    body = text ? JSON.parse(text) : undefined;
  } catch {
    body = undefined;
  }
  if (!response.ok) {
    throw new Error(
      bodyMessage(body) || `文件直传失败（HTTP ${response.status}）`
    );
  }
  return (body ?? {}) as HomeTransferDirectResult;
}

export async function uploadFile(
  file: File,
  purpose: HomeTransferPurpose,
  opts?: { sessionId?: string }
): Promise<UploadFileResult> {
  let apply: HomeTransferApplyResult;
  try {
    // request 拦截器已解包 Response 信封并注入鉴权，这里拿到的是 data。
    apply = (await request.post("/api/agent/file/transfer/apply", {
      purpose,
      name: file.name,
      size: file.size,
      ...(opts?.sessionId ? { sessionId: opts.sessionId } : {}),
    })) as unknown as HomeTransferApplyResult;
  } catch (error) {
    throw toUploadError(error, "申请上传票失败");
  }
  if (!apply?.fileId || !apply.uploadUrl) {
    throw new Error("申请上传票失败：后端未返回直传地址");
  }

  const direct = await directUpload(apply.uploadUrl, apply.method || "PUT", file);

  if (purpose === "skill-parse") {
    return {
      fileId: apply.fileId,
      purpose,
      name: direct.name ?? undefined,
      direct,
    };
  }

  let confirm: HomeTransferConfirmResult;
  try {
    confirm = (await request.post("/api/agent/file/transfer/confirm", {
      fileId: apply.fileId,
      // skill 的落点安装后才定（skills/<name>），以直传返回为准。
      homePath: direct.homePath || apply.homePath,
      hash: direct.hash,
    })) as unknown as HomeTransferConfirmResult;
  } catch (error) {
    throw toUploadError(error, "确认上传失败");
  }

  return {
    fileId: confirm.fileId || apply.fileId,
    purpose,
    name: confirm.name || direct.name || undefined,
    homePath: confirm.homePath || direct.homePath || apply.homePath,
    hash: confirm.hash || direct.hash,
    size: confirm.size ?? direct.size ?? file.size,
    skillName: direct.skillName,
    previewUrl: confirm.previewUrl,
    downloadUrl: confirm.downloadUrl,
    direct,
    confirm,
  };
}
