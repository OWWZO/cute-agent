export type JsxMode = 'code' | 'jsxTag' | 'jsxChildren';

export interface OpenBracket {
  ch: '(' | '[' | '{';
  index: number;
  jsxExpr: boolean;
  returnMode: JsxMode | null;
}

export interface OpenElement {
  tag: string;
  start: number;
  parentMode: JsxMode;
  /** 是否已经包含完整闭合的子元素（用于区分“刚开始写的元素”和“只差父级收尾”） */
  closedChild: boolean;
}

export interface ScanState {
  mode: JsxMode;
  brackets: OpenBracket[];
  jsxStack: OpenElement[];
  /** 尚未匹配到 `:` 的三元 `?`（按出现顺序），用于补全 `cond ? <X/> : null` */
  ternaries: Array<{ index: number; depth: number }>;
  /** 代码区里出现过的标识符（已跳字符串/注释/属性名），供禁用 API 检测使用 */
  identifiers: Array<{ name: string; index: number }>;
  /** 正在写、还没出现 `>` 的开标签 / 收标签起点 */
  partialTagStart: number | null;
  unterminated: { kind: 'string' | 'template' | 'comment' | 'regex'; start: number } | null;
  mismatch: { expected: string; actual: string; index: number } | null;
}

const IDENT_START = /[A-Za-z_$]/;
const WORD_CHAR = /[\w$]/;
const TAG_CHAR = /[\w$.-]/;
const HOOK_NAMES = new Set([
  'useState',
  'useReducer',
  'useRef',
  'useMemo',
  'useCallback',
  'useId',
  'useValue',
]);
const REGEX_KEYWORDS = new Set([
  'return',
  'typeof',
  'case',
  'in',
  'of',
  'new',
  'delete',
  'void',
  'instanceof',
  'yield',
  'await',
  'throw',
  'else',
  'do',
]);

function isIdentStart(ch: string | undefined): boolean {
  return ch !== undefined && IDENT_START.test(ch);
}

function closerOf(ch: '(' | '[' | '{'): string {
  return ch === '(' ? ')' : ch === '[' ? ']' : '}';
}

/** 跳过字符串；返回结束位置（闭引号之后），未闭合返回 -1。 */
function skipQuoted(src: string, start: number): number {
  const quote = src[start];
  let i = start + 1;
  while (i < src.length) {
    const ch = src[i];
    if (ch === '\\') {
      i += 2;
      continue;
    }
    if (ch === quote) return i + 1;
    if (ch === '\n') return -1;
    i++;
  }
  return -1;
}

/** 从 `{` 开始跳到配对 `}` 之后；处理字符串/模板/注释。 */
function skipBraced(src: string, braceStart: number): number {
  let depth = 0;
  let i = braceStart;
  while (i < src.length) {
    const ch = src[i];
    if (ch === '"' || ch === "'") {
      const end = skipQuoted(src, i);
      if (end === -1) return -1;
      i = end;
      continue;
    }
    if (ch === '`') {
      const end = skipTemplate(src, i);
      if (end === -1) return -1;
      i = end;
      continue;
    }
    if (ch === '/' && src[i + 1] === '/') {
      const nl = src.indexOf('\n', i);
      i = nl === -1 ? src.length : nl + 1;
      continue;
    }
    if (ch === '/' && src[i + 1] === '*') {
      const end = src.indexOf('*/', i + 2);
      if (end === -1) return -1;
      i = end + 2;
      continue;
    }
    if (ch === '{') depth++;
    if (ch === '}') {
      depth--;
      if (depth === 0) return i + 1;
    }
    i++;
  }
  return -1;
}

/** 跳过模板字符串（含 ${...} 嵌套）；未闭合返回 -1。 */
function skipTemplate(src: string, start: number): number {
  let i = start + 1;
  while (i < src.length) {
    const ch = src[i];
    if (ch === '\\') {
      i += 2;
      continue;
    }
    if (ch === '`') return i + 1;
    if (ch === '$' && src[i + 1] === '{') {
      const end = skipBraced(src, i + 1);
      if (end === -1) return -1;
      i = end;
      continue;
    }
    i++;
  }
  return -1;
}

