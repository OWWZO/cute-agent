import { useEffect, useRef, useState, type ChangeEvent, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Image as ImageIcon, Send, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ROUTES } from "@/router/routes";
import {
  hotspotPublicApi,
  PublicApiError,
} from "@/services/hotspot/publicApi";
import { PageWidth } from "../components";
import { applySeo } from "../seo";
import { useHotspotReadingStore } from "../readingStore";

export interface FeedbackFormValues {
  content: string;
  email: string;
  pageUrl: string;
}

const EMPTY_VALUES: FeedbackFormValues = { content: "", email: "", pageUrl: "" };
const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const SCREENSHOT_TYPES = new Set(["image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif"]);
const MAX_SCREENSHOT_BYTES = 8 * 1024 * 1024;

export function validateFeedbackForm(values: FeedbackFormValues): string | null {
  const content = values.content.trim();
  if (content.length < 2) {
    return "请写下反馈内容。";
  }
  if (content.length > 5000) {
    return "反馈内容最多 5000 字。";
  }
  const email = values.email.trim();
  if (email && (email.length > 200 || !EMAIL_RE.test(email))) {
    return "邮箱格式不正确。";
  }
  return null;
}

export function validateScreenshot(file: File | null): string | null {
  if (!file) {
    return null;
  }
  if (!SCREENSHOT_TYPES.has(file.type.toLowerCase())) {
    return "截图需要是 PNG、JPG、WebP 或 GIF。";
  }
  if (file.size > MAX_SCREENSHOT_BYTES) {
    return "截图最大 8MB。";
  }
  return null;
}

export function describeFeedbackFailure(error: unknown): string {
  if (error instanceof PublicApiError) {
    if (error.code === "rate_limited" && error.retryAfter) {
      return `${error.message}（约 ${Math.ceil(error.retryAfter / 60)} 分钟后再试）`;
    }
    return error.message || "提交失败，请稍后再试。";
  }
  return "网络不太顺，草稿已保存在本机，稍后再提交。";
}

