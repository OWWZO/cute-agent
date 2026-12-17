/**
 * 两阶段懒加载开关：首屏只取轮头 + 提问 + 终答，展开某轮时再取完整轨迹。
 *
 * <p>默认开启；`VITE_TURN_SUMMARY_FIRST=0` 可退回整轮全量。测试与线上必须
 * 走同一默认值，不再按 `MODE` 分叉，否则测试覆盖不到真实首屏路径。</p>
 */
export function isTurnSummaryFirst(): boolean {
  const raw = import.meta.env?.VITE_TURN_SUMMARY_FIRST;
  return raw !== "0";
}
