import { useEffect, useState } from "react";

import FeaturedConversationDetailPage from "@/pages/FeaturedConversationDetail";
import {
  featuredConversationApi,
  type FeaturedConversationPage,
} from "@/services/featuredConversation";

import { FeaturedConversationsView } from "./view";

const PAGE_SIZE = 20;
const EMPTY_PAGE: FeaturedConversationPage = {
  total: 0,
  list: [],
};

interface FeaturedConversationsPageProps {
  embedded?: boolean;
  initialFeaturedId?: string;
}

export default function FeaturedConversationsPage(props: FeaturedConversationsPageProps) {
  const { embedded, initialFeaturedId = "" } = props;
  const [pageNo, setPageNo] = useState(1);
  const [page, setPage] = useState<FeaturedConversationPage>(EMPTY_PAGE);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);
  const [selectedFeaturedId, setSelectedFeaturedId] = useState(initialFeaturedId);

  useEffect(() => {
    // initialFeaturedId 由嵌入容器控制，变化时同步清除/切换详情视图。
    setSelectedFeaturedId(initialFeaturedId);
  }, [initialFeaturedId]);

  useEffect(() => {
    // 请求结束前用 disposed 丢弃旧分页响应，避免快速翻页时后返回的数据覆盖新页。
    let disposed = false;
    setLoading(true);

    featuredConversationApi
      .list({
        pageNo,
        pageSize: PAGE_SIZE,
      })
      .then((data) => {
        if (disposed) {
          return;
        }
        setPage(data || EMPTY_PAGE);
        setLoadError(null);
      })
      .catch((error) => {
        console.error("加载精品对话列表失败", error);
        if (disposed) {
          return;
        }
        // 失败不转空页：保留已有数据并置错误态，视图给重试入口。
        setLoadError(
          error instanceof Error ? error.message : "加载精品对话列表失败"
        );
      })
      .finally(() => {
        if (!disposed) {
          setLoading(false);
        }
      });

    return () => {
      disposed = true;
    };
  }, [pageNo, reloadNonce]);

  if (embedded && selectedFeaturedId) {
    // 嵌入模式在同一页面内切换详情；独立模式交给路由页面处理。
    return (
      <FeaturedConversationDetailPage
        embedded
        featuredId={selectedFeaturedId}
        onBack={() => setSelectedFeaturedId("")}
      />
    );
  }

  return (
    <FeaturedConversationsView
      embedded={embedded}
      page={page}
      loading={loading}
      loadError={loadError}
      onRetry={() => setReloadNonce((nonce) => nonce + 1)}
      pageNo={pageNo}
      pageSize={PAGE_SIZE}
      onPageChange={setPageNo}
      onSelectCard={
        embedded
          ? (featuredId) => setSelectedFeaturedId(featuredId)
          : undefined
      }
    />
  );
}
