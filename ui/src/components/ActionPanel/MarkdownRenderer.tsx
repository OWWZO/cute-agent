import ReactMarkdown from 'react-markdown';
import { StreamingCursor } from "@/components/StreamingCursor";
import type { ExtraProps } from 'react-markdown';
import gfm from 'remark-gfm';
import { cloneElement, isValidElement, memo, useEffect, useMemo, useRef, useState, type ComponentProps, type ReactElement, type ReactNode } from 'react';
import { EmptyState } from '@/components/ui/empty-state';
import { cn } from '@/lib/utils';
import { usePanelContext } from './PanelProvider';
import {
  containsMathIncremental,
  loadMathPlugins,
  type MathPlugins,
} from '@/lib/lazy/math';
import { createCodeBlock } from './MarkdownCodeBlock';
import {
  MarkdownFileCard,
  MarkdownImagePreview,
  MarkdownMediaPlayer,
} from './MarkdownMedia';
import {
  collectUnresolvedMarkdownImageHomePaths,
  createMarkdownArtifactHrefResolver,
  IncrementalMarkdownArtifactRewriter,
  resolveMarkdownMediaKind,
} from '@/utils/markdownArtifacts';
import {
  agentWorkspaceApi,
  toChatWorkspaceFile,
} from '@/services/agentWorkspace';
import { resolveFilePreviewKind } from '@/lib/filePreview/kinds';
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";
import {
  IncrementalMarkdownBlockSplitter,
  LinkDefinitionCache,
  MarkdownBlockContentsCache,
} from '@/lib/markdownBlocks';

/** `ReactMarkdown` 的 props 形状：块级组件只取插件相关的三个字段。 */
type ReactMarkdownProps = ComponentProps<typeof ReactMarkdown>;

/** react-markdown 默认 pre>code；我们的 fence 自带外壳，必须拆掉外层 pre，否则套住 Shiki 的 pre 会重复渲染 HTML 源码 */
const MarkdownPre: CuteType.FC<{ children?: ReactNode }> = ({ children }) =>
  isValidElement(children)
    ? cloneElement(children as ReactElement<Record<string, unknown>>, { "data-block": "" })
    : <>{children}</>;

/** 剥掉 react-markdown 注入的 AST 节点，避免它被当作属性透传到 DOM。 */
function stripNode<T extends { node?: unknown }>(props: T): Omit<T, "node"> {
  const rest = { ...props };
  delete rest.node;
  return rest;
}

/** 只有音视频交给内嵌播放器；图片与其他链接维持默认渲染。 */
function resolvePlayableMediaKind(href?: string | null): 'video' | 'audio' | null {
  const kind = resolveMarkdownMediaKind(href);
  return kind === 'video' || kind === 'audio' ? kind : null;
}

/**
 * Markdown 图片语法的目标类型。
 *
 * `![]()` 在语法上声明的是「图片」，但目标可能被写成 PDF / Office / 压缩包。
 * 这类文件交给 `<img>` 只会裂图，必须降级成文件卡；未知类型（如远程无扩展名
 * 图片）仍保留图片渲染，避免误伤。
 */
