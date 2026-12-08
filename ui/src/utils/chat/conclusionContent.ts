/**
 * 结论是否真的有可展示内容。
 *
 * <p>`result` 帧即使 eligibility 通过，也可能只带一个空正文外壳。
 * 空对象不是“用户已经看到终答”，不能覆盖上一轮终答，也不能挡住账本摘要兜底。</p>
 */
export function hasConclusionContent(
  task?: CHAT.Task | null
): boolean {
  if (!task) {
    return false;
  }
  const raw = task as unknown as Record<string, unknown>;
  const text = (value: unknown): string =>
    typeof value === "string" ? value.trim() : "";
  const list = (value: unknown): unknown[] =>
    Array.isArray(value) ? value : [];

  if (
    text(raw.result)
    || text(raw.taskSummary)
    || text(raw.toolThought)
    || list(raw.artifactKeys).length
    || list(raw.fileList).length
    || list(raw.artifactRefs).length
  ) {
    return true;
  }

  const resultMap = raw.resultMap;
  if (resultMap && typeof resultMap === "object" && !Array.isArray(resultMap)) {
    const nested = resultMap as Record<string, unknown>;
    if (
      text(nested.result)
      || text(nested.taskSummary)
      || list(nested.artifactKeys).length
      || list(nested.fileList).length
      || list(nested.artifactRefs).length
    ) {
      return true;
    }
  }
  return false;
}

export default hasConclusionContent;
