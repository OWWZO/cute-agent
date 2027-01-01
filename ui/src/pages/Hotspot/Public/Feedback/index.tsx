// Feedback form. Adapted from AIHOT routes/feedback.tsx (MIT); cute keeps its
// pageUrl field, 5000-char cap, screenshot rules and local draft.
import { useEffect, useRef, useState, type ChangeEvent, type ClipboardEvent, type DragEvent, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { hotspotPublicApi, PublicApiError } from "@/services/hotspot/publicApi";
import { PhoneBar } from "../shell/shell";
import { AsideCard, MoreLink, ReadingLayout, buttonClass } from "../shell/ui";
import { IconCheck, IconClose, IconImage, IconMessage } from "../shell/icons";
import { useInsideShell, useShellSafe } from "../Reports/shared";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";

export interface FeedbackFormValues {
  content: string;
  email: string;
  pageUrl: string;
}

const MAX_CONTENT_LENGTH = 5000;
const MAX_SCREENSHOT_BYTES = 8 * 1024 * 1024;
const ALLOWED_IMAGE_TYPES = new Set(["image/png", "image/jpeg", "image/webp", "image/gif"]);

export function validateFeedbackForm(values: FeedbackFormValues): string | null {
  const content = values.content.trim();
  if (!content) return "请写下反馈内容。";
  if (content.length > MAX_CONTENT_LENGTH) return `反馈内容最多 ${MAX_CONTENT_LENGTH} 字。`;
  const email = values.email.trim();
  if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return "邮箱格式不正确。";
  return null;
}

export function validateScreenshot(file: { type: string; size: number } | null): string | null {
  if (!file) return null;
  if (!ALLOWED_IMAGE_TYPES.has(file.type)) return "截图只支持 PNG、JPG、WebP 或 GIF 图片。";
  if (file.size > MAX_SCREENSHOT_BYTES) return "截图最大 8MB。";
  return null;
}

export function describeFeedbackFailure(error: unknown): string {
  if (error instanceof PublicApiError) {
    if (error.status === 429) return "提交太频繁了，请 60 分钟后再试。草稿已保存在本机。";
    if (error.code === "validation_error") return "反馈没有通过校验，请检查内容后重试。草稿已保存在本机。";
    return "反馈暂时没发出去，请稍后再试。草稿已保存在本机。";
  }
  return "网络好像断了，请检查连接后再试。草稿已保存在本机。";
}

interface Shot {
  file: File;
  url: string;
}

export default function FeedbackPage() {
  const { l, to, english } = useShellSafe();
  const insideShell = useInsideShell();
  const [searchParams] = useSearchParams();
  const feedbackDraft = useHotspotReadingStore((state) => state.feedbackDraft);
  const saveFeedbackDraft = useHotspotReadingStore((state) => state.saveFeedbackDraft);
  const clearFeedbackDraft = useHotspotReadingStore((state) => state.clearFeedbackDraft);
  const [content, setContent] = useState(feedbackDraft?.content ?? "");
  const [email, setEmail] = useState(feedbackDraft?.email ?? "");
  const [pageUrl, setPageUrl] = useState(() => {
    const from = searchParams.get("from")?.trim();
    if (from) return from;
    if (feedbackDraft?.pageUrl) return feedbackDraft.pageUrl;
    if (typeof document !== "undefined" && document.referrer) return document.referrer;
    return "";
  });
  const [screenshot, setScreenshot] = useState<Shot | null>(null);
  const [drag, setDrag] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [submittedId, setSubmittedId] = useState<number | null>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  const shotRef = useRef<Shot | null>(null);

  useEffect(() => {
    applySeo({
      title: l("反馈", "Feedback"),
      description: l(
        "给 AI热点 反馈问题、提出建议或报告来源错误。",
        "Send feedback to AI Hot: report a problem, suggest something, or flag a source error."
      ),
      path: to("/feedback"),
      noindex: true,
    });
  }, [l, to]);

  useEffect(() => {
    if (submittedId) return;
    saveFeedbackDraft({ content, email, pageUrl });
  }, [content, email, pageUrl, saveFeedbackDraft, submittedId]);

  useEffect(() => {
    shotRef.current = screenshot;
  }, [screenshot]);
  useEffect(
    () => () => {
      if (shotRef.current) URL.revokeObjectURL(shotRef.current.url);
    },
    []
  );

  const pickFile = (file: File | undefined | null) => {
    if (!file) return;
    const problem = validateScreenshot(file);
    if (problem) {
      setError(english ? "That screenshot doesn't work: PNG, JPG, WebP or GIF, up to 8MB." : problem);
      return;
    }
    setError(null);
    setScreenshot((old) => {
      if (old) URL.revokeObjectURL(old.url);
      return { file, url: URL.createObjectURL(file) };
    });
  };

  const clearShot = () => {
    setScreenshot((old) => {
      if (old) URL.revokeObjectURL(old.url);
      return null;
    });
    if (fileRef.current) fileRef.current.value = "";
  };

  const onDrop = (e: DragEvent) => {
    e.preventDefault();
    setDrag(false);
    pickFile([...e.dataTransfer.files].find((f) => f.type.startsWith("image/")));
  };
  const onPaste = (e: ClipboardEvent) => {
    const file = [...e.clipboardData.files].find((f) => f.type.startsWith("image/"));
    if (file) pickFile(file);
  };

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const validation = validateFeedbackForm({ content, email, pageUrl });
    if (validation) {
      setError(
        english
          ? content.trim().length === 0
            ? "Please write your feedback."
            : content.trim().length > MAX_CONTENT_LENGTH
              ? `Feedback is limited to ${MAX_CONTENT_LENGTH} characters.`
              : "That email address doesn't look right."
          : validation
      );
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const result = await hotspotPublicApi.submitFeedback({
        content: content.trim(),
        email: email.trim() || undefined,
        pageUrl: pageUrl.trim() || undefined,
        screenshot: screenshot?.file,
      });
      setSubmittedId(result.id);
      clearFeedbackDraft();
      clearShot();
    } catch (err) {
      setError(
        english
          ? err instanceof PublicApiError && err.status === 429
            ? "Too many submissions. Please try again in 60 minutes. Your draft is saved in this browser."
            : "Your feedback didn't go through. Please try again later; your draft is saved in this browser."
          : describeFeedbackFailure(err)
      );
    } finally {
      setSubmitting(false);
    }
  }

  const field =
    "w-full rounded-md border border-line bg-card px-3.5 py-2.5 text-ui-lg leading-[1.7] text-foreground outline-none transition placeholder:text-foreground-subtle focus:border-action-bd/60 focus:border-2 focus:bg-action-soft";
  const label = "block text-ui-caption font-normal text-foreground";
  const note = "mt-1.5 block text-ui-caption text-foreground-subtle";
  const tipList = english
    ? [
        "What's happening: say it in one sentence first",
        "Where: the page or story link (we attach it for you)",
        "Steps: what you tapped, and what you expected",
        "Device and browser: e.g. iPhone · Safari",
      ]
    : [
        "发生了什么：一句话说清",
        "在哪里：出问题的页面或条目链接（已自动带上）",
        "怎么复现：点了什么、预期是什么",
        "设备和浏览器：例如 iPhone · Safari",
      ];

  const aside = (
    <>
      <AsideCard title={l("写清楚这几点，处理更快", "A few details make it faster")}>
        <ol className="space-y-2.5">
          {tipList.map((t, i) => (
            <li key={t} className="flex gap-2.5 text-ui-caption leading-[1.6] text-foreground">
              <span className="num grid size-[18px] shrink-0 translate-y-px place-items-center rounded-full bg-surface-sunken text-ui-xs font-semibold text-foreground-subtle">
                {i + 1}
              </span>
              <span>{t}</span>
            </li>
          ))}
        </ol>
      </AsideCard>
      <AsideCard title={l("你是内容来源方？", "Are you a content source?")}>
        <p className="text-ui-caption leading-[1.75] text-foreground-subtle">
          {l(
            "来源被收录、摘要出错、想下架或更新署名，在表单里写清站点和链接，我们会优先处理。",
            "Your source is included, a summary is wrong, you want something taken down or a credit corrected? Put your site and the link in the form and we'll handle it first."
          )}
        </p>
        <MoreLink size="md" to={to("/about")} className="mt-3">
          {l("关于 AI热点", "About AI Hot")}
        </MoreLink>
      </AsideCard>
    </>
  );

  return (
    <>
      {insideShell && <PhoneBar back={{ to: "/more", zh: "我的", en: "Me" }} title={l("反馈", "Feedback")} />}
      <ReadingLayout aside={aside}>
        <header className="hs-lg:pt-5">
          <h1 data-page-title="" className="text-display-sm font-semibold leading-[1.3] text-foreground hs-sm:text-display-md">
            {l("说说你的想法", "Tell us what you think")}
          </h1>
          <p className="mt-3 max-w-[var(--container-reading)] text-ui-lg leading-[1.8] text-foreground-subtle">
            {l(
              "用着不顺、内容出错，或者想要一个功能，都可以写在这里。写清楚在哪里、发生了什么，我们处理起来会快很多。",
              "Something feels off, a story has an error, or there's a feature you want—write it here. Say where it happened and what you saw, and we'll get to it faster."
            )}
          </p>
        </header>

        {submittedId ? (
          <section className="mt-8 hs-card px-6 py-10 text-center">
            <span className="anim-pop-in mx-auto grid size-12 place-items-center rounded-full bg-action text-white">
              <IconCheck size={22} />
            </span>
            <h2 className="mt-4 text-ui-xl font-semibold text-foreground">{l("已收到你的反馈", "Got it—thank you")}</h2>
            <p className="mt-2 text-ui-base text-foreground-subtle">
              {l(`反馈编号 #${submittedId}，我们会认真看。`, `Feedback #${submittedId}. We'll read it carefully.`)}
            </p>
            <div className="mt-6 flex flex-wrap justify-center gap-3">
              <Link to={to("/")} className={buttonClass("primary", "lg")}>
                {l("返回首页", "Back to Top Picks")}
              </Link>
              <button
                type="button"
                className={buttonClass("secondary", "lg")}
                onClick={() => {
                  setSubmittedId(null);
                  setContent("");
                  setPageUrl("");
                  setError(null);
                }}
              >
                {l("再写一条", "Write another")}
              </button>
            </div>
          </section>
        ) : (
          <form onSubmit={(event) => void submit(event)} onPaste={onPaste} className="mt-8 hs-card p-5 hs-sm:p-6">
            <label className="block">
              <span className={label}>{l("反馈内容", "Your feedback")}</span>
              <span className="relative mt-2 block">
                <textarea
                  value={content}
                  maxLength={MAX_CONTENT_LENGTH}
                  rows={7}
                  onChange={(event) => setContent(event.target.value)}
                  placeholder={l(
                    "例如：在全部动态点开一条后，返回位置跳回了顶部……",
                    "For example: after opening a story from All News, going back jumps to the top…"
                  )}
                  className={`${field} block resize-y pb-7`}
                />
                <span
                  className={`num pointer-events-none absolute bottom-2.5 right-3.5 text-ui-caption ${
                    content.length >= MAX_CONTENT_LENGTH ? "text-danger" : "text-foreground-subtle"
                  }`}
                  aria-hidden="true"
                >
                  {content.length}/{MAX_CONTENT_LENGTH}
                </span>
              </span>
            </label>

            <div className="mt-5 grid gap-5 hs-sm:grid-cols-2">
              <label className="block">
                <span className={label}>{l("联系邮箱（可选）", "Contact email (optional)")}</span>
                <input
                  type="email"
                  value={email}
                  onChange={(event) => setEmail(event.target.value)}
                  placeholder="name@example.com"
                  autoComplete="email"
                  className={`${field} mt-2 h-11 py-0`}
                />
                <span className={note}>
                  {l("只用来回复你这条反馈，不会订阅任何东西。", "Only used to reply to this feedback. It won't subscribe you to anything.")}
                </span>
              </label>
              <label className="block">
                <span className={label}>{l("相关页面", "Related page")}</span>
                <input
                  type="url"
                  value={pageUrl}
                  onChange={(event) => setPageUrl(event.target.value)}
                  placeholder={l("出问题的页面链接", "Link to the page")}
                  className={`${field} mt-2 h-11 py-0`}
                />
                <span className={note}>{l("从哪个页面进来，会自动带上。", "Filled in automatically from where you came from.")}</span>
              </label>
            </div>

            <div className="mt-5">
              <span className={label}>{l("截图（可选）", "Screenshot (optional)")}</span>
              {screenshot ? (
                <div className="mt-2 flex h-[90px] items-center gap-3 rounded-md border border-line bg-card p-2.5">
                  <img
                    src={screenshot.url}
                    alt={l("待发送的截图预览", "Screenshot to be sent")}
                    width={104}
                    height={70}
                    className="h-full w-[104px] shrink-0 rounded-xs object-cover"
                  />
                  <span className="min-w-0 flex-1">
                    <span className="block truncate text-ui-caption text-foreground">{screenshot.file.name}</span>
                    <span className="num mt-0.5 block text-ui-caption text-foreground-subtle">
                      {(screenshot.file.size / 1024).toFixed(0)} KB
                    </span>
                  </span>
                  <button
                    type="button"
                    aria-label={l("移除截图", "Remove screenshot")}
                    onClick={clearShot}
                    className="hs-press grid size-11 shrink-0 place-items-center rounded-sm text-foreground-subtle transition-colors hover:bg-surface-sunken hover:text-foreground hs-lg:size-8 hs-touch:size-11"
                  >
                    <IconClose size={16} />
                  </button>
                </div>
              ) : (
                <button
                  type="button"
                  onClick={() => fileRef.current?.click()}
                  onDragOver={(e) => {
                    e.preventDefault();
                    setDrag(true);
                  }}
                  onDragLeave={() => setDrag(false)}
                  onDrop={onDrop}
                  className={`mt-2 flex h-[90px] w-full flex-col items-center justify-center gap-1.5 rounded-md border border-dashed px-4 text-center transition-colors ${
                    drag ? "border-action-bd bg-action-soft/60" : "border-line-strong hover:border-line-strong hover:bg-surface-sunken/50"
                  }`}
                >
                  <IconImage size={20} className="text-foreground-subtle" />
                  <span className="text-ui-caption text-foreground">
                    {l("添加一张问题截图", "Add a screenshot of the problem")}
                  </span>
                  <span className="text-ui-caption text-foreground-subtle">
                    {l("拖到这里、直接粘贴，或点击选择 · PNG / JPG / WebP / GIF，最大 8MB", "Drag it here, paste it, or click to choose · PNG / JPG / WebP / GIF, up to 8MB")}
                  </span>
                </button>
              )}
              <input
                ref={fileRef}
                type="file"
                accept="image/png,image/jpeg,image/webp,image/gif"
                className="sr-only"
                aria-label={l("选择截图", "Choose a screenshot")}
                onChange={(event: ChangeEvent<HTMLInputElement>) => pickFile(event.target.files?.[0])}
              />
            </div>

            {error && (
              <p role="alert" className="mt-5 rounded-md bg-danger-soft px-4 py-3 text-ui-caption leading-[1.7] text-danger">
                {error}
              </p>
            )}

            <div className="mt-6 flex flex-wrap items-center justify-between gap-3 border-t border-line/60 pt-5">
              <p className="max-w-[var(--container-reading)] text-ui-sm leading-[1.7] text-foreground-subtle">
                {l(
                  <>
                    草稿只保存在当前浏览器；提交后我们会保存你填写的内容，用来处理问题。详见
                    <Link to={to("/privacy")} className="text-action hover:underline">
                      隐私说明
                    </Link>
                    。
                  </>,
                  <>
                    Your draft stays in this browser. When you send it, we keep what you wrote so we can look into it.
                    See the{" "}
                    <Link to={to("/privacy")} className="text-action hover:underline">
                      Privacy Notice
                    </Link>
                    .
                  </>
                )}
              </p>
              <button type="submit" disabled={submitting} className={`${buttonClass("primary", "lg")} min-w-[132px]`}>
                <span className="grid justify-items-center">
                  <span
                    aria-hidden={submitting || undefined}
                    className={`flex items-center gap-2 [grid-area:1/1] transition-opacity ${submitting ? "opacity-0" : ""}`}
                  >
                    <IconMessage size={16} /> {l("发送反馈", "Send feedback")}
                  </span>
                  <span
                    aria-hidden={!submitting || undefined}
                    className={`flex items-center gap-2 [grid-area:1/1] transition-opacity ${submitting ? "" : "opacity-0"}`}
                  >
                    <span className="size-4 animate-spin rounded-full border-2 border-current border-t-transparent" aria-hidden="true" />
                    {l("发送中…", "Sending…")}
                  </span>
                </span>
              </button>
            </div>
          </form>
        )}
      </ReadingLayout>
    </>
  );
}
