import type { CSSProperties } from "react";
import { cn } from "@/lib/utils";
import "./TriDotMark.css";

/**
 * 三圆点品牌标识：Cute 的运行阶段靠三颗圆点的队形表达，不靠转圈。
 *
 * 队形与真实运行阶段一一对应（阶段推导见 TurnWorkStatus.resolveTurnPhase，
 * 只吃真实事件行，不假轮换、不编进度）：
 * - connecting    连接聚合：三点向中心收拢（建连/重连/尚无事件）
 * - thinking      思考呼吸：三角簇错峰呼吸
 * - planning      规划成列：横排成列、依次点亮（todo/计划工具运行中）
 * - executing     执行路径：横排沿路径依次推进（工具运行/生成回复）
 * - collaborating 协作分散：三点散开各自微动（子 Agent 运行中）
 * - waiting       等待橙停：橙色横排静止（等用户确认/输入）
 * - done          完成聚合勾：三点收拢后落成对勾（run 成功终态）
 * - idle          空闲品牌态：三角簇静置微呼吸（欢迎页等无运行状态处）
 *
 * MoonSpinner 月相是王指定的个人印记，与本标识并存、互不替代。
 * prefers-reduced-motion 时全部静态，只保留队形与颜色区分阶段。
 */
export type TriDotPhase =
  | "connecting"
  | "thinking"
  | "planning"
  | "executing"
  | "collaborating"
  | "waiting"
  | "done"
  | "idle";

type TriDotMarkProps = {
  phase?: TriDotPhase;
  /** 边长 px，圆点直径按比例缩放。 */
  size?: number;
  className?: string;
  /** 无障碍标签；缺省为纯装饰（阶段文案由相邻文字承担）。 */
  label?: string;
};

type TriDotStyle = CSSProperties & { "--tri-dot-size": string };

export function TriDotMark({
  phase = "idle",
  size = 24,
  className,
  label,
}: TriDotMarkProps) {
  return (
    <span
      className={cn("ui-tri-dot", `ui-tri-dot--${phase}`, className)}
      style={{ "--tri-dot-size": `${size}px` } as TriDotStyle}
      data-phase={phase}
      {...(label
        ? { role: "img", "aria-label": label }
        : { "aria-hidden": true })}
    >
      {[1, 2, 3].map((index) => (
        <span key={index} className={`ui-tri-dot__slot ui-tri-dot__slot--${index}`}>
          <span className={`ui-tri-dot__dot ui-tri-dot__dot--${index}`} />
        </span>
      ))}
      {/* 完成态对勾：三点收拢淡出后描边画出，reduced-motion 时直接呈现。 */}
      <svg
        className="ui-tri-dot__check"
        viewBox="0 0 24 24"
        fill="none"
        aria-hidden="true"
      >
        <path
          d="M5 12.5 L10 17.5 L19 7"
          stroke="currentColor"
          strokeWidth="3"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>
    </span>
  );
}
