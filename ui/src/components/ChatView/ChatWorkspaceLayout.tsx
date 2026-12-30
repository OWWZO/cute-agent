import {
  useEffect,
  useRef,
  useSyncExternalStore,
  type ComponentProps,
  type KeyboardEvent,
  type PointerEvent,
  type ReactNode,
  type RefObject,
} from "react";
import {
  Group,
  Panel,
  Separator,
  type GroupImperativeHandle,
} from "react-resizable-panels";

import { cn } from "@/lib/utils";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import {
  CHAT_PANEL_DEFAULT_SIZE,
  CHAT_PANEL_MIN_SIZE,
  MAX_LEFT_WIDTH,
  MIN_LEFT_WIDTH,
  WORKSPACE_PANEL_MIN_SIZE,
  panelPercent,
} from "./useWorkspacePanels";

const MOBILE_SHEET_QUERY = "(max-width: 1023px)";

function subscribeMobileSheet(onChange: () => void) {
  const query = window.matchMedia(MOBILE_SHEET_QUERY);
  query.addEventListener("change", onChange);
  return () => query.removeEventListener("change", onChange);
}

function isMobileSheetViewport() {
  return window.matchMedia(MOBILE_SHEET_QUERY).matches;
}

/** 上拖橡皮筋上限（px）：越拉阻力越大，位移渐近此值，不硬钳。 */
export const SHEET_RUBBER_BAND_LIMIT_PX = 48;
/** 松手速度只看最近这个窗口（ms），全程平均会把末尾甩动稀释掉。 */
export const SHEET_VELOCITY_WINDOW_MS = 100;

/** 拖拽位移：下拖 1:1 跟手，上拖橡皮筋（渐近上限）。 */
export function sheetDragDisplacement(dy: number): number {
  if (dy >= 0) return dy;
  const pull = -dy;
  return -SHEET_RUBBER_BAND_LIMIT_PX * (1 - 1 / (1 + pull / SHEET_RUBBER_BAND_LIMIT_PX));
}

/** 最近 100ms 窗口内的下甩速度（px/ms）；样本不足或时间为 0 返回 0。 */
export function sheetDragVelocity(
  samples: readonly { y: number; t: number }[]
): number {
  if (samples.length < 2) return 0;
  const last = samples[samples.length - 1];
  const windowStart = last.t - SHEET_VELOCITY_WINDOW_MS;
  const first = samples.find((sample) => sample.t >= windowStart) ?? last;
  const dt = last.t - first.t;
  return dt > 0 ? (last.y - first.y) / dt : 0;
}

/**
 * 当前呈现位移（px）：从计算 transform 的 ty 读回弹中途位置，
 * 回弹中再次按下以此为基准接管，不写 0 跳回原位（动效计划 6.4）。
 * 无变换或非 matrix 形式返回 0。
 */
export function sheetPresentedDisplacement(transform: string): number {
  const match = /^matrix(3d)?\(([^)]+)\)$/.exec(transform.trim());
  if (!match) return 0;
  const values = match[2].split(",").map((value) => Number(value.trim()));
  const ty = match[1] ? values[13] : values[5];
  return Number.isFinite(ty) ? ty : 0;
}

/** 回弹时长按距离缩放：贴近原位短促回、拉得远给足行程，封顶 panel 档。 */
export function sheetReboundDurationMs(displacement: number): number {
  return Math.round(
    Math.min(320, Math.max(140, 120 + Math.abs(displacement) * 1.2))
  );
}

const FOCUSABLE_SELECTOR =
  'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])';

type ChatWorkspaceLayoutProps = {
  chatColumn: ReactNode;
  workspaceContent: ReactNode;
  workspaceKeepAliveMounted: boolean;
  hasWorkspaceLayout: boolean;
  hasWorkspaceContent: boolean;
  readOnly: boolean;
  isFocusMode: boolean;
  isLeftCollapsed: boolean;
  workspaceRef: RefObject<HTMLDivElement | null>;
  groupRef: RefObject<GroupImperativeHandle | null>;
  onLayoutChange: ComponentProps<typeof Group>["onLayoutChange"];
  onLayoutChanged: ComponentProps<typeof Group>["onLayoutChanged"];
  onCloseMobileWorkspace: () => void;
};

