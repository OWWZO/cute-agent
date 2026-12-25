/**
 * Markdown 块级切分的纯逻辑。
 *
 * 抽成独立模块（同 `Dialogue/markdown/codeHighlightPolicy.ts`）：
 * 1. 策略是纯函数，可以直接断言，不必搭渲染环境；
 * 2. `MarkdownRenderer` 只导出组件，避免 fast-refresh 失效。
 */

import { parseMarkdownIntoBlocks } from "streamdown";

/**
 * 链接引用定义：`[ref]: https://example.com`。
 *
 * 块级切分会把它与引用它的正文切到不同块，而每个块是**独立文档**解析的 ——
 * 定义不在同一文档里，`[文档][ref]` 就会退化成字面文本。
 * 实测：`参见 [文档][ref]。` 单独渲染 → `参见 [文档][ref]。`（链接丢失）。
 */
const LINK_DEF_LINE = /^\s{0,3}\[[^\]^]+\]:\s*\S+/;

/**
 * 脚注定义：`[^1]: 脚注内容`。
 *
 * 必须**排除**：它不像链接定义那样渲染为空，而是会渲染出一整个
 * `<section data-footnotes>`。追加到每个块会让脚注区重复 N 次。
 * 实测：脚注引用与定义切到同一块时切分结果与整段渲染完全一致，无需处理。
 */
const FOOTNOTE_DEF_LINE = /^\s{0,3}\[\^[^\]]+\]:/;

/**
 * 收集全部块里的链接引用定义（去重、保序）。
 *
 * 返回空串表示「这份内容没有链接引用定义」，调用方据此跳过追加。
 *
 * ⚠️ 必须跳过代码围栏内的行。围栏里的 `[ref]: url` 只是被展示的文本，
 * CommonMark 不会把它当作链接定义 —— 实测整段渲染 `WHOLE_HAS_ANCHOR=false`，
 * 若把它提升为文档级定义再追加给正文块，就会凭空生成指向该 URL 的真实 `<a>`：
 * 任何展示 YAML / Markdown 示例配置的回答都会中招（内容完整性 + 链接注入）。
 */
