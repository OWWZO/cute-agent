// Adapted from AIHOT open-source frontend features/item/{ArticleBody,MediaGallery,QuotedPost}.tsx
// and components/ui/Lightbox.tsx (MIT). Brand stays AI热点; no AIHOT name/domain is rendered.
import { useEffect, useRef, useState } from "react";
import { useHotspotShell } from "../shell/context";
import { IconArrowLeft, IconArrowRight, IconArrowUpRight, IconChevronRight, IconClose, IconPlay } from "../shell/icons";
import { copyText, type XMedia, type XQuoted } from "./parts";

export interface LightboxImage {
  src: string;
  alt?: string | null;
}

/**
 * Pictures shown full size over the page (simplified Lightbox): Escape / backdrop / close button
 * dismiss, arrow keys and side buttons step through, body scroll locks while open. Rendered inline
 * (not portalled) so the .hotspot-scope tokens still apply.
 */
export function Lightbox({
  images,
  index,
  onIndex,
  onClose,
}: {
  images: LightboxImage[];
  index: number | null;
  onIndex: (i: number) => void;
  onClose: () => void;
}) {
  const { l } = useHotspotShell();
  const open = index !== null && !!images[index];
  const closeRef = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    closeRef.current?.focus();
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
      else if ((e.key === "ArrowRight" || e.key === "ArrowLeft") && images.length > 1 && index !== null) {
        e.preventDefault();
        onIndex((index + (e.key === "ArrowRight" ? 1 : -1) + images.length) % images.length);
      }
    };
    document.addEventListener("keydown", onKey);
    return () => {
      document.body.style.overflow = prevOverflow;
      document.removeEventListener("keydown", onKey);
    };
  }, [open, index, images.length, onClose, onIndex]);
  if (!open || index === null) return null;
  const image = images[index];
  const step = (delta: number) => onIndex((index + delta + images.length) % images.length);
  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={l("查看大图", "View full size")}
      className="fx-fade fixed inset-0 z-[65] flex items-center justify-center bg-black/85 p-4"
      onClick={onClose}
    >
      <img
        src={image.src}
        alt={image.alt ?? ""}
        className="lightbox-stage max-h-[92dvh] max-w-full rounded-md object-contain"
        onClick={(e) => e.stopPropagation()}
      />
      <button
        ref={closeRef}
        type="button"
        aria-label={l("关闭", "Close")}
        onClick={onClose}
        className="absolute right-4 top-4 grid size-11 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
      >
        <IconClose size={20} />
      </button>
      {images.length > 1 && (
        <>
          <button
            type="button"
            aria-label={l("上一张", "Previous image")}
            onClick={(e) => {
              e.stopPropagation();
              step(-1);
            }}
            className="absolute left-3 top-1/2 grid size-11 -translate-y-1/2 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
          >
            <IconArrowLeft size={20} />
          </button>
          <button
            type="button"
            aria-label={l("下一张", "Next image")}
            onClick={(e) => {
              e.stopPropagation();
              step(1);
            }}
            className="absolute right-3 top-1/2 grid size-11 -translate-y-1/2 place-items-center rounded-full bg-white/10 text-white transition-colors hover:bg-white/20"
          >
            <IconArrowRight size={20} />
          </button>
          <div className="num absolute bottom-4 left-1/2 -translate-x-1/2 rounded-full bg-white/10 px-3 py-1 text-ui-sm text-white">
            {index + 1} / {images.length}
          </div>
        </>
      )}
    </div>
  );
}

function fullImageUrl(preview: string, signature?: string): string {
  if (!signature) return preview;
  try {
    const url = new URL(preview);
    url.searchParams.set("mode", "full");
    url.searchParams.set("sig", signature);
    return url.href;
  } catch {
    return preview;
  }
}

/** Pictures worth enlarging: not inside a link, not tiny icons. */
function canZoom(img: HTMLImageElement): boolean {
  return !img.closest("a") && !(img.naturalWidth && img.naturalWidth < 120);
}

function zoomable(root: HTMLElement): HTMLImageElement[] {
  return [...root.querySelectorAll<HTMLImageElement>("img")].filter(canZoom);
}

/** Language named by a `language-*` class on the code element, for the code-block head. */
function codeLanguage(code: HTMLElement): string | null {
  for (const cls of code.classList) {
    const match = /^(?:language|lang)-(.+)$/.exec(cls);
    if (match && match[1] !== "plaintext" && match[1] !== "text") return match[1];
  }
  return null;
}

/**
 * Code blocks get a head with the language (when the markup names one) and a copy button.
 * Unlike the original there is no syntax colouring pass (no highlighter is bundled for this page);
 * the .prose code styles in hotspot.css carry the presentation.
 */
