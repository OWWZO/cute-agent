import { useState, type ImgHTMLAttributes } from "react";

import { cn } from "@/lib/utils";

/**
 * 图片淡入：加载完成前透明（占位底色由外层容器给），onLoad 后
 * opacity 过渡到 1，避免图片到位时硬切闪现。src 变化重新淡入；
 * 加载失败也切到可见态，让浏览器裂图/alt 正常呈现而不是永远透明。
 * 过渡本身在 global.css .cute-img-fade（reduced 时只留短淡入）。
 */
export function FadeImage({
  src,
  alt,
  className,
  onLoad,
  onError,
  ...props
}: ImgHTMLAttributes<HTMLImageElement>) {
  const [loadedSrc, setLoadedSrc] = useState<string | null>(null);
  const loaded = loadedSrc === src;
  return (
    <img
      src={src}
      alt={alt}
      data-loaded={loaded}
      className={cn("cute-img-fade", className)}
      onLoad={(event) => {
        setLoadedSrc(src ?? null);
        onLoad?.(event);
      }}
      onError={(event) => {
        setLoadedSrc(src ?? null);
        onError?.(event);
      }}
      {...props}
    />
  );
}