export default function ChatWorkspaceLayout({
  chatColumn,
  workspaceContent,
  workspaceKeepAliveMounted,
  hasWorkspaceLayout,
  hasWorkspaceContent,
  readOnly,
  isFocusMode,
  isLeftCollapsed,
  workspaceRef,
  groupRef,
  onLayoutChange,
  onLayoutChanged,
  onCloseMobileWorkspace,
}: ChatWorkspaceLayoutProps) {
  // 移动端工作区是模态 bottom sheet（dialog 语义 + 焦点陷阱），桌面端只是
  // 普通分栏 —— 同一棵 DOM 按视口切换语义，不能把 aria-modal 写死。
  const isMobileSheet = useSyncExternalStore(
    subscribeMobileSheet,
    isMobileSheetViewport,
    () => false
  );
  const workspacePanelRef = useRef<HTMLDivElement | null>(null);
  const sheetWasOpenRef = useRef(false);
  const restoreFocusRef = useRef<HTMLElement | null>(null);
  // grabber 拖拽：位移只写 ref + 外层 Panel 的 CSS 变量（内层 sheet
  // 继承），不进 state —— pointermove 每帧 setState 会整棵对话树重渲染。
  // 外层 Panel 一旦 transform 会成为 fixed 内层的包含块、位置跳变，
  // 所以变量喂内层、transform 只在内层。
  const reduceMotion = usePrefersReducedMotion();
  const sheetDragRef = useRef<{
    pointerId: number;
    startY: number;
    /** 接管回弹时的当前位移，后续位移以它为基准叠加手指行程。 */
    baseDisplacement: number;
    moved: boolean;
    samples: { y: number; t: number }[];
  } | null>(null);
  const sheetReboundTimerRef = useRef<number | null>(null);
  const suppressGrabberClickRef = useRef(false);

  const writeSheetDrag = (displacement: number | null) => {
    const panel = workspacePanelRef.current;
    if (!panel) return;
    if (displacement === null) {
      panel.removeAttribute("data-sheet-dragging");
      panel.style.setProperty("--cute-sheet-drag-y", "0px");
    } else {
      panel.setAttribute("data-sheet-dragging", "true");
      panel.style.setProperty("--cute-sheet-drag-y", `${displacement}px`);
    }
  };

  // sheet 打开时把焦点移入面板、关闭时归还打开前的元素；只响应
  // 关→开 / 开→关的边沿，首帧就开着（恢复会话）不抢焦点。
  useEffect(() => {
    const sheetOpen = isMobileSheet && hasWorkspaceLayout;
    if (sheetOpen && !sheetWasOpenRef.current) {
      restoreFocusRef.current =
        document.activeElement instanceof HTMLElement
          ? document.activeElement
          : null;
      workspacePanelRef.current?.focus({ preventScroll: true });
    } else if (!sheetOpen && sheetWasOpenRef.current) {
      const restore = restoreFocusRef.current;
      restoreFocusRef.current = null;
      if (restore && document.contains(restore)) {
        restore.focus({ preventScroll: true });
      }
    }
    sheetWasOpenRef.current = sheetOpen;
  }, [isMobileSheet, hasWorkspaceLayout]);

  const handleSheetKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (!isMobileSheet || !hasWorkspaceLayout || event.defaultPrevented) {
      return;
    }
    if (event.key === "Escape") {
      event.preventDefault();
      onCloseMobileWorkspace();
      return;
    }
    if (event.key !== "Tab") {
      return;
    }
    // 焦点陷阱：Tab 只在 sheet 内部循环，scrim 后面的对话区不可达。
    const panel = workspacePanelRef.current;
    if (!panel) return;
    const focusable = Array.from(
      panel.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)
    ).filter((el) => el.offsetParent !== null || el === document.activeElement);
    if (focusable.length === 0) {
      event.preventDefault();
      panel.focus({ preventScroll: true });
      return;
    }
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && (document.activeElement === first || document.activeElement === panel)) {
      event.preventDefault();
      last.focus({ preventScroll: true });
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus({ preventScroll: true });
    }
  };

  const handleGrabberPointerDown = (event: PointerEvent<HTMLButtonElement>) => {
    // 第二根手指不接管：已有拖拽时忽略新 pointerdown。
    if (sheetDragRef.current) return;
    // 回弹中接管：先读当前呈现位移再清回弹，以它为基准续拖，
    // 不写 0 把面板瞬跳回原位。非回弹态（静止/打开中）基准为 0。
    let baseDisplacement = 0;
    if (sheetReboundTimerRef.current !== null) {
      window.clearTimeout(sheetReboundTimerRef.current);
      sheetReboundTimerRef.current = null;
      const panel = workspacePanelRef.current;
      if (panel) {
        baseDisplacement = Math.min(
          80,
          Math.max(
            -SHEET_RUBBER_BAND_LIMIT_PX,
            sheetPresentedDisplacement(
              window.getComputedStyle(panel).transform
            )
          )
        );
      }
    }
    workspacePanelRef.current?.style.removeProperty(
      "--cute-sheet-rebound-duration"
    );
    sheetDragRef.current = {
      pointerId: event.pointerId,
      startY: event.clientY,
      baseDisplacement,
      moved: false,
      samples: [{ y: event.clientY, t: performance.now() }],
    };
    event.currentTarget.setPointerCapture(event.pointerId);
    writeSheetDrag(baseDisplacement);
  };
  const handleGrabberPointerMove = (event: PointerEvent<HTMLButtonElement>) => {
    const drag = sheetDragRef.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    const now = performance.now();
    drag.samples.push({ y: event.clientY, t: now });
    // 只留速度窗口内的样本（留一个窗口外的锚点给 find 兜底即可）。
    while (
      drag.samples.length > 2 &&
      drag.samples[1].t < now - SHEET_VELOCITY_WINDOW_MS
    ) {
      drag.samples.shift();
    }
    const dy = event.clientY - drag.startY;
    if (Math.abs(dy) > 4) drag.moved = true;
    writeSheetDrag(sheetDragDisplacement(drag.baseDisplacement + dy));
  };
  const handleGrabberPointerUp = (
    event: PointerEvent<HTMLButtonElement>,
    cancelled = false
  ) => {
    const drag = sheetDragRef.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    sheetDragRef.current = null;
    // 关停判据看总位移（接管基准 + 手指行程），速度只看手指行程。
    const dy = drag.baseDisplacement + (event.clientY - drag.startY);
    const displacement = sheetDragDisplacement(dy);
    drag.samples.push({ y: event.clientY, t: performance.now() });
    const velocity = sheetDragVelocity(drag.samples);
    // 拖过 80px 或最近 100ms 快速下甩即关闭，否则按距离回弹；
    // pointercancel 不是用户甩关，只回弹。拖过的 click 必须吞掉，
    // 不然回弹后 click 又把 sheet 关掉。
    suppressGrabberClickRef.current = drag.moved;
    if (!cancelled && (dy > 80 || velocity > 0.5)) {
      writeSheetDrag(null);
      onCloseMobileWorkspace();
      return;
    }
    const panel = workspacePanelRef.current;
    if (panel && !reduceMotion && displacement !== 0) {
      // 回弹时长经变量喂内层 transition，播完摘掉恢复 panel 档，
      // 免得下次打开也借用这次的回弹时长。
      const reboundMs = sheetReboundDurationMs(displacement);
      panel.style.setProperty(
        "--cute-sheet-rebound-duration",
        `${reboundMs}ms`
      );
      sheetReboundTimerRef.current = window.setTimeout(() => {
        sheetReboundTimerRef.current = null;
        panel.style.removeProperty("--cute-sheet-rebound-duration");
      }, reboundMs + 50);
    }
    // reduced：拖拽中跟手（CSS 拖拽态覆盖 transform:none），
    // 松手摘拖拽态即瞬时归位，不播回弹。
    writeSheetDrag(null);
  };
  // 还没有任何需要保活的工作区时保留最初的轻量单栏结构。
  if (!workspaceKeepAliveMounted) {
    return (
      <div
        className="cute-chat-workspace-layout cute-single-chat-shell flex h-full w-full justify-center overflow-hidden bg-background px-4 pt-4 md:px-6"
        data-workspace-open="false"
        data-workspace-empty={hasWorkspaceContent ? "false" : "true"}
        data-chat-read-only={readOnly ? "true" : "false"}
      >
        {chatColumn}
      </div>
    );
  }

  return (
    <Group
      id="chat-workspace"
      orientation="horizontal"
      elementRef={workspaceRef}
      groupRef={groupRef}
      className={cn(
        "cute-chat-workspace-layout flex h-full w-full",
        !hasWorkspaceLayout && "cute-single-chat-shell",
        // 双栏：外壳铺一层浅底（与左侧会话栏同色），两个面板保持纯白圆角、**不描边**。
        // 分栏靠这层底色差表达，而不是靠 border —— 这样「面板边框」这条线就不存在了。
        hasWorkspaceLayout
          ? "gap-0 bg-chat-nav p-1"
          : "gap-0 bg-background"
      )}
      data-workspace-open={hasWorkspaceLayout ? "true" : "false"}
      data-workspace-empty={hasWorkspaceContent ? "false" : "true"}
      data-chat-read-only={readOnly ? "true" : "false"}
      onLayoutChange={onLayoutChange}
      onLayoutChanged={onLayoutChanged}
    >
      {/* Left Panel - Chat Area */}
      <Panel
        id="chat"
        style={{ overflow: "hidden" }}
        className={cn(
          "cute-chat-panel-left flex min-h-0 flex-col overflow-hidden bg-background",
          !hasWorkspaceLayout && "items-center",
          // 双栏时只保留圆角，不加描边 —— 与预览面板的分界由外壳底色差表达。
          hasWorkspaceLayout && "rounded-[var(--workspace-panel-radius)]",
          isLeftCollapsed && !isFocusMode && "w-14 min-w-14",
          (!isLeftCollapsed || isFocusMode) && "shrink-0"
        )}
        // ⚠️ 两个约束，缺一个都会把布局做坏：
        // 1. 必须走 `panelPercent`：库把裸数字当像素（v4 起），而这里的常量全是
        //    百分比语义。漏了 `%` 会把对话区压成 24~56px，工作区吃掉整屏。
        // 2. `defaultSize` 必须用常量：绑定拖拽中的宽度 state 会让库把布局重置
        //    回原值，分隔条拖不动。宽度回写统一走 `groupRef.setLayout()`。
        // 约束始终用常规区间：沉浸模式只走 setLayout(24%)，不再同步改 min/max。
        // 否则退出沉浸的那一帧，宽度恢复会先被旧的 maxSize(28%) 夹住，导致对话区变小。
        // 桌面双栏用像素下限防对话列被百分比压扁；移动 sheet / 左栏
        // 收起 / 单栏时仍走百分比，不跟 320px 打架。
        minSize={
          hasWorkspaceLayout && !isMobileSheet && !isLeftCollapsed
            ? CHAT_PANEL_MIN_SIZE
            : panelPercent(MIN_LEFT_WIDTH)
        }
        maxSize={panelPercent(hasWorkspaceLayout ? MAX_LEFT_WIDTH : 100)}
        defaultSize={CHAT_PANEL_DEFAULT_SIZE}
      >
        {chatColumn}
      </Panel>

      {!isFocusMode && !isLeftCollapsed ? (
        <Separator
          aria-label="调整对话区和工作区宽度"
          disabled={!hasWorkspaceLayout}
          className={cn(
            // ZCode WorkspaceShellLayout.tsx:1626 —— 分隔条本体是一条透明命中条，
            // 平时完全不可见（无底色、无描边、无手柄），只有 hover / 拖拽 / 焦点时才浮出指示线。
            // 宽度 `w-1`（4px）与 ZCode 的分隔条一致；容器 `gap-0`，所以两栏之间**就只有这 4px**，
            // 外壳浅底从这条缝里透出来当分界。
            // 关闭时不卸载：宽度随面板一起过渡到 0，避免 4px 瞬跳；
            // disabled 同时让它退出 Tab 顺序、不可拖。
            "cute-workspace-resizer group/handle relative z-10 flex h-full shrink-0 touch-none items-center justify-center bg-transparent outline-none transition-[width,opacity]",
            // 打开 320ms / 关闭 220ms，与面板进出时长一致。
            hasWorkspaceLayout
              ? "duration-[var(--duration-slow)]"
              : "duration-[var(--duration-panel-close)]",
            hasWorkspaceLayout
              ? "w-1 cursor-ew-resize opacity-100"
              : "pointer-events-none w-0 cursor-default opacity-0",
            "focus:outline-none focus-visible:ring-0",
            // 透明命中扩展：把 4px 视觉条的可拖拽区域撑到 20px，兼顾 ZCode 的极简外观与可用性。
            "before:absolute before:-inset-x-2 before:inset-y-0 before:content-['']",
            // 指示线：2px 圆角、三级前景半透明；上下按面板圆角内缩，默认完全透明。
            "after:pointer-events-none after:absolute after:left-1/2 after:-translate-x-1/2 after:w-0.5 after:rounded-full after:bg-foreground-subtlest/50 after:opacity-0 after:transition-opacity after:content-['']",
            "after:inset-y-[var(--workspace-panel-radius)]",
            // hover / 键盘焦点 / 拖拽中点亮（拖拽态由容器 data-workspace-resizing 驱动）
            "hover:after:opacity-100 focus-visible:after:opacity-100 [[data-workspace-resizing=true]_&]:after:opacity-100"
          )}
        />
      ) : null}

      {/* scrim 常驻挂载靠 opacity/visibility 淡入淡出；卸载式渲染播不了退出。 */}
      <button
        type="button"
        className="cute-workspace-scrim lg:hidden"
        data-open={hasWorkspaceLayout ? "true" : "false"}
        aria-label="关闭工作区"
        aria-hidden={hasWorkspaceLayout ? undefined : true}
        tabIndex={hasWorkspaceLayout ? undefined : -1}
        onClick={onCloseMobileWorkspace}
      />

      <Panel
        id="workspace"
        elementRef={workspacePanelRef}
        style={{ overflow: "hidden" }}
        className="cute-workspace-panel relative flex min-h-0 flex-1 flex-col overflow-hidden rounded-[var(--workspace-panel-radius)] bg-background"
        data-workspace-collapsed={hasWorkspaceLayout ? "false" : "true"}
        // 关闭态面板仍挂载保活：inert + aria-hidden 让它退出键盘与无障碍树，
        // 否则 Tab 会落进看不见的工作区。
        inert={hasWorkspaceLayout ? undefined : true}
        aria-hidden={hasWorkspaceLayout ? undefined : true}
        role={isMobileSheet && hasWorkspaceLayout ? "dialog" : undefined}
        aria-modal={isMobileSheet && hasWorkspaceLayout ? true : undefined}
        aria-label={isMobileSheet && hasWorkspaceLayout ? "工作区" : undefined}
        tabIndex={-1}
        onKeyDown={handleSheetKeyDown}
        collapsible
        collapsedSize={0}
        // 桌面双栏用像素下限防右面板被百分比/记忆宽度压扁（与对话列
        // 320px 下限对称）；移动 sheet / 关闭保活时仍走百分比，
        // 不跟 sheet 的全宽语义打架。
        minSize={
          hasWorkspaceLayout && !isMobileSheet
            ? WORKSPACE_PANEL_MIN_SIZE
            : panelPercent(24)
        }
      >
        {/* 移动 sheet 的 grabber：可拖关（下拖/下甩），点按也关闭；
            桌面端 CSS 隐藏。原 ::before 纯装饰已移除，避免双手柄。 */}
        <button
          type="button"
          className="cute-workspace-grabber"
          aria-label="拖拽关闭工作区"
          onPointerDown={handleGrabberPointerDown}
          onPointerMove={handleGrabberPointerMove}
          onPointerUp={handleGrabberPointerUp}
          onPointerCancel={(event) => handleGrabberPointerUp(event, true)}
          onClick={() => {
            if (suppressGrabberClickRef.current) {
              suppressGrabberClickRef.current = false;
              return;
            }
            onCloseMobileWorkspace();
          }}
        >
          <span aria-hidden="true" />
        </button>
        {/* 会话级 ActionView 常驻挂载；隐藏会话用 hidden 容器保留 DOM 与 iframe。 */}
        {workspaceContent}
      </Panel>
    </Group>
  );
}
