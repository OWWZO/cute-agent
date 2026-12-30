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
/**
 * 终态自动定位的放行判定。
 *
 * 进入会话（历史回放或本轮刚完成）都定位到该会话最终交付：
 * 存档里停着的旧标签保留在标签条里，但选中项落到交付文件，
 * 否则硬刷新后右侧永远停在上次的旧标签。重复触发由调用方按
 * 会话+轮次 intentKey 去重，用户在会话内手动切走不会被拉回。
 * 用户手动关过工作区则始终不弹回，流式中不抢。
 */
export function shouldAutoOpenFinalPreview(options: {
  streamLoading: boolean;
  hasTabs: boolean;
  userClosedWorkspace: boolean;
  justFinishedPending: boolean;
}): boolean {
  return !options.streamLoading && !options.userClosedWorkspace;
}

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