function resolveMarkdownImageKind(
  src?: string | null
): 'image' | 'video' | 'audio' | 'file' {
  if (!src || /^(?:data:|#)/i.test(src)) {
    return 'image';
  }
  const kind = resolveFilePreviewKind({ name: src, url: src });
  if (kind === 'video' || kind === 'audio') {
    return kind;
  }
  if (
    kind === 'image' ||
    kind === 'svg' ||
    kind === 'unknown' ||
    // 未知扩展名在 kinds.ts 里按 text 兜底（如 .heic / .jfif / 动态图片地址）。
    // 这类目标以前就是 <img>，不能因为「不在已知图片表里」被降级成文件卡。
    kind === 'text'
  ) {
    return 'image';
  }
  return 'file';
}

/** homePath stat 结果缓存：同一会话同一文件只请求一次。 */
const markdownStatCache = new Map<string, Promise<CHAT.TFile | null>>();

/**
 * components 工厂。
 *
 * 提到模块级是为了让「已落定」与「流式」两套 components 各自**引用稳定** ——
 * 它们是块级 `memo` 的 prop，每次渲染新建对象会让所有块的 memo 全部失效。
 */
const buildMarkdownComponents = (
  artifactFiles: CHAT.TFile[] | undefined,
  isStreaming: boolean,
  baseUrl?: string,
  sessionId?: string
) => {
  // 产物 lookup 在这里建一次，供该 components 下的所有链接 / 图片复用。
  // 每个 `<a>` / `<img>` 各自重建是 O(链接 × 文件) —— 正是 markdownArtifacts
  // 里刚修掉的热点，不能在渲染层又引回来。
  const resolveHref = createMarkdownArtifactHrefResolver(
    artifactFiles,
    baseUrl,
    sessionId
  );

  // 链接统一新标签打开；相对文件名先走产物表解析。
  // 指向 mp4/mp3 等时内嵌 video/audio，避免只显示冷链接。
  const MarkdownLink = (linkProps: ComponentProps<'a'> & ExtraProps) => {
    const anchorProps = stripNode(linkProps);
    const href = resolveHref(
      typeof anchorProps.href === 'string' ? anchorProps.href : undefined
    );
    const mediaKind = resolvePlayableMediaKind(href);
    if (mediaKind && href) {
      const label =
        typeof anchorProps.children === 'string'
          ? anchorProps.children
          : undefined;
      return <MarkdownMediaPlayer kind={mediaKind} src={href} title={label} />;
    }
    return (
      <a
        {...anchorProps}
        href={href}
        target="_blank"
        rel="noreferrer"
      />
    );
  };

  const MarkdownImage = (imageProps: ComponentProps<'img'> & ExtraProps) => {
    const imgProps = stripNode(imageProps);
    const src = resolveHref(
      typeof imgProps.src === 'string' ? imgProps.src : undefined
    );
    const alt = typeof imgProps.alt === 'string' ? imgProps.alt : undefined;
    const toDimension = (value: unknown) => {
      const num = Number(value);
      return Number.isFinite(num) && num > 0 ? num : undefined;
    };
    const width = toDimension(imgProps.width);
    const height = toDimension(imgProps.height);
    const imageKind = resolveMarkdownImageKind(src);
    if (src && (imageKind === 'video' || imageKind === 'audio')) {
      return <MarkdownMediaPlayer kind={imageKind} src={src} title={alt} />;
    }
    if (src && imageKind === 'file') {
      return <MarkdownFileCard href={src} label={alt} />;
    }
    return <MarkdownImagePreview src={src || ''} alt={alt} width={width} height={height} />;
  };

  return {
    pre: MarkdownPre,
    code: createCodeBlock(isStreaming),
    a: MarkdownLink,
    img: MarkdownImage,
  };
};

/**
 * 单个 Markdown 块。
 *
 * `memo` 是块级增量的关键：流式时只有最后一块内容在变，前面的块靠 memo 跳过
 * 整棵子树的重新解析与 reconcile。
 *
 * 所有 prop 都必须引用稳定：`components` 由 `buildMarkdownComponents` 工厂按
 * `artifactFiles` 缓存，remark / rehype 插件按 `mathPlugins` 缓存。
 * 任一 prop 每次渲染都新建对象，都会让所有块的 memo 全部失效。
 */
const MarkdownBlock = memo(function MarkdownBlock(props: {
  content: string;
  components: ReturnType<typeof buildMarkdownComponents>;
  remarkPlugins: ReactMarkdownProps['remarkPlugins'];
  rehypePlugins: ReactMarkdownProps['rehypePlugins'];
}) {
  const { content, components, remarkPlugins, rehypePlugins } = props;
  return (
    <ReactMarkdown
      remarkPlugins={remarkPlugins}
      rehypePlugins={rehypePlugins}
      components={components}
    >
      {content}
    </ReactMarkdown>
  );
});

const MarkdownRenderer: CuteType.FC<{
  markDownContent?: string;
  isStreaming?: boolean;
  /** 本轮产物文件；相对路径 Markdown 引用据此解析为 preview/download URL */
  artifactFiles?: CHAT.TFile[];
  /**
   * 文档自身 URL。文件预览用它作「文档目录」基准，解析同目录 / 子目录相对引用
   * （`![](equity_curve.png)` → `…/report.md` 所在目录下的 `equity_curve.png`）。
   */
  baseUrl?: string;
  /**
   * 是否把正文里的裸文件路径改写成链接 / 图片。
   *
   * 聊天终答默认开启；文件预览要保留文档原文，只解析真正的 Markdown 链接和图片。
   */
  rewriteBareRefs?: boolean;
  /**
   * 会话身份（归属定位）。相对图片引用是 homePath 且未命中产物清单时，
   * 按 homePath stat 换后端 previewUrl，清单滞后 / 跨会话也不裂图；
   * 文件预览等无会话场景不传。前端不拼 content URL。
   */
  sessionId?: string;
  /** 视觉密度；compact 供思考块等次要内容使用 */
  density?: "default" | "compact";
  /** 流式光标：内联在最后一行末尾（段落尾时），由调用方决定是否显示。 */
  streamingCursor?: boolean;
}> = (props) => {
  const isDark = useIsDarkTheme();
  const {
    markDownContent,
    className,
    isStreaming = false,
    artifactFiles,
    baseUrl,
    rewriteBareRefs = true,
    sessionId,
    density = "default",
    streamingCursor = false,
  } = props;
  // Agent 输出按合法 Markdown 原样渲染；仅把相对文件名替换成产物 URL。
  // 同一份内容 / 文件集在父组件重渲染时不重复扫描全文。
  // 增量改写：流式追加时只改写尾部，已落定前缀复用（见 rewriter 守卫）。
  const artifactRewriterRef =
    useRef<IncrementalMarkdownArtifactRewriter | null>(null);
  if (artifactRewriterRef.current === null) {
    artifactRewriterRef.current = new IncrementalMarkdownArtifactRewriter();
  }
  // 未命中清单的 homePath 图片引用：stat 换 previewUrl 后注入清单。
  // 模块级缓存按 sessionId+homePath 去重，流式每帧不重复请求；
  // stat 失败记 null 不重试刷屏，文件真出现后清单刷新会命中。
  const [statFiles, setStatFiles] = useState<CHAT.TFile[]>([]);
  useEffect(() => {
    if (!sessionId || baseUrl || !markDownContent) {
      return;
    }
    const homePaths = collectUnresolvedMarkdownImageHomePaths(
      markDownContent,
      artifactFiles
    ).filter(
      (homePath) =>
        !statFiles.some((file) => file.homePath === homePath)
    );
    if (!homePaths.length) {
      return;
    }
    let cancelled = false;
    void Promise.all(
      homePaths.map(async (homePath) => {
        const key = `${sessionId}\u0000${homePath}`;
        let pending = markdownStatCache.get(key);
        if (!pending) {
          pending = agentWorkspaceApi
            .statFile(sessionId, homePath)
            .then((entry) =>
              entry && !entry.directory ? toChatWorkspaceFile(entry) : null
            )
            .catch(() => null);
          markdownStatCache.set(key, pending);
        }
        return pending;
      })
    ).then((resolved) => {
      if (cancelled) {
        return;
      }
      const files = resolved.filter(
        (file): file is CHAT.TFile => Boolean(file)
      );
      if (files.length) {
        setStatFiles((prev) => {
          const known = new Set(prev.map((file) => file.homePath));
          const next = files.filter((file) => !known.has(file.homePath));
          return next.length ? [...prev, ...next] : prev;
        });
      }
    });
    return () => {
      cancelled = true;
    };
    // statFiles 只作已注入过滤，变化时靠 artifactFiles 合并触发重扫。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [markDownContent, artifactFiles, baseUrl, sessionId]);
  const effectiveArtifactFiles = useMemo(
    () =>
      statFiles.length
        ? [...(artifactFiles || []), ...statFiles]
        : artifactFiles,
    [artifactFiles, statFiles]
  );

  const normalizedContent = useMemo(
    () =>
      artifactRewriterRef.current!.rewrite(
        markDownContent || '',
        effectiveArtifactFiles,
        baseUrl,
        {
          rewriteBareRefs,
          sessionId,
        }
      ),
    [markDownContent, effectiveArtifactFiles, baseUrl, rewriteBareRefs, sessionId]
  );

  const { scrollToBottom } = usePanelContext() || {};
  const lastScrollAtRef = useRef<number>(0);

  // 数学公式按需加载：只有内容里出现 `$...$` / `$$...$$` 时才拉取 katex（含样式）。
  // 流式时每帧全文扫 $ 是 O(n^2) 累计：前缀已确认无公式时只扫新增尾部，
  // 已确认有公式直接命中（见 containsMathIncremental 的边界处理）。
  const mathScanRef = useRef<{ content: string; hasMath: boolean } | null>(
    null
  );
  const hasMath = useMemo(() => {
    const result = containsMathIncremental(
      mathScanRef.current,
      normalizedContent
    );
    mathScanRef.current = { content: normalizedContent, hasMath: result };
    return result;
  }, [normalizedContent]);
  const [mathPlugins, setMathPlugins] = useState<MathPlugins | null>(null);
  const [mathLoadFailed, setMathLoadFailed] = useState(false);
  const [mathLoadAttempt, setMathLoadAttempt] = useState(0);

  useEffect(() => {
    if (!hasMath || mathPlugins) return;
    let cancelled = false;
    void loadMathPlugins()
      .then((plugins) => {
        if (cancelled) return;
        setMathPlugins(plugins);
        setMathLoadFailed(false);
      })
      .catch((error) => {
        // 公式插件加载失败不影响其余 markdown 渲染，退化成纯文本并给出重试入口。
        console.error('加载数学公式插件失败', error);
        if (!cancelled) setMathLoadFailed(true);
      });
    return () => {
      cancelled = true;
    };
  }, [hasMath, mathPlugins, mathLoadAttempt]);

  const remarkPlugins = useMemo(
    () => (mathPlugins ? [gfm, ...mathPlugins.remarkPlugins] : [gfm]),
    [mathPlugins]
  );
  const rehypePlugins = useMemo(
    () => (mathPlugins ? [...mathPlugins.rehypePlugins] : []),
    [mathPlugins]
  );

  /**
   * 两套 components，**引用必须稳定**，否则每个块的 `memo` 都会失效。
   *
   * 区别只在 `code` 渲染器要不要跳过 shiki / Mermaid：已落定的块应该高亮，
   * 正在增长的最后一块才跳过 —— 流式时每帧重跑 TextMate 语法是纯浪费。
   */
  const settledComponents = useMemo(
    () => buildMarkdownComponents(effectiveArtifactFiles, false, baseUrl, sessionId),
    [effectiveArtifactFiles, baseUrl, sessionId]
  );
  const streamingComponents = useMemo(
    () => buildMarkdownComponents(effectiveArtifactFiles, true, baseUrl, sessionId),
    [effectiveArtifactFiles, baseUrl, sessionId]
  );

  useEffect(() => {
    if (!isStreaming || !normalizedContent) return;
    const now = Date.now();
    if (now - lastScrollAtRef.current < 80) return;
    lastScrollAtRef.current = now;
    scrollToBottom?.();
  }, [normalizedContent, scrollToBottom, isStreaming]);

  /**
   * 块级切分 + 链接引用定义收集。
   *
   * 必须在任何早退之前调用（hooks 不能条件执行）。
   *
   * 流式时整段重解析是 O(n²)：内容每帧增长，每帧都把**全部**文本再解析一遍
   * （实测每帧 +10 行、累计 400 行：整段 51.6ms/帧，块级 13.2ms/帧，3.9x）。
   *
   * 切块后每块是独立的 `ReactMarkdown`，配 `memo`：内容没变的块不会重解析，
   * 只有最后一块（正在增长的那块）会。
   *
   * 切分用 `streamdown` 的 `parseMarkdownIntoBlocks`，但它有个坑：块与块之间是
   * 独立文档，链接引用定义（`[ref]: url`）落在别的块里时，正文块的 `[文本][ref]`
   * 会退化成字面文本。所以要把收集到的定义追加回每个块 —— 定义段渲染为空，
   * 追加它不会有可见内容。脚注定义**不能**追加（会渲染出重复的脚注区）。
   */
  // 增量切块：流式追加时只重切尾部约 2KB，不再每帧全文 parse
  // （40KB 正文全量切块实测约 10ms/帧，是帧预算最大单项）。
  const blockSplitterRef = useRef<IncrementalMarkdownBlockSplitter | null>(
    null
  );
  if (blockSplitterRef.current === null) {
    blockSplitterRef.current = new IncrementalMarkdownBlockSplitter();
  }
  const blocks = useMemo(
    () => blockSplitterRef.current!.split(normalizedContent),
    [normalizedContent]
  );
  const linkDefinitionCacheRef = useRef<LinkDefinitionCache | null>(null);
  if (linkDefinitionCacheRef.current === null) {
    linkDefinitionCacheRef.current = new LinkDefinitionCache();
  }
  const linkDefs = useMemo(
    () => linkDefinitionCacheRef.current!.collect(blocks),
    [blocks]
  );
  // 块内容身份缓存：defs 非空时每帧拼新字符串会击穿逐块 memo，
  // 缓存后未变块返回同一字符串引用。
  const blockContentsCacheRef = useRef<MarkdownBlockContentsCache | null>(
    null
  );
  if (blockContentsCacheRef.current === null) {
    blockContentsCacheRef.current = new MarkdownBlockContentsCache();
  }
  const blockContents = useMemo(
    () => blockContentsCacheRef.current!.build(blocks, linkDefs),
    [blocks, linkDefs]
  );
  /**
   * 已落定块的 React 元素缓存。逐块 memo 只能跳过重解析，React 仍要
   * 逐个克隆全部块的子树 fiber 做 reconcile（长正文数百块时是帧成本
   * 大头）；元素对象本身复用时，React 对相同元素引用直接 bailout，
   * 前缀块整棵子树不再逐帧遍历。
   */
  const blockElementsCacheRef = useRef<{
    contents: string[];
    elements: ReactElement[];
    remarkPlugins: typeof remarkPlugins;
    rehypePlugins: typeof rehypePlugins;
    settledComponents: typeof settledComponents;
    streamingComponents: typeof streamingComponents;
    wasStreaming: boolean;
  } | null>(null);

  if (!normalizedContent) {
    return (
      <div className="mx-auto mt-32">
        <EmptyState variant="compact" title="暂无内容" />
      </div>
    );
  }

  // 光标内联只对「最后一块是普通段落」成立：列表/表格/代码块尾巴
  // 把段落改 inline 会压坏布局，那种情况光标退回块后独立一行。
  const lastBlock = (blocks[blocks.length - 1] ?? "").trimStart();
  const inlineCursorTail =
    streamingCursor &&
    lastBlock.length > 0 &&
    !/^(#{1,6}\s|[-*+]\s|\d+[.)]\s|>|```|~~~|\||---)/.test(lastBlock);

  const blockElements = ((): ReactElement[] => {
    const cache = blockElementsCacheRef.current;
    let reusable = 0;
    if (
      cache &&
      cache.remarkPlugins === remarkPlugins &&
      cache.rehypePlugins === rehypePlugins &&
      cache.settledComponents === settledComponents &&
      cache.streamingComponents === streamingComponents
    ) {
      // 流式最后一块用 streamingComponents，永不复用；上一帧的最后一块
      // 同理（它当时也是 streaming 元素，本帧要换 settled 补高亮）。
      let limit = blockContents.length - (isStreaming ? 1 : 0);
      if (cache.wasStreaming) {
        limit = Math.min(limit, cache.contents.length - 1);
      }
      while (
        reusable < limit &&
        cache.contents[reusable] === blockContents[reusable]
      ) {
        reusable += 1;
      }
    }
    const elements: ReactElement[] =
      cache && reusable > 0 ? cache.elements.slice(0, reusable) : [];
    for (let index = reusable; index < blockContents.length; index += 1) {
      elements.push(
        <MarkdownBlock
          key={index}
          content={blockContents[index]}
          remarkPlugins={remarkPlugins}
          rehypePlugins={rehypePlugins}
          // 已落定的块要补上 shiki / Mermaid；只有正在增长的最后一块跳过。
          components={
            isStreaming && index === blockContents.length - 1
              ? streamingComponents
              : settledComponents
          }
        />
      );
    }
    blockElementsCacheRef.current = {
      contents: blockContents,
      elements,
      remarkPlugins,
      rehypePlugins,
      settledComponents,
      streamingComponents,
      wasStreaming: isStreaming,
    };
    return elements;
  })();

  return (
    <div
      className={cn(
        'w-full markdown-body cute-markdown',
        density === 'compact' && 'cute-markdown-compact',
        inlineCursorTail && 'cute-streaming-inline-tail',
        className
      )}
      data-theme={isDark ? "dark" : "light"}
    >
      {hasMath && mathLoadFailed ? (
        <div
          role="status"
          className="mb-3 flex items-center gap-2 rounded-lg border border-chat-border bg-chat-surface-muted px-3 py-2 text-ui-sm text-chat-text-soft"
        >
          <span className="min-w-0 flex-1">公式渲染组件加载失败，当前按原始文本显示。</span>
          <button
            type="button"
            className="shrink-0 underline hover:text-chat-text"
            onClick={() => {
              setMathLoadFailed(false);
              setMathLoadAttempt((attempt) => attempt + 1);
            }}
          >
            重试
          </button>
        </div>
      ) : null}
      {blockElements}
      {streamingCursor ? (
        <span data-testid="streaming-cursor">
          <StreamingCursor />
        </span>
      ) : null}
    </div>
  );
};

export default memo(
  MarkdownRenderer,
  (prevProps, nextProps) =>
    prevProps.markDownContent === nextProps.markDownContent &&
    prevProps.isStreaming === nextProps.isStreaming &&
    prevProps.className === nextProps.className &&
    prevProps.artifactFiles === nextProps.artifactFiles &&
    prevProps.baseUrl === nextProps.baseUrl &&
    prevProps.rewriteBareRefs === nextProps.rewriteBareRefs &&
    prevProps.sessionId === nextProps.sessionId &&
    prevProps.density === nextProps.density &&
    prevProps.streamingCursor === nextProps.streamingCursor
);
