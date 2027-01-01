import { useEffect, useMemo, useState } from "react";
import { useReducedMotion, type Transition } from "motion/react";

/**
 * 动效时长的唯一真相源（2026-12-22 口径收敛定版，DESIGN.md §8/§18）。
 *
 * 数值只在这里定义：JS 直接引用 DURATION / 预设；CSS 侧 global.css 的
 * --duration-* 是逐值镜像（CSS 无法 import TS），由
 * lib/motionContract.test.ts 逐项对账，改一处不改另一处测试即红。
 * 组件里禁止散写 duration 数值与 Tailwind duration-<数字> 档位。
 */
export const EASE_OUT = [0.25, 1, 0.5, 1] as const;
/** 侧栏折叠/Glide 滑块曲线（参考 SidebarNav 手感）。 */
export const EASE_SIDEBAR = [0.16, 1, 0.3, 1] as const;
/** 侧栏菜单 pop-in 曲线。 */
export const EASE_POP = [0.23, 1, 0.32, 1] as const;

export const DURATION = {
  press: 0.1,
  feedback: 0.16,
  tooltip: 0.16,
  dropdown: 0.22,
  layerExit: 0.15,
  panel: 0.32,
  /** 面板关闭比打开短一档：进 320ms / 关 220ms，进出不对称但方向对称。 */
  panelClose: 0.22,
  modal: 0.38,
  message: 0.26,
  fast: 0.14,
  base: 0.2,
  slow: 0.32,
  quick: 0.18,
  intro: 0.5,
  reduced: 0.12,
  /** P2：主题切换整屏颜色交叉过渡（临时 data-theme-switching 类驱动）。 */
  theme: 0.25,
  /** P2：关键数字滚动（上下文大面板 Token/复盘指标）统一一档；角标不翻滚。 */
  digit: 0.3,
  /** P2：图片 blur-up 渐显（blur 20→0 + scale 1.02→1），登记特例档。 */
  imageReveal: 0.6,
  /** 品牌/特殊状态：ContextMeter 分段占比 morph（数据形变，批次 E 入册）。 */
  morph: 0.82,
  /** 侧栏折叠宽度过渡（参考 SidebarNav 280ms）。 */
  sidebar: 0.28,
} as const;

/**
 * 生图点阵参数（DESIGN.md §22.6 / tip 024 收敛版）：固定一对
 * fBm breath + Halftone grow，参数只登记在这里，组件不散写。
 * 揭示时长沿用 imageReveal 档（工作台下调口径，上限 1400ms）；
 * 等待层淡入归 modal 档。非 DURATION 常量不进 CSS 镜像，
 * 因此不触发 motionContract 对账。
 */
export const IMAGE_GENERATION = {
  /** 点阵间距 px。 */
  dotSpacingPx: 20,
  /** 点半径下限 px，上限为间距的 15%。 */
  dotMinRadiusPx: 0.55,
  dotMaxRadiusRatio: 0.15,
  /** 点不透明度 0.1 → 1。 */
  dotMinAlpha: 0.1,
  /** 状态行高 px，只对应真实状态。 */
  statusLineHeightPx: 20,
  /** 300ms 内就绪跳过点阵直接揭示。 */
  antiFlashMs: 300,
  revealMs: DURATION.imageReveal * 1000,
  waitingFadeInMs: DURATION.modal * 1000,
} as const;

/** 多图揭示错峰：间隔递增（90 / 150 / 210…），不等距。 */
export function imageRevealStaggerMs(index: number): number {
  if (index <= 0) return 0;
  return 90 * index + 30 * index * (index - 1);
}

/** EASE_OUT 的 CSS 字符串镜像（WAAPI/内联 transition 用，禁止组件散写曲线）。 */
export const EASE_OUT_CSS = "cubic-bezier(0.25, 1, 0.5, 1)";

/** spinner 旋转 / 光标 blink 的 1s 通行节奏（CSS 镜像 --loop-spin）。 */
export const SPIN_LOOP_MS = 1000;

