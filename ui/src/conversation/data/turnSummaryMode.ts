/**
 * 两阶段懒加载开关：首屏只取轮头 + 提问 + 终答，展开某轮时再取完整轨迹。
 *
 * <p>默认开启；`VITE_TURN_SUMMARY_FIRST=0` 可退回整轮全量。</p>
 */
export function isTurnSummaryFirst(): boolean {
  const raw = import.meta.env?.VITE_TURN_SUMMARY_FIRST;
  if (raw === "0") {
    return false;
  }
  if (raw === "1") {
    return true;
  }
  return import.meta.env?.MODE !== "test";
}
