import { useEffect, useRef } from "react";

import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { IMAGE_GENERATION } from "@/lib/motion";
import { cn } from "@/lib/utils";

/**
 * 生图点阵层（DESIGN.md §22.6 / tip 024 收敛版）：固定一对
 * fBm breath（等待）+ Halftone grow（揭示），中性墨色取
 * currentColor，浅色无辉光、深色不额外加光。不开四色冲击波、
 * 不加调参面板，参数全部登记在 motion.ts 的 IMAGE_GENERATION。
 *
 * - waiting：点半径/不透明度随三倍频 value-noise 场呼吸，
 *   边缘晕影淡出；离屏或页面隐藏停帧。
 * - reveal：decode 后点半径逐渐变细至消失，随后回调卸载；
 *   落定停帧，不留常驻动画。
 * - static：失败原地停住 / reduced-motion 时只画一帧。
 * canvas 只盖图像盒，DPR 至多 2；无 2D 上下文时静默不画，
 * 状态文案仍在，不阻塞真实状态表达。
 */
export type ImageDotMatrixMode = "waiting" | "reveal" | "static";

function hash(ix: number, iy: number, seed: number): number {
  let h = (ix * 374761393 + iy * 668265263 + seed * 974634211) | 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177);
  return ((h ^ (h >>> 16)) >>> 0) / 4294967295;
}

function valueNoise(x: number, y: number, seed: number): number {
  const ix = Math.floor(x);
  const iy = Math.floor(y);
  const fx = x - ix;
  const fy = y - iy;
  const sx = fx * fx * (3 - 2 * fx);
  const sy = fy * fy * (3 - 2 * fy);
  const top = hash(ix, iy, seed) + (hash(ix + 1, iy, seed) - hash(ix, iy, seed)) * sx;
  const bottom =
    hash(ix, iy + 1, seed) +
    (hash(ix + 1, iy + 1, seed) - hash(ix, iy + 1, seed)) * sx;
  return top + (bottom - top) * sy;
}

/** 三倍频 fBm，返回值约 0..1。 */
function fbm(x: number, y: number): number {
  return (
    valueNoise(x, y, 1) * 0.55 +
    valueNoise(x * 2.1, y * 2.1, 2) * 0.3 +
    valueNoise(x * 4.3, y * 4.3, 3) * 0.15
  );
}

/** 与 EASE_OUT 同向的减速形态；canvas 逐帧推进不用 CSS 曲线字符串。 */
function easeOutCubic(t: number): number {
  return 1 - Math.pow(1 - t, 3);
}

interface ImageDotMatrixProps {
  mode: ImageDotMatrixMode;
  /** reveal 模式的错峰延迟（多图不等距，见 imageRevealStaggerMs）。 */
  delayMs?: number;
  onRevealDone?: () => void;
  className?: string;
}

export function ImageDotMatrix({
  mode,
  delayMs = 0,
  onRevealDone,
  className,
}: ImageDotMatrixProps) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const reduceMotion = usePrefersReducedMotion();
  const doneRef = useRef(onRevealDone);
  doneRef.current = onRevealDone;

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) {
      if (mode === "reveal") doneRef.current?.();
      return;
    }

    const effectiveMode: ImageDotMatrixMode = reduceMotion ? "static" : mode;
    if (mode === "reveal" && reduceMotion) {
      // reduced-motion：揭示归淡入（FadeImage 侧），点阵不参与。
      doneRef.current?.();
      return;
    }

    let width = 0;
    let height = 0;
    let raf = 0;
    let running = false;
    let visible = true;
    let disposed = false;
    const startedAt = performance.now();

    const draw = (now: number) => {
      if (!width || !height) return;
      const dpr = Math.min(2, window.devicePixelRatio || 1);
      if (canvas.width !== Math.round(width * dpr)) {
        canvas.width = Math.round(width * dpr);
        canvas.height = Math.round(height * dpr);
      }
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);
      ctx.fillStyle = getComputedStyle(canvas).color;

      const spacing = IMAGE_GENERATION.dotSpacingPx;
      const maxRadius = spacing * IMAGE_GENERATION.dotMaxRadiusRatio;
      const elapsed = now - startedAt;
      const t = elapsed / 1000;

      let revealScale = 1;
      if (effectiveMode === "reveal") {
        const progress = Math.min(
          1,
          Math.max(0, (elapsed - delayMs) / IMAGE_GENERATION.revealMs)
        );
        revealScale = 1 - easeOutCubic(progress);
        if (progress >= 1) {
          doneRef.current?.();
          return;
        }
      }

      const cx = width / 2;
      const cy = height / 2;
      const maxDist = Math.hypot(cx, cy) || 1;
      for (let y = spacing / 2; y < height; y += spacing) {
        for (let x = spacing / 2; x < width; x += spacing) {
          const field =
            effectiveMode === "waiting"
              ? fbm(x * 0.012 + t * 0.06, y * 0.012 - t * 0.04)
              : fbm(x * 0.012, y * 0.012);
          const breath =
            effectiveMode === "waiting"
              ? 0.5 + 0.5 * Math.sin(t * ((Math.PI * 2) / 2.8) + field * Math.PI)
              : 0.65;
          const energy = Math.min(1, field * 0.7 + breath * 0.45);
          const vignette = Math.max(
            0,
            1 - Math.hypot(x - cx, y - cy) / maxDist
          );
          const radius =
            (IMAGE_GENERATION.dotMinRadiusPx +
              (maxRadius - IMAGE_GENERATION.dotMinRadiusPx) * energy) *
            revealScale;
          if (radius <= 0.05) continue;
          ctx.globalAlpha =
            (IMAGE_GENERATION.dotMinAlpha +
              (1 - IMAGE_GENERATION.dotMinAlpha) * energy) *
            (0.25 + 0.75 * vignette) *
            revealScale;
          ctx.beginPath();
          ctx.arc(x, y, radius, 0, Math.PI * 2);
          ctx.fill();
        }
      }
      ctx.globalAlpha = 1;
    };

    const loop = (now: number) => {
      if (disposed || !visible || document.hidden) {
        running = false;
        return;
      }
      draw(now);
      if (effectiveMode === "static") {
        running = false;
        return;
      }
      raf = requestAnimationFrame(loop);
    };
    const kick = () => {
      if (!running && !disposed) {
        running = true;
        raf = requestAnimationFrame(loop);
      }
    };

    const resize = new ResizeObserver((entries) => {
      const rect = entries[0]?.contentRect;
      if (!rect) return;
      width = rect.width;
      height = rect.height;
      kick();
    });
    resize.observe(canvas);

    const intersection = new IntersectionObserver((entries) => {
      visible = entries[0]?.isIntersecting ?? true;
      if (visible) kick();
    });
    intersection.observe(canvas);

    const onVisibility = () => {
      if (!document.hidden) kick();
    };
    document.addEventListener("visibilitychange", onVisibility);
    kick();

    return () => {
      disposed = true;
      cancelAnimationFrame(raf);
      resize.disconnect();
      intersection.disconnect();
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [mode, delayMs, reduceMotion]);

  return (
    <canvas
      ref={canvasRef}
      aria-hidden
      data-slot="image-dot-matrix"
      data-mode={mode}
      className={cn(
        "pointer-events-none absolute inset-0 h-full w-full text-text-muted",
        className
      )}
    />
  );
}