/**
 * 纯透明度/旋转类过渡的完整 transition 预设。
 *
 * 这类变化没有位移，弹簧回弹无从体现，所以用缓动而不是 spring；
 * 但时长与曲线仍必须从这里取，不允许组件里散写 `duration: 0.18`。
 */
export const DURATION_QUICK: Transition = {
  duration: DURATION.quick,
  ease: EASE_OUT,
};

export const DURATION_MODAL: Transition = {
  duration: DURATION.modal,
  ease: EASE_OUT,
};

/** 消息/卡片进场（淡入 + 小位移）的完整 transition 预设。 */
export const DURATION_MESSAGE: Transition = {
  duration: DURATION.message,
  ease: EASE_OUT,
};

/** 面板级进场（行程大、时长长一档）的完整 transition 预设。 */
export const DURATION_PANEL: Transition = {
  duration: DURATION.panel,
  ease: EASE_OUT,
};

/**
 * 循环节拍（动效批6）：全站装饰性无限循环时长对齐 1.4s 的整数倍
 * （1.4 / 2.8），多行同屏时节拍同相、不互相打架。CSS 镜像
 * --loop-beat（global.css）。AnimatedOrb / MoonSpinner 是品牌
 * 动画，不在此列；spinner 旋转与光标 blink 保持 1s 通行节奏。
 */
export const LOOP_BEAT_SECONDS = 1.4;

/** 呼吸脉冲：流式进行中的无限循环节奏（2 拍，reduced 时由调用方关闭）。 */
export const PULSE_LOOP: Transition = {
  duration: LOOP_BEAT_SECONDS * 2,
  repeat: Number.POSITIVE_INFINITY,
  ease: "easeInOut",
};

/**
 * 弹簧预设 —— Apple-grade 动效的唯一来源。
 *
 * 物理感来自弹簧而不是 cubic-bezier：真正的位移/高亮/悬浮反馈必须用这三档，
 * 纯淡入淡色等不可中断的短过渡才继续用 `DURATION` + `EASE_OUT`。
 *
 * 参数取向（低阻尼 → 跟手、有轻微回弹；高阻尼 → 稳、不晃）：
 * - `SPRING_SOFT`   侧栏高亮、tab 切换等「跟随选择」的块位移，回弹最明显
 * - `SPRING_SNAPPY` 卡片浮起、hover/按压反馈，短促不拖沓
 * - `SPRING_GENTLE` 面板展开、欢迎页主视觉，行程大所以要更稳
 */
export const SPRING_SOFT: Transition = {
  type: "spring",
  stiffness: 320,
  damping: 30,
  mass: 0.9,
};

export const SPRING_SNAPPY: Transition = {
  type: "spring",
  stiffness: 480,
  damping: 32,
  mass: 0.6,
};

export const SPRING_GENTLE: Transition = {
  type: "spring",
  stiffness: 210,
  damping: 26,
  mass: 1,
};

/** reduced-motion 下的弹簧替身：保留状态变化，去掉位移感。 */
export const REDUCED_SPRING: Transition = {
  duration: DURATION.reduced,
  ease: EASE_OUT,
};

/**
 * 按 reduce 取弹簧；reduced 时退化为短淡入，不做位移。
 * 组件里一律通过这个工厂取 transition，不要直接引用 SPRING_*。
 */
export const useSpring = (
  spring: Transition = SPRING_SOFT
): Transition => {
  const reduce = !!useReducedMotion();
  return reduce ? REDUCED_SPRING : spring;
};

/**
 * 进场 transition 工厂：正常走给定预设（可带交错延迟），reduced 时
 * 退化为 DURATION.reduced 的纯淡入且延迟归零。根部 MotionConfig
 * reducedMotion="user" 已统一去掉 transform/layout 位移，这里再把
 * 保留下来的 opacity 时长收敛到 reduced 唯一 token。
 */
