import { basenameOfPath, normalizeRelativePath } from "@/utils/taskArtifacts";
import {
  extractArtifactSection,
  stripArtifactSection,
} from "@/utils/artifactContent";

/** 终答正文去掉 `$$$` 产物段，只留用户可见文本。 */
export function stripSummaryArtifactSection(text: string): string {
  return stripArtifactSection(text);
}

/** 终答正文里 `$$$` 段声明的产物路径。 */
export function parseSummaryArtifactKeys(text: string): string[] {
  return extractArtifactSection(text)?.artifactKeys ?? [];
}

function workspacePathOf(file: CHAT.TFile) {
  return normalizeRelativePath(
    file.relativePath || file.originFileName || file.name
  ).toLowerCase();
}

function pickFileByWorkspacePath(files: CHAT.TFile[], key: string, used: Set<number>) {
  const needle = normalizeRelativePath(key).toLowerCase();
  if (!needle) {
    return -1;
  }
  const exact = files.findIndex(
    (file, index) => !used.has(index) && workspacePathOf(file) === needle
  );
  if (exact >= 0) {
    return exact;
  }
  const base = basenameOfPath(needle).toLowerCase();
  const matches = files
    .map((file, index) => ({ file, index }))
    .filter(
      ({ file, index }) =>
        !used.has(index) && basenameOfPath(workspacePathOf(file)) === base
    );
  return matches.length === 1 ? matches[0].index : -1;
}

export function isSameDeliveryFile(left: CHAT.TFile, right: CHAT.TFile) {
  const leftKey = String(left.resourceKey || "").toLowerCase();
  const rightKey = String(right.resourceKey || "").toLowerCase();
  if (leftKey && rightKey && leftKey === rightKey) {
    return true;
  }
  const leftPath = String(
    left.relativePath || left.originFileName || left.name || ""
  )
    .replace(/\\/g, "/")
    .toLowerCase();
  const rightPath = String(
    right.relativePath || right.originFileName || right.name || ""
  )
    .replace(/\\/g, "/")
    .toLowerCase();
  if (leftPath && rightPath && leftPath === rightPath) {
    return true;
  }
  if (left.url && right.url && left.url === right.url) {
    return true;
  }
  if (left.downloadUrl && right.downloadUrl && left.downloadUrl === right.downloadUrl) {
    return true;
  }
  return false;
}

function pickFilesByArtifactKeys(files: CHAT.TFile[], keys: string[]) {
  const used = new Set<number>();
  const featured: CHAT.TFile[] = [];
  for (const key of keys) {
    const index = pickFileByWorkspacePath(files, key, used);
    if (index >= 0) {
      used.add(index);
      featured.push(files[index]);
    }
  }
  return featured;
}

export function pickFeaturedDeliveryFiles(
  artifactKeys: string[],
  sessionFiles?: CHAT.TFile[]
): CHAT.TFile[] {
  if (!artifactKeys.length) {
    return [];
  }
  return pickFilesByArtifactKeys(sessionFiles || [], artifactKeys);
}

export function shouldShowWorkspaceFilesEntry(
  featured: CHAT.TFile[],
  _artifactKeys: string[],
  sessionFiles?: CHAT.TFile[]
) {
  // 会话里还有没被 `$$$` 点名的文件时，终答下方要留一个「全部文件」入口；
  // 没有点名时同样成立（此时 featured 为空，任何会话文件都算未点名）。
  const candidates = sessionFiles || [];
  return candidates.some(
    (candidate) =>
      !featured.some((file) => isSameDeliveryFile(file, candidate))
  );
}
