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
 * 历史会话进入时已有恢复标签就不抢面板；但本轮刚流式完成
 * （justFinishedPending）时必须定位到本次交付，哪怕右侧还停着
 * 上一轮 / 旧会话的标签。用户手动关过工作区则始终不弹回。
 */
export function shouldAutoOpenFinalPreview(options: {
  streamLoading: boolean;
  hasTabs: boolean;
  userClosedWorkspace: boolean;
  justFinishedPending: boolean;
}): boolean {
  if (options.streamLoading || options.userClosedWorkspace) {
    return false;
  }
  return !options.hasTabs || options.justFinishedPending;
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
