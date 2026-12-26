"use client";

import { defineComponent } from "@openuidev/react-lang";
import { ImageIcon } from "lucide-react";
import { useState } from "react";
import { z } from "zod/v4";
import { Glyph } from "./glyph";
import { color, cx, fg, radius, radiusSchema, webUrl } from "./style";

const ICON_SIZE = { sm: 14, md: 18, lg: 24, xl: 32 } as const;

export const Icon = defineComponent({
  name: "Icon",
  props: z.object({
    name: z.string(),
    size: z.enum(["sm", "md", "lg", "xl"]).optional(),
    color: color.optional(),
  }),
  description: 'Lucide icon by name, e.g. "map-pin".',
  component: ({ props }) => (
    <span className="iui-icon" style={{ color: fg(props.color) }}>
      <Glyph name={props.name} size={ICON_SIZE[props.size ?? "md"]} />
    </span>
  ),
});

type PhotoProps = {
  src?: string | null;
  query?: string | null;
  alt?: string | null;
  aspectRatio?: number | null;
  radius?: z.infer<typeof radiusSchema> | null;
  fit?: "cover" | "contain" | null;
};

/** A photo from a ready http(s) URL. Missing, invalid or failed URLs render a placeholder. */
function Photo(props: PhotoProps) {
  // 动态表达式（如 cityData["img"]）求值前可能是 null；这里只负责展示，
  // 不能因为一个空地址或旧 query 把整棵界面树打崩。
  const alt =
    (typeof props.alt === "string" ? props.alt.trim() : "") ||
    (typeof props.query === "string" ? props.query.trim() : "");
  const src = webUrl(props.src);
  const [failed, setFailed] = useState<string[]>([]);
  const [loaded, setLoaded] = useState<string | null>(null);
  const current = src && !failed.includes(src) ? src : null;
  const ratio = typeof props.aspectRatio === "number" && props.aspectRatio > 0.2 && props.aspectRatio < 5 ? props.aspectRatio : 1.5;
  const renderBody = () => {
    if (current) {
      return (
        <img
          key={current}
          src={current}
          alt={alt}
          loading="lazy"
          decoding="async"
          referrerPolicy="no-referrer"
          onLoad={() => setLoaded(current)}
          onError={() => setFailed((list) => [...list, current])}
        />
      );
    }
    return <ImageIcon aria-hidden className="iui-image-empty" strokeWidth={1.5} />;
  };
  return (
    <div
      className={cx("iui-image", props.fit === "contain" && "is-contain", loaded === current && "is-loaded")}
      style={{ aspectRatio: ratio, borderRadius: radius(props.radius ?? "lg") }}
      role={current ? undefined : "img"}
      aria-label={current ? undefined : alt || "图片不可用"}
    >
      {renderBody()}
    </div>
  );
}

const fit = z.enum(["cover", "contain"]).optional();

export const SearchImage = defineComponent({
  name: "SearchImage",
  props: z.object({
    src: z.string().optional(),
    alt: z.string().optional(),
    aspectRatio: z.number().optional(),
    radius: radiusSchema.optional(),
    fit,
  }),
  description:
    'Display a real http(s) image URL from web_search (include_images: true) or the user; never invent URLs. Legacy query-only props show a placeholder and never search.',
  component: ({ props }) => <Photo {...props} />,
});

/** 历史 OpenUI 程序仍按 query 位置参数解析；只渲染占位，不恢复搜索链路。 */
export const LegacySearchImage = defineComponent({
  name: "SearchImage",
  props: z.object({ query: z.string(), aspectRatio: z.number().optional(), radius: radiusSchema.optional(), fit }),
  description: "Legacy SearchImage placeholder; query is never searched.",
  component: ({ props }) => (
    <Photo
      query={props.query}
      aspectRatio={props.aspectRatio}
      radius={props.radius}
      fit={props.fit}
    />
  ),
});

export const Image = defineComponent({
  name: "Image",
  props: z.object({ src: z.string(), alt: z.string(), aspectRatio: z.number().optional(), radius: radiusSchema.optional(), fit }),
  description: "Display a ready http(s) image URL; invalid or failed URLs render a placeholder and never search.",
  component: ({ props }) => <Photo alt={props.alt} src={props.src} aspectRatio={props.aspectRatio} radius={props.radius} fit={props.fit} />,
});
