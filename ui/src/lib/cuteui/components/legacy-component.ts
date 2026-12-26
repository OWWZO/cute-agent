const BADGE_COLORS = new Set([
  'neutral',
  'info',
  'success',
  'warning',
  'danger',
  'purple',
  'pink',
]);

const TAG_COLORS = new Set(['neutral', 'info', 'success', 'warning', 'danger']);

const BADGE_COLOR_ALIASES: Record<string, string> = {
  gray: 'neutral',
  grey: 'neutral',
  slate: 'neutral',
  secondary: 'neutral',
  default: 'neutral',
  blue: 'info',
  cyan: 'info',
  sky: 'info',
  teal: 'info',
  primary: 'info',
  green: 'success',
  emerald: 'success',
  lime: 'success',
  ok: 'success',
  yellow: 'warning',
  orange: 'warning',
  amber: 'warning',
  warn: 'warning',
  red: 'danger',
  rose: 'danger',
  error: 'danger',
  violet: 'purple',
  indigo: 'purple',
  magenta: 'pink',
};

/** 把常见颜色名收敛到 Badge 的枚举，未知值仍交给严格校验。 */
export function normalizeLegacyBadgeProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const color = props.color;
  if (typeof color !== 'string') return props;
  const normalized = color.trim().toLowerCase();
  if (BADGE_COLORS.has(normalized)) {
    return normalized === color ? props : { ...props, color: normalized };
  }
  const alias = BADGE_COLOR_ALIASES[normalized];
  return alias ? { ...props, color: alias } : props;
}

/** Tag 只有五个语义色；紫色/粉色等常见标签色收敛到 info。 */
export function normalizeLegacyTagProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const variant = props.variant;
  if (typeof variant !== 'string') return props;
  const normalized = variant.trim().toLowerCase();
  if (TAG_COLORS.has(normalized)) {
    return normalized === variant ? props : { ...props, variant: normalized };
  }
  if (BADGE_COLORS.has(normalized)) {
    return { ...props, variant: 'info' };
  }
  const alias = BADGE_COLOR_ALIASES[normalized];
  if (!alias) return props;
  return { ...props, variant: TAG_COLORS.has(alias) ? alias : 'info' };
}

/** EntityList 的 small 与 header/footer 互斥；有表头/表尾时按默认尺寸渲染。 */
export function normalizeLegacyEntityListProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const size =
    typeof props.size === 'string' ? props.size.trim().toLowerCase() : props.size;
  if (size !== 'small' && size !== 'default') {
    return props;
  }
  if (size === 'small' && (props.header !== undefined || props.footer !== undefined)) {
    return { ...props, size: 'default' };
  }
  return size === props.size ? props : { ...props, size };
}
