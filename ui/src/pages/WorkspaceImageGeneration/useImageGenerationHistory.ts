import { useCallback, useEffect, useRef, useState } from "react";

import { requestImageGenerationHistory } from "@/services/imageGeneration";
import type { ImageGenerationHistoryBatch } from "./types";

export const HISTORY_PAGE_SIZE = 10;

/**
 * 历史列表单独收口，页面只负责渲染，不再关心分页和 loading 细节。
 */
export function useImageGenerationHistory() {
  const [historyBatches, setHistoryBatches] = useState<ImageGenerationHistoryBatch[]>([]);
  const [historyTotal, setHistoryTotal] = useState(0);
  const [historyPageNo, setHistoryPageNo] = useState(1);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [historyLoadingMore, setHistoryLoadingMore] = useState(false);
  const [historyError, setHistoryError] = useState("");
  // 最新请求守卫：刷新与加载更多竞态时旧响应不覆盖/不重复追加。
  const historyRequestSeqRef = useRef(0);

  const loadHistory = useCallback(async (pageNo = 1, replace = true) => {
    const seq = ++historyRequestSeqRef.current;
    if (replace) {
      setHistoryLoading(true);
    } else {
      setHistoryLoadingMore(true);
    }
    setHistoryError("");

    try {
      const page = await requestImageGenerationHistory({
        pageNo,
        pageSize: HISTORY_PAGE_SIZE,
      });
      if (seq !== historyRequestSeqRef.current) return;
      setHistoryTotal(page.total || 0);
      setHistoryPageNo(pageNo);
      setHistoryBatches((previous) => {
        if (replace) return page.list || [];
        const seenRequestIds = new Set(previous.map((batch) => batch.requestId));
        const appended = (page.list || []).filter(
          (batch) => !seenRequestIds.has(batch.requestId)
        );
        return [...previous, ...appended];
      });
    } catch (error) {
      if (seq !== historyRequestSeqRef.current) return;
      setHistoryError(error instanceof Error ? error.message : "历史查询失败");
    } finally {
      if (seq === historyRequestSeqRef.current) {
        setHistoryLoading(false);
        setHistoryLoadingMore(false);
      }
    }
  }, []);

  useEffect(() => {
    void loadHistory(1, true);
  }, [loadHistory]);

  return {
    historyBatches,
    historyTotal,
    historyPageNo,
    historyLoading,
    historyLoadingMore,
    historyError,
    loadHistory,
  };
}
