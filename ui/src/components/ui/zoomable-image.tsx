import { useRef, useState, type CSSProperties } from "react";
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog";
import { FadeImage, isImageSrcLoaded, markImageSrcLoaded } from "@/components/ui/fade-image";
import { cn } from "@/lib/utils";


/**
 * 放大进出场的 transform-origin：对准缩略图中心。
 * 入参是缩略图中心（视口坐标）与 Dialog 内容盒，返回相对内容盒
 * 左上角的 px 原点；内容盒居中放大时，视觉上从缩略图位置长出来、
 * 关闭时缩回原处，而不是永远从屏幕中心缩放。
 */
export function zoomTransformOrigin(
  thumbCenter: { x: number; y: number },
  contentRect: { left: number; top: number }
): string {
  return `${thumbCenter.x - contentRect.left}px ${thumbCenter.y - contentRect.top}px`;
}

interface ZoomableImageProps {
  src: string;
  alt: string;
  /** 缩略图尺寸样式；放大后不受影响。 */
  style?: CSSProperties;
  /** 预留缩略图的宽高，图片加载前也不发生布局跳动。 */
  width?: number;
  height?: number;
  className?: string;
  /** 点击放大时给用户的提示文案，undefined 表示不显示提示。 */
  maskText?: string;
  /** 图片加载失败回调（如截取路径 404），调用方据此降级展示。 */
  onError?: () => void;
  /** 终答嵌图在视口内：eager/high 立即拉，不等 lazy 队列。 */
  loading?: "lazy" | "eager";
  fetchPriority?: "high" | "low" | "auto";
}

/**
 * 点击放大的图片。
 *
 * 替代 antd `Image` 的 `preview`：缩略图按传入样式渲染，点击后在 Dialog 里
 * 以视口最大尺寸展示原图。只依赖 `ui/dialog`，不引入图片预览库。
 */
export function ZoomableImage({
  src,
  alt,
  style,
  className,
  width,
  height,
  maskText = "点击放大",
  onError,
  loading = "lazy",
  fetchPriority,
}: ZoomableImageProps) {
  const [open, setOpen] = useState(false);
  const thumbRef = useRef<HTMLButtonElement>(null);
  const thumbCenterRef = useRef<{ x: number; y: number } | null>(null);
  const [loadedSrc, setLoadedSrc] = useState<string | null>(null);
  const loaded = loadedSrc === src || isImageSrcLoaded(src);

  return (
    <>
      <button
        ref={thumbRef}
        type="button"
        className={cn("group relative block cursor-zoom-in", className)}
        style={style}
        onClick={() => {
          const rect = thumbRef.current?.getBoundingClientRect();
          thumbCenterRef.current = rect
            ? { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 }
            : null;
          setOpen(true);
        }}
        aria-label={maskText || alt}
      >
        {/* 宽度由外层 button 的 style 决定（Retina 素材要按物理像素折算），
            这里只兜底不溢出 —— 写 `w-full` 会把 style.width 盖掉。 */}
        <img
          src={src}
          alt={alt}
          loading={loading}
          fetchPriority={fetchPriority}
          decoding="async"
          ref={(node) => {
            // 缓存图挂载时已 complete，onLoad 可能不再触发：
            // 不补这一查，cute-img-fade 永远 opacity:0 只剩占位。
            if (node?.complete && node.naturalWidth > 0 && loadedSrc !== src) {
              markImageSrcLoaded(src);
              setLoadedSrc(src);
            }
          }}
          width={width}
          height={height}
          onLoad={() => { markImageSrcLoaded(src); setLoadedSrc(src); }}
          onError={() => { markImageSrcLoaded(src); setLoadedSrc(src); onError?.(); }}
          style={{
            // 无宽高信息时加载前先占 4:3 占位，避免图片到位时整段对话跳动
            // 并干扰贴底滚动 / 虚拟列表测高；加载后恢复自然尺寸。
            aspectRatio:
              width && height
                ? `${width} / ${height}`
                : loaded
                  ? undefined
                  : "4 / 3",
            width:
              !loaded && !(width && height)
                ? "min(320px, 80vw)"
                : undefined,
          }}
          data-loaded={loaded}
          className={cn("cute-img-fade block h-auto max-w-full", !loaded && "cute-skeleton")}
        />
        {maskText ? (
          <span className="pointer-events-none absolute inset-0 flex items-center justify-center bg-black/40 text-ui-base text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100">
            {maskText}
          </span>
        ) : null}
      </button>

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent
          ref={(node: HTMLDivElement | null) => {
            // 挂载即测（首帧绘制前）：把进出场缩放原点对准缩略图中心。
            const center = thumbCenterRef.current;
            if (node && center) {
              node.style.transformOrigin = zoomTransformOrigin(
                center,
                node.getBoundingClientRect()
              );
            }
          }}
          className="w-fit max-w-[96vw] place-items-center border-0 bg-transparent p-0 shadow-none sm:max-w-[96vw]"
        >
          <DialogTitle className="sr-only">{alt}</DialogTitle>
          <FadeImage
            src={src}
            alt={alt}
            decoding="async"
            className="max-h-[92vh] max-w-[96vw] object-contain"
          />
        </DialogContent>
      </Dialog>
    </>
  );
}
