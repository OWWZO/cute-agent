import {
  parseSummaryArtifactKeys,
  pickFeaturedDeliveryFiles,
} from "@/components/Dialogue/contentHelpers";

function isPreviewable(file: CHAT.TFile): boolean {
  return Boolean(
    !file.missing &&
      (file.previewUrl || file.downloadUrl || file.url)
  );
}

/**
 * 终态自动展开只认最终回复文件块（`$$$` 产物段）的第一个文件。
 *
 * 文件块顺序就是模型交付清单的顺序，第一个即主产物；没有文件块
 * 就不展开，不回退到最后一个工具产物——工具过程文件不等于交付。
 * 首个文件缺失或无可读 URL 时跳到文件块内下一个可预览文件，
 * 仍不跨出文件块找。
 */
export function selectFinalReplyFirstPreviewFile(
  finalText: string | undefined,
  files: CHAT.TFile[]
): CHAT.TFile | undefined {
  if (!finalText) {
    return undefined;
  }
  const artifactKeys = parseSummaryArtifactKeys(finalText);
  if (!artifactKeys.length) {
    return undefined;
  }
  return pickFeaturedDeliveryFiles(artifactKeys, files).find(isPreviewable);
}
