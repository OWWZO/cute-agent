// MRag 工作区 类型定义（架构降熵 P0 批次4 从页面目录下沉到 services）。
// services 此前反向 import 页面 types（services→pages 反向边）；
// 类型归 services 所有，页面经原 types.ts 的 re-export 继续引用，
// 页面内部文件零改动。新增类型直接加在这里，不要再加回页面 types.ts。

export type MRagFileStatus = "PENDING" | "RUNNING" | "SUCCESS" | "FAILED" | "UNKNOWN";

export type MRagSourceType = "file" | "url";

export type MRagFullContentStatus =
  | "IDLE"
  | "READY"
  | "PROCESSING"
  | "FAILED"
  | "UNAVAILABLE";

export type MRagWorkspaceStoredState = {
  toolBaseUrl: string;
  selectedKnowledgeBaseId: string;
};

export type MRagSessionSummary = {
  sessionId: string;
  title: string;
  kbScope: string[];
  coverKbId: string;
  latestQuestion: string;
  latestAnswerPreview: string;
  turnCount: number;
  status: string;
  createdAt: string;
  updatedAt: string;
};

export type MRagTurn = {
  turnId: string;
  sessionId: string;
  question: string;
  answerMarkdown: string;
  status: string;
  errorMessage: string;
  requestKbScope: string[];
  requestImageUrls: string[];
  answerImageUrls: string[];
  rawChunks: unknown[];
  createdAt: string;
  updatedAt: string;
};

export type MRagSessionDetail = {
  session: MRagSessionSummary;
  turns: MRagTurn[];
};

export type KnowledgeBase = {
  id: string;
  name: string;
  description: string;
  chunkType: string;
  chunkSize?: number | null;
  chunkOverlapSize?: number | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  raw: Record<string, unknown>;
};

export type KnowledgeBaseFile = {
  id: string;
  knowledgeBaseId: string;
  title: string;
  sourceType: MRagSourceType;
  sourceUrl: string;
  fileUrl: string;
  previewUrl: string;
  downloadUrl: string;
  fileExt: string;
  fileStatus: MRagFileStatus;
  taskStatus: Record<string, unknown>;
  docCount: number;
  createdAt?: string | null;
  updatedAt?: string | null;
  errorMessage: string;
  raw: Record<string, unknown>;
};

export type UploadDocumentResult = {
  documentId: string;
  filename: string;
  originalFilename: string;
  previewUrl: string;
  permanentUrl: string;
  presignedUrl: string;
  storageType: string;
  contentType: string;
  fileSize: number;
  uploadTime: string;
  raw: Record<string, unknown>;
};

export type MRagChunkEnvelope = {
  raw: unknown;
  content: string;
  finishReason?: string | null;
};

export type KnowledgeBaseDeleteResult = {
  kbId: string;
  deletedFileCount: number;
};

export type KnowledgeBaseFileFullContent = Pick<
  KnowledgeBaseFile,
  "knowledgeBaseId" | "title" | "sourceType" | "sourceUrl" | "fileStatus"
> & {
  fileId: string;
  contentStatus: MRagFullContentStatus;
  contentFormat: string;
  content: string;
  errorMessage: string;
  raw: Record<string, unknown>;
};
