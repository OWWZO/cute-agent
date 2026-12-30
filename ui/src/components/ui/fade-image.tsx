import { useState, type ImgHTMLAttributes } from "react";

import { cn } from "@/lib/utils";

/**
 * 图片 blur-up 渐显：加载完成前透明 + blur + 微放大（占位底色由
 * 外层容器给），onLoad 后 600ms 收敛清晰，避免图片到位时硬切闪现。
 * src 变化重新渐显；
 * 加载失败也切到可见态，让浏览器裂图/alt 正常呈现而不是永远透明。
 * 过渡本身在 global.css .cute-img-fade（reduced 时只留短淡入）。
 */
/** 已加载过的 src 全局缓存：虚拟列表卸载/重挂同一图片时不再重播 blur-up，
 * 否则长对话（精品预览）滚回图片处会反复屏闪。 */
const loadedSrcCache = new Set<string>();
export function markImageSrcLoaded(src?: string | null) {
  if (src) loadedSrcCache.add(src);
}
export function isImageSrcLoaded(src?: string | null) {
  return Boolean(src && loadedSrcCache.has(src));
}

export function FadeImage({
  src,
  alt,
  className,
  onLoad,
  onError,
  ...props
}: ImgHTMLAttributes<HTMLImageElement>) {
  const [loadedSrc, setLoadedSrc] = useState<string | null>(null);
  const loaded = loadedSrc === src || isImageSrcLoaded(src);
  return (
    <img
      ref={(node) => {
        if (node?.complete && node.naturalWidth > 0 && loadedSrc !== src) {
          markImageSrcLoaded(src);
          setLoadedSrc(src ?? null);
        }
      }}
      src={src}
      alt={alt}
      data-loaded={loaded}
      className={cn("cute-img-fade", className)}
      onLoad={(event) => {
        markImageSrcLoaded(src);
        setLoadedSrc(src ?? null);
        onLoad?.(event);
      }}
      onError={(event) => {
        markImageSrcLoaded(src);
        setLoadedSrc(src ?? null);
        onError?.(event);
      }}
      {...props}
    />
  );
}
