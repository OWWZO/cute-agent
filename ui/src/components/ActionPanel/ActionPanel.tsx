import React, { memo, useEffect, useMemo, useRef } from "react";
import { cn } from "@/lib/utils";
import { motion } from "motion/react";
import { CircleHelpIcon, MonitorIcon } from "lucide-react";
import { EASE_OUT } from "@/lib/motion";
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
import DataQueryPanel from "./DataQueryPanel";
import DocumentFallback from "./DocumentFallback";
import { PanelItemType } from "./type";
import { PanelProvider } from ".";
import { useMemoizedFn } from "ahooks";
import { getPrimaryTaskFile } from "@/utils/taskArtifacts";
import { resolvePanelView } from "./panelResolver";
import { resolveTaskResultMap } from "@/utils/chat/toolCalls";

interface ActionPanelProps {
  taskItem?: PanelItemType;
  allowShowToolBar?: boolean;
  className?: string;
  noPadding?: boolean;
  /** 会话工作区文件清单；文件预览里的 Markdown 相对引用据此解析。 */
  artifactFiles?: CHAT.TFile[];
  /** 同一轮的工具调用记录，供问数面板推导阶段与尝试序号。 */
  peerTasks?: PanelItemType[];
}

// 内容包装动画组件
const ContentWrapper = ({ children }: { children: React.ReactNode }) => (
  <motion.div
    initial={{
      opacity: 0,
      y: 10,
    }}
    animate={{
      opacity: 1,
      y: 0,
    }}
    transition={{
      duration: 0.18,
      ease: EASE_OUT,
    }}
    className="h-full"
  >
    {children}
  </motion.div>
);

// Markdown 流式内容动画包装
const StreamingMarkdownWrapper = memo(
  ({
    content,
    isStreaming,
    artifactFiles,
  }: {
    content: string;
    isStreaming: boolean;
    artifactFiles?: CHAT.TFile[];
  }) => {
    return (
      <div className="chat-dialogue flex min-h-full flex-col">
        <MarkdownRenderer
          markDownContent={content}
          isStreaming={isStreaming}
          artifactFiles={artifactFiles}
          className="chat-markdown conclusion-markdown"
        />
        <div
          aria-hidden
          className="shrink-0 transition-[height] duration-200 ease-out"
          style={{ height: isStreaming ? "clamp(180px, 34vh, 320px)" : "24px" }}
        />
      </div>
    );
  },
  (prevProps, nextProps) => {
    return (
      prevProps.content === nextProps.content &&
      prevProps.isStreaming === nextProps.isStreaming &&
      prevProps.artifactFiles === nextProps.artifactFiles
    );
  }
);

StreamingMarkdownWrapper.displayName = "StreamingMarkdownWrapper";

const ActionPanel: CuteType.FC<ActionPanelProps> = React.memo((props) => {
  const { taskItem, className, allowShowToolBar, noPadding, artifactFiles, peerTasks } = props;

  const msgTypes = useMsgTypes(taskItem);
  // 复用 useMsgTypes 已解析的 resultMap / toolResult，避免同一面板再遍历一次任务树。
  const { markDownContent } = resolvePanelContent(taskItem, msgTypes);

  const resultMap = msgTypes?.resultMap ?? resolveTaskResultMap(taskItem);
  const toolResult = msgTypes?.toolResult;
  const toolResultText = msgTypes?.toolResultText ?? "";
  const primaryFile = useMemo(() => getPrimaryTaskFile(taskItem), [taskItem]);
  const htmlUrl = primaryFile?.url;
  const downloadHtmlUrl = primaryFile?.downloadUrl;
  const missingReason = primaryFile?.missingReason;

  const { codeOutput } = resultMap || {};
  const isFinal = Boolean(
    taskItem?.isFinal || taskItem?.finish || resultMap?.isFinal
  );

  const panelView = useMemo(() => {
    return resolvePanelView({
      taskItem,
      msgTypes,
      markDownContent,
      htmlUrl,
      downloadHtmlUrl,
      missingReason,
      allowShowToolBar,
      isFinal,
      codeOutput,
      resultMap,
      toolResult,
      toolResultText,
      primaryFile,
    });
  }, [
    taskItem,
    msgTypes,
    markDownContent,
    htmlUrl,
    downloadHtmlUrl,
    missingReason,
    allowShowToolBar,
    isFinal,
    resultMap,
    toolResult,
    toolResultText,
    primaryFile,
    codeOutput,
  ]);

  const panelNode = useMemo(() => {
    switch (panelView.type) {
      case "empty":
        return null;
      case "ask_user_question":
        return (
          <ContentWrapper key="ask_user_question">
            <div className={cn("h-full overflow-auto", !noPadding && "px-1 py-1")}>
              <div className="kimi-ui-card kimi-qcard">
                <div className="kimi-ui-card__head">
                  <span className="kimi-qcard-ic" aria-hidden>
                    <CircleHelpIcon />
                  </span>
                  <span className="kimi-qcard-title">提问</span>
                </div>
                <div className="kimi-ui-card__body">请在底部输入区作答</div>
              </div>
            </div>
          </ContentWrapper>
        );
      case "desktop_control": {
        const resultMap = (panelView.tool.resultMap || {}) as Record<string, unknown>;
        const nested = (resultMap.resultMap || resultMap) as Record<string, unknown>;
        const streamUrl = String(nested.streamUrl || resultMap.streamUrl || "");
        const status = String(nested.status || resultMap.status || "pending");
        return (
          <ContentWrapper key="desktop_control">
            <div className={cn("flex h-full flex-col", !noPadding && "px-1 py-1")}>
              {streamUrl && status === "pending" ? (
                <iframe
                  title="用户桌面"
                  src={streamUrl}
                  className="min-h-0 flex-1 w-full rounded-lg border border-[var(--color-line)] bg-black"
                />
              ) : (
                <div className="kimi-ui-card kimi-qcard">
                  <div className="kimi-ui-card__head">
                    <span className="kimi-qcard-ic" aria-hidden>
                      <MonitorIcon />
                    </span>
                    <span className="kimi-qcard-title">桌面控制</span>
                  </div>
                  <div className="kimi-ui-card__body">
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
            <DeepSearchChapterPanel model={panelView.model} />
          </ContentWrapper>
        );
      case "data-query":
        return (
          <ContentWrapper key="data-query">
            <DataQueryPanel taskItem={panelView.tool} peerTasks={peerTasks} />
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
          />
        );
      default:
        return null;
    }
  }, [panelView, noPadding, artifactFiles, peerTasks]);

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

  useEffect(() => {
    const element = ref.current;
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
  }, [cancelAutoScrollFrame]);

  const animateAutoScroll = useMemoizedFn(() => {
    if (autoScrollFrameRef.current !== null) {
      return;
    }

    const step = () => {
      autoScrollFrameRef.current = requestAnimationFrame(() => {
        autoScrollFrameRef.current = null;
        const element = ref.current;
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
    const element = ref.current;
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

  useEffect(() => {
    if (!taskItem || !shouldAutoFollowRef.current) return;
    scrollToFollowTarget(true);
  }, [
    scrollToFollowTarget,
    taskItem,
    taskItem?.id,
    taskItem?.messageId,
    taskItem?.messageTime,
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
          isImmersivePreview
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
