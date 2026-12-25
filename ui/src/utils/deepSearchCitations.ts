import type { DeepSearchCardItem } from "@/types/deepSearch";

/**
 * Deep Research 报告尾部参考文献段的剥离与解析。
 *
 * 引用改走右上角「来源」侧边栏后，报告正文不再在最下面堆一遍链接：
 * - 有结构化 sources 时，尾部参考文献段直接剥掉，侧边栏用结构化数据；
 * - 结构化 sources 为空（旧数据/兜底）时，先从该段解析出链接再剥掉，
 *   保证引用不丢、只是换了位置。
 *
 * 保守原则：只处理文档尾部最后一个此类标题，且其后没有其他标题正文、
 * 段落以链接列表为主时才剥离；正文中间的同名标题、纯文字段落原样保留。
 * 流式中标题刚出现、链接还没写完时先把标题藏掉，避免底部闪一截
 * 「参考文献」再消失；后续若写成正文段落，判定不成立会自动恢复。
 */

export type DeepSearchCitationsResult = {
  content: string;
  sources: DeepSearchCardItem[];
};

const CITATION_HEADING_RE =
  /^(#{1,6})\s+(?:\*\*|__)?\s*(参考文献|参考来源|引用来源|引用|来源|references|sources)\s*(?:\*\*|__)?\s*[:：]?\s*$/i;

/** 独占一行的加粗标题，如 `**参考文献**`。 */
const CITATION_BOLD_HEADING_RE =
  /^(?:\*\*|__)\s*(参考文献|参考来源|引用来源|引用|来源|references|sources)\s*[:：]?\s*(?:\*\*|__)\s*[:：]?\s*$/i;

const ANY_HEADING_RE = /^#{1,6}\s+\S/;
const FENCE_RE = /^\s*(```|~~~)/;
const MARKDOWN_LINK_RE = /\[([^\]]*)\]\(\s*<?(https?:\/\/[^)\s>]+)>?(?:\s+"[^"]*")?\s*\)/g;
const BARE_URL_RE = /https?:\/\/[^\s<>"'）】\]]+/g;
const FOOTNOTE_DEF_RE = /^\s*\[\^[^\]]+\]\s*[:：]\s*(.+)$/;

function isCitationHeading(line: string): boolean {
  const trimmed = line.trim();
  return CITATION_HEADING_RE.test(trimmed) || CITATION_BOLD_HEADING_RE.test(trimmed);
}

function lineHasLink(line: string): boolean {
  MARKDOWN_LINK_RE.lastIndex = 0;
  BARE_URL_RE.lastIndex = 0;
  return MARKDOWN_LINK_RE.test(line) || BARE_URL_RE.test(line);
}

function cleanUrl(url: string): string {
  return url.replace(/[.,;:!?，。；：！？]+$/, "").replace(/\)+$/, "");
}

function hostnameOf(url: string): string {
  try {
    return new URL(url).hostname.replace(/^www\./, "");
  } catch {
    return "";
  }
}

/** 从参考文献段的文本里解析链接条目（标题 + URL），按 URL 去重保序。 */
function parseCitationLinks(tail: string): DeepSearchCardItem[] {
  const sources: DeepSearchCardItem[] = [];
  const seen = new Set<string>();
  const push = (name: string, url: string) => {
    const cleaned = cleanUrl(url.trim());
    if (!cleaned || seen.has(cleaned)) {
      return;
    }
    seen.add(cleaned);
    sources.push({
      name: name.trim() || hostnameOf(cleaned) || cleaned,
      url: cleaned,
      pageContent: "",
    });
  };

  for (const rawLine of tail.split("\n")) {
    const line = rawLine.trim();
    if (!line) {
      continue;
    }
    // 脚注定义行 [^1]: 标题 https://… —— 先剥掉脚注标记再走通用解析。
    const footnote = FOOTNOTE_DEF_RE.exec(line);
    const body = footnote ? footnote[1] : line;

    let matchedMarkdown = false;
    MARKDOWN_LINK_RE.lastIndex = 0;
    for (const match of body.matchAll(MARKDOWN_LINK_RE)) {
      matchedMarkdown = true;
      push(match[1], match[2]);
    }
    if (matchedMarkdown) {
      continue;
    }
    BARE_URL_RE.lastIndex = 0;
    for (const match of body.matchAll(BARE_URL_RE)) {
      // 裸链接行：链接前的文字（去掉列表/编号标记）当标题。
      const before = body
        .slice(0, match.index)
        .replace(/^[-*+]\s+/, "")
        .replace(/^\d+[.)、]\s*/, "")
        .replace(/^\[\d+\]\s*/, "")
        .replace(/[:：\-—–·\s]+$/, "")
        .trim();
      push(before, match[0]);
    }
  }
  return sources;
}

function usableSources(
  sources: DeepSearchCardItem[] | undefined
): DeepSearchCardItem[] {
  return (sources ?? []).filter(
    (source) => source.url?.trim() || source.name?.trim()
  );
}

export function extractDeepSearchCitations(
  content: string,
  structuredSources?: DeepSearchCardItem[]
): DeepSearchCitationsResult {
  const structured = usableSources(structuredSources);
  if (!content) {
    return { content, sources: structured };
  }

  const lines = content.split("\n");
  // 找尾部最后一个引用标题（跳过代码围栏内的行）。
  let headingIndex = -1;
  let inFence = false;
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index];
    if (FENCE_RE.test(line)) {
      inFence = !inFence;
      continue;
    }
    if (!inFence && isCitationHeading(line)) {
      headingIndex = index;
    }
  }
  if (headingIndex < 0) {
    return { content, sources: structured };
  }

  const tailLines = lines.slice(headingIndex + 1);
  // 标题之后还有其他标题，说明它在正文中间（或后面还有章节），不剥。
  if (tailLines.some((line) => ANY_HEADING_RE.test(line.trim()))) {
    return { content, sources: structured };
  }

  const nonEmpty = tailLines.filter((line) => line.trim());
  if (nonEmpty.length > 0) {
    const linkLines = nonEmpty.filter(lineHasLink).length;
    // 段落以链接列表为主才剥；纯文字/以正文为主的同名段落原样保留。
    if (linkLines === 0 || linkLines / nonEmpty.length < 0.6) {
      return { content, sources: structured };
    }
  }

  const parsed = structured.length ? [] : parseCitationLinks(tailLines.join("\n"));
  // 剥掉标题前紧贴的分隔线，避免正文末尾留一条孤线。
  let cutIndex = headingIndex;
  while (cutIndex > 0 && !lines[cutIndex - 1].trim()) {
    cutIndex -= 1;
  }
  if (cutIndex > 0 && /^\s*(-{3,}|\*{3,}|_{3,})\s*$/.test(lines[cutIndex - 1])) {
    cutIndex -= 1;
  }
  const stripped = lines.slice(0, cutIndex).join("\n").trimEnd();
  return {
    content: stripped,
    sources: structured.length ? structured : parsed,
  };
}