export const enterTransition = (
  reduce: boolean,
  preset: Transition = DURATION_MESSAGE,
  delay = 0
): Transition => (reduce ? REDUCED_SPRING : { ...preset, delay });

export const useEnterTransition = (
  preset: Transition = DURATION_MESSAGE,
  delay = 0
): Transition => enterTransition(!!useReducedMotion(), preset, delay);

/** Shared motion config for high-traffic surfaces. */
const MOTION_FADE = {
  initial: {
    opacity: 0,
    y: 8,
  },
  animate: {
    opacity: 1,
    y: 0,
  },
  exit: {
    opacity: 0,
    y: -6,
  },
} as const;

const REDUCED_MOTION_FADE = {
  initial: { opacity: 0 },
  animate: { opacity: 1 },
  exit: { opacity: 0 },
} as const;

/** 非 hook 版减弱动态读取：供被测试以普通函数调用的组件使用。 */
export function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-reduced-motion: reduce)").matches
  );
}

export function useMotionConfig() {
  const reduce = !!useReducedMotion();
  // 尊重系统减弱动态设置：缩短过渡并关闭无限循环，避免仅隐藏动画仍持续占用资源。
  // 按 reduce 缓存整个返回值，保证 initial/animate/exit 的引用跨渲染稳定。
  return useMemo(
    () => ({
      reduce,
      duration: reduce ? DURATION.reduced : DURATION.message,
      ease: EASE_OUT,
      fade: reduce ? REDUCED_MOTION_FADE : MOTION_FADE,
      /** When reduce is true, do not pass this as transition.repeat. */
      loop: reduce ? undefined : Number.POSITIVE_INFINITY,
    }),
    [reduce]
  );
}

/**
 * 深搜预览卡片的进场过渡预设。
 * 供 Timeline 中 DeepSearchPreviewItem 使用。
 */
export const DEEP_SEARCH_PREVIEW_ENTER: Transition = {
  duration: DURATION.base,
  ease: EASE_OUT,
};

/**
 * 排队摘要滚动切换的过渡预设。
 * 供 QueuedSummaryContent 使用。
 */
export const SUMMARY_ROLL_TRANSITION: Transition = {
  duration: DURATION.slow,
  ease: EASE_OUT,
};

/**
 * 指标数值翻转的过渡预设。
 * 供 FlipMetricValue 使用。
 */
export const FLIP_TRANSITION: Transition = {
  duration: DURATION.digit,
  ease: EASE_OUT,
};

/**
 * ContextMeter 大面板数字滚动（问题 4）：只留 transform/opacity 的
 * 平稳翻转——去过冲曲线、去逐位交错、去 blur；时长走 DURATION.digit
 * （300ms，与复盘指标统一），曲线收敛到语义 EASE_OUT。角标不翻滚
 * （tabular-nums 瞬换）；reduced 时组件直接渲染静态数字。
 */
export const DIGIT_ROLL_TRANSITION: Transition = {
  duration: DURATION.digit,
  ease: EASE_OUT,
};
export const DIGIT_EXIT_TRANSITION: Transition = {
  duration: DURATION.feedback,
  ease: EASE_OUT,
};

/** 列表进场交错延迟：步进与封顶都从这里取，组件不散写。 */
export const staggerDelay = (index: number, step = 0.04, cap = 0.24) =>
  Math.min(index * step, cap);

/**
 * 动效性能专项（P2）：后台停持续动画 + 急速事件合并。
 *
 * 审计结论（2026-12-23 静态计数）：transition-all 已清零、reduced
 * 由 MotionConfig + motion-utilities 双兜底；真缺口是页面切后台后
 * 装饰性无限动画（pulse/orb/工具字形/光标）与 JS 时钟还在空转，
 * 以及高频事件（滚动/拖拽/流式）逐个触发渲染。
 * - 页面可见性：installPageVisibilityGate 在 <html> 上打
 *   data-page-hidden，motion-utilities.css 据此暂停装饰动画；
 *   JS 侧用 usePageVisible 停自己的循环。
 * - 急速事件合并：createFrameCoalescer 把一帧内的多次 schedule
 *   合成一次回调（只保留最后一个值），滚动/拖拽/resize 共用。
 */
