export interface CuteUiTextSegment {
  kind: 'text';
  text: string;
}

export interface CuteUiBlockSegment {
  kind: 'ui';
  /** 消息内顺序号；身份由外层再叠加会话与消息，流式增长期间不换 id */
  blockId: string;
  index: number;
  code: string;
  /** 是否已经出现收尾围栏；流式未结束时为 false */
  closed: boolean;
}

export type CuteUiSegment = CuteUiTextSegment | CuteUiBlockSegment;

const OPEN_FENCE = /^ {0,3}```cute-ui(?:[ \t][^\r\n]*)?\r?\n$/;
const CLOSE_FENCE = /^ {0,3}```[ \t]*\r?\n?$/;

export function cuteUiBlockId(index: number): string {
  return `b${index}`;
}

/**
 * 把 Markdown 切成「正文 / ```cute-ui 围栏块」交替序列。
 * 只认 ```cute-ui 围栏，其它围栏（```js、```json 等）原样留在正文里。
 */
export function splitCuteUiBlocks(markdown: string): CuteUiSegment[] {
  // 快速路径：没有 cute-ui 围栏时整段是正文，不逐行扫描全文。
  if (!markdown.includes('cute-ui')) {
    return markdown ? [{ kind: 'text', text: markdown }] : [];
  }
  const lines = markdown.match(/[^\n]*\n|[^\n]+$/g) ?? [];
  const segments: CuteUiSegment[] = [];
  let textBuffer = '';
  let index = 0;
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];
    if (!OPEN_FENCE.test(line)) {
      textBuffer += line;
      i++;
      continue;
    }

    if (textBuffer) {
      segments.push({ kind: 'text', text: textBuffer });
      textBuffer = '';
    }
    i++;

    const codeLines: string[] = [];
    let closed = false;
    while (i < lines.length) {
      if (CLOSE_FENCE.test(lines[i])) {
        closed = true;
        i++;
        break;
      }
      codeLines.push(lines[i]);
      i++;
    }

    const code = codeLines.join('');
    segments.push({
      kind: 'ui',
      blockId: cuteUiBlockId(index),
      index,
      code,
      closed,
    });
    index++;
  }

  if (textBuffer) {
    segments.push({ kind: 'text', text: textBuffer });
  }
  return segments;
}

/**
 * 流式渲染专用：末尾半截的开围栏和闭围栏先留在扫描器里，不闪成正文/代码。
 * 完整消息仍走 splitCuteUiBlocks，避免把普通文本里行首的反引号误吞。
 */
export function splitStreamingCuteUiBlocks(markdown: string): CuteUiSegment[] {
  // 快速路径：没有 cute-ui 且末行不是半截开围栏时整段是正文。
  if (!markdown.includes('cute-ui')) {
    const lastLine = markdown.slice(markdown.lastIndexOf('\n') + 1);
    const trimmed = lastLine.trimStart();
    const partialFence =
      !/\r?\n$/.test(lastLine) &&
      trimmed.startsWith('`') &&
      '```cute-ui'.startsWith(trimmed);
    if (!partialFence) {
      return markdown ? [{ kind: 'text', text: markdown }] : [];
    }
  }
  const lines = markdown.match(/[^\n]*\n|[^\n]+$/g) ?? [];
  const segments: CuteUiSegment[] = [];
  let textBuffer = '';
  let index = 0;
  let i = 0;

  const isPartialOpeningFence = (line: string, last: boolean) => {
    if (!last || /\r?\n$/.test(line)) return false;
    const trimmed = line.trimStart();
    return trimmed.startsWith('`') && '```cute-ui'.startsWith(trimmed);
  };

  while (i < lines.length) {
    const line = lines[i];
    const last = i === lines.length - 1;
    if (isPartialOpeningFence(line, last)) break;

    const openingWithoutNewline = /^ {0,3}```cute-ui(?:[ \t][^\r\n]*)?$/.test(line);
    if (!OPEN_FENCE.test(line) && !openingWithoutNewline) {
      textBuffer += line;
      i++;
      continue;
    }

    if (textBuffer) {
      segments.push({ kind: 'text', text: textBuffer });
      textBuffer = '';
    }
    i++;

    const codeLines: string[] = [];
    let closed = false;
    while (i < lines.length) {
      const codeLine = lines[i];
      const codeLast = i === lines.length - 1;
      if (CLOSE_FENCE.test(codeLine)) {
        closed = true;
        i++;
        break;
      }
      if (
        codeLast &&
        !/\r?\n$/.test(codeLine) &&
        /^ {0,3}`{1,2}[ \t]*$/.test(codeLine)
      ) {
        break;
      }
      codeLines.push(codeLine);
      i++;
    }

    const code = codeLines.join('');
    segments.push({
      kind: 'ui',
      blockId: cuteUiBlockId(index),
      index,
      code,
      closed,
    });
    index++;
  }

  if (textBuffer) segments.push({ kind: 'text', text: textBuffer });
  return segments;
}

/** 只取 UI 块，供编译调度使用。 */
export function collectCuteUiBlocks(markdown: string): CuteUiBlockSegment[] {
  return splitCuteUiBlocks(markdown).filter(
    (segment): segment is CuteUiBlockSegment => segment.kind === 'ui',
  );
}
