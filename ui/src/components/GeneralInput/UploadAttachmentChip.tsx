import React from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Spinner } from "@/components/ui/spinner";
import { AlertCircleIcon, CheckIcon, FileIcon, RefreshCwIcon, XIcon } from "lucide-react";

import { usePromptInputAttachments } from "@/components/ai-elements/prompt-input";
import { cn } from "@/lib/utils";
import type { PromptInputAttachmentItem } from "@/components/ai-elements/prompt-input";
import type { UploadAttachmentState } from "./uploadQueue";

function formatAttachmentSize(size?: number) {
  // 采用 1024 进位并固定两位小数，让上传中/成功状态的文本长度稳定。
  if (typeof size !== "number" || Number.isNaN(size) || size < 0) {
    return "未知大小";
  }

  const units = ["B", "KB", "MB", "GB"];
  let unitIndex = 0;
  let currentSize = size;
  while (currentSize >= 1024 && unitIndex < units.length - 1) {
    currentSize /= 1024;
    unitIndex += 1;
  }
  return `${currentSize.toFixed(2)} ${units[unitIndex]}`;
}

export function resolveUploadStatusLabel(uploadState?: UploadAttachmentState) {
  // pending/uploading 共用进行中文案，success 展示最终文件大小，error 优先展示服务端原因。
  // 无上传状态（刚选中、队列未接管）也要有已选反馈，不能空白。
  if (!uploadState) {
    return "已添加";
  }
  switch (uploadState.status) {
    case "pending":
    case "uploading":
      return "上传中";
    case "success":
      return formatAttachmentSize(
        uploadState.uploadedFile?.size ?? uploadState.file.size
      );
    case "error":
      return uploadState.error || "上传失败";
    default:
      return "";
  }
}

const UploadAttachmentChip = React.memo(function UploadAttachmentChip(props: {
  attachment: PromptInputAttachmentItem;
  uploadState?: UploadAttachmentState;
  onRemoveAttachment: (id: string) => void;
  onRetryAttachment: (id: string) => void;
}) {
  const attachments = usePromptInputAttachments();
  const isImage = Boolean(
    props.attachment.mediaType?.startsWith("image/") && props.attachment.url
  );
  const isUploading =
    props.uploadState?.status === "pending" ||
    props.uploadState?.status === "uploading";
  const isSuccess = props.uploadState?.status === "success";
  const isError = props.uploadState?.status === "error";

  const removeAttachment = (event: React.MouseEvent<HTMLButtonElement>) => {
    // 同步移除 prompt input 和上传队列，避免 UI 消失但异步上传结果随后重新写回。
    event.stopPropagation();
    attachments.remove(props.attachment.id);
    props.onRemoveAttachment(props.attachment.id);
  };

  const retryAttachment = (event: React.MouseEvent<HTMLButtonElement>) => {
    // 重试只触发上传 hook，附件本身仍保留在输入框中。
    event.stopPropagation();
    props.onRetryAttachment(props.attachment.id);
  };

  return (
    <div
      data-testid="composer-attachment-chip"
      className="cute-composer-attachment-chip cute-stage-in group flex min-w-0 max-w-full items-center gap-1.5 rounded-full border border-line bg-surface-raised px-1.5 py-1 text-ui-sm shadow-none transition-colors hover:border-line-strong"
    >
      <div className="flex size-5 shrink-0 items-center justify-center overflow-hidden rounded-full bg-surface-sunken">
        {isImage ? (
          <img
            alt={props.attachment.filename || "attachment"}
            width={20}
            height={20}
            className="size-full object-cover"
            src={props.attachment.url}
          />
        ) : (
          <FileIcon className="size-3.5 text-text-muted" />
        )}
      </div>
      <div className="min-w-0 flex-1">
        <div className="truncate text-ui-sm font-normal text-text">
          {props.attachment.filename || "未命名文件"}
        </div>
        <div
          className={cn(
            "flex items-center gap-1 text-ui-sm leading-3.5",
            isError ? "text-danger" : "text-text-muted"
          )}
        >
          {/* 状态图标定宽槽交叉淡入：上传中→成功/失败不顶版。 */}
          <span className="relative block size-3 shrink-0" aria-hidden="true">
            {isUploading ? (
              <Spinner className="absolute inset-0 size-full" />
            ) : null}
            {isSuccess ? (
              <CheckIcon className="cute-icon-swap absolute inset-0 size-full text-action" />
            ) : null}
            {isError ? (
              <AlertCircleIcon className="cute-icon-swap absolute inset-0 size-full" />
            ) : null}
          </span>
          <span
            key={props.uploadState?.status ?? "none"}
            className="cute-stage-in truncate"
          >
            {resolveUploadStatusLabel(props.uploadState)}
          </span>
        </div>
      </div>
      {isError ? (
        <SimpleTooltip label="重试上传">
        <button
          type="button"
          aria-label="重试上传"
          className="cute-icon-swap relative flex size-5 shrink-0 items-center justify-center rounded-full text-text-muted transition-colors before:absolute before:-inset-1 before:content-[''] hover:bg-hover hover:text-text active:[&>svg]:rotate-180 [&>svg]:transition-transform [&>svg]:duration-[var(--duration-feedback)]"
          onClick={retryAttachment}
        >
          <RefreshCwIcon className="size-3" />
        </button>
        </SimpleTooltip>
      ) : null}
      <SimpleTooltip label="移除附件">
      <button
        type="button"
        aria-label="移除附件"
        className="relative flex size-5 shrink-0 items-center justify-center rounded-full text-text-muted transition-colors before:absolute before:-inset-1 before:content-[''] hover:bg-hover hover:text-text"
        onClick={removeAttachment}
      >
        <XIcon className="size-3" />
      </button>
      </SimpleTooltip>
    </div>
  );
});

UploadAttachmentChip.displayName = "UploadAttachmentChip";

export default UploadAttachmentChip;
