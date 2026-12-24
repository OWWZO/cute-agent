function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function normalizeLegacyChartProps(
  props: Record<string, unknown>,
): Record<string, unknown> {
  const series = props.series;
  if (!Array.isArray(series) || series.length === 0 || Array.isArray(series[0])) {
    return props;
  }
  return {
    ...props,
    series: series.map((item) =>
      isRecord(item) && item.type !== 'element'
        ? { type: 'element', props: item }
        : item,
    ),
  };
}
