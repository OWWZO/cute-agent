import React, { memo, useEffect, useMemo, useRef } from "react";
import { cn } from "@/lib/utils";
import { motion } from "motion/react";
import { CircleHelpIcon, MonitorIcon } from "lucide-react";
import { DURATION_QUICK, useEnterTransition } from "@/lib/motion";
import { useMsgTypes } from "./useMsgTypes";
import HTMLRenderer from "./HTMLRenderer";
import resolvePanelContent from "./panelContent";
import MarkdownRenderer from "./MarkdownRenderer";
import TableRenderer from "./TableRenderer";
import FilePreviewSwitch from "./FilePreviewSwitch";
import ImageRenderer from "./ImageRenderer";
import MediaFileRenderer from "./MediaFileRenderer";
import PdfRenderer from "./PdfRenderer";
import PptxRenderer from "./PptxRenderer";
import SvgFileRenderer from "./SvgFileRenderer";
import WordRenderer from "./WordRenderer";
import SearchListRenderer from "./SearchListRenderer";
import DeepSearchChapterPanel from "./DeepSearchChapterPanel";
import DeepSearchProgressPanel from "./DeepSearchProgressPanel";
import DeepSearchSplitLayout from "./DeepSearchSourcesPanel";
import { hasDeepSearchRailData } from "@/utils/deepSearchRail";
import type { DeepSearchActivityModel } from "@/types/deepSearch";
import type { SearchListItem } from "./type";
import DataQueryPanel from "./DataQueryPanel";
import DocumentFallback from "./DocumentFallback";
import { PanelItemType } from "./type";
import PanelProvider from "./PanelProvider";
import { useMemoizedFn } from "ahooks";
import { resolvePanelView } from "./panelResolver";

interface ActionPanelProps {
  item?: PanelItemType;
  className?: string;
  noPadding?: boolean;
  /** 会话工作区文件清单；文件预览里的 Markdown 相对引用据此解析。 */
  artifactFiles?: CHAT.TFile[];
  /** 同一轮的工具调用记录，供问数面板推导阶段与尝试序号。 */
  peerItems?: PanelItemType[];
  /** 主文件真实地址：由宿主从 workspace catalog 解析。 */
  primaryFile?: CHAT.TFile;
  /** DeepSearch 章节定位；指定时右侧展示对应章节。 */
  chapterId?: string;
}

// 内容包装动画组件
const ContentWrapper = ({ children }: { children: React.ReactNode }) => {
  const enterTransition = useEnterTransition(DURATION_QUICK);
  return (
    <motion.div
      initial={{
        opacity: 0,
        y: 10,
      }}
      animate={{
        opacity: 1,
        y: 0,
      }}
      transition={enterTransition}
      className="h-full"
    >
      {children}
    </motion.div>
  );
};

// Markdown 流式内容动画包装
const StreamingMarkdownWrapper = memo(
  ({
    content,
    isStreaming,
    artifactFiles,
    sources,
    activity,
    scrollRef,
  }: {
    content: string;
    isStreaming: boolean;
    artifactFiles?: CHAT.TFile[];
    sources?: SearchListItem[];
    activity?: DeepSearchActivityModel;
    scrollRef?: React.RefObject<HTMLDivElement | null>;
  }) => {
    const body = (
      <div className="chat-dialogue flex min-h-full flex-col">
        <MarkdownRenderer
          markDownContent={content}
          isStreaming={isStreaming}
          artifactFiles={artifactFiles}
          className="chat-markdown conclusion-markdown"
        />
        <div
          aria-hidden
          className="shrink-0 transition-[height] duration-[var(--duration-base)] ease-out"
          style={{ height: isStreaming ? "clamp(180px, 34vh, 320px)" : "24px" }}
        />
      </div>
    );
    // Deep Research 报告：正文 + 右侧「来源 / 活动」分栏，正文自有滚动；
    // 无来源且无活动数据的普通 Markdown 保持原样零变化。
    if (hasDeepSearchRailData(sources ?? [], activity)) {
      return (
        <DeepSearchSplitLayout
          sources={sources ?? []}
          activity={activity}
          scrollRef={scrollRef}
          bodyClassName="px-[clamp(24px,6%,64px)]"
        >
          {body}
        </DeepSearchSplitLayout>
      );
    }
    return body;
  },
  (prevProps, nextProps) => {
    return (
      prevProps.content === nextProps.content &&
      prevProps.isStreaming === nextProps.isStreaming &&
      prevProps.artifactFiles === nextProps.artifactFiles &&
      prevProps.sources === nextProps.sources &&
      prevProps.activity === nextProps.activity
    );
  }
);

