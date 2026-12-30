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
  // 身份只认 homePath（relativePath 与它同义，作旧字段兜底）。
  return normalizeRelativePath(
    file.homePath || file.relativePath || file.originFileName || file.name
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
  if (needle.includes("/")) {
    // 带目录点名只认目录后缀唯一命中（`accept-1230/report.md` →
    // `workspace/accept-1230/report.md`）。本次文件还没进清单时
    // 绝不按裸文件名拿旧目录同名文件顶替——终态预览会停在旧交付上；
    // 不命中就等清单刷新后由调用方重选。
    const suffixMatches = files
      .map((file, index) => ({ file, index }))
      .filter(
        ({ file, index }) =>
          !used.has(index) && workspacePathOf(file).endsWith(`/${needle}`)
      );
    return suffixMatches.length === 1 ? suffixMatches[0].index : -1;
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
    left.homePath || left.relativePath || left.originFileName || left.name || ""
  )
    .replace(/\\/g, "/")
    .toLowerCase();
  const rightPath = String(
    right.homePath || right.relativePath || right.originFileName || right.name || ""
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
  artifactKeys: string[],
  sessionFiles?: CHAT.TFile[]
) {
  // 只有本轮终答声明了产物（`$$$` 点名）才有交付语义：会话里还有
  // 没被点名的文件时留「全部文件」入口。只读查询没有点名时不生成
  // 交付卡——会话旧文件不该冒充本轮交付物。
  if (!artifactKeys.length) {
    return false;
  }
  const candidates = sessionFiles || [];
  return candidates.some(
    (candidate) =>
      !featured.some((file) => isSameDeliveryFile(file, candidate))
  );
}
