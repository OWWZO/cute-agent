import { useEffect, useRef } from "react";
import { cn } from "@/lib/utils";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";

/**
 * Moon loader（王 2026-12-28 拍板）：一个月亮球说清五种状态。
 * Thinking 相位慢转、Working 相位快转且光向旋转、Waiting 呼吸、
 * Done 写勾、Error 写叉带一次短抖。状态切换 520ms 参数 morph，
 * 单色墨（currentColor）双主题自适应，共享一个 rAF，离屏/隐藏停绘。
 */
export type MoonLoaderState =
  | "thinking"
  | "working"
  | "waiting"
  | "done"
  | "error";

const MORPH_MS = 520;
const FADE_MS = 240;
const WRITE_DELAY_MS = 140;
const WRITE_MS = 420;
const RADIUS = 24; // 64 单位方框内月球半径

type Params = { phaseRate: number; spinRate: number; guide: number };
const PARAMS: Record<MoonLoaderState, Params> = {
  thinking: { phaseRate: 0.5, spinRate: 0, guide: 1 },
  working: { phaseRate: 0.95, spinRate: 2.4, guide: 1 },
  waiting: { phaseRate: 0, spinRate: 0, guide: 0.6 },
  done: { phaseRate: 0, spinRate: 0, guide: 1 },
  error: { phaseRate: 0, spinRate: 0, guide: 1 },
};

// 共享 rAF：所有 loader 实例共用一个循环
type Tick = (now: number) => void;
const ticks = new Set<Tick>();
let rafId: number | null = null;
function loop(now: number) {
  rafId = null;
  if (document.hidden) return;
  for (const tick of ticks) tick(now);
  if (ticks.size > 0) rafId = requestAnimationFrame(loop);
}
function subscribe(tick: Tick): () => void {
  ticks.add(tick);
  if (rafId === null && !document.hidden) rafId = requestAnimationFrame(loop);
  const onVisible = () => {
    if (!document.hidden && rafId === null && ticks.size > 0)
      rafId = requestAnimationFrame(loop);
  };
  document.addEventListener("visibilitychange", onVisible);
  return () => {
    ticks.delete(tick);
    document.removeEventListener("visibilitychange", onVisible);
    // 最后一个订阅者退出（终帧/reduced/离屏）时连待执行的 rAF 一起
    // 取消，静置后调度队列归零，不留一帧空转。
    if (ticks.size === 0 && rafId !== null) {
      cancelAnimationFrame(rafId);
      rafId = null;
    }
  };
}

const easeOutCubic = (t: number) => 1 - Math.pow(1 - t, 3);
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;

function inkWithAlpha(ink: string, alpha: number): string {
  const m = ink.match(/rgba?\(([^)]+)\)/);
  if (!m) return ink;
  const parts = m[1].split(",").map((s) => s.trim());
  return `rgba(${parts[0]}, ${parts[1]}, ${parts[2]}, ${alpha})`;
}

/** 画月球：淡色轮廓环 + 明暗界线切出的亮部。phase 0=新月 0.5=满月。 */
function drawMoon(
  ctx: CanvasRenderingContext2D,
  phase: number,
  angle: number,
  guide: number,
  alpha: number,
  ink: string
) {
  ctx.save();
  ctx.translate(32, 32);
  ctx.rotate(angle);
  // 轮廓环（guide）
  ctx.beginPath();
  ctx.arc(0, 0, RADIUS, 0, Math.PI * 2);
  ctx.strokeStyle = inkWithAlpha(ink, 0.16 * guide * alpha);
  ctx.lineWidth = 2.8;
  ctx.stroke();
  // 亮部：外半圆 + 明暗界线椭圆。cos(2πphase) 控制界线弯向。
  const k = Math.cos(phase * Math.PI * 2);
  const waxing = phase < 0.5;
  ctx.beginPath();
  if (waxing) {
    ctx.arc(0, 0, RADIUS, -Math.PI / 2, Math.PI / 2, false);
    ctx.ellipse(0, 0, Math.abs(k) * RADIUS, RADIUS, 0, Math.PI / 2, -Math.PI / 2, k > 0);
  } else {
    ctx.arc(0, 0, RADIUS, Math.PI / 2, -Math.PI / 2, false);
    ctx.ellipse(0, 0, Math.abs(k) * RADIUS, RADIUS, 0, -Math.PI / 2, Math.PI / 2, k > 0);
  }
  ctx.closePath();
  ctx.fillStyle = inkWithAlpha(ink, alpha);
  ctx.fill();
  ctx.restore();
}