/** 依据前一个有效字符/关键字判断 `/` 是否开始正则字面量（而非除法）。 */
function canStartRegex(
  src: string,
  slashIndex: number,
  prevSig: string,
  prevWord: string,
): boolean {
  if (REGEX_KEYWORDS.has(prevWord)) return true;
  if (prevSig === '') return true;
  if (prevSig === '"' || prevSig === "'") return false;
  if (/[A-Za-z0-9_$)\]}]/.test(prevSig)) return false;
  let j = slashIndex - 1;
  while (j >= 0 && /\s/.test(src[j])) j--;
  if (
    (src[j] === '+' && src[j - 1] === '+') ||
    (src[j] === '-' && src[j - 1] === '-')
  ) {
    return false;
  }
  return true;
}

/** 跳过正则字面量；返回结束位置（含 flags），未闭合返回 -1。 */
function skipRegex(src: string, start: number): number {
  let i = start + 1;
  let inClass = false;
  while (i < src.length) {
    const ch = src[i];
    if (ch === '\\') {
      i += 2;
      continue;
    }
    if (ch === '\n') return -1;
    if (ch === '[') inClass = true;
    else if (ch === ']') inClass = false;
    else if (ch === '/' && !inClass) {
      i++;
      while (i < src.length && /[a-z]/i.test(src[i])) i++;
      return i;
    }
    i++;
  }
  return -1;
}

function looksLikeJsxStart(
  src: string,
  i: number,
  prevSig: string,
  prevWord: string,
): boolean {
  const next = src[i + 1];
  if (!(isIdentStart(next) || next === '>')) return false;
  if (prevWord === 'return' || prevWord === 'default' || prevWord === 'case' || prevWord === 'yield') {
    return true;
  }
  return prevSig === '' || '(=,:?{[;&|!>'.includes(prevSig);
}

function readTagHead(src: string, start: number): { tag: string; next: number } | null {
  const i = start + 1;
  if (src[i] === '>') return { tag: '', next: i };
  if (!isIdentStart(src[i])) return null;
  let j = i;
  while (j < src.length && TAG_CHAR.test(src[j])) j++;
  const tag = src.slice(i, j);
  const after = src[j];
  if (after !== undefined && !/[\s/>]/.test(after)) return null;
  return { tag, next: j };
}

function nextNonSpaceChar(src: string, from: number): string {
  for (let i = from; i < src.length; i++) {
    if (!/\s/.test(src[i])) return src[i];
  }
  return '';
}

interface PendingTag {
  tag: string;
  start: number;
  parentMode: JsxMode;
}

/**
 * 对残缺的 JS/JSX 源码做一次结构扫描：
 * 记录当前处于代码 / JSX 开标签 / JSX 子节点哪种模式，以及所有尚未闭合的括号和元素。
 */
