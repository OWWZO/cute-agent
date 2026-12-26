const NUMERIC_PROPS: Record<string, readonly string[]> = {
  Circle: ['cx', 'cy', 'r', 'strokeWidth', 'opacity'],
  Ellipse: ['cx', 'cy', 'rx', 'ry', 'strokeWidth', 'opacity'],
  Rect: ['x', 'y', 'width', 'height', 'rx', 'strokeWidth', 'opacity'],
  Line: ['x1', 'y1', 'x2', 'y2', 'strokeWidth', 'opacity'],
  Path: ['strokeWidth', 'opacity'],
  Polyline: ['strokeWidth', 'opacity'],
  Polygon: ['strokeWidth', 'opacity'],
  SvgText: ['x', 'y', 'size'],
  G: ['opacity'],
};

/**
 * SVG 图元是数值属性，但模型常按 HTML 写法输出 `"50"`。
 * 只在数值字符串可被完整解析时归一化，保留 `"100%"` 等单位值给严格校验拒绝。
 */
export function normalizeLegacySvgProps(
  name: string,
  props: Record<string, unknown>,
): Record<string, unknown> {
  const keys = NUMERIC_PROPS[name];
  if (!keys) {
    return props;
  }
  let changed = false;
  const normalized = { ...props };
  for (const key of keys) {
    const value = normalized[key];
    if (typeof value !== 'string' || value.trim() === '') {
      continue;
    }
    const parsed = Number(value);
    if (Number.isFinite(parsed)) {
      normalized[key] = parsed;
      changed = true;
    }
  }
  return changed ? normalized : props;
}
