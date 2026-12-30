import { normalizeRelativePath } from "@/utils/taskArtifacts";
import { resolveFilePreviewKind } from "@/lib/filePreview/kinds";
import {
  buildHomePreviewUrl,
  extractHomePathFromContentUrl,
  isHomeRelativePath,
} from "@/utils/homePreviewUrl";

/**
 * 终答 Markdown 里的相对文件引用解析。
 *
 * Agent 只看得到 Home 相对路径，回复里输出相对路径即可
 * （如 `![](workspace/your_files/chart.png)` 或裸写路径）：
 * 已登记产物先按 homePath 精确命中清单 URL，未登记的 Home 相对
 * 路径由前端截取、补预览 URL 前缀（homePreviewUrl 唯一定义处）
 * 直接请求展示。404 由渲染层降级，不破图刷屏。
 */

const ABSOLUTE_OR_SPECIAL_URL_PATTERN =
  /^(?:[a-z][a-z0-9+.-]*:|\/\/|#|data:|mailto:|tel:)/i;

export type MarkdownMediaKind = "video" | "audio" | "image" | "other";

const toText = (value: unknown) => {
  if (value == null) {
    return "";
  }
  return String(value).trim();
};

const basenameOf = (pathLike: string) => {
  const normalized = pathLike.replace(/\\/g, "/");
  const segments = normalized.split("/");
  return segments[segments.length - 1] || normalized;
};

/**
 * 从 URL 或文件名取扩展名（忽略 query/hash）。
 */
export function resolveMarkdownMediaExtension(href?: string | null): string {
  const text = toText(href);
  if (!text) {
    return "";
  }
  let pathPart = text;
  try {
    if (/^[a-z][a-z0-9+.-]*:/i.test(text) || text.startsWith("//")) {
      pathPart = new URL(text, "https://workspace.local").pathname;
    } else {
      pathPart = text.split("#")[0]?.split("?")[0] || text;
    }
  } catch {
    pathPart = text.split("#")[0]?.split("?")[0] || text;
  }
  const base = basenameOf(pathPart);
  const dot = base.lastIndexOf(".");
  if (dot < 0 || dot === base.length - 1) {
    return "";
  }
  return base.slice(dot + 1).toLowerCase();
}

/**
 * 终答里 ![]() / []() 指向媒体文件时，用 video/audio 播放器而非 img/链接。
 *
 * 扩展名判定复用 `lib/filePreview/kinds.ts` 的唯一真相，避免 Markdown 与独立
 * 文件预览各维护一份集合后继续漂移（历史上 `.ogv` / `.aac` / `.weba` 已不一致）。
 */
export function resolveMarkdownMediaKind(href?: string | null): MarkdownMediaKind {
  const kind = resolveFilePreviewKind({ name: href, url: href });
  if (kind === "video") {
    return "video";
  }
  if (kind === "audio") {
    return "audio";
  }
  if (kind === "image" || kind === "svg") {
    return "image";
  }
  return "other";
}

/**
 * 协议链接、锚点、data URI 等不走产物解析，避免误伤外链。
 */
export function isAbsoluteOrSpecialMarkdownUrl(href?: string | null): boolean {
  const text = toText(href);
  if (!text) {
    return true;
  }
  return ABSOLUTE_OR_SPECIAL_URL_PATTERN.test(text);
}

/**
 * 将 Markdown 引用路径收敛为工作区相对路径（去掉 ./、query、hash，保留目录）。
 */
export function normalizeMarkdownArtifactRef(href?: string | null): string {
  const text = toText(href);
  if (!text || isAbsoluteOrSpecialMarkdownUrl(text)) {
    return "";
  }

  let decoded = text;
  try {
    decoded = decodeURIComponent(text);
  } catch {
    decoded = text;
  }

  const withoutQuery = decoded.split("#")[0]?.split("?")[0] || "";
  return normalizeRelativePath(withoutQuery);
}

/**
 * 用文档自身的 URL 解析相对引用。
 *
 * 预览面板把 Markdown 取下文本后重新渲染，浏览器已经丢失「这份 md 在哪个
 * 目录」的上下文，`equity_curve.png` 会被当成站点根路径下的资源。而产物预览
 * URL 保留了目录层级（`…/preview/{id}/output/report.md`），以它为 base 做
 * URL 解析，同目录、子目录、`../` 都能得到正确地址，且不依赖产物表。
 */
export function resolveMarkdownUrlAgainstBase(
  href?: string | null,
  baseUrl?: string | null
): string {
  const text = toText(href);
  const base = toText(baseUrl);
  if (!text || !base || isAbsoluteOrSpecialMarkdownUrl(text)) {
    return text;
  }
  try {
    return new URL(text, base).toString();
  } catch {
    return text;
  }
}

const fileLookupKeys = (file: CHAT.TFile): string[] => {
  const keys = new Set<string>();
  const relativePath = normalizeRelativePath(
    file.homePath || file.relativePath || file.originFileName || file.name
  ).toLowerCase();
  if (relativePath) {
    keys.add(relativePath);
    // 带目录的后缀键：回复写 `accept-1230/chart.png`（cwd 相对）时
    // 仍能精确命中 `workspace/accept-1230/chart.png`，而不会像裸
    // basename 回退那样串到 `workspace/e2e-flow/chart.png` 旧图。
    const segments = relativePath.split("/");
    for (let index = 1; index < segments.length; index += 1) {
      keys.add(segments.slice(index).join("/"));
    }
  }
  const name = toText(file.name).toLowerCase();
  if (name) {
    keys.add(name);
    keys.add(basenameOf(name).toLowerCase());
  }
  const resourceKey = toText(file.resourceKey).toLowerCase();
  if (resourceKey) {
    keys.add(resourceKey);
  }
  return [...keys].filter(Boolean);
};

/**
 * 后写覆盖先写：同名多次生成时优先命中较新的产物。
 * missing 文件不参与解析，避免把失效地址塞进 img/a。
 *
 * 身份键是 homePath 全路径（其 URL 已带 version，见后端
 * WorkspaceFileApplicationService）。后缀键（`accept-1230/chart.png`、
 * 裸 `chart.png`）只在唯一归属时保留：多个不同目录的同名文件共享
 * 同一后缀键时直接丢弃该键，宁可不命中走 homePath 预览，也不串旧图。
 * 全路径键永远保留，后写覆盖先写（同一 homePath 覆盖生成取新版）。
 */
export function buildArtifactFileLookup(
  files?: CHAT.TFile[] | null
): Map<string, CHAT.TFile> {
  const entries: Array<{ file: CHAT.TFile; keys: string[]; fullKeys: Set<string> }> = [];
  const keyOwners = new Map<string, number>();
  for (const file of files || []) {
    if (!file || file.missing) {
      continue;
    }
    const resolvedUrl =
      toText(file.previewUrl) || toText(file.url) || toText(file.downloadUrl);
    if (!resolvedUrl) {
      continue;
    }
    const keys = fileLookupKeys(file);
    const fullKeys = new Set<string>();
    for (const raw of [file.homePath, file.relativePath, file.name, file.resourceKey]) {
      const normalized = normalizeRelativePath(raw).toLowerCase();
      if (normalized) {
        fullKeys.add(normalized);
      }
      const text = toText(raw).toLowerCase();
      if (text) {
        fullKeys.add(text);
      }
    }
    entries.push({ file, keys, fullKeys });
    for (const key of keys) {
      keyOwners.set(key, (keyOwners.get(key) || 0) + 1);
    }
  }
  const lookup = new Map<string, CHAT.TFile>();
  for (const { file, keys, fullKeys } of entries) {
    for (const key of keys) {
      if (fullKeys.has(key) || keyOwners.get(key) === 1) {
        lookup.set(key, file);
      }
    }
  }
  return lookup;
}

const urlPathnameKey = (url?: string | null): string => {
  const text = toText(url);
  if (!text) {
    return "";
  }
  try {
    return new URL(text, "https://workspace.local").pathname;
  } catch {
    return "";
  }
};

/** 预览/下载端点指向同一份文件，匹配时统一收敛到 preview。 */
const artifactPathKey = (url?: string | null): string =>
  urlPathnameKey(url).replace("/download/", "/preview/");

/**
 * 按 preview URL 的 pathname 建表。
 *
 * 文件预览知道文档自身的 URL，可以先把「文档目录 + 相对引用」算成绝对 URL，
 * 再确认该 URL 是否真的对应工作区里的某个文件。命中时以文档相对路径为准，
 * 避免同名的根目录文件把 `notes/assets/a.png` 劫持成 `assets/a.png`。
 */
export function buildArtifactUrlLookup(
  files?: CHAT.TFile[] | null
): Map<string, CHAT.TFile> {
  const lookup = new Map<string, CHAT.TFile>();
  for (const file of files || []) {
    if (!file || file.missing) {
      continue;
    }
    for (const rawUrl of [toText(file.previewUrl), toText(file.url), toText(file.downloadUrl)]) {
      const key = artifactPathKey(rawUrl);
      if (key) {
        lookup.set(key, file);
      }
    }
  }
  return lookup;
}

export function resolveMarkdownArtifactHref(
  href?: string | null,
  files?: CHAT.TFile[] | null,
  baseUrl?: string | null,
  sessionId?: string | null
): string {
  return resolveMarkdownArtifactHrefWithLookup(
    href,
    buildArtifactFileLookup(files),
    baseUrl,
    buildArtifactUrlLookup(files),
    sessionId
  );
}

/**
 * 建一次 lookup、返回一个可复用的解析函数。
 *
 * 渲染层每个 `<a>` / `<img>` 都要解析一次 href，而 `buildArtifactFileLookup`
 * 是 O(文件数)：200 个产物 × 300 个链接 = 6 万次操作。用这个工厂在
 * `components` 构建时建一次表，避免把上面刚修掉的热点在渲染层又引回来。
 */
export function createMarkdownArtifactHrefResolver(
  files?: CHAT.TFile[] | null,
  baseUrl?: string | null,
  sessionId?: string | null
): (href?: string | null) => string {
  const lookup = buildArtifactFileLookup(files);
  const urlLookup = buildArtifactUrlLookup(files);
  return (href) =>
    resolveMarkdownArtifactHrefWithLookup(
      href,
      lookup,
      baseUrl,
      urlLookup,
      sessionId
    );
}

/**
 * 已持有 lookup 表时的解析。
 *
 * `buildArtifactFileLookup` 是 O(文件数)，而 `rewriteMarkdownArtifactRefs` 要对
 * **每一个链接**调一次解析 —— 原实现每次调用都重建整张表，600 个链接 × 200 文件
 * 就是 12 万次操作（实测 32KB 内容 158ms）。表建一次、解析 N 次后降到个位数毫秒。
 */
/**
 * 存量引用形态提取：旧 file_tool URL 与 Windows Home 物理路径。
 *
 * 共享 Home 改造前终答里嵌的是
 * `http://127.0.0.1:1601/v1/file_tool/preview/{session}/{path}`，
 * 端口已死、直连必 404，渲染层降级成链接。path 是旧 workspace
 * 根相对路径，与新 Home 的 `workspace/{path}` 同一文件；已是
 * Home 相对形态则原样。Windows 物理路径只认 home-data/home 段
 * 后的 Home 相对身份，不猜盘上其他目录。
 */
function legacyArtifactPath(raw: string): string {
  const contentPath = extractHomePathFromContentUrl(raw);
  if (contentPath) {
    return contentPath;
  }
  const slash = raw.replace(/\\/g, "/").replace(/\/{2,}/g, "/");
  const fileTool = slash.match(
    /\/v1\/file_tool\/(?:preview|download)\/[^/]+\/(.+)$/
  );
  if (fileTool) {
    let decoded = fileTool[1];
    try {
      decoded = decodeURIComponent(decoded);
    } catch {
      // 保持原样，下面 normalize 会拒绝越界形态。
    }
    return normalizeRelativePath(decoded.split("#")[0]?.split("?")[0]);
  }
  const physical = slash.match(
    /(?:home-data\/[^/]+\/home\/|\/home\/)((?:workspace|memory|skills|\.cute)\/.+)$/
  );
  if (physical && /^[a-z]:\//i.test(slash)) {
    return normalizeRelativePath(
      physical[1].split("#")[0]?.split("?")[0]
    );
  }
  return "";
}

/**
 * 从 Markdown 原始引用提取 Home 身份路径，供嵌图加载失败时
 * stat 换新票：清单 previewUrl 可能是无 path 身份的签名直连
 * （transfer preview），解析成 URL 后身份就丢了，必须在解析前
 * 从 Agent 写的相对路径/旧地址里留住。裸 basename 不猜目录。
 */
export function markdownArtifactIdentityPath(
  href?: string | null
): string {
  const raw = toText(href);
  if (!raw) {
    return "";
  }
  const legacy = legacyArtifactPath(raw);
  if (legacy) {
    return isHomeRelativePath(legacy) ? legacy : `workspace/${legacy}`;
  }
  const ref = normalizeMarkdownArtifactRef(raw);
  if (!ref) {
    return "";
  }
  if (isHomeRelativePath(ref)) {
    return ref;
  }
  return ref.includes("/") ? `workspace/${ref}` : "";
}

function resolveMarkdownArtifactHrefWithLookup(
  href: string | null | undefined,
  lookup: Map<string, CHAT.TFile>,
  baseUrl?: string | null,
  urlLookup?: Map<string, CHAT.TFile>,
  sessionId?: string | null
): string {
  const raw = toText(href);
  if (!raw) {
    return raw;
  }
  // 存量形态先于「绝对 URL 不动」：旧 file_tool 死端口与 Windows
  // 物理路径都不是可直连地址，按路径身份解析到当前预览。
  const legacyPath = legacyArtifactPath(raw);
  if (legacyPath) {
    const matched =
      lookup.get(legacyPath.toLowerCase()) ||
      lookup.get(`workspace/${legacyPath}`.toLowerCase());
    if (matched) {
      return (
        toText(matched.previewUrl) ||
        toText(matched.url) ||
        toText(matched.downloadUrl) ||
        raw
      );
    }
    if (sessionId) {
      const homePath = isHomeRelativePath(legacyPath)
        ? legacyPath
        : `workspace/${legacyPath}`;
      return buildHomePreviewUrl(sessionId, homePath);
    }
    return raw;
  }
  if (isAbsoluteOrSpecialMarkdownUrl(raw)) {
    return raw;
  }

  // 文档预览：先按「文档目录 + 相对引用」算出的真实地址匹配文件清单。
  // 这样 `notes/report.md` 写 `assets/a.png` 时优先命中 `notes/assets/a.png`，
  // 而不是同名/同路径的根目录文件。
  if (baseUrl && urlLookup?.size) {
    const documentRelativeUrl = resolveMarkdownUrlAgainstBase(raw, baseUrl);
    const matched = urlLookup.get(artifactPathKey(documentRelativeUrl));
    if (matched) {
      // 命中的是同一路径的文件；返回文档相对的 preview 地址，下载端点也能内联预览。
      return documentRelativeUrl;
    }
  }

  const lookupName = normalizeMarkdownArtifactRef(raw);
  if (lookupName) {
    // 只认全路径 / 唯一后缀键（建表时已隔离同名不同目录）。
    // 带目录引用未命中时绝不回退裸 basename——那会把本次
    // `workspace/accept-1230/chart.png` 串成旧目录的同名图；
    // 未命中走下方 homePath 预览前缀，请求的就是本次路径本身。
    const matched =
      lookup.get(lookupName.toLowerCase()) ||
      // 旧 workspace 根相对引用缺 workspace/ 前缀：补前缀是确定
      // 映射（旧根 = Home 的 workspace/），只认补完的全路径键。
      (isHomeRelativePath(lookupName)
        ? undefined
        : lookup.get(`workspace/${lookupName}`.toLowerCase()));
    if (matched) {
      return (
        toText(matched.previewUrl) ||
        toText(matched.url) ||
        toText(matched.downloadUrl) ||
        raw
      );
    }
  }

  // 文档预览有 baseUrl 时以文档目录为准，不拼会话根路径，避免
  // notes/assets/a.png 被劫持成工作区根的 assets/a.png。
  if (baseUrl) {
    return resolveMarkdownUrlAgainstBase(raw, baseUrl);
  }

  // 聊天终答没有 baseUrl：登记清单未命中时，Home 相对路径截取
  // 补预览前缀直接请求（王的设计）；裸文件名/cwd 相对不是身份，
  // 不截取。文件不存在时请求 404，渲染层降级为普通文本/链接。
  if (sessionId && lookupName && lookupName.includes("/")) {
    // 存量引用缺 workspace/ 前缀（如 output/chart.png，旧 workspace
    // 根相对）：与 identityPath 同口径补前缀拼预览，不把裸相对
    // 路径留给浏览器按当前页面解析成 404 链接。
    const homePath = isHomeRelativePath(lookupName)
      ? lookupName
      : `workspace/${lookupName}`;
    return buildHomePreviewUrl(sessionId, homePath);
  }
  return raw;
}

const CODE_FENCE_SEGMENT_PATTERN = /(```[\s\S]*?```)/g;
// ![alt](path) 与 [text](path)，排除已是协议/锚点的目标
const MARKDOWN_LINK_OR_IMAGE_PATTERN =
  /(!?\[[^\]]*]\()([^)\s]+)(\))/g;