export function scanSource(src: string): ScanState {
  const brackets: OpenBracket[] = [];
  const jsxStack: OpenElement[] = [];
  const ternaries: ScanState['ternaries'] = [];
  const identifiers: ScanState['identifiers'] = [];
  const pendingTags: PendingTag[] = [];
  let mode: JsxMode = 'code';
  let partialTagStart: number | null = null;
  let unterminated: ScanState['unterminated'] = null;
  let mismatch: ScanState['mismatch'] = null;
  let prevSig = '';
  let prevWord = '';
  let i = 0;
  const n = src.length;

  while (i < n) {
    const ch = src[i];

    if (mode === 'code') {
      if (/\s/.test(ch)) {
        i++;
        continue;
      }
      if (ch === '/' && src[i + 1] === '/') {
        const nl = src.indexOf('\n', i);
        i = nl === -1 ? n : nl + 1;
        continue;
      }
      if (ch === '/' && src[i + 1] === '*') {
        const end = src.indexOf('*/', i + 2);
        if (end === -1) {
          unterminated = { kind: 'comment', start: i };
          break;
        }
        i = end + 2;
        continue;
      }
      if (
        ch === '/' &&
        src[i + 1] !== '/' &&
        src[i + 1] !== '*' &&
        canStartRegex(src, i, prevSig, prevWord)
      ) {
        const end = skipRegex(src, i);
        if (end === -1) {
          unterminated = { kind: 'regex', start: i };
          break;
        }
        i = end;
        prevSig = '"';
        prevWord = '';
        continue;
      }
      if (ch === '"' || ch === "'") {
        const end = skipQuoted(src, i);
        if (end === -1) {
          unterminated = { kind: 'string', start: i };
          break;
        }
        i = end;
        prevSig = '"';
        prevWord = '';
        continue;
      }
      if (ch === '`') {
        const end = skipTemplate(src, i);
        if (end === -1) {
          unterminated = { kind: 'template', start: i };
          break;
        }
        i = end;
        prevSig = '"';
        prevWord = '';
        continue;
      }
      if (ch === '(' || ch === '[' || ch === '{') {
        brackets.push({ ch, index: i, jsxExpr: false, returnMode: null });
        prevSig = ch;
        prevWord = '';
        i++;
        continue;
      }
      if (ch === ')' || ch === ']' || ch === '}') {
        const top = brackets[brackets.length - 1];
        if (!top || closerOf(top.ch) !== ch) {
          mismatch = {
            expected: top ? closerOf(top.ch) : ch,
            actual: ch,
            index: i,
          };
          break;
        }
        brackets.pop();
        if (top.jsxExpr && top.returnMode) mode = top.returnMode;
        prevSig = ch;
        prevWord = '';
        i++;
        continue;
      }
      if (ch === '?') {
        const next = src[i + 1];
        if (next === '.' && !/[0-9]/.test(src[i + 2] ?? '')) {
          i += 2;
          prevSig = '.';
          prevWord = '';
          continue;
        }
        if (next === '?') {
          i += 2;
          if (src[i] === '=') i++;
          prevSig = '?';
          prevWord = '';
          continue;
        }
        ternaries.push({ index: i, depth: brackets.length });
        prevSig = '?';
        prevWord = '';
        i++;
        continue;
      }
      if (ch === ':') {
        const top = ternaries[ternaries.length - 1];
        if (top && top.depth === brackets.length) ternaries.pop();
        prevSig = ':';
        prevWord = '';
        i++;
        continue;
      }
      if (ch === '<' && looksLikeJsxStart(src, i, prevSig, prevWord)) {
        const head = readTagHead(src, i);
        if (head) {
          pendingTags.push({ tag: head.tag, start: i, parentMode: 'code' });
          mode = 'jsxTag';
          i = head.next;
          prevSig = '';
          prevWord = '';
          continue;
        }
      }
      if (WORD_CHAR.test(ch)) {
        const before = prevSig;
        let j = i;
        while (j < n && WORD_CHAR.test(src[j])) j++;
        const word = src.slice(i, j);
        prevWord = word;
        prevSig = src[j - 1];
        const isObjectKey =
          (before === '{' || before === ',') && nextNonSpaceChar(src, j) === ':';
        if (isIdentStart(word[0]) && before !== '.' && !isObjectKey) {
          identifiers.push({ name: word, index: i });
        }
        i = j;
        continue;
      }
      prevSig = ch;
      prevWord = '';
      i++;
      continue;
    }

    if (mode === 'jsxTag') {
      if (/\s/.test(ch)) {
        i++;
        continue;
      }
      if (ch === '"' || ch === "'") {
        const end = skipQuoted(src, i);
        if (end === -1) {
          unterminated = { kind: 'string', start: i };
          break;
        }
        i = end;
        continue;
      }
      if (ch === '{') {
        brackets.push({ ch: '{', index: i, jsxExpr: true, returnMode: 'jsxTag' });
        mode = 'code';
        prevSig = '{';
        prevWord = '';
        i++;
        continue;
      }
      if (ch === '>') {
        const pending = pendingTags.pop();
        if (!pending) {
          i++;
          continue;
        }
        let k = i - 1;
        while (k > 0 && /\s/.test(src[k])) k--;
        const selfClosing = src[k] === '/';
        if (selfClosing) {
          const parent = jsxStack[jsxStack.length - 1];
          if (parent && pending.parentMode === 'jsxChildren') parent.closedChild = true;
          mode = pending.parentMode;
        } else {
          jsxStack.push({
            tag: pending.tag,
            start: pending.start,
            parentMode: pending.parentMode,
            closedChild: false,
          });
          mode = 'jsxChildren';
        }
        i++;
        continue;
      }
      if (isIdentStart(ch)) {
        let j = i;
        while (j < n && TAG_CHAR.test(src[j])) j++;
        i = j;
        continue;
      }
      i++;
      continue;
    }

    // mode === 'jsxChildren'
    if (ch === '<') {
      if (src[i + 1] === '/') {
        const gt = src.indexOf('>', i + 2);
        if (gt === -1) {
          partialTagStart = i;
          break;
        }
        const rawName = src.slice(i + 2, gt).trim();
        const top = jsxStack[jsxStack.length - 1];
        if (!top || top.tag !== rawName) {
          mismatch = {
            expected: top ? top.tag : '',
            actual: rawName,
            index: i,
          };
          break;
        }
        jsxStack.pop();
        const parent = jsxStack[jsxStack.length - 1];
        if (parent) parent.closedChild = true;
        mode = top.parentMode;
        i = gt + 1;
        continue;
      }
      const head = readTagHead(src, i);
      if (head) {
        pendingTags.push({ tag: head.tag, start: i, parentMode: 'jsxChildren' });
        mode = 'jsxTag';
        i = head.next;
        continue;
      }
      i++;
      continue;
    }

    if (ch === '{') {
      brackets.push({ ch: '{', index: i, jsxExpr: true, returnMode: 'jsxChildren' });
      mode = 'code';
      prevSig = '{';
      prevWord = '';
      i++;
      continue;
    }
    i++;
  }

  const pendingTop = pendingTags[pendingTags.length - 1];
  if (pendingTop && partialTagStart === null) {
    partialTagStart = pendingTop.start;
  }

  return {
    mode,
    brackets,
    jsxStack,
    ternaries,
    identifiers,
    partialTagStart,
    unterminated,
    mismatch,
  };
}

