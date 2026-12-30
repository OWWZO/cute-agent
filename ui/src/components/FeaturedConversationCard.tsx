import dayjs from "dayjs";
import { ArrowUpRight, MessagesSquare } from "lucide-react";
import { FadeImage } from "@/components/ui/fade-image";
import { Link } from "react-router-dom";
import type { ReactNode } from "react";

import type { FeaturedConversationCard as FeaturedConversationCardModel } from "@/services/featuredConversation";
import { buildFeaturedConversationDetailPath } from "@/router/routes";

type FeaturedConversationCardProps = {
  card: FeaturedConversationCardModel;
  variant?: "grid" | "row";
  /**
   * 卡片所在页面的底色。
   *
   * `muted`（默认）：页面是浅灰底，白卡片靠阴影浮起，无需边框。
   * `plain`：页面是纯白底（如首页欢迎页），白卡片必须用细边框才看得出边界，
   *          因为 `--shadow-sm` 在纯白上几乎不可见。
   */
  surface?: "muted" | "plain";
  onSelect?: (featuredId: string) => void;
};

function formatDateTime(value?: string) {
  if (!value) {
    return "";
  }
  const parsed = dayjs(value);
  return parsed.isValid() ? parsed.format("YYYY-MM-DD") : value;
}

/**
 * 发布精品时摘要默认回填会话首句，标题也来自同一句，卡片上会出现两段相同文案。
 * 摘要只有带来标题之外的信息时才值得占用版面。
 */
function hasDistinctSummary(title: string, summary: string) {
  const normalize = (value: string) =>
    value.replace(/\s+/g, "").replace(/[。.!！?？…]+$/, "");
  const normalizedSummary = normalize(summary || "");
  return (
    normalizedSummary !== "" && normalizedSummary !== normalize(title || "")
  );
}