const PROTECTED_MARKDOWN_SEGMENT_PATTERN =
  /(\[[^\]]*]\([^)]+\)|`[^`]+`|https?:\/\/[^\s)]+|<\/?[A-Za-z][^>]*>)/g;

const BARE_IMAGE_URL_PATTERN =
  /(https?:\/\/[^\s<>"'`\]()]+\.(?:png|jpe?g|gif|webp|avif|bmp|apng)(?:[?#][^\s<>"'`\]()]*)?)/gi;

/** offset 是否落在 `[text](` 之后、`)` 之前的链接目标区（等价于原正则对前缀的判定）。 */
function isInsideMarkdownLinkTarget(segment: string, offset: number): boolean {
  const closeBracket = segment.lastIndexOf("](", offset);
  if (closeBracket < 0) {
    return false;
  }
  const parenAt = closeBracket + 1;
  const closeParen = segment.indexOf(")", parenAt);
  if (closeParen >= 0 && closeParen < offset) {
    return false;
  }
  const openBracket = segment.lastIndexOf("[", closeBracket - 1);
  if (openBracket < 0) {
    return false;
  }
  return segment.lastIndexOf("]", closeBracket - 1) < openBracket;
}

/** offset 是否落在未闭合的 `<...` 标签内。 */
function isInsideHtmlTag(segment: string, offset: number): boolean {
  const openAt = segment.lastIndexOf("<", offset);
  if (openAt < 0) {
    return false;
  }
  const closeAt = segment.indexOf(">", openAt);
  return closeAt < 0 || closeAt >= offset;
}

function rewriteBareImageUrls(
  segment: string,
  resolveUrl: (url: string) => string = (url) => url
): string {
  if (!segment.includes("http")) {
    return segment;
  }
  const parts = segment.includes("```")
    ? segment.split(CODE_FENCE_SEGMENT_PATTERN)
    : [segment];
  return parts
    .map((fenceSegment) => {
      if (fenceSegment.startsWith("```")) {
        return fenceSegment;
      }
      BARE_IMAGE_URL_PATTERN.lastIndex = 0;
      // 反引号奇偶增量计数：原实现每个命中都 slice 全文前缀再数 tick，
      // 长正文里链接越多越接近 O(n²)。命中按序到达，只扫新增区间。
      let scannedUpTo = 0;
      let tickCount = 0;
      return fenceSegment.replace(BARE_IMAGE_URL_PATTERN, (full, url: string, ...args: unknown[]) => {
        const offsetMatch = args.find((value): value is number => typeof value === "number");
        const offset = offsetMatch ?? fenceSegment.indexOf(full);
        for (
          let tickAt = fenceSegment.indexOf("`", scannedUpTo);
          tickAt >= 0 && tickAt < offset;
          tickAt = fenceSegment.indexOf("`", tickAt + 1)
        ) {
          tickCount += 1;
        }
        scannedUpTo = Math.max(scannedUpTo, offset);
        if (tickCount % 2 === 1) {
          return full;
        }
        if (isInsideMarkdownLinkTarget(fenceSegment, offset)) {
          return full;
        }
        if (isInsideHtmlTag(fenceSegment, offset)) {
          return full;
        }
        return full.replace(url, `![](${resolveUrl(url)})`);
      });
    })
    .join("");
}

function embedBareWorkspaceRef(needle: string, url: string) {
  const kind = resolveMarkdownMediaKind(needle);
  if (kind === "image") {
    return `![](${url})`;
  }
  return `[${needle}](${url})`;
}

function collectBareWorkspacePathRefs(files?: CHAT.TFile[] | null) {
  const refs: Array<{ needle: string; url: string }> = [];
  const byPath = new Map<string, CHAT.TFile>();
  const basenameCount = new Map<string, number>();
  for (const file of files || []) {
    if (!file || file.missing) {
      continue;
    }
    const url =
      toText(file.previewUrl) || toText(file.url) || toText(file.downloadUrl);
    if (!url) {
      continue;
    }
    const path = normalizeRelativePath(
      file.homePath || file.relativePath || file.originFileName || file.name
    );
    if (!path) {
      continue;
    }
    byPath.set(path.toLowerCase(), file);
    const base = basenameOf(path).toLowerCase();
    basenameCount.set(base, (basenameCount.get(base) || 0) + 1);
  }
  for (const [path, file] of byPath) {
    const url =
      toText(file.previewUrl) || toText(file.url) || toText(file.downloadUrl);
    const originalPath =
      normalizeRelativePath(
        file.homePath || file.relativePath || file.originFileName || file.name
      ) ||
      path;
    refs.push({
      needle: originalPath,
      url
    });
    const base = basenameOf(originalPath);
    if (base && basenameCount.get(base.toLowerCase()) === 1 && base !== originalPath) {
      refs.push({
        needle: base,
        url
      });
    }
  }
  refs.sort((left, right) => right.needle.length - left.needle.length);
  return refs;
}

type BareWorkspaceRefMatcher = {
  /** 单个合并正则：所有 needle 的 alternation，**一次扫描**取代「每 ref 扫一遍」。 */
  pattern: RegExp;
  /** 命中的原文 → 产物 URL。 */
  urlByNeedle: Map<string, string>;
};

type ArtifactRewriteIndex = {
  matcher: BareWorkspaceRefMatcher | null;
  lookup: Map<string, CHAT.TFile>;
  urlLookup: Map<string, CHAT.TFile>;
};

/**
 * 产物文件数组通常在一轮对话内保持引用稳定；按数组引用缓存索引，
 * 流式每个 token 不再重建 matcher / lookup。
 */
const artifactRewriteIndexCache = new WeakMap<
  CHAT.TFile[],
  ArtifactRewriteIndex
>();

function getArtifactRewriteIndex(files: CHAT.TFile[]): ArtifactRewriteIndex {
  const cached = artifactRewriteIndexCache.get(files);
  if (cached) {
    return cached;
  }
  const index = {
    matcher: buildBareWorkspaceRefMatcher(files),
    lookup: buildArtifactFileLookup(files),
    urlLookup: buildArtifactUrlLookup(files),
  };
  artifactRewriteIndexCache.set(files, index);
  return index;
}

/**
 * 把 refs 编译成**一个**可复用的正则。
 *
 * 原实现是「每个 ref 建一个 `RegExp`、对每个文本段各扫一遍」：
 * 50 个文件 × 30 个段 = 1500 次正则编译 + 1500 次全段扫描，
 * 实测 16KB 内容要 98ms、32KB 要 741ms —— 单帧预算只有 16ms。
 *
 * 合并成一个 alternation 后是「一次扫描」，代价从
 * O(段 × 文件 × 长度) 降到 O(段 × 长度)。
 *
 * needle 已按长度降序排好，alternation 里长的在前 —— 保证 `out/a.md`
 * 优先于 `a.md` 命中（正则 alternation 取最先匹配的分支）。
 */
function buildBareWorkspaceRefMatcher(
  files?: CHAT.TFile[] | null
): BareWorkspaceRefMatcher | null {
  const refs = collectBareWorkspacePathRefs(files);
  if (!refs.length) {
    return null;
  }

  const urlByNeedle = new Map<string, string>();
  const alternatives: string[] = [];
  for (const ref of refs) {
    if (urlByNeedle.has(ref.needle)) {
      continue;
    }
    urlByNeedle.set(ref.needle, ref.url);
    alternatives.push(ref.needle.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"));
  }

  return {
    pattern: new RegExp(
      `(?<![\\w./-])(?:${alternatives.join("|")})(?![\\w./-])`,
      "g"
    ),
    urlByNeedle,
  };
}

function rewriteBareWorkspaceFileRefs(
  segment: string,
  matcher: BareWorkspaceRefMatcher | null
) {
  if (!matcher) {
    return segment;
  }
  // 裸文件名一个都不在正文里时跳过整趟 protected 分段扫描；
  // includes 是 memchr 级扫描，比正则分段便宜一个量级。
  let anyNeedle = false;
  for (const needle of matcher.urlByNeedle.keys()) {
    if (segment.includes(needle)) {
      anyNeedle = true;
      break;
    }
  }
  if (!anyNeedle) {
    return segment;
  }
  return segment
    .split(PROTECTED_MARKDOWN_SEGMENT_PATTERN)
    .map((part) => {
      if (
        !part ||
        part.startsWith("[") ||
        part.startsWith("`") ||
        part.startsWith("<") ||
        /^https?:\/\//i.test(part)
      ) {
        return part;
      }
      return part.replace(matcher.pattern, (needle) => {
        const url = matcher.urlByNeedle.get(needle);
        return url ? embedBareWorkspaceRef(needle, url) : needle;
      });
    })
    .join("");
}

/**
 * 沙箱 / 本机 Home 物理绝对路径的展示规范化。
 *
 * Agent 的 cwd 是沙箱 `home/workspace`，`pwd` 给出
 * `/home/user/workspace/home/workspace/accept-1230`——物理上没错，
 * 但回复里展示成重复嵌套路径是错的。展示层统一剥到 Home 相对
 * 路径 `workspace/accept-1230`（与 normalizeRelativePath 同一身份），
 * 后续裸路径改写再把它嵌图 / 变链接。代码围栏由调用方分段排除。
 */
const HOME_ABSOLUTE_PATH_PATTERN =
  /(?<![\w./-])(?:\/home\/user\/workspace\/home\/|[^\s<>"'`()[\]{}]*?\/home-data\/[^/\s<>"'`()[\]{}]+\/home\/)((?:workspace|memory|skills|\.cute)\/[^\s<>"'`()[\]{}]+|(?:workspace|memory|skills|\.cute)(?![\w/-])|MEMORY\.md(?![\w/-]))/g;

const WINDOWS_HOME_ABSOLUTE_PATH_PATTERN =
  /(?<![\w./-])[A-Za-z]:\\(?:[^\s<>"'`()[\]{}]+\\)*?home-data\\[^\\\s<>"'`()[\]{}]+\\home\\((?:workspace|memory|skills|\.cute)\\[^\s<>"'`()[\]{}]+)/g;

function normalizeHomeAbsolutePaths(segment: string): string {
  if (
    !segment.includes("/home/") &&
    !segment.includes("/home-data/") &&
    !segment.includes("home-data\\")
  ) {
    return segment;
  }
  const windowsNormalized = segment.replace(
    WINDOWS_HOME_ABSOLUTE_PATH_PATTERN,
    (_full, homePath: string) => {
      const slashPath = homePath.replace(/\\/g, "/");
      const trailing = slashPath.match(/[.,;:!?，。；：！？、]+$/)?.[0] || "";
      return slashPath.slice(0, slashPath.length - trailing.length) + trailing;
    }
  );
  segment = windowsNormalized;
  HOME_ABSOLUTE_PATH_PATTERN.lastIndex = 0;
  return segment.replace(HOME_ABSOLUTE_PATH_PATTERN, (_full, homePath: string) => {
    // 尾随标点不属于路径，剥掉后原样保留在路径之后。
    const trailing = homePath.match(/[.,;:!?，。；：！？、]+$/)?.[0] || "";
    return homePath.slice(0, homePath.length - trailing.length) + trailing;
  });
}

const BARE_HOME_PATH_PATTERN =
  /(?<![\w./-])((?:workspace|memory|skills|\.cute)\/[^\s<>"'`()\[\]{}]+?\.[A-Za-z0-9]{1,10})(?![\w./-])/g;

/**
 * 正文裸写的 Home 相对路径截取补前缀：图片嵌图、其他文件变链接。
 * 代码围栏由调用方分段排除，行内代码/已有链接/外链由 protected
 * 分段排除；尾随中英文标点不吞进路径。
 */
function rewriteBareHomePathRefs(segment: string, sessionId: string) {
  if (!sessionId) {
    return segment;
  }
  return segment
    .split(PROTECTED_MARKDOWN_SEGMENT_PATTERN)
    .map((part) => {
      if (
        !part ||
        part.startsWith("[") ||
        part.startsWith("`") ||
        part.startsWith("<") ||
        /^https?:\/\//i.test(part)
      ) {
        return part;
      }
      BARE_HOME_PATH_PATTERN.lastIndex = 0;
      return part.replace(BARE_HOME_PATH_PATTERN, (full, homePath: string) => {
        const trimmed = homePath.replace(/[.,;:!?，。；：！？、]+$/, "");
        if (!isHomeRelativePath(trimmed)) {
          return full;
        }
        const url = buildHomePreviewUrl(sessionId, trimmed);
        return embedBareWorkspaceRef(trimmed, url) + full.slice(trimmed.length);
      });
    })
    .join("");
}

/**
 * 渲染前把相对文件引用替换为产物 URL。
 * 比仅改 img/a 组件更稳：浏览器默认会把 report.md 解析成当前页 origin，
 * 第三方渲染器也各有自己的 URL 处理。
 */
export function rewriteMarkdownArtifactRefs(
  content?: string | null,
  files?: CHAT.TFile[] | null,
  baseUrl?: string | null,
  options?: { rewriteBareRefs?: boolean; sessionId?: string | null }
): string {
  const source = content ?? "";
  const hasBaseUrl = Boolean(toText(baseUrl));
  const sessionId = toText(options?.sessionId);
  if (!source) {
    return source;
  }

  // matcher 与 lookup 都只建一次：按文件数组引用缓存，流式 token 不再重复建索引。
  // 没有产物表（文件预览）时只走 baseUrl 解析，不做「裸文件名变链接」的猜测。
  const index = files?.length ? getArtifactRewriteIndex(files) : null;
  const matcher = index?.matcher ?? null;
  const lookup = index?.lookup ?? new Map<string, CHAT.TFile>();
  const urlLookup = index?.urlLookup ?? new Map<string, CHAT.TFile>();
  const rewriteBareRefs = options?.rewriteBareRefs !== false;

  // 快速路径：三趟改写都无命中可能时原样返回，不做全文正则分段。
  // 流式长正文每帧都走这里，includes 预检比正则扫描便宜得多。
  const mayRewriteLinks =
    Boolean(files?.length || hasBaseUrl || sessionId) &&
    source.includes("](");
  const mayRewriteBareImages = source.includes("http");
  const mayRewriteBareRefs =
    rewriteBareRefs &&
    matcher !== null &&
    [...matcher.urlByNeedle.keys()].some((needle) =>
      source.includes(needle)
    );
  const mayRewriteBareHomePaths =
    rewriteBareRefs &&
    Boolean(sessionId) &&
    !hasBaseUrl &&
    /(?:workspace|memory|skills|\.cute)\//.test(source);
  const mayNormalizeHomeAbsolutePaths =
    source.includes("/home/user/workspace/home/") ||
    source.includes("/home-data/") ||
    source.includes("home-data\\");
  if (
    !mayRewriteLinks &&
    !mayRewriteBareImages &&
    !mayRewriteBareRefs &&
    !mayRewriteBareHomePaths &&
    !mayNormalizeHomeAbsolutePaths
  ) {
    return source;
  }

  const segments = source.includes("```")
    ? source.split(CODE_FENCE_SEGMENT_PATTERN)
    : [source];
  return segments
    .map((segment) => {
      if (segment.startsWith("```")) {
        return segment;
      }
      const normalizedSegment = mayNormalizeHomeAbsolutePaths
        ? normalizeHomeAbsolutePaths(segment)
        : segment;
      const withMarkdownLinks = mayRewriteLinks
        ? normalizedSegment.replace(
            MARKDOWN_LINK_OR_IMAGE_PATTERN,
            (full, prefix: string, href: string, suffix: string) => {
              const resolved = resolveMarkdownArtifactHrefWithLookup(
                href,
                lookup,
                baseUrl,
                urlLookup,
                sessionId
              );
              if (!resolved || resolved === href) {
                return full;
              }
              return `${prefix}${resolved}${suffix}`;
            }
          )
        : normalizedSegment;
      const withLinks =
        withMarkdownLinks && mayRewriteBareImages
          ? rewriteBareImageUrls(withMarkdownLinks, (url) =>
            resolveMarkdownArtifactHrefWithLookup(
              url,
              lookup,
              undefined,
              urlLookup,
              sessionId
            )
          )
          : withMarkdownLinks;
      const withBareRefs = mayRewriteBareRefs
        ? rewriteBareWorkspaceFileRefs(withLinks, matcher)
        : withLinks;
      return mayRewriteBareHomePaths
        ? rewriteBareHomePathRefs(withBareRefs, sessionId)
        : withBareRefs;
    })
    .join("");
}

/**
 * 流式增量改写器：内容只追加时，已落定前缀的改写结果直接复用，
 * 每帧只改写尾部约 2KB，不再对全文跑三趟正则（40KB 正文实测约 1ms/帧）。
 *
 * 落定边界选在空行处，且必须满足跨界构造守卫，否则本帧不推进落定点
 * （尾部变大、结果仍正确）：
 * - 反引号总数为偶数（裸图改写的行内代码奇偶判定不翻转）；
 * - ``` 出现次数为偶数（围栏分段配对在边界处重置）；
 * - 落定块内没有未闭合的 `[`（链接可能在尾部补完）；
 * - 落定块内没有未闭合的 `<`（HTML 标签可能跨界）。
 * 产物表 / baseUrl / sessionId / rewriteBareRefs 任一变化都全量重算。
 */
export class IncrementalMarkdownArtifactRewriter {
  private prevContent = "";
  private prevFiles: CHAT.TFile[] | null | undefined;
  private prevKey = "";
  private settledLength = 0;
  private settledNormalized = "";
  /** 最近一次实际改写的字符数（测试用）。 */
  lastRewrittenChars = 0;

  rewrite(
    content: string,
    files?: CHAT.TFile[] | null,
    baseUrl?: string | null,
    options?: { rewriteBareRefs?: boolean; sessionId?: string | null }
  ): string {
    const key = [
      baseUrl ?? "",
      options?.sessionId ?? "",
      options?.rewriteBareRefs === false ? "0" : "1",
    ].join("\u0000");
    const appendOnly =
      files === this.prevFiles &&
      key === this.prevKey &&
      content.length >= this.prevContent.length &&
      content.startsWith(this.prevContent);
    if (!appendOnly) {
      this.prevFiles = files;
      this.prevKey = key;
      this.prevContent = content;
      this.settledLength = 0;
      this.settledNormalized = "";
      this.lastRewrittenChars = content.length;
      return rewriteMarkdownArtifactRefs(content, files, baseUrl, options);
    }
    this.prevContent = content;
    if (content.length < 4096) {
      this.lastRewrittenChars = content.length;
      return rewriteMarkdownArtifactRefs(content, files, baseUrl, options);
    }
    // 推进落定点到尾部约 2KB 之前的最后一个空行边界。
    const limit = content.length - 2048;
    const boundary = content.lastIndexOf("\n\n", limit);
    if (boundary > this.settledLength) {
      const nextSettled = boundary + 2;
      const chunk = content.slice(this.settledLength, nextSettled);
      if (canSettleChunk(chunk)) {
        this.settledNormalized += rewriteMarkdownArtifactRefs(
          chunk,
          files,
          baseUrl,
          options
        );
        this.settledLength = nextSettled;
      }
    }
    const tail = content.slice(this.settledLength);
    this.lastRewrittenChars = tail.length;
    return (
      this.settledNormalized +
      rewriteMarkdownArtifactRefs(tail, files, baseUrl, options)
    );
  }
}

function canSettleChunk(chunk: string): boolean {
  let ticks = 0;
  for (
    let at = chunk.indexOf("`");
    at >= 0;
    at = chunk.indexOf("`", at + 1)
  ) {
    ticks += 1;
  }
  if (ticks % 2 === 1) {
    return false;
  }
  let fences = 0;
  for (
    let at = chunk.indexOf("```");
    at >= 0;
    at = chunk.indexOf("```", at + 3)
  ) {
    fences += 1;
  }
  if (fences % 2 === 1) {
    return false;
  }
  if (chunk.lastIndexOf("[") > chunk.lastIndexOf("]")) {
    return false;
  }
  if (chunk.lastIndexOf("<") > chunk.lastIndexOf(">")) {
    return false;
  }
  return true;
}