/** 去掉尾部悬空的操作符/逗号，避免拼出 `foo(1,)`、`a +}` 这类非法补全。 */
export function trimDangling(text: string): string {
  let out = text.replace(/\s+$/, '');
  for (let k = 0; k < 8; k++) {
    const before = out;
    if (out.endsWith('=>')) {
      out = out.slice(0, -2).replace(/\s+$/, '');
      continue;
    }
    out = out.replace(/[,\s]+$/, '');
    out = out.replace(/[+\-*/%&|^!?=:.]+$/, '');
    out = out.replace(/\s+$/, '');
    if (out === before) break;
  }
  return out;
}

function statementBoundary(src: string, pos: number): number {
  for (let i = pos - 1; i >= 0; i--) {
    const ch = src[i];
    if (ch === '\n' || ch === ';' || ch === '{' || ch === '}') return i + 1;
  }
  return 0;
}

function cutFor(src: string, scan: ScanState): number | null {
  if (scan.partialTagStart !== null) return scan.partialTagStart;
  if (scan.unterminated) {
    for (let k = scan.brackets.length - 1; k >= 0; k--) {
      if (scan.brackets[k].jsxExpr) return scan.brackets[k].index;
    }
    return statementBoundary(src, scan.unterminated.start);
  }
  const innermost = scan.brackets[scan.brackets.length - 1];
  if (innermost) return innermost.index;
  if (scan.jsxStack.length > 0) return scan.jsxStack[scan.jsxStack.length - 1].start;
  return null;
}

/** 按“谁开得更晚谁先关”给残缺源码补齐括号与 JSX 闭合标签；不丢弃任何元素。 */
function closeAll(base: string, scan: ScanState): string | null {
  if (completionFabricatesCall(base, scan)) return null;
  const closers: Array<{ position: number; text: string; bracketIndex?: number }> = [];
  scan.brackets.forEach((bracket, bracketIndex) => {
    closers.push({
      position: bracket.index,
      text: closerOf(bracket.ch),
      bracketIndex,
    });
  });
  for (const element of scan.jsxStack) {
    closers.push({
      position: element.start,
      text: element.tag ? `</${element.tag}>` : '</>',
    });
  }
  if (closers.length === 0) return null;
  closers.sort((a, b) => b.position - a.position);
  // JSX 文本尾部不是代码，不能 trimDangling，否则「收入:」这类文本会被削掉标点。
  const trimmedBase = scan.mode === 'jsxChildren' ? base : trimDangling(base);
  let suffix = '';
  for (const closer of closers) {
    if (closer.bracketIndex !== undefined) {
      const depth = closer.bracketIndex + 1;
      for (let t = scan.ternaries.length - 1; t >= 0; t--) {
        const ternary = scan.ternaries[t];
        if (ternary.depth === depth && ternary.index < trimmedBase.length) {
          suffix += ': null';
        }
      }
    }
    suffix += closer.text;
  }
  return trimmedBase + suffix;
}

