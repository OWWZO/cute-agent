/**
 * 界面时长文案的唯一入口（秒表刻度）。
 *
 * 工具卡、步骤、复盘指标统一用它；"已工作时长"那种中文刻度仍走
 * `lib/workDuration.ts` 的 `formatWorkDuration`，两者是有意区分的两种用途。
 */
export function formatDurationCompact(ms?: number | null): string {
  if (ms == null || !Number.isFinite(ms) || ms < 0) {
    return "";
  }
  if (ms < 1000) {
    return `${Math.round(ms)}ms`;
  }

  const seconds = ms / 1000;
  const totalSeconds = Math.round(seconds);
  if (totalSeconds < 60) {
    if (seconds < 10) {
      const rounded = Math.round(seconds * 10) / 10;
      if (rounded < 10) {
        return Number.isInteger(rounded) ? `${rounded}s` : `${rounded.toFixed(1)}s`;
      }
    }
    return `${totalSeconds}s`;
  }

  const minutes = Math.floor(totalSeconds / 60);
  const rest = totalSeconds % 60;
  return `${minutes}m ${rest}s`;
}
