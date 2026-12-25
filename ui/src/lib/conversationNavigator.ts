/**
 * 会话轮次导航的纯逻辑层。
 *
 * 移植自 ZCode `v4/conversationTurnNavigatorHelpers.ts`。导航轨和会话列表
 * 一样使用 `@tanstack/react-virtual`：DOM 只渲染视口附近的刻度，但轨道
 * 总高度覆盖全部轮次，任意轮次都可以滚动到并跳转。
 *
 * 视觉状态（`resolveBarVisualState`）的数值**逐值照抄** ZCode，
 * 因为那是设计稿定死的刻度手感：越靠近焦点越粗越长、越不透明。
 */

import { parseComposerPromptContexts } from "@/lib/promptContexts";
import type { TurnRenderUnit } from "@/conversation/render/buildTurnRenderUnits";
import { finalAssistantRow } from "@/conversation/render/finalAssistantRow";

export interface ConversationNavigatorItem {
  /** 稳定 key，用于 React 列表 */
  key: string;
  requestId: string;
  userPreview: string;
  assistantPreview: string;
}

/** 刻度行的行高（px）。粗指针设备按 WCAG 2.2 放大到 32px。 */
export const TICK_ROW_HEIGHT_PX = 24;
export const TICK_ROW_HEIGHT_COARSE_PX = 32;

/** 轨道内容上下各留的内边距（px）。 */
export const TICK_RAIL_PAD_PX = 16;

/** 静息比例：指针远离时缩到 1/3（8px）。 */
export const TICK_REST_RATIO = 1 / 3;

/** 当前轮的下限比例：任何情况下不低于 2/3（16px）。 */
export const TICK_ACTIVE_RATIO = 2 / 3;

/** 余弦衰减半径（行）：3 行之外完全回到静息。 */
export const TICK_FALLOFF_ROWS = 3;

export const DEFAULT_MAX_PREVIEW_CHARS = 220;
export const DEFAULT_MAX_PREVIEW_PARAGRAPHS = 2;

/** 助手无正文时预览留空（不渲染占位文案）。 */
export const ASSISTANT_EMPTY_PREVIEW = "";
export const ASSISTANT_RUNNING_PREVIEW = "助手仍在工作";
export const USER_FALLBACK_PREVIEW = "（空消息）";

function normalizePreviewParagraphs(text: string, maxParagraphs: number): string[] {
  return text
    .trim()
    .split(/\n\s*\n/u)
    .map((paragraph) => paragraph.replace(/\s+/gu, " ").trim())
    .filter(Boolean)
    .slice(0, Math.max(1, maxParagraphs));
}

function truncatePreview(text: string, maxChars: number): string {
  const normalizedMaxChars = Math.max(8, maxChars);
  if (text.length <= normalizedMaxChars) {
    return text;
  }
  return `${text.slice(0, normalizedMaxChars - 3).trimEnd()}...`;
}

/** 把多段文本压成「最多 N 段、最多 M 字符」的预览，超长用 `...` 截断。 */
export function buildPreviewText(
  texts: readonly string[],
  options: {
    fallback: string;
    maxPreviewChars?: number;
    maxPreviewParagraphs?: number;
  }
): string {
  const maxPreviewChars = options.maxPreviewChars ?? DEFAULT_MAX_PREVIEW_CHARS;
  const maxPreviewParagraphs =
    options.maxPreviewParagraphs ?? DEFAULT_MAX_PREVIEW_PARAGRAPHS;
  const paragraphs = normalizePreviewParagraphs(
    texts.join("\n\n"),
    maxPreviewParagraphs
  );
  if (paragraphs.length === 0) {
    return options.fallback;
  }
  return truncatePreview(paragraphs.join("\n"), maxPreviewChars);
}

/**
 * 每条「用户可见 query」建一个导航项。
 *
 * 用户正文会先剥掉上下文尾块（`# Code comments:` / `# Web page elements:` /
 * `# userselect:`），否则浮层里会显示原始 markdown。
 */
const MAX_ASSISTANT_SOURCE_CHARS =
  DEFAULT_MAX_PREVIEW_CHARS * DEFAULT_MAX_PREVIEW_PARAGRAPHS * 4;

function buildAssistantPreview(text: string): string {
  // 长回复先截到「最多两段、最多 220 字」所需的前缀，再走原有整理逻辑；
  // 不再对整段 response 做 trim / split。
  const source =
    text.length > MAX_ASSISTANT_SOURCE_CHARS
      ? text.slice(0, MAX_ASSISTANT_SOURCE_CHARS)
      : text;
  const normalized = source.trim();
  if (!normalized) {
    return ASSISTANT_EMPTY_PREVIEW;
  }
  return buildPreviewText([normalized], { fallback: ASSISTANT_EMPTY_PREVIEW });
}

