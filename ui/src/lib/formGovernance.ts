/**
 * 表单治理小工具：dirty 判定与校验失败聚焦。
 * 管理表单（模型 / 子 Agent）共用，避免各页再写一套快照比对。
 */
import { prefersReducedMotion } from "./motion";

/** 与已保存快照比对判 dirty；字段顺序一致时 JSON 比对足够且可预测。 */
export function isFormDirty<T>(current: T, snapshot: T | null): boolean {
  if (snapshot == null) return false;
  return JSON.stringify(current) !== JSON.stringify(snapshot);
}

/**
 * 校验失败后聚焦第一个 aria-invalid 字段并滚入视口。
 * 等一帧让 InlineError 先渲染，字段位置稳定后再滚，避免跳动。
 */
// reduced-motion 时瞬时滚动：JS 主动 smooth 必须服从减弱动态。
export function focusFirstInvalidField(root?: ParentNode | null): boolean {
  const scope: ParentNode = root ?? document;
  const field = scope.querySelector<HTMLElement>('[aria-invalid="true"]');
  if (!field) return false;
  requestAnimationFrame(() => {
    field.scrollIntoView({
      block: "center",
      behavior: prefersReducedMotion() ? "auto" : "smooth",
    });
    field.focus({ preventScroll: true });
  });
  return true;
}