function strokeProgress(
  ctx: CanvasRenderingContext2D,
  points: [number, number][],
  progress: number,
  ink: string
) {
  const lengths: number[] = [];
  let total = 0;
  for (let i = 1; i < points.length; i++) {
    const d = Math.hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1]);
    lengths.push(d);
    total += d;
  }
  let remain = total * Math.min(1, Math.max(0, progress));
  ctx.beginPath();
  ctx.moveTo(points[0][0], points[0][1]);
  for (let i = 1; i < points.length && remain > 0; i++) {
    const d = lengths[i - 1];
    if (remain >= d) {
      ctx.lineTo(points[i][0], points[i][1]);
      remain -= d;
    } else {
      const t = remain / d;
      ctx.lineTo(
        lerp(points[i - 1][0], points[i][0], t),
        lerp(points[i - 1][1], points[i][1], t)
      );
      remain = 0;
    }
  }
  ctx.strokeStyle = ink;
  ctx.lineWidth = 4.8;
  ctx.lineCap = "round";
  ctx.lineJoin = "round";
  ctx.stroke();
}

export function MoonLoader({
  state,
  size = 24,
  label,
  className,
  settled = false,
}: {
  state: MoonLoaderState;
  size?: number;
  label: string;
  className?: string;
  /**
   * 历史终态静态呈现：done/error 直接画终帧，不重播写勾/写叉动画，
   * 也不挂 rAF。刚由运行态落定时不传（播一次），历史重挂传 true，
   * 避免整屏勾叉一起重写。仅对 done/error 有意义。
   */
  settled?: boolean;
}) {
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const reduced = usePrefersReducedMotion();
  // 已消费完的终态：写勾/写叉播完或 reduced 静态呈现后记下，
  // 之后 reduced 开关、尺寸变化只静态重画，不重播有限动画。
  const finishedRef = useRef<MoonLoaderState | null>(null);
  const animRef = useRef({
    phase: 0.27,
    angle: 0,
    params: { ...PARAMS[state] },
    from: { ...PARAMS[state] },
    morphStart: 0,
    stateStart: 0,
    stateKey: null as MoonLoaderState | null,
    last: 0,
  });

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    const anim = animRef.current;
    const now0 = performance.now();
    if (anim.stateKey !== state) {
      anim.from = { ...anim.params };
      anim.morphStart = now0;
      anim.stateStart = now0;
      anim.stateKey = state;
      if (state !== "done" && state !== "error") {
        finishedRef.current = null;
      }
    }
    anim.last = now0;

    const terminal = state === "done" || state === "error";
    const endMs =
      WRITE_DELAY_MS + WRITE_MS + (state === "error" ? 1000 : 0);
    const isStatic =
      reduced ||
      (terminal && (settled || finishedRef.current === state));
    let visible = true;
    let dpr = Math.min(window.devicePixelRatio || 1, 2);
    const resize = () => {
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      canvas.width = size * dpr;
      canvas.height = size * dpr;
    };
    resize();
    // 取色缓存：只在挂载/状态/主题实际变化时 getComputedStyle，
    // 不逐帧读样式。主题走 html 的 dark class / data-theme（lib/theme.ts）。
    let ink = getComputedStyle(canvas).color;

    /** 画一帧；返回是否还需要继续调度。 */
    const draw = (now: number): boolean => {
      const dt = Math.min(0.1, (now - anim.last) / 1000);
      anim.last = now;
      const target = PARAMS[state];
      const morphT = isStatic
        ? 1
        : easeOutCubic(Math.min(1, (now - anim.morphStart) / MORPH_MS));
      anim.params = {
        phaseRate: lerp(anim.from.phaseRate, target.phaseRate, morphT),
        spinRate: lerp(anim.from.spinRate, target.spinRate, morphT),
        guide: lerp(anim.from.guide, target.guide, morphT),
      };
      if (!isStatic) {
        if (state === "waiting") {
          // Waiting 相位固定 0.27：明暗界线不再大幅盈亏摆动，
          // 只靠下方亮度/guide 微呼吸（alpha 0.82–1.0）。
          anim.phase = 0.27;
        } else {
          anim.phase = (anim.phase + anim.params.phaseRate * dt) % 1;
        }
        anim.angle += anim.params.spinRate * dt;
        if (anim.params.spinRate === 0) {
          // 无自转时明暗界线回正
          const twoPi = Math.PI * 2;
          const normalized = ((anim.angle % twoPi) + twoPi) % twoPi;
          const delta = normalized > Math.PI ? normalized - twoPi : normalized;
          anim.angle -= delta * Math.min(1, dt * 7);
        }
      }
      ctx.setTransform((size * dpr) / 64, 0, 0, (size * dpr) / 64, 0, 0);
      ctx.clearRect(0, 0, 64, 64);
      const sinceState = isStatic ? endMs + 1000 : now - anim.stateStart;
      if (terminal) {
        const fade = isStatic ? 0 : Math.max(0, 1 - sinceState / FADE_MS);
        if (fade > 0)
          drawMoon(ctx, anim.phase, anim.angle, anim.params.guide, fade, ink);
        const writeT = isStatic
          ? 1
          : Math.min(1, Math.max(0, (sinceState - WRITE_DELAY_MS) / WRITE_MS));
        if (writeT > 0) {
          ctx.save();
          if (state === "error" && !isStatic && writeT >= 1) {
            const t = (sinceState - WRITE_DELAY_MS - WRITE_MS) / 1000;
            if (t > 0 && t < 1) {
              // 抖动按尺寸反比放大：64 单位坐标系缩到 size px 后，
              // 峰值位移约 1.5px（18px 下旧 1.6 单位只有约 0.36px 看不见）。
              const amplitude = Math.max(1.6, 96 / size);
              ctx.translate(
                amplitude * Math.sin(2 * Math.PI * 7 * t) * Math.exp(-7 * t),
                0
              );
            }
          }
          if (state === "done") {
            strokeProgress(ctx, [[17, 33], [27, 43], [47, 22]], writeT, ink);
          } else {
            strokeProgress(ctx, [[21, 21], [43, 43]], Math.min(1, writeT * 2), ink);
            if (writeT > 0.5)
              strokeProgress(ctx, [[43, 21], [21, 43]], (writeT - 0.5) * 2, ink);
          }
          ctx.restore();
        }
        if (isStatic || sinceState >= endMs) {
          // 有限动画终帧已画：标记消费并退出共享调度，不持续绘制。
          finishedRef.current = state;
          return false;
        }
        return true;
      }
      // Waiting 微呼吸：相位不动，亮度与 guide 在 0.82–1.0 间缓慢起伏。
      const breath =
        state === "waiting" && !isStatic
          ? 0.91 + 0.09 * Math.sin((now / 1000) * 1.7)
          : 1;
      drawMoon(
        ctx,
        isStatic ? (state === "waiting" ? 0.27 : 0.35) : anim.phase,
        isStatic ? 0 : anim.angle,
        anim.params.guide * breath,
        breath,
        ink
      );
      return !isStatic;
    };

    let unsubscribe: (() => void) | null = null;
    const stop = () => {
      unsubscribe?.();
      unsubscribe = null;
    };
    const tick = (now: number) => {
      if (!visible) return;
      if (!draw(now)) stop();
    };
    const start = () => {
      if (!unsubscribe && !isStatic) {
        unsubscribe = subscribe(tick);
      }
    };

    if (isStatic) {
      // settled / reduced / 已消费终态：静态画一次，不挂 rAF、不设
      // interval。主题/尺寸/DPR 变化时由下方观察者各重画一次。
      draw(now0);
    } else {
      start();
    }

    const observer =
      typeof IntersectionObserver === "function"
        ? new IntersectionObserver(
            (entries) => {
              const nextVisible = entries[0]?.isIntersecting ?? true;
              if (nextVisible === visible) return;
              visible = nextVisible;
              if (!visible) {
                // 离屏退出调度；回屏按真实经过时间决定续播或终帧。
                stop();
                return;
              }
              anim.last = performance.now();
              if (isStatic) {
                ink = getComputedStyle(canvas).color;
                draw(performance.now());
              } else if (
                terminal &&
                performance.now() - anim.stateStart >= endMs
              ) {
                // 离屏期间有限动画已结束：只补终帧，不补播积压。
                draw(performance.now());
              } else {
                start();
              }
            },
            { rootMargin: "64px" }
          )
        : null;
    observer?.observe(canvas);

    const themeObserver =
      typeof MutationObserver === "function"
        ? new MutationObserver(() => {
            const nextInk = getComputedStyle(canvas).color;
            if (nextInk === ink) return;
            ink = nextInk;
            // 动画中下一帧自然用新墨色；静态/已退出调度时重画一次。
            if (visible && !unsubscribe) draw(performance.now());
          })
        : null;
    themeObserver?.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ["class", "style", "data-theme", "data-openui-theme"],
    });

    const dprQuery =
      typeof window.matchMedia === "function"
        ? window.matchMedia(`(resolution: ${dpr}dppx)`)
        : null;
    const onDprChange = () => {
      resize();
      if (visible && !unsubscribe) draw(performance.now());
    };
    dprQuery?.addEventListener?.("change", onDprChange);

    return () => {
      stop();
      observer?.disconnect();
      themeObserver?.disconnect();
      dprQuery?.removeEventListener?.("change", onDprChange);
    };
  }, [reduced, settled, size, state]);

  return (
    <span
      className={cn("inline-flex flex-none items-center justify-center", className)}
      style={{ width: size, height: size }}
      role="status"
      aria-label={label}
      data-moon-state={state}
    >
      <canvas
        ref={canvasRef}
        style={{ width: size, height: size }}
        aria-hidden="true"
      />
    </span>
  );
}