/**
 * 轮次对象 → 导航项缓存。未变化轮次的 unit 引用稳定（轮次级身份缓存），
 * 流式每帧只有尾轮是新对象；不缓存时每帧对全部轮次重跑上下文解析
 * （parseComposerPromptContexts 三趟正则），200 轮时实测约 5.5ms/帧。
 * turnId 为空时 key 依赖下标，不进缓存。
 */
const navigatorItemCache = new WeakMap<
  TurnRenderUnit,
  ConversationNavigatorItem | null
>();

function buildNavigatorItem(
  turn: TurnRenderUnit,
  index: number
): ConversationNavigatorItem | null {
  const cacheable = Boolean(turn.turnId);
  if (cacheable) {
    const cached = navigatorItemCache.get(turn);
    if (cached !== undefined) {
      return cached;
    }
  }
  const item = buildNavigatorItemUncached(turn, index);
  if (cacheable) {
    navigatorItemCache.set(turn, item);
  }
  return item;
}

function buildNavigatorItemUncached(
  turn: TurnRenderUnit,
  index: number
): ConversationNavigatorItem | null {
  const rawQuery =
    turn.userInput?.kind === "userInput" ? turn.userInput.payload.text : "";
  const visibleQuery = parseComposerPromptContexts(rawQuery || "")
    .visibleContent.trim();
  if (!visibleQuery) {
    return null;
  }

  const finalRow = finalAssistantRow(turn);
  const assistantText =
    finalRow?.kind === "assistantText" ? finalRow.payload.text || "" : "";
  const assistantPreview = assistantText.trim()
    ? buildAssistantPreview(assistantText)
    : turn.status === "RUNNING"
      ? ASSISTANT_RUNNING_PREVIEW
      : ASSISTANT_EMPTY_PREVIEW;

  return {
    key: turn.turnId || `turn-${index}`,
    requestId: turn.runId || turn.turnId,
    userPreview: buildPreviewText([visibleQuery], {
      fallback: USER_FALLBACK_PREVIEW,
    }),
    assistantPreview,
  };
}

/**
 * 上一次的导航项数组。流式时尾轮 unit 每帧都是新对象、导航项随之新建，
 * 但字段（key/预览）通常没变；字段相等就复用旧项对象，整表相等就复用
 * 旧数组引用，让导航轨 memo 在纯文本流式期间直接命中、不再每帧重渲染。
 */
let lastNavigatorItems: ConversationNavigatorItem[] = [];

export function buildNavigatorItems(
  turns: readonly TurnRenderUnit[]
): ConversationNavigatorItem[] {
  const items: ConversationNavigatorItem[] = [];
  for (let index = 0; index < turns.length; index += 1) {
    const item = buildNavigatorItem(turns[index], index);
    if (item) {
      items.push(item);
    }
  }
  const previous = lastNavigatorItems;
  if (previous.length === items.length) {
    let identical = true;
    for (let index = 0; index < items.length; index += 1) {
      const item = items[index];
      const prev = previous[index];
      if (item === prev) {
        continue;
      }
      if (
        item.key === prev.key &&
        item.requestId === prev.requestId &&
        item.userPreview === prev.userPreview &&
        item.assistantPreview === prev.assistantPreview
      ) {
        items[index] = prev;
      } else {
        identical = false;
      }
    }
    if (identical) {
      return previous;
    }
  }
  lastNavigatorItems = items;
  return items;
}

/**
 * 第 `index` 根刻度在轨道内容坐标系中的中心 y（px）。
 *
 * 内容坐标 = 不含 `scrollTop` 的坐标系，首个刻度行从 `pad` 开始。
 */
export function resolveTickCenter(
  index: number,
  rowHeight: number,
  pad: number = TICK_RAIL_PAD_PX
): number {
  return pad + index * rowHeight + rowHeight / 2;
}

/**
 * 指针在轨道内容坐标系中的小数行号。
 *
 * 减 0.5 让「行中心」对应整数行号；**必须用小数**，按行取整会造成
 * 「跨行跳变、行内静止」。
 */
export function resolvePointerRow(
  clientY: number,
  railTop: number,
  scrollTop: number,
  rowHeight: number,
  pad: number = TICK_RAIL_PAD_PX
): number {
  const contentY = clientY - railTop + scrollTop;
  return (contentY - pad) / rowHeight - 0.5;
}

/** 内容坐标 → 容器坐标：全项目唯一的减法，卡片定位只走这里。 */
export function toContainerY(contentY: number, scrollTop: number): number {
  return contentY - scrollTop;
}