function enhanceCode(root: HTMLElement, l: (zh: string, en: string) => string): () => void {
  const blocks = [...root.querySelectorAll<HTMLPreElement>("pre")].filter((pre) => pre.textContent?.trim());
  const timers = new Set<ReturnType<typeof setTimeout>>();
  for (const pre of blocks) {
    if (pre.parentElement?.classList.contains("code-block")) continue;
    const code = pre.querySelector("code") ?? pre;
    const source = code.textContent ?? "";
    const shell = document.createElement("div");
    shell.className = "code-block";
    const head = document.createElement("div");
    head.className = "code-block-head";
    const label = document.createElement("span");
    label.textContent = codeLanguage(code) ?? l("代码", "Code");
    const button = document.createElement("button");
    button.type = "button";
    button.className = "code-block-copy";
    button.textContent = l("复制", "Copy");
    button.setAttribute("aria-label", l("复制代码", "Copy code"));
    let reset: ReturnType<typeof setTimeout> | undefined;
    button.addEventListener("click", async () => {
      if (reset !== undefined) {
        clearTimeout(reset);
        timers.delete(reset);
      }
      let ok = true;
      try {
        await copyText(source);
      } catch {
        ok = false;
      }
      button.dataset.status = ok ? "copied" : "error";
      button.textContent = ok ? l("已复制", "Copied") : l("请手动复制", "Copy manually");
      const timer = setTimeout(() => {
        timers.delete(timer);
        reset = undefined;
        button.dataset.status = "";
        button.textContent = l("复制", "Copy");
      }, ok ? 1500 : 2400);
      reset = timer;
      timers.add(timer);
    });
    head.append(label, button);
    pre.parentNode?.insertBefore(shell, pre);
    shell.append(head, pre);
  }
  return () => {
    for (const timer of timers) clearTimeout(timer);
  };
}

/**
 * An article body as the server sent it (sanitised HTML), enhanced after mount: code blocks get a
 * head with language + copy, and pictures that are not links open in the viewer, stepping through
 * the body's pictures.
 */