export default function Feedback() {
  const [searchParams] = useSearchParams();
  const [values, setValues] = useState<FeedbackFormValues>(EMPTY_VALUES);
  const [screenshot, setScreenshot] = useState<File | null>(null);
  const [previewUrl, setPreviewUrl] = useState<string | null>(null);
  const [status, setStatus] = useState<"idle" | "sending" | "done" | "error">("idle");
  const [message, setMessage] = useState("");
  const fileRef = useRef<HTMLInputElement>(null);
  const hydrated = useRef(false);
  const saveFeedbackDraft = useHotspotReadingStore((state) => state.saveFeedbackDraft);
  const clearFeedbackDraft = useHotspotReadingStore((state) => state.clearFeedbackDraft);

  useEffect(() => {
    applySeo({
      title: "反馈",
      description: "告诉 AI热点 哪里可以做得更好：内容、功能、接入或来源方的更正与下架请求。",
      path: ROUTES.HOTSPOT_FEEDBACK,
      noindex: true,
    });
    const saved = useHotspotReadingStore.getState().feedbackDraft;
    const fromQuery = searchParams.get("from");
    const referrer =
      typeof document !== "undefined" && document.referrer.startsWith(window.location.origin)
        ? document.referrer
        : "";
    setValues({
      content: saved?.content ?? "",
      email: saved?.email ?? "",
      pageUrl: fromQuery || saved?.pageUrl || referrer,
    });
    hydrated.current = true;
  }, [searchParams]);

  useEffect(() => {
    if (!hydrated.current) {
      return;
    }
    if (!values.content && !values.email && !values.pageUrl) {
      return;
    }
    saveFeedbackDraft(values);
  }, [saveFeedbackDraft, values]);

  useEffect(
    () => () => {
      if (previewUrl) {
        URL.revokeObjectURL(previewUrl);
      }
    },
    [previewUrl]
  );

  function updateField(field: keyof FeedbackFormValues, value: string) {
    setValues((current) => ({ ...current, [field]: value }));
    if (status === "error") {
      setStatus("idle");
      setMessage("");
    }
  }

  function handleScreenshot(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0] ?? null;
    event.target.value = "";
    if (!file) {
      return;
    }
    const error = validateScreenshot(file);
    if (error) {
      setStatus("error");
      setMessage(error);
      return;
    }
    if (previewUrl) {
      URL.revokeObjectURL(previewUrl);
    }
    setScreenshot(file);
    setPreviewUrl(typeof URL.createObjectURL === "function" ? URL.createObjectURL(file) : null);
    if (status === "error") {
      setStatus("idle");
      setMessage("");
    }
  }

  function removeScreenshot() {
    if (previewUrl) {
      URL.revokeObjectURL(previewUrl);
    }
    setScreenshot(null);
    setPreviewUrl(null);
  }

  async function handleSubmit(event: FormEvent) {
    event.preventDefault();
    const validation = validateFeedbackForm(values);
    if (validation) {
      setStatus("error");
      setMessage(validation);
      return;
    }
    setStatus("sending");
    setMessage("");
    try {
      const result = await hotspotPublicApi.submitFeedback({
        content: values.content.trim(),
        email: values.email.trim() || undefined,
        pageUrl: values.pageUrl.trim() || undefined,
        screenshot,
      });
      clearFeedbackDraft();
      setValues(EMPTY_VALUES);
      removeScreenshot();
      setStatus("done");
      setMessage(`反馈已提交，编号 #${result.id}。感谢你的帮助，我们会尽快查看。`);
    } catch (error) {
      setStatus("error");
      setMessage(describeFeedbackFailure(error));
    }
  }

  return (
    <PageWidth className="max-w-[var(--container-reading)]">
      <div className="mb-5">
        <h1 className="text-display-md font-semibold text-foreground">反馈</h1>
        <p className="mt-1 text-ui-caption text-foreground-subtle">
          告诉 AI热点 哪里可以做得更好：内容问题、功能建议、接入疑问，或来源方的更正与下架请求。
        </p>
      </div>

      {status === "done" ? (
        <section
          role="status"
          className="rounded-3xl border border-card-border bg-surface px-5 py-8 text-center sm:px-8"
        >
          <h2 className="text-display-sm font-semibold text-foreground">已收到你的反馈</h2>
          <p className="mt-2 text-ui-base text-foreground-subtle">{message}</p>
          <div className="mt-5 flex justify-center gap-2">
            <Button asChild>
              <Link to={ROUTES.HOTSPOT}>返回首页</Link>
            </Button>
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setStatus("idle");
                setMessage("");
                setValues(EMPTY_VALUES);
              }}
            >
              再写一条
            </Button>
          </div>
        </section>
      ) : (
        <form
          onSubmit={handleSubmit}
          noValidate
          className="space-y-4 rounded-3xl border border-card-border bg-surface p-5 sm:p-6"
        >
          <div>
            <label htmlFor="feedback-content" className="text-ui-caption font-semibold text-foreground">
              反馈内容 <span className="text-danger">*</span>
            </label>
            <textarea
              id="feedback-content"
              value={values.content}
              onChange={(event) => updateField("content", event.target.value)}
              rows={7}
              maxLength={5000}
              placeholder="描述你看到的问题或想要的功能…"
              className="mt-1.5 w-full resize-y rounded-xl border border-input-border bg-surface px-3 py-2 text-ui-base leading-relaxed text-foreground outline-none focus-visible:border-input-border-focused focus-visible:ring-2 focus-visible:ring-action"
            />
            <div className="mt-1 flex justify-between text-ui-sm text-foreground-subtlest">
              <span>写清楚页面、现象和你的预期，处理会更快。</span>
              <span>{values.content.length} / 5000</span>
            </div>
          </div>

          <div className="grid gap-4 sm:grid-cols-2">
            <div>
              <label htmlFor="feedback-email" className="text-ui-caption font-semibold text-foreground">
                联系邮箱（可选）
              </label>
              <Input
                id="feedback-email"
                type="email"
                value={values.email}
                onChange={(event) => updateField("email", event.target.value)}
                placeholder="方便我们回复你"
                className="mt-1.5 h-9"
              />
            </div>
            <div>
              <label htmlFor="feedback-page" className="text-ui-caption font-semibold text-foreground">
                相关页面（可选）
              </label>
              <Input
                id="feedback-page"
                value={values.pageUrl}
                onChange={(event) => updateField("pageUrl", event.target.value)}
                placeholder="/hotspot/items/… 或 https://…"
                className="mt-1.5 h-9"
              />
            </div>
          </div>

          <div>
            <span className="text-ui-caption font-semibold text-foreground">问题截图（可选）</span>
            {screenshot ? (
              <div className="mt-2 flex items-center gap-3 rounded-xl border border-card-border p-3">
                {previewUrl ? (
                  <img
                    src={previewUrl}
                    alt="待上传的截图预览"
                    className="size-16 rounded-lg object-cover"
                  />
                ) : (
                  <div className="grid size-16 place-items-center rounded-lg bg-muted">
                    <ImageIcon className="size-5 text-foreground-subtle" />
                  </div>
                )}
                <div className="min-w-0 flex-1">
                  <p className="truncate text-ui-caption text-foreground">{screenshot.name}</p>
                  <p className="text-ui-sm text-foreground-subtlest">
                    {(screenshot.size / 1024 / 1024).toFixed(2)} MB
                  </p>
                </div>
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  onClick={removeScreenshot}
                  aria-label="移除截图"
                >
                  <X className="size-3.5" />
                  移除
                </Button>
              </div>
            ) : (
              <button
                type="button"
                onClick={() => fileRef.current?.click()}
                className="mt-2 flex w-full items-center justify-center gap-2 rounded-xl border border-dashed border-card-border px-4 py-4 text-ui-caption text-foreground-subtle transition-colors hover:bg-muted hover:text-foreground"
              >
                <ImageIcon className="size-4" />
                添加一张问题截图（PNG / JPG / WebP / GIF，最大 8MB）
              </button>
            )}
            <input
              ref={fileRef}
              type="file"
              accept="image/png,image/jpeg,image/webp,image/gif"
              className="hidden"
              aria-label="选择反馈截图"
              onChange={handleScreenshot}
            />
          </div>

          {status === "error" && message ? (
            <p
              role="alert"
              className="rounded-xl bg-danger-soft px-4 py-3 text-ui-caption text-danger"
            >
              {message}
            </p>
          ) : null}

          <div className="flex flex-wrap items-center justify-between gap-3 border-t border-card-border pt-4">
            <p className="text-ui-sm text-foreground-subtlest">
              草稿只保存在当前浏览器；提交后按隐私说明处理。
            </p>
            <Button type="submit" disabled={status === "sending"} aria-busy={status === "sending"}>
              <Send className="size-3.5" />
              {status === "sending" ? "正在发送…" : "发送反馈"}
            </Button>
          </div>
        </form>
      )}
    </PageWidth>
  );
}