/**
 * 刻度长度比例（用于 `transform: scaleX()`）。
 *
 * 由**指针的小数行号**驱动：`d` 是到指针所在位置的行距离，
 * `(1 + cos(π · min(d / 3, 1))) / 2` 在 3 行内平滑衰减到 0，
 * 行距 3 之外恒为静息 `1/3`。
 *
 * 当前轮额外取 `max(scale, 2/3)`（16px），保证指针在别处时
 * 仍能靠长度而非只靠颜色辨认。
 */
export function resolveTickScale(
  index: number,
  pointerRow: number | undefined,
  activeIndex: number | undefined
): number {
  let scale = TICK_REST_RATIO;
  if (pointerRow !== undefined && Number.isFinite(pointerRow)) {
    const distance = Math.abs(index - pointerRow);
    const weight =
      (1 + Math.cos(Math.PI * Math.min(distance / TICK_FALLOFF_ROWS, 1))) / 2;
    scale = TICK_REST_RATIO + (1 - TICK_REST_RATIO) * weight;
  }
  if (index === activeIndex) {
    scale = Math.max(scale, TICK_ACTIVE_RATIO);
  }
  return scale;
}

/**
 * 按「离区域顶部最近」挑活跃项。
 *
 * 输入是每个锚点相对区域顶部的偏移（px），越接近 0 越活跃。
 */
export function resolveActiveItemIndex(
  anchorOffsets: readonly number[]
): number | undefined {
  if (anchorOffsets.length === 0) {
    return undefined;
  }
  let bestIndex = 0;
  let bestDistance = Number.POSITIVE_INFINITY;
  anchorOffsets.forEach((offset, index) => {
    if (!Number.isFinite(offset)) {
      return;
    }
    const distance = Math.abs(offset);
    if (distance < bestDistance) {
      bestDistance = distance;
      bestIndex = index;
    }
  });
  return Number.isFinite(bestDistance) ? bestIndex : undefined;
}

export interface VirtualRowPosition {
  index: number;
  start: number;
  size: number;
}

/**
 * 按「阅读线」判定当前轮。
 *
 * 阅读线 = 视口顶 + 视口高 × 30%。取**最后一个顶部越过阅读线**的轮次；
 * 滚到内容底部时直接取最后一轮 —— 会话末尾那一轮常常到不了 30% 线，
 * 不这样兜底就会永远显示倒数第二轮。
 *
 * `rows` 只需包含当前已挂载的行（虚拟窗口内），因为阅读线一定落在窗口内；
 * 若阅读线在第一可见行之上，则回退到它的前一行。
 *
 * 坐标契约：`rows[].start`、`scrollOffset`、`contentHeight` 必须属于**同一坐标系**。
 * 当前调用方统一用「扣掉顶部 header 的列表内容坐标」；虚拟列表原始
 * `row.start` 带 `scrollMargin = headerHeight`，调用前必须先减掉，
 * 否则有「加载更早记录」header 的会话会整体偏一轮。
 */
export function resolveCurrentTurnIndex(
  rows: readonly VirtualRowPosition[],
  scrollOffset: number,
  viewportHeight: number,
  contentHeight: number,
  itemCount: number
): number | undefined {
  if (itemCount <= 0) {
    return undefined;
  }
  const safeViewport = Math.max(1, viewportHeight);
  if (scrollOffset + safeViewport >= contentHeight - 1) {
    return itemCount - 1;
  }
  if (rows.length === 0) {
    return undefined;
  }

  const readLine = Math.max(0, scrollOffset) + safeViewport * 0.3;
  let current: number | undefined;
  for (const row of rows) {
    if (row.start <= readLine) {
      current = row.index;
    }
  }
  if (current !== undefined) {
    return current;
  }
  return Math.max(0, rows[0].index - 1);
}


/** 轮次跳转近/远分界：1.5 屏内平滑滚过去，超过瞬移 + 淡入。 */
export const TURN_JUMP_SMOOTH_MAX_VIEWPORTS = 1.5;

export type TurnJumpMode = "smooth" | "instant-fade";

/**
 * 轮次导航跳转方式（动效批6）：近处 smooth 保留空间感；远处 smooth
 * 要滚过几十屏、虚拟行逐行挂载既慢又晕，改瞬移后淡入落点。
 * reduced 一律瞬移（淡入时长由调用方收敛到 reduced 档）。
 */
export function resolveTurnJumpMode(input: {
  distancePx: number;
  viewportHeightPx: number;
  reduceMotion: boolean;
}): TurnJumpMode {
  if (input.reduceMotion) return "instant-fade";
  const viewport = Math.max(1, input.viewportHeightPx);
  return Math.abs(input.distancePx) <= viewport * TURN_JUMP_SMOOTH_MAX_VIEWPORTS
    ? "smooth"
    : "instant-fade";
}