StreamingMarkdownWrapper.displayName = "StreamingMarkdownWrapper";

const ActionPanel: CuteType.FC<ActionPanelProps> = React.memo((props) => {
  const {
    item,
    className,
    noPadding,
    artifactFiles,
    peerItems,
    primaryFile,
    chapterId,
  } = props;

  const msgTypes = useMsgTypes(item);
  const model = msgTypes?.model;
  const { markDownContent } = resolvePanelContent(model);
  const panelView = useMemo(() => {
    return resolvePanelView({
      item,
      model,
      msgTypes,
      markDownContent,
      primaryFile,
      chapterId,
    });
  }, [
    item,
    model,
    msgTypes,
    markDownContent,
    primaryFile,
    chapterId,
  ]);

  // 分栏视图（Deep Research 报告/章节）正文自有滚动区，自动跟随要滚它，
  // 不是根容器；根容器此时 overflow-hidden 只负责撑满高度。
  const splitScrollRef = useRef<HTMLDivElement>(null);
  const isSplitPreview =
    (panelView.type === "markdown" &&
      hasDeepSearchRailData(panelView.sources ?? [], panelView.activity)) ||
    (panelView.type === "deep-search-chapter" &&
      hasDeepSearchRailData(panelView.model.sources, panelView.model.activity));

  const panelNode = useMemo(() => {
    switch (panelView.type) {
      case "empty":
        return null;
      case "ask_user_question":
        return (
          <ContentWrapper key="ask_user_question">
            <div className={cn("h-full overflow-auto", !noPadding && "px-1 py-1")}>
              <div className="cute-ui-card cute-question-card">
                <div className="cute-ui-card__head">
                  <span className="cute-question-card-ic" aria-hidden>
                    <CircleHelpIcon />
                  </span>
                  <span className="cute-question-card-title">提问</span>
                </div>
                <div className="cute-ui-card__body">请在底部输入区作答</div>
              </div>
            </div>
          </ContentWrapper>
        );
      case "desktop_control": {
        const { streamUrl, status } = panelView;
        return (
          <ContentWrapper key="desktop_control">
            <div className={cn("flex h-full flex-col", !noPadding && "px-1 py-1")}>
              {streamUrl && status === "pending" ? (
                <iframe
                  title="用户桌面"
                  src={streamUrl}
                  className="min-h-0 flex-1 w-full rounded-lg border border-line bg-black"
                />
              ) : (
                <div className="cute-ui-card cute-question-card">
                  <div className="cute-ui-card__head">
                    <span className="cute-question-card-ic" aria-hidden>
                      <MonitorIcon />
                    </span>
                    <span className="cute-question-card-title">桌面控制</span>
                  </div>
                  <div className="cute-ui-card__body">
                    {status === "completed" ? "用户已完成桌面操作" : "请在底部完成桌面操作"}
                  </div>
                </div>
              )}
            </div>
          </ContentWrapper>
        );
      }
      case "search":
        return (
          <ContentWrapper key="search">
            <SearchListRenderer list={panelView.searchList} />
          </ContentWrapper>
        );
      case "deep-search-chapter":
        return (
          <ContentWrapper key="deep-search-chapter">
            <DeepSearchChapterPanel model={panelView.model} scrollRef={splitScrollRef} />
          </ContentWrapper>
        );
      case "deep-search-progress":
        return (
          <ContentWrapper key="deep-search-progress">
            <DeepSearchProgressPanel
              stage={panelView.stage}
              query={panelView.query}
              queries={panelView.queries}
            />
          </ContentWrapper>
        );
      case "data-query":
        return (
          <ContentWrapper key="data-query">
            <DataQueryPanel item={panelView.item} peerItems={peerItems} />
          </ContentWrapper>
        );
      case "html":
        return (
          <ContentWrapper key="html">
            <HTMLRenderer
              htmlUrl={panelView.htmlUrl}
              className="h-full"
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
              outputCode={panelView.outputCode}
              showToolBar={panelView.showToolBar}
              isStreaming={panelView.isStreaming}
            />
          </ContentWrapper>
        );
      case "inline-html":
        return (
          <ContentWrapper key="code">
            <HTMLRenderer htmlUrl={panelView.htmlUrl} />
          </ContentWrapper>
        );
      case "download-only":
        return (
          <ContentWrapper key="download-only">
            <DocumentFallback
              label={panelView.label}
              title={panelView.title}
              description={panelView.description}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              type="info"
            />
          </ContentWrapper>
        );
      case "excel":
        return (
          <ContentWrapper key="excel">
            <TableRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
            />
          </ContentWrapper>
        );
      case "image":
        return (
          <ContentWrapper key="image">
            <ImageRenderer
              imageUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              missingReason={panelView.missingReason}
            />
          </ContentWrapper>
        );
      case "svg":
        return (
          <ContentWrapper key="svg">
            <SvgFileRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
              className="h-full"
            />
          </ContentWrapper>
        );
      case "media":
        return (
          <ContentWrapper key="media">
            <MediaFileRenderer
              kind={panelView.mediaKind}
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              missingReason={panelView.missingReason}
              className="h-full"
            />
          </ContentWrapper>
        );
      case "pdf":
        return (
          <ContentWrapper key="pdf">
            <PdfRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
            />
          </ContentWrapper>
        );
      case "pptx":
        return (
          <ContentWrapper key="pptx">
            <PptxRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
              className="h-full"
            />
          </ContentWrapper>
        );
      case "docx":
        return (
          <ContentWrapper key="docx">
            <WordRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
            />
          </ContentWrapper>
        );
      case "legacy-doc":
        return (
          <ContentWrapper key="legacy-doc">
            <WordRenderer
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
              legacyDoc
            />
          </ContentWrapper>
        );
      case "file":
        return (
          <ContentWrapper key="file">
            <FilePreviewSwitch
              fileUrl={panelView.fileUrl}
              fileName={panelView.fileName}
              downloadUrl={panelView.downloadUrl}
              missingReason={panelView.missingReason}
              artifactFiles={artifactFiles}
            />
          </ContentWrapper>
        );
      case "markdown":
        return (
          <StreamingMarkdownWrapper
            content={panelView.content}
            isStreaming={panelView.isStreaming}
            artifactFiles={artifactFiles}
            sources={panelView.sources}
            activity={panelView.activity}
            scrollRef={splitScrollRef}
          />
        );
      default:
        return null;
    }
  }, [panelView, noPadding, artifactFiles, peerItems]);

  const isImmersivePreview =
    panelView.type === "html" ||
    panelView.type === "inline-html" ||
    panelView.type === "pdf" ||
    panelView.type === "pptx" ||
    panelView.type === "docx" ||
    panelView.type === "svg" ||
    panelView.type === "media" ||
    panelView.type === "legacy-doc";
  const isDataQueryPreview = panelView.type === "data-query";

  const ref = useRef<HTMLDivElement>(null);
  const shouldAutoFollowRef = useRef(true);
  const autoScrollFrameRef = useRef<number | null>(null);
  const autoScrollTargetRef = useRef(0);
  const programmaticScrollRef = useRef(false);
  const lastScrollTopRef = useRef(0);

  const cancelAutoScrollFrame = useMemoizedFn(() => {
    if (autoScrollFrameRef.current !== null) {
      cancelAnimationFrame(autoScrollFrameRef.current);
      autoScrollFrameRef.current = null;
    }
  });

  const getScrollElement = useMemoizedFn(() =>
    isSplitPreview ? splitScrollRef.current : ref.current
  );

  useEffect(() => {
    const element = getScrollElement();
    if (!element) return;

    const resumeFollowThreshold = 32;

    const updateAutoFollowState = () => {
      if (programmaticScrollRef.current) {
        lastScrollTopRef.current = element.scrollTop;
        return;
      }

      const currentScrollTop = element.scrollTop;
      const distanceToBottom =
        element.scrollHeight - currentScrollTop - element.clientHeight;
      const isBackToBottom = distanceToBottom <= resumeFollowThreshold;
      const isUserScrollingUp = currentScrollTop < lastScrollTopRef.current - 1;

      // 用户主动往上翻历史时，立即停止自动跟随。
      if (isUserScrollingUp) {
        shouldAutoFollowRef.current = false;
        cancelAutoScrollFrame();
      }

      // 用户自己滑回到底部后，恢复自动跟随。
      if (isBackToBottom) {
        shouldAutoFollowRef.current = true;
      }

      lastScrollTopRef.current = currentScrollTop;
    };

    const handleWheel = (event: WheelEvent) => {
      if (event.deltaY >= 0) {
        return;
      }

      // 滚轮向上说明用户想看更早内容，优先尊重用户操作。
      shouldAutoFollowRef.current = false;
      programmaticScrollRef.current = false;
      cancelAutoScrollFrame();
    };

    lastScrollTopRef.current = element.scrollTop;
    updateAutoFollowState();
    element.addEventListener("wheel", handleWheel, { passive: true });
    element.addEventListener("scroll", updateAutoFollowState, { passive: true });

    return () => {
      element.removeEventListener("wheel", handleWheel);
      element.removeEventListener("scroll", updateAutoFollowState);
    };
  }, [cancelAutoScrollFrame, getScrollElement, isSplitPreview]);

  const animateAutoScroll = useMemoizedFn(() => {
    if (autoScrollFrameRef.current !== null) {
      return;
    }

    const step = () => {
      autoScrollFrameRef.current = requestAnimationFrame(() => {
        autoScrollFrameRef.current = null;
        const element = getScrollElement();
        if (!element || !shouldAutoFollowRef.current) {
          programmaticScrollRef.current = false;
          return;
        }

        const target = autoScrollTargetRef.current;
        const current = element.scrollTop;
        const delta = target - current;

        if (Math.abs(delta) <= 0.5) {
          element.scrollTop = target;
          programmaticScrollRef.current = false;
          return;
        }

        // 使用缓动追踪目标位，让工作区流式跟随更像自然滚动而不是生硬跳变。
        const nextScrollTop = current + delta * 0.18;
        element.scrollTop = nextScrollTop;
        step();
      });
    };

    step();
  });

  const scrollToFollowTarget = useMemoizedFn((immediate = false) => {
    const element = getScrollElement();
    if (!element || !shouldAutoFollowRef.current) return;

    autoScrollTargetRef.current = Math.max(0, element.scrollHeight - element.clientHeight);
    programmaticScrollRef.current = true;

    if (immediate) {
      cancelAutoScrollFrame();
      element.scrollTop = autoScrollTargetRef.current;
      requestAnimationFrame(() => {
        programmaticScrollRef.current = false;
      });
      return;
    }

    animateAutoScroll();
  });

  const scrollToBottom = useMemoizedFn(() => {
    scrollToFollowTarget(false);
  });

  // 自动跟随只属于「正在生长」的内容：流式 Markdown、研究进行中、
  // 章节总结流式中。已完成的章节/来源是阅读材料，点开必须从顶部读起——
  // 旧逻辑对所有面板无条件滚底，章节总结被滚过去、第一眼只剩来源列表。
  const shouldFollowContent =
    panelView.type === "deep-search-progress" ||
    (panelView.type === "markdown" && panelView.isStreaming) ||
    (panelView.type === "deep-search-chapter" &&
      Boolean(panelView.model.isStreaming));
  const panelIdentity = `${panelView.type}:${item?.key ?? ""}:${chapterId ?? ""}`;
  const lastPanelIdentityRef = useRef(panelIdentity);

  useEffect(() => {
    if (!item) return;
    if (shouldFollowContent) {
      if (shouldAutoFollowRef.current) {
        scrollToFollowTarget(true);
      }
      return;
    }
    // 换了一个阅读对象（新章节/新工具）才回顶部；
    // 同一对象内容更新不打断正在读的位置。
    if (lastPanelIdentityRef.current !== panelIdentity) {
      lastPanelIdentityRef.current = panelIdentity;
      cancelAutoScrollFrame();
      const element = getScrollElement();
      if (element) {
        element.scrollTop = 0;
      }
    }
  }, [
    scrollToFollowTarget,
    cancelAutoScrollFrame,
    item,
    item?.key,
    item?.outputText,
    shouldFollowContent,
    panelIdentity,
    getScrollElement,
  ]);

  useEffect(() => {
    return () => {
      cancelAutoScrollFrame();
      programmaticScrollRef.current = false;
    };
  }, [cancelAutoScrollFrame]);

  // 流式时 ActionPanel 每帧重渲染，内联对象会让 PanelProvider 的所有消费者
  // 跟着重渲染；scrollToBottom 是 useMemoizedFn，引用稳定。
  const panelContextValue = useMemo(
    () => ({
      scrollToBottom,
    }),
    [scrollToBottom]
  );

  return (
    <PanelProvider value={panelContextValue}>
      <div
        className={cn(
          "w-full",
          isSplitPreview
            ? "h-full overflow-hidden px-0"
            : isImmersivePreview
              ? "overflow-hidden px-1 sm:px-2"
              : isDataQueryPreview
                ? "overflow-hidden px-0"
                : "overflow-auto px-16",
          noPadding && "px-0",
          className
        )}
        ref={ref}
      >
        {panelNode}
      </div>
    </PanelProvider>
  );
});

ActionPanel.displayName = 'ActionPanel';

export default ActionPanel;
