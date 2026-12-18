import type { UploadStatus } from "./uploadQueue";

export type AssetKind = "image" | "file";
export type AssetPlaceholderKind = AssetKind | "asset";

export type AssetPlaceholderOccurrence = {
  kind: AssetPlaceholderKind;
  slot: number;
  raw: string;
  start: number;
  end: number;
};

export type AssetBinding = {
  id: string;
  slot?: number;
  kind?: AssetKind;
  status?: UploadStatus;
  relativePath?: string;
};

export type AssetBindingIssueCode =
  | "duplicate"
  | "missing"
  | "uploading"
  | "failed"
  | "invalid_path"
  | "kind_mismatch"
  | "missing_kind";

export type AssetBindingIssue = {
  code: AssetBindingIssueCode;
  slot?: number;
  message: string;
};

export type AssetBindingValidation = {
  occurrences: AssetPlaceholderOccurrence[];
  activeSlots: Set<number>;
  unusedIds: string[];
  issues: AssetBindingIssue[];
  valid: boolean;
};

const ASSET_PLACEHOLDER_PATTERN = /\[(Image|File|Asset) #([1-9]\d*)\]/g;
const IMAGE_FILE_EXTENSION_PATTERN =
  /\.(avif|bmp|gif|heic|jpe?g|png|svg|webp)$/i;

function normalizePlaceholderKind(kind: string): AssetPlaceholderKind {
  if (kind === "Image") {
    return "image";
  }
  if (kind === "File") {
    return "file";
  }
  return "asset";
}

export function resolveAssetKind(
  file: Pick<File, "name" | "type">
): AssetKind {
  if (
    file.type?.toLowerCase().startsWith("image/") ||
    IMAGE_FILE_EXTENSION_PATTERN.test(file.name || "")
  ) {
    return "image";
  }
  return "file";
}

export function formatAssetPlaceholder(slot: number, kind: AssetKind): string {
  const prefix = kind === "image" ? "Image" : "File";
  return `[${prefix} #${slot}]`;
}

export function parseAssetPlaceholders(
  text: string
): AssetPlaceholderOccurrence[] {
  if (!text) {
    return [];
  }
  const occurrences: AssetPlaceholderOccurrence[] = [];
  for (const match of text.matchAll(ASSET_PLACEHOLDER_PATTERN)) {
    const raw = match[0];
    const slot = Number(match[2]);
    const start = match.index ?? 0;
    if (!Number.isSafeInteger(slot) || slot <= 0) {
      continue;
    }
    occurrences.push({
      kind: normalizePlaceholderKind(match[1]),
      slot,
      raw,
      start,
      end: start + raw.length,
    });
  }
  return occurrences;
}

export type AssetPlaceholderDeletion = {
  start: number;
  end: number;
  caret: number;
};

export function resolveAssetPlaceholderDeletion(
  text: string,
  selectionStart: number,
  selectionEnd: number,
  key: "Backspace" | "Delete"
): AssetPlaceholderDeletion | null {
  if (!text) {
    return null;
  }
  const start = Math.max(0, Math.min(selectionStart, text.length));
  const end = Math.max(start, Math.min(selectionEnd, text.length));
  const occurrences = parseAssetPlaceholders(text);
  if (!occurrences.length) {
    return null;
  }

  if (start === end) {
    const target =
      key === "Backspace"
        ? occurrences.find((item) => item.start < start && start <= item.end)
        : occurrences.find((item) => item.start <= start && start < item.end);
    if (!target) {
      return null;
    }
    return { start: target.start, end: target.end, caret: target.start };
  }

  const overlapping = occurrences.filter(
    (item) => item.start < end && item.end > start
  );
  if (!overlapping.length) {
    return null;
  }
  const from = Math.min(start, ...overlapping.map((item) => item.start));
  const to = Math.max(end, ...overlapping.map((item) => item.end));
  return { start: from, end: to, caret: from };
}

export function insertAssetPlaceholders(
  text: string,
  selectionStart: number,
  selectionEnd: number,
  firstSlot: number,
  kinds: AssetKind[]
): { text: string; caret: number } {
  if (!kinds.length) {
    const caret = Math.max(0, Math.min(selectionStart, text.length));
    return { text, caret };
  }
  const start = Math.max(0, Math.min(selectionStart, text.length));
  const end = Math.max(start, Math.min(selectionEnd, text.length));
  const tokens = kinds
    .map((kind, index) => formatAssetPlaceholder(firstSlot + index, kind))
    .join(" ");
  return {
    text: `${text.slice(0, start)}${tokens}${text.slice(end)}`,
    caret: start + tokens.length,
  };
}

export function findFirstFreeSlotRange(
  occupiedSlots: Set<number>,
  count: number
): number {
  let firstSlot = 1;
  while (true) {
    let available = true;
    for (let index = 0; index < count; index += 1) {
      if (occupiedSlots.has(firstSlot + index)) {
        available = false;
        break;
      }
    }
    if (available) {
      return firstSlot;
    }
    firstSlot += 1;
  }
}

export function removeAssetPlaceholders(text: string, slot: number): string {
  return text.replace(ASSET_PLACEHOLDER_PATTERN, (match, _kind, rawSlot) =>
    Number(rawSlot) === slot ? "" : match
  );
}

export function isSafeWorkspaceRelativePath(raw?: string): boolean {
  if (!raw) {
    return false;
  }
  let path = raw.replace(/\\/g, "/").trim();
  while (path.startsWith("./")) {
    path = path.slice(2);
  }
  if (
    !path ||
    path.startsWith("/") ||
    path.startsWith("~") ||
    path.includes("\0") ||
    path.includes(":")
  ) {
    return false;
  }
  return !path.split("/").some((segment) => segment === "..");
}

export function validateAssetBindings(
  text: string,
  assets: AssetBinding[]
): AssetBindingValidation {
  const occurrences = parseAssetPlaceholders(text);
  const activeSlots = new Set(occurrences.map((item) => item.slot));
  const assetsBySlot = new Map<number, AssetBinding>();
  for (const asset of assets) {
    if (asset.slot !== undefined && !assetsBySlot.has(asset.slot)) {
      assetsBySlot.set(asset.slot, asset);
    }
  }

  const counts = new Map<number, number>();
  for (const occurrence of occurrences) {
    counts.set(occurrence.slot, (counts.get(occurrence.slot) ?? 0) + 1);
  }

  const issuesBySlot = new Map<number | undefined, AssetBindingIssue>();
  const addIssue = (issue: AssetBindingIssue) => {
    if (!issuesBySlot.has(issue.slot)) {
      issuesBySlot.set(issue.slot, issue);
    }
  };

  for (const occurrence of occurrences) {
    const slot = occurrence.slot;
    if ((counts.get(slot) ?? 0) > 1) {
      addIssue({
        code: "duplicate",
        slot,
        message: `附件占位符 #${slot} 重复出现，请删除多余的占位符`,
      });
      continue;
    }
    const asset = assetsBySlot.get(slot);
    if (!asset) {
      addIssue({
        code: "missing",
        slot,
        message: `正文引用了不存在的附件 #${slot}`,
      });
      continue;
    }
    if (!asset.kind) {
      addIssue({
        code: "missing_kind",
        slot,
        message: `附件 #${slot} 类型无效`,
      });
      continue;
    }
    if (occurrence.kind !== "asset" && occurrence.kind !== asset.kind) {
      addIssue({
        code: "kind_mismatch",
        slot,
        message: `附件 #${slot} 类型与占位符不一致`,
      });
      continue;
    }
    if (asset.status === "error") {
      addIssue({
        code: "failed",
        slot,
        message: `附件 #${slot} 上传失败，请重试或移除`,
      });
      continue;
    }
    if (asset.status !== "success") {
      addIssue({
        code: "uploading",
        slot,
        message: `附件 #${slot} 仍在上传，请稍候`,
      });
      continue;
    }
    if (!isSafeWorkspaceRelativePath(asset.relativePath)) {
      addIssue({
        code: "invalid_path",
        slot,
        message: `附件 #${slot} 缺少合法的工作区路径`,
      });
    }
  }

  const unusedIds = assets
    .filter((asset) => asset.slot === undefined || !activeSlots.has(asset.slot))
    .map((asset) => asset.id);
  const issues = [...issuesBySlot.values()];
  return {
    occurrences,
    activeSlots,
    unusedIds,
    issues,
    valid: issues.length === 0,
  };
}