function collectBlockLinkDefinitions(block: string): string[] {
  const defs: string[] = [];
  let fence: string | null = null;
  for (const line of block.split("\n")) {
    const fenceMatch = /^\s{0,3}(`{3,}|~{3,})/.exec(line);
    if (fenceMatch) {
      const marker = fenceMatch[1][0];
      if (fence === null) {
        fence = marker;
      } else if (fence === marker) {
        fence = null;
      }
      continue;
    }
    // 围栏内（含缩进代码块）一律不参与定义收集。
    if (fence !== null || /^\s{4,}\S/.test(line)) {
      continue;
    }
    if (FOOTNOTE_DEF_LINE.test(line)) {
      continue;
    }
    if (LINK_DEF_LINE.test(line)) {
      defs.push(line);
    }
  }
  return defs;
}

/**
 * 跨渲染复用每块的定义扫描结果：流式时只有末尾块在增长，前缀块直接命中缓存。
 */
export class LinkDefinitionCache {
  private entries: Array<{ block: string; defs: string[] }> = [];
  /** 最近一次 collect 实际扫描的块数（测试用，避免为扫全量做隐式回归）。 */
  lastScannedBlockCount = 0;

  collect(blocks: readonly string[]): string {
    const nextEntries: Array<{ block: string; defs: string[] }> = [];
    let scanned = 0;
    for (let index = 0; index < blocks.length; index += 1) {
      const block = blocks[index];
      const previous = this.entries[index];
      if (previous && previous.block === block) {
        nextEntries.push(previous);
        continue;
      }
      nextEntries.push({
        block,
        defs: collectBlockLinkDefinitions(block),
      });
      scanned += 1;
    }
    this.entries = nextEntries;
    this.lastScannedBlockCount = scanned;

    const defs: string[] = [];
    const seen = new Set<string>();
    for (const entry of nextEntries) {
      for (const line of entry.defs) {
        if (!seen.has(line)) {
          seen.add(line);
          defs.push(line);
        }
      }
    }
    return defs.join("\n");
  }
}

const defaultLinkDefinitionCache = new LinkDefinitionCache();

export function collectLinkDefinitions(blocks: readonly string[]): string {
  return defaultLinkDefinitionCache.collect(blocks);
}

/**
 * 把 Markdown 切成可独立渲染的块。
 *
 * 流式期间每帧只有**最后一块**在增长，前面几块内容不变 —— 配上逐块 `memo`
 * 就能只重解析最后一块，而不是每帧整段重解析（实测 400 行累计场景 4.4x）。
 *
 * 切分本身用 `streamdown` 导出的 `parseMarkdownIntoBlocks`：它已经处理了
 * 未闭合围栏、HTML 块、表格等边界，不自己再写一遍切分规则。
 */
export function splitMarkdownBlocks(content: string): string[] {
  return parseMarkdownIntoBlocks(content);
}

/** 增量切块时尾部至少保留重切的字符数（覆盖跨块构造的回溯范围）。 */
const INCREMENTAL_TAIL_CHARS = 2048;

/**
 * 计算每块在原文中的偏移。streamdown 的块是原文的精确子串且按序排列
 * （含 "\n\n" 分隔块）；顺序查找 + 间隙只能是空白，任一不符返回 null，
 * 调用方回退全量切分，不拿猜测的偏移冒险。
 */
function blockOffsets(
  content: string,
  blocks: readonly string[],
  baseOffset: number
): number[] | null {
  const offsets: number[] = [];
  let pos = 0;
  for (const block of blocks) {
    const index = content.indexOf(block, pos);
    if (index < 0) {
      return null;
    }
    if (content.slice(pos, index).trim() !== "") {
      return null;
    }
    offsets.push(baseOffset + index);
    pos = index + block.length;
  }
  if (content.slice(pos).trim() !== "") {
    return null;
  }
  return offsets;
}

/**
 * 流式增量切块器：内容只追加时，已落定块直接复用，只重切尾部。
 *
 * 全量 parseMarkdownIntoBlocks 是 O(全文)/帧（40KB 正文实测约 10ms/帧，
 * 是流式帧预算的最大单项）。追加场景下前面的块不会被尾部改写，
 * 唯一例外是跨块构造（未闭合 HTML pre/script/comment、列表/表格/
 * setext 等把上一块并入尾块）：尾部至少保留最后 2 块且约 2KB 重切，
 * 未闭合的 pre/script/style/textarea/comment 则从其起始块重切。
 * 内容不是追加（换消息、产物表变化导致改写不同）时自动全量切分。
 */
export class IncrementalMarkdownBlockSplitter {
  private prevContent = "";
  private prevBlocks: string[] = [];
  private prevOffsets: number[] = [];
  /** 最近一次实际重切的字符数（测试用）。 */
  lastResplitChars = 0;

  split(content: string): string[] {
    if (content === this.prevContent) {
      this.lastResplitChars = 0;
      return this.prevBlocks;
    }
    const canIncrement =
      this.prevBlocks.length >= 4 &&
      content.length > this.prevContent.length &&
      content.startsWith(this.prevContent);
    if (canIncrement) {
      const incremental = this.splitIncremental(content);
      if (incremental) {
        return incremental;
      }
    }
    return this.splitFull(content);
  }

  private splitFull(content: string): string[] {
    const blocks = parseMarkdownIntoBlocks(content);
    const offsets = blockOffsets(content, blocks, 0);
    this.prevContent = content;
    this.prevBlocks = blocks;
    this.prevOffsets = offsets ?? [];
    this.lastResplitChars = content.length;
    return blocks;
  }

  private splitIncremental(content: string): string[] | null {
    if (this.prevOffsets.length !== this.prevBlocks.length) {
      return null;
    }
    // 重切起点：最后 2 块之前、且尾部约 INCREMENTAL_TAIL_CHARS 的块边界。
    let keep = this.prevBlocks.length - 2;
    const tailStartLimit = this.prevContent.length - INCREMENTAL_TAIL_CHARS;
    while (keep > 0 && this.prevOffsets[keep] > tailStartLimit) {
      keep -= 1;
    }
    // 未闭合的跨块 HTML 构造从其起始块重切。
    const unclosedAt = unclosedHtmlConstructStart(this.prevContent);
    if (unclosedAt >= 0) {
      while (keep > 0 && this.prevOffsets[keep] > unclosedAt) {
        keep -= 1;
      }
    }
    if (keep <= 0) {
      return null;
    }
    const tailOffset = this.prevOffsets[keep];
    const tail = content.slice(tailOffset);
    const tailBlocks = parseMarkdownIntoBlocks(tail);
    const tailOffsets = blockOffsets(tail, tailBlocks, tailOffset);
    if (!tailOffsets) {
      return null;
    }
    const blocks = [...this.prevBlocks.slice(0, keep), ...tailBlocks];
    const offsets = [...this.prevOffsets.slice(0, keep), ...tailOffsets];
    this.prevContent = content;
    this.prevBlocks = blocks;
    this.prevOffsets = offsets;
    this.lastResplitChars = tail.length;
    return blocks;
  }
}

/** 未闭合的 pre/script/style/textarea/comment 起始位置；没有返回 -1。 */
function unclosedHtmlConstructStart(content: string): number {
  const lower = content.toLowerCase();
  let earliest = -1;
  const constructs: Array<[string, string]> = [
    ["<pre", "</pre>"],
    ["<script", "</script>"],
    ["<style", "</style>"],
    ["<textarea", "</textarea>"],
    ["<!--", "-->"],
  ];
  for (const [open, close] of constructs) {
    const openAt = lower.lastIndexOf(open);
    if (openAt >= 0 && lower.indexOf(close, openAt) < 0) {
      earliest = earliest < 0 ? openAt : Math.min(earliest, openAt);
    }
  }
  return earliest;
}

/**
 * 给单个块补上链接引用定义。
 *
 * 定义段渲染出来是**空的**（实测 `[ref]: https://e.com` → `""`），所以追加
 * 它不会多出可见内容，只是让 `[文档][ref]` 能在块内解析成真正的链接。
 *
 * 只追加**该块还没有**的那几行。原先用 `block.includes(defs)` 整组判等：
 * 块只含多个定义中的某一个时判定失败，整组被重复追加（实测
 * `"[r]: https://x.com"` → `"[r]: https://x.com\n\n[r]: https://x.com\n[r2]: https://y.com"`）。
 * CommonMark 取首个定义，所以不致错渲染，但每帧都要多解析这段冗余文本。
 */
export function withLinkDefinitions(block: string, defs: string): string {
  if (!defs) {
    return block;
  }
  const existing = new Set(block.split("\n"));
  const missing = defs.split("\n").filter((line) => !existing.has(line));
  if (missing.length === 0) {
    return block;
  }
  return `${block}\n\n${missing.join("\n")}`;
}

/**
 * 批量为每个块补齐链接定义。
 *
 * 抽成单一入口是为了让调用方能用 `useMemo` 只算一次：流式时父组件每帧重渲染，
 * 若在 render 里内联 `blocks.map(...)`，已落定的块每次也会拿到**新字符串**，
 * 逐块 `memo` 的 `content` 比较永远不相等，块级增量直接失效。
 */
export function buildMarkdownBlockContents(
  blocks: readonly string[],
  defs: string
): string[] {
  if (!defs) {
    return blocks.slice();
  }
  return blocks.map((block) => withLinkDefinitions(block, defs));
}

/**
 * 块内容身份缓存：defs 非空时 withLinkDefinitions 每帧给每块拼新字符串，
 * 逐块 memo 的 content 比较永不相等、全部块每帧重解析。按下标缓存
 * (block, defs) → content，块与 defs 都没变时返回同一字符串引用。
 */
export class MarkdownBlockContentsCache {
  private entries: Array<{ block: string; defs: string; content: string }> =
    [];

  build(blocks: readonly string[], defs: string): string[] {
    if (!defs) {
      this.entries = [];
      return blocks.slice();
    }
    const nextEntries: typeof this.entries = [];
    const contents = blocks.map((block, index) => {
      const previous = this.entries[index];
      if (previous && previous.block === block && previous.defs === defs) {
        nextEntries.push(previous);
        return previous.content;
      }
      const content = withLinkDefinitions(block, defs);
      nextEntries.push({ block, defs, content });
      return content;
    });
    this.entries = nextEntries;
    return contents;
  }
}