export function isPageVisible(): boolean {
  return typeof document === "undefined" || !document.hidden;
}

export function installPageVisibilityGate(): () => void {
  if (
    typeof document === "undefined" ||
    !document.documentElement ||
    typeof document.addEventListener !== "function"
  ) {
    return () => undefined;
  }
  const apply = () => {
    document.documentElement.dataset.pageHidden = document.hidden
      ? "true"
      : "false";
  };
  apply();
  document.addEventListener("visibilitychange", apply);
  return () => document.removeEventListener("visibilitychange", apply);
}

export function usePageVisible(): boolean {
  const [visible, setVisible] = useState(isPageVisible);
  useEffect(() => {
    const onChange = () => setVisible(isPageVisible());
    document.addEventListener("visibilitychange", onChange);
    return () => document.removeEventListener("visibilitychange", onChange);
  }, []);
  return visible;
}

/** 无限循环动画是否该跑：reduced 或后台都停（状态靠文案/图标表达）。 */
export function shouldRunLoop(reduce: boolean, visible: boolean): boolean {
  return !reduce && visible;
}

export type FrameCoalescer<T> = {
  schedule: (value: T) => void;
  cancel: () => void;
  /** 立即执行待合并的值（手势结束时收尾用），无待办则无-op。 */
  flush: () => void;
};

export function createFrameCoalescer<T>(
  callback: (value: T) => void,
  raf: (cb: () => void) => number = (cb) =>
    typeof requestAnimationFrame === "function"
      ? requestAnimationFrame(cb)
      : (setTimeout(cb, 16) as unknown as number),
  caf: (id: number) => void = (id) => {
    if (typeof cancelAnimationFrame === "function") {
      cancelAnimationFrame(id);
    }
    clearTimeout(id);
  }
): FrameCoalescer<T> {
  let frameId: number | null = null;
  let pending: { value: T } | null = null;
  const run = () => {
    frameId = null;
    if (!pending) return;
    const { value } = pending;
    pending = null;
    callback(value);
  };
  return {
    schedule(value) {
      pending = { value };
      if (frameId === null) {
        frameId = raf(run);
      }
    },
    cancel() {
      pending = null;
      if (frameId !== null) {
        caf(frameId);
        frameId = null;
      }
    },
    flush() {
      if (frameId !== null) {
        caf(frameId);
        frameId = null;
      }
      run();
    },
  };
}

/**
 * 展开/高度类过渡的弹簧近似曲线（CSS --ease-spring 的 JS 镜像）。
 * WAAPI（Collapsible 接管、思考展开全部、dock 高度）与 motion 预设
 * 共用这一份，组件里禁止再散写 cubic-bezier(0.32, 0.72, 0, 1)。
 */
export const EASE_SPRING = [0.32, 0.72, 0, 1] as const;
export const EASE_SPRING_CSS = "cubic-bezier(0.32, 0.72, 0, 1)";

/**
 * 展开速度连续：反向/打断时时长按剩余距离占全程的比例缩放，
 * 而不是每次都跑满一档——中途反向只走剩下的路，速度不跳变。
 * fullHeight<=0 或距离为 0 时返回 0（无动画）；最短保留 40ms，
 * 避免贴近终点反向时动画短到像瞬切。
 */
export function proportionalExpandDurationMs(input: {
  baseMs: number;
  fromHeight: number;
  targetHeight: number;
  fullHeight: number;
}): number {
  const { baseMs, fromHeight, targetHeight, fullHeight } = input;
  const distance = Math.abs(targetHeight - fromHeight);
  if (!(baseMs > 0) || !(fullHeight > 0) || distance <= 0.5) {
    return 0;
  }
  const ratio = Math.min(1, distance / fullHeight);
  return Math.max(40, Math.round(baseMs * ratio));
}