export function ArticleBody({ html, bodyKey }: { html: string; bodyKey?: string }) {
  const { l } = useHotspotShell();
  const ref = useRef<HTMLDivElement>(null);
  const [images, setImages] = useState<LightboxImage[]>([]);
  const [open, setOpen] = useState<number | null>(null);
  useEffect(() => {
    const root = ref.current;
    if (!root) return;
    const cleanCode = enhanceCode(root, l);
    const mark = (img: HTMLImageElement) => {
      if (canZoom(img)) {
        img.classList.add("zoomable");
        img.tabIndex = 0;
        img.setAttribute("role", "button");
        img.setAttribute("aria-label", img.alt ? l(`查看大图：${img.alt}`, `View full size: ${img.alt}`) : l("查看大图", "View full size"));
      } else if (img.classList.contains("zoomable")) {
        img.classList.remove("zoomable");
        img.removeAttribute("tabindex");
        img.removeAttribute("role");
        img.removeAttribute("aria-label");
      }
    };
    for (const img of root.querySelectorAll("img")) mark(img);
    const onLoad = (e: Event) => {
      if (e.target instanceof HTMLImageElement) mark(e.target);
    };
    // A first play can arrive before the background encoder has finished.
    const onVideoError = (event: Event) => {
      const video = event.target;
      if (!(video instanceof HTMLVideoElement) || !video.dataset.fullSig) return;
      const image = document.createElement("img");
      image.alt = video.getAttribute("aria-label") ?? "";
      image.onload = () => video.replaceWith(image);
      image.onerror = () => video.replaceWith(video.cloneNode(true));
      image.src = fullImageUrl(video.poster, video.dataset.fullSig);
    };
    const showImage = (e: MouseEvent | KeyboardEvent) => {
      const img = e.target instanceof HTMLImageElement ? e.target : null;
      if (!img || !img.classList.contains("zoomable")) return;
      const list = zoomable(root);
      const index = list.indexOf(img);
      if (index < 0) return;
      e.preventDefault();
      setImages(list.map((i) => ({ src: fullImageUrl(i.src, i.dataset.fullSig), alt: i.alt })));
      setOpen(index);
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Enter" || e.key === " ") showImage(e);
    };
    root.addEventListener("error", onVideoError, true);
    root.addEventListener("load", onLoad, true);
    root.addEventListener("click", showImage);
    root.addEventListener("keydown", onKeyDown);
    return () => {
      cleanCode();
      root.removeEventListener("error", onVideoError, true);
      root.removeEventListener("load", onLoad, true);
      root.removeEventListener("click", showImage);
      root.removeEventListener("keydown", onKeyDown);
    };
    // l is recreated per render by the shell provider; the body only re-enhances when html changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [html]);
  return (
    <>
      <div ref={ref} data-article-body={bodyKey} className="prose" dangerouslySetInnerHTML={{ __html: html }} />
      <Lightbox images={images} index={open} onIndex={setOpen} onClose={() => setOpen(null)} />
    </>
  );
}

function PlayMark() {
  return (
    <span className="absolute inset-0 grid place-items-center" aria-hidden="true">
      <span className="grid size-11 place-items-center rounded-full bg-black/55 text-white ring-1 ring-white/30 backdrop-blur-sm transition-transform group-hover:scale-105">
        <IconPlay size={16} className="ml-0.5" />
      </span>
    </span>
  );
}

/**
 * The post's pictures as tiles, all of them (X allows up to nine). Images open in a viewer that
 * steps through them; videos are only a still in our data, so they open the original post.
 */
export function MediaGallery({ media, postUrl }: { media: XMedia[]; postUrl: string | null }) {
  const { l } = useHotspotShell();
  const [open, setOpen] = useState<number | null>(null);
  const shown = media.slice(0, 9);
  const images = shown.filter((m) => m.kind !== "video");
  const single = shown.length === 1;
  const tile = `group relative overflow-hidden rounded-md border border-line/60 bg-surface-sunken ${single ? "max-w-[var(--container-composer)]" : "aspect-[16/10]"}`;
  return (
    <>
      <div className={`mt-5 grid gap-2 ${single ? "grid-cols-1" : shown.length === 2 || shown.length === 4 ? "grid-cols-2" : "grid-cols-2 hs-sm:grid-cols-3"}`}>
        {shown.map((m, i) => {
          const img = (
            <img
              src={m.poster ?? m.url}
              srcSet={m.srcSet ?? undefined}
              width={m.width ?? undefined}
              height={m.height ?? undefined}
              decoding="async"
              alt={m.alt ?? ""}
              loading={i === 0 ? "eager" : "lazy"}
              className={`block w-full object-cover transition-transform duration-(--dur-move) group-hover:scale-[1.02] ${single ? "max-h-[360px]" : "h-full"}`}
              style={single && m.width && m.height ? { aspectRatio: `${m.width} / ${m.height}` } : undefined}
            />
          );
          const imageIndex = m.kind === "video" ? -1 : images.indexOf(m);
          return m.kind === "video" ? (
            <a
              key={`${m.url}#${i}`}
              href={postUrl ?? undefined}
              target="_blank"
              rel="noopener noreferrer"
              aria-label={l("打开原推播放视频", "Play the video on X")}
              className={tile}
            >
              {img}
              <PlayMark />
            </a>
          ) : (
            <button
              key={`${m.url}#${i}`}
              type="button"
              onClick={() => setOpen(imageIndex)}
              aria-label={m.alt ? l(`查看大图：${m.alt}`, `View full size: ${m.alt}`) : l("查看大图", "View full size")}
              className={`${tile} cursor-zoom-in`}
            >
              {img}
            </button>
          );
        })}
      </div>
      <Lightbox images={images.map((m) => ({ src: m.fullUrl ?? m.url, alt: m.alt }))} index={open} onIndex={setOpen} onClose={() => setOpen(null)} />
    </>
  );
}

/**
 * The post an X item quotes, as X shows it under the post: who wrote it, what they said and a way
 * to it. Chinese first with the original a tap away (the original view shows the original).
 */
export function QuotedPost({ quoted, original = false }: { quoted: XQuoted; original?: boolean }) {
  const { l } = useHotspotShell();
  const zh = original ? null : quoted.translationHtml;
  const body = zh ?? quoted.html;
  return (
    <figure className="mt-6 rounded-md border border-line px-4 py-3.5">
      <figcaption className="flex flex-wrap items-baseline gap-x-1.5 text-ui-caption">
        <span className="text-foreground-subtle">{l("引用", "Quoting")}</span>
        <span className="font-semibold text-foreground">{quoted.authorName || (quoted.handle ? `@${quoted.handle}` : "")}</span>
        {quoted.authorName && quoted.handle && <span className="text-foreground-subtle">@{quoted.handle}</span>}
      </figcaption>
      {body ? (
        <blockquote className="prose prose-quote mt-2" dangerouslySetInnerHTML={{ __html: body }} />
      ) : quoted.text ? (
        <blockquote className="prose prose-quote mt-2">
          <p>{quoted.translation ?? quoted.text}</p>
        </blockquote>
      ) : null}
      {zh && quoted.html && (
        <details className="disclosure group/original mt-0 text-ui-caption text-foreground-subtle hs-lg:mt-2 hs-touch:mt-0">
          <summary className="flex select-none items-center gap-0.5 py-3 hover:text-foreground-subtle hs-lg:py-0 hs-touch:py-3">
            {l("原文", "Original")}
            <IconChevronRight size={13} className="hs-turn group-open/original:rotate-90" />
          </summary>
          <div className="prose prose-quote-original mt-0 hs-lg:mt-1.5 hs-touch:mt-0" dangerouslySetInnerHTML={{ __html: quoted.html }} />
        </details>
      )}
      {quoted.url && (
        <a
          href={quoted.url}
          target="_blank"
          rel="noopener noreferrer"
          className="mt-0 inline-flex min-h-11 items-center gap-0.5 text-ui-caption text-action hover:text-action-hover hs-lg:mt-2 hs-lg:min-h-0 hs-touch:mt-0 hs-touch:min-h-11"
        >
          {l("在 X 查看被引用的帖子 ", "View the quoted post on X ")}
          <IconArrowUpRight size={13} />
        </a>
      )}
    </figure>
  );
}