function tryClose(src: string, scan: ScanState): string | null {
  if (scan.partialTagStart !== null || scan.unterminated) return null;

  let state = scan;
  let base = src;
  const insideJsxExpr = state.brackets.some((b) => b.jsxExpr);

  // 正在写的元素（还没有任何完整子元素）整块丢掉；只给父级补闭合
  if (!insideJsxExpr && state.mode === 'jsxChildren' && state.jsxStack.length > 0) {
    const top = state.jsxStack[state.jsxStack.length - 1];
    if (!top.closedChild) {
      base = src.slice(0, top.start);
      const rescan = scanSource(base);
      if (rescan.mismatch) return null;
      state = rescan;
    }
  }

  return closeAll(base, state);
}

/** 去掉对象里写了一半的条目（`{ label: "a", value:`），避免补出引用未定义变量的简写属性。 */
function stripIncompleteObjectEntry(text: string): string {
  return text.replace(/([{,])\s*[A-Za-z_$][\w$]*\s*:\s*$/, '$1');
}

/**
 * 流式放宽补全：写到哪长到哪。
 * - 未闭合标签按已写完的 props 先渲染（写一半的字符串截断显示）；
 * - 文本节点随打字流式显示，不等闭合标签；
 * - 写一半的属性名/空表达式整条丢弃，校验不过的节点由渲染层先隐藏。
 * 只用于流式中间态；终态仍走保守补全，校验口径不变。
 * hook 调用与写一半的普通调用仍不凭空补实参（见 completionFabricatesCall）。
 */
function relaxedCandidate(source: string): string | null {
  const scan = scanSource(source);
  if (scan.mismatch) return null;
  let base = source;

  if (scan.partialTagStart !== null) {
    const start = scan.partialTagStart;
    const tail = source.slice(start);
    if (tail.startsWith('</')) {
      // 写一半的闭合标签：丢掉它，元素与已写文本保留。
      base = source.slice(0, start);
    } else {
      const head = readTagHead(source, start);
      if (!head) return null;
      if (head.next >= source.length) {
        // 只有 `<Ca` 这种半截标签名，渲染出来只会是未知组件，先不显示。
        base = source.slice(0, start);
      } else {
        let tagText = tail;
        if (scan.unterminated && scan.unterminated.start > start) {
          const kind = scan.unterminated.kind;
          if (kind === 'string') tagText += source[scan.unterminated.start];
          else if (kind === 'template') tagText += '`';
          else if (kind === 'regex') tagText += '/';
          else tagText += source.startsWith('/*', scan.unterminated.start) ? '*/' : '\n';
        }
        // 标签内打开的表达式括号先关掉，再关标签本身。
        const innerBrackets = scan.brackets.filter((b) => b.index > start);
        if (innerBrackets.length > 0) {
          tagText = trimDangling(stripIncompleteObjectEntry(tagText));
          // 空表达式属性 `title={` 整条丢弃，不能补成 `title={}`。
          const emptyExpr = tagText.match(/\s+[A-Za-z_$][\w$-]*\s*=\s*\{\s*$/);
          if (emptyExpr && innerBrackets.length === 1) {
            tagText = tagText.slice(0, tagText.length - emptyExpr[0].length);
          } else {
            for (let k = innerBrackets.length - 1; k >= 0; k--) {
              tagText += closerOf(innerBrackets[k].ch);
            }
          }
        } else {
          // 写一半的属性名（或 `title=` 没写值）整条丢弃，已写完的 props 保留。
          tagText = tagText.replace(/\s+[A-Za-z_$][\w$-]*\s*(=\s*)?$/, '');
        }
        base = source.slice(0, start) + tagText + '>';
      }
    }
  } else if (scan.unterminated) {
    const { kind, start } = scan.unterminated;
    if (kind === 'string') {
      base = source + source[start];
    } else if (kind === 'template') {
      // 模板里 `${` 还没关时，先关表达式再关反引号。
      const inner = scan.brackets.filter((b) => b.index > start);
      base = trimDangling(stripIncompleteObjectEntry(source));
      for (let k = inner.length - 1; k >= 0; k--) base += closerOf(inner[k].ch);
      base += '`';
    } else if (kind === 'regex') {
      base = source + '/';
    } else {
      base = source + (source.startsWith('/*', start) ? '*/' : '\n');
    }
  }

  if (scan.mode === 'code') {
    base = stripIncompleteObjectEntry(base);
  }
  const rescan = scanSource(base);
  if (rescan.mismatch || rescan.partialTagStart !== null || rescan.unterminated) {
    return null;
  }
  return closeAll(base, rescan);
}

function isHookCall(src: string, parenIndex: number): boolean {
  let i = parenIndex - 1;
  while (i >= 0 && /\s/.test(src[i])) i--;
  if (i < 0 || !WORD_CHAR.test(src[i])) return false;
  let start = i;
  while (start > 0 && WORD_CHAR.test(src[start - 1])) start--;
  return HOOK_NAMES.has(src.slice(start, i + 1));
}

/**
 * 补全不能替“还没写完的调用”凭空补出实参：
 * - hook 调用（useState 等）一旦被补出，就会把错误初始值永久写进 hook 槽位；
 * - 空参数或尾部悬空操作符（如 `foo(a +`）补成 `foo()` / `foo(a)` 都会改变语义。
 */
function completionFabricatesCall(src: string, scan: ScanState): boolean {
  for (const bracket of scan.brackets) {
    if (bracket.ch !== '(') continue;
    if (isHookCall(src, bracket.index)) return true;
    // 括号里已经打开 JSX 元素（如 return (<Stack><Text>收入:）时，
    // 尾部是 JSX 文本不是调用实参，不能按悬空操作符误判。
    if (scan.jsxStack.some((element) => element.start > bracket.index)) continue;
    const inner = src.slice(bracket.index + 1);
    const trimmed = inner.replace(/\s+$/, '');
    if (trimmed === '' || trimDangling(inner) !== trimmed) return true;
  }
  return false;
}

function hasClosedJsx(source: string): boolean {
  return /<\/[A-Za-z>]|\/>/.test(source);
}

/**
 * 由完整到更残缺依次产出可编译候选：
 * 1) 优先“丢掉正在写的子元素 + 补父级闭合标签”；
 * 2) 若不合法，再往回砍一层继续尝试。
 */
export function* completionCandidates(
  source: string,
  options: { relaxed?: boolean } = {},
): Generator<string> {
  const originalHasJsx = /<[A-Za-z>]/.test(source);
  // hook 调用还没写完时不产任何候选：砍掉调用尾巴补出的版本会把错误初始值写进 hook 槽位，
  // 宁可这一帧不更新、保留上一帧界面。
  const initialScan = scanSource(source);
  const hookBracket = initialScan.brackets.find(
    (bracket) => bracket.ch === '(' && isHookCall(source, bracket.index),
  );
  if (hookBracket) {
    // hook 所在函数之前已有完整定义时，只保留完整前缀产出 partial，
    // 不补 hook 实参，也不丢掉已经长出来的界面。
    const fnStart = source.lastIndexOf('\nfunction ', hookBracket.index);
    if (fnStart > 0) {
      const prefix = source.slice(0, fnStart).trim();
      if (prefix && hasClosedJsx(prefix)) yield prefix;
    }
    return;
  }
  const yielded = new Set<string>();
  if (options.relaxed !== false) {
    const relaxed = relaxedCandidate(source);
    if (relaxed && relaxed !== source && (!originalHasJsx || hasClosedJsx(relaxed))) {
      yielded.add(relaxed);
      yield relaxed;
    }
  }
  let current = source;

  for (let depth = 0; depth < 16 && current.trim(); depth++) {
    const scan = scanSource(current);
    if (scan.mismatch) return;

    const closed = tryClose(current, scan);
    if (
      closed &&
      closed !== current &&
      !yielded.has(closed) &&
      (!originalHasJsx || hasClosedJsx(closed))
    ) {
      yielded.add(closed);
      yield closed;
    }

    const cut = cutFor(current, scan);
    if (cut === null || cut <= 0) return;
    const next = trimDangling(current.slice(0, cut));
    if (!next || next.length >= current.length) return;
    current = next;
  }
}