const SHELL_COMMAND_RE =
  /^(?:\$|>|#\s*)?(?:sudo\s+)?(?:rm|mv|cp|mkdir|rmdir|chmod|chown|del|erase|Remove-Item|Copy-Item|Move-Item|New-Item|Get-ChildItem|Set-Location|ls|cat|echo|touch|curl|wget|bash|sh|zsh|powershell|pwsh|cmd)(?:\s|$)/i;
const TOOL_COMMAND_RE =
  /^(?:git|npm|pnpm|yarn|node|python3?|pip3?|docker|kubectl)\s+(?:status|diff|log|add|commit|push|pull|checkout|clone|install|run|build|test|dev|start|exec|-\w|[\w./~\\:-]+\.(?:py|js|ts|sh|ps1|bat|cmd))\b/i;

/**
 * 摘要来自会话首句/过程，常混进 shell 命令。展示层按子句清洗：
 * 命令子句整段丢弃，人话保留；全是命令时给人话占位，不暴露命令细节。
 */
export function cleanFeaturedSummary(summary: string): string {
  const raw = (summary || "").trim();
  if (!raw) return "";
  const withoutFences = raw.replace(/```[\s\S]*?```/g, " ");
  const clauses = withoutFences
    .split(/(?<=[。！？!?；;])|\n+/)
    .map((clause) => clause.trim())
    .filter(Boolean)
    .filter((clause) => {
      const bare = clause.replace(/^[。！？!?；;\s]+/, "");
      return !SHELL_COMMAND_RE.test(bare) && !TOOL_COMMAND_RE.test(bare);
    })
    .map((clause) =>
      clause
        .replace(/`([^`]*)`/g, "$1")
        .replace(/\s+/g, " ")
        .trim()
    )
    .filter(Boolean);
  const cleaned = clauses.join("").trim();
  return cleaned || "打开查看完整会话过程与结论。";
}

/**
 * 无封面时的占位底。
 *
 * 以前按 featuredId 哈希出紫/橙/绿/粉四套渐变，结果 14 张卡像调色板——
 * 占位底色是「缺省材质」，不是内容，不该抢标题的注意力。收敛成单一中性渐变。
 */
const PLACEHOLDER_GRADIENT =
  "bg-gradient-to-br from-chat-surface-soft to-chat-surface-muted";

function CardShell(props: {
  href: string;
  onSelect?: () => void;
  className: string;
  children: ReactNode;
}) {
  // 动效批次 D：卡片默认当前页连续打开（来源与去处不断开，返回保
  // 滚动）；Ctrl/⌘+点击走浏览器原生新窗口，右上角小图标显式新窗口。
  // 小图标必须是主链接的兄弟节点——嵌套 <a> 不合法。
  const newWindowLink = (
    <Link
      to={props.href}
      target="_blank"
      rel="noreferrer"
      aria-label="在新窗口打开"
      className="absolute right-2 top-2 z-10 inline-flex size-7 items-center justify-center rounded-full bg-chat-surface/85 text-chat-text-soft opacity-0 shadow-sm backdrop-blur-sm transition-[opacity,color] duration-[var(--duration-feedback)] hover:text-chat-text focus-visible:opacity-100 group-hover:opacity-100 [@media(hover:none)]:opacity-70"
    >
      <ArrowUpRight className="h-4 w-4" aria-hidden />
    </Link>
  );

  // 嵌入场景由调用方接管选择（同页切详情），独立页面当前页路由跳转。
  if (props.onSelect) {
    return (
      <div className="group relative h-full w-full">
        <button
          type="button"
          onClick={props.onSelect}
          className={props.className}
        >
          {props.children}
        </button>
        {newWindowLink}
      </div>
    );
  }

  return (
    <div className="group relative h-full w-full">
      <Link to={props.href} className={props.className}>
        {props.children}
      </Link>
      {newWindowLink}
    </div>
  );
}

/**
 * 标签 + 发布日期：row / grid 两种布局共用同一套展示规则（最多 3 个标签、日期缺省不渲染），
 * 只有间距与对齐不同，用 `compact` 区分。
 */
function CardMeta(props: {
  tags: string[];
  publishedLabel: string;
  compact: boolean;
}) {
  return (
    <div
      className={
        props.compact
          ? "mt-2.5 flex flex-wrap items-center gap-2"
          : "mt-auto flex flex-wrap items-center gap-2 pt-1"
      }
    >
      {props.tags.slice(0, 3).map((tag) => (
        <span
          key={tag}
          className={
            props.compact
              ? "rounded-full bg-chat-surface-soft px-2 py-0.5 text-ui-sm text-chat-text-soft"
              : "rounded-full bg-chat-surface-soft px-2.5 py-1 text-ui-sm text-chat-text-soft"
          }
        >
          {tag}
        </span>
      ))}
      {props.publishedLabel ? (
        <span
          className={
            props.compact
              ? "text-ui-sm text-chat-text-soft"
              : "ml-auto text-ui-sm tabular-nums text-chat-text-soft"
          }
        >
          {props.publishedLabel}
        </span>
      ) : null}
    </div>
  );
}

export default function FeaturedConversationCard(
  props: FeaturedConversationCardProps
) {
  const { card, variant = "grid", surface = "muted", onSelect } = props;
  const tags = Array.isArray(card.tags) ? card.tags : [];
  const publishedLabel = formatDateTime(card.publishedAt);
  const href = buildFeaturedConversationDetailPath(card.featuredId);
  const summary = cleanFeaturedSummary(card.summary);
  const showSummary = hasDistinctSummary(card.title, summary);
  // 统一在渲染前准备标签、日期和跳转地址，grid/row 两种布局共享同一数据语义。
  const handleSelect = onSelect
    ? () => onSelect(card.featuredId)
    : undefined;

  if (variant === "row") {
    return (
      <CardShell
        href={href}
        onSelect={handleSelect}
        className="flex h-full w-full items-stretch gap-4 rounded-xl bg-chat-surface p-3 text-left shadow-sm transition-[transform,background-color] duration-[var(--duration-base)] ease-out hover:bg-chat-surface-soft/50 hover:-translate-y-0.5 active:scale-[0.99] motion-reduce:translate-none motion-reduce:active:scale-100 sm:gap-5 sm:p-4"
      >
        <div
          className={`relative h-20 w-20 shrink-0 overflow-hidden rounded-md sm:h-24 sm:w-28 ${PLACEHOLDER_GRADIENT}`}
        >
          {card.coverUrl ? (
            <FadeImage
              src={card.coverUrl}
              alt={card.title}
              className="h-full w-full object-cover group-hover:scale-[1.04]"
            />
          ) : (
            <div className="flex h-full flex-col justify-between p-3">
              <MessagesSquare className="h-5 w-5 text-chat-text-soft" aria-hidden />
              <span className="text-ui-sm font-normal text-chat-text-soft">
                会话回放
              </span>
            </div>
          )}
        </div>

        <div className="min-w-0 flex-1 py-0.5">
          <div className="flex items-start justify-between gap-3">
            <h3 className="line-clamp-1 pr-8 text-ui-lg font-semibold text-chat-text">
              {card.title}
            </h3>
          </div>
          {showSummary ? (
            <p className="mt-1.5 line-clamp-2 text-ui-caption leading-6 text-chat-text-soft">
              {summary}
            </p>
          ) : null}
          <CardMeta tags={tags} publishedLabel={publishedLabel} compact />
        </div>
      </CardShell>
    );
  }

  // 纯白页面上白卡片只能靠细边框立住；浅灰页面上白卡片靠阴影浮起，加边框反而显脏。
  const surfaceClass =
    surface === "plain"
      ? "border border-chat-border"
      : "shadow-sm";

  return (
    <CardShell
      href={href}
      onSelect={handleSelect}
      className={`flex h-full w-full flex-col overflow-hidden rounded-xl bg-chat-surface text-left transition-[box-shadow,transform] duration-[var(--duration-base)] ease-out hover:-translate-y-0.5 active:scale-[0.99] motion-reduce:translate-none motion-reduce:active:scale-100 ${surfaceClass}`}
    >
      <div className={`relative aspect-[16/5] overflow-hidden ${PLACEHOLDER_GRADIENT}`}>
        {card.coverUrl ? (
          <FadeImage
            src={card.coverUrl}
            alt={card.title}
            className="h-full w-full object-cover group-hover:scale-[1.03]"
          />
        ) : (
          <div className="flex h-full flex-col justify-between p-5">
            <div className="flex items-center justify-between gap-3">
              <span className="flex h-9 w-9 items-center justify-center rounded-full bg-chat-surface/80 text-chat-text-soft shadow-sm">
                <MessagesSquare className="h-4.5 w-4.5" aria-hidden />
              </span>
              {tags[0] ? (
                <span className="rounded-full bg-chat-surface/80 px-2.5 py-1 text-ui-sm text-chat-text-soft">
                  {tags[0]}
                </span>
              ) : null}
            </div>
            <div>
              <div className="text-ui-base font-semibold text-chat-text">
                会话回放
              </div>
              <div className="mt-0.5 text-ui-sm text-chat-text-soft">
                完整过程与结论{publishedLabel ? ` · ${publishedLabel}` : ""}
              </div>
            </div>
          </div>
        )}
      </div>

      <div className="flex flex-1 flex-col gap-3 p-5">
        <div className="space-y-2">
          <div className="flex items-start justify-between gap-2">
            <h3 className="line-clamp-2 pr-8 text-ui-lg font-semibold leading-snug text-chat-text">
              {card.title}
            </h3>
          </div>
          {showSummary ? (
            <p className="line-clamp-3 text-ui-caption leading-6 text-chat-text-soft">
              {summary}
            </p>
          ) : null}
        </div>

        <CardMeta tags={tags} publishedLabel={publishedLabel} compact={false} />
      </div>
    </CardShell>
  );
}
