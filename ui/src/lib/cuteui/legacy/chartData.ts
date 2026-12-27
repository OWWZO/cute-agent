import { z } from "zod/v4";

type Row = Record<string, unknown>;

export type ChartType =
  | "bar"
  | "line"
  | "area"
  | "horizontalBar"
  | "singleStackedBar"
  | "radial"
  | "pie"
  | "donut"
  | "scatter";

const chartTypes = [
  "bar",
  "line",
  "area",
  "horizontalBar",
  "singleStackedBar",
  "radial",
  "pie",
  "donut",
  "scatter",
] as const;

export const chartProps = z.object({
  type: z.enum(chartTypes),
  data: z.array(z.record(z.string(), z.union([z.string(), z.number(), z.null()]))),
  x: z.string().optional(),
  series: z.array(z.string()).optional(),
  z: z.string().optional(),
  format: z.enum(["number", "currency", "percent"]).optional(),
  currency: z.string().optional(),
  stacked: z.boolean().optional(),
  height: z.number().optional(),
});

export interface ChartSpec {
  type: ChartType;
  rows: Row[];
  x: string;
  series: string[];
  z?: string;
  stacked: boolean;
  height: number;
  /**
   * 官方图表没有数字格式化回调，只能把单位放到轴标题上：
   * `%`、货币符号或货币代码。
   */
  unit?: string;
  pieFormat: "percentage" | "number";
}

/**
 * 模型输出的数值经常带着"给人看"的形态："1,234"、"45%"、"12.4万"、全角数字、
 * 尾随单位（"12 元"）。直接 Number() 全是 NaN，`|| 0` 就把整列静默归零——
 * 这是图表数据全 0 的主要来源。这里做保守清洗：只剥装饰、换算万/亿，
 * 解析不出就回退旧行为（Number || 0），绝不猜数。
 */
function numericString(value: string): number | null {
  // 全角数字/标点归一（0xfee0 偏移），剥千分位逗号、空格、百分号。
  const cleaned = value
    .trim()
    .replace(/[０-９．，％]/g, (ch) => String.fromCharCode(ch.charCodeAt(0) - 0xfee0))
    .replace(/[,\s%]/g, "");
  const match = /^(-?\d+(?:\.\d+)?)(万|亿)?(元|美元)?$/.exec(cleaned);
  if (!match) return null;
  let n = parseFloat(match[1]);
  if (match[2] === "万") n *= 1e4;
  else if (match[2] === "亿") n *= 1e8;
  return n;
}

export function parseChartNumber(value: unknown): number {
  if (typeof value === "number") return Number.isFinite(value) ? value : 0;
  if (typeof value !== "string") return Number(value) || 0;
  const parsed = numericString(value);
  if (parsed !== null) return parsed;
  return Number(value.trim()) || 0;
}

/** 能否当作数值列：只认数字和可清洗的数值字符串，纯文本列不算。 */
export function isNumericLike(value: unknown): boolean {
  if (typeof value === "number") return Number.isFinite(value);
  if (typeof value !== "string") return false;
  return numericString(value) !== null;
}

const label = (row: Row, x: string) => String(row[x] ?? "");

function currencySymbol(currency: string | undefined): string {
  const code = typeof currency === "string" && /^[A-Za-z]{3}$/.test(currency) ? currency.toUpperCase() : "USD";
  try {
    const part = new Intl.NumberFormat("en-US", { style: "currency", currency: code })
      .formatToParts(0)
      .find((item) => item.type === "currency");
    return part?.value ?? code;
  } catch {
    return code;
  }
}

function axisUnit(kind: string | undefined, currency: string | undefined): string | undefined {
  if (kind === "percent") return "%";
  if (kind === "currency") return currencySymbol(currency);
  return undefined;
}

export function toSpec(props: z.infer<typeof chartProps>): ChartSpec | null {
  const rows = ((Array.isArray(props.data) ? props.data : []) as unknown[]).filter(
    (r): r is Row => !!r && typeof r === "object" && !Array.isArray(r),
  );
  const first = rows[0];
  if (!first) return null;
  const type = chartTypes.includes(props.type)
    ? props.type
    : "bar";
  const x =
    (props.x && props.x in first ? props.x : null) ??
    Object.keys(first).find((k) =>
      type === "scatter" ? isNumericLike(first[k]) : typeof first[k] === "string",
    ) ??
    Object.keys(first)[0];
  // 模型写的 series 名经常与 data key 差一个字符（全角括号、单位、翻译不一致），
  // 幻影 key 在 row[s] 里全变 undefined → 整列归零。这里只保留真实存在的 key，
  // 全部落空就回退到默认的"所有数值 key"——宁可自动改用对的列，也不画全 0 的图。
  const explicitSeries = (props.series ?? []).filter((s) => typeof s === "string" && s in first);
  const autoSeries = Object.keys(first).filter(
    (k) => k !== x && !(props.type === "scatter" && k === props.z) && isNumericLike(first[k]),
  );
  const series = (explicitSeries.length ? explicitSeries : autoSeries).slice(0, 8);
  return {
    type,
    rows,
    x,
    series,
    z: props.type === "scatter" && props.z && props.z in first ? props.z : undefined,
    stacked: !!props.stacked,
    height: Math.min(480, Math.max(140, props.height ?? 240)),
    unit: axisUnit(props.format, props.currency),
    pieFormat: props.format === "percent" ? "percentage" : "number",
  };
}

/**
 * 数据已经不合法时给出可见错误，避免坐标轴正常、数据却静默清空。
 * 正常链路会先由中文语法纠偏修好；这里只负责最后一层兜底。
 */
export function chartRenderIssue(spec: ChartSpec | null): string | null {
  if (!spec) {
    return "图表没有可显示的数据";
  }
  if (spec.rows.some((row) => Object.prototype.hasOwnProperty.call(row, "?"))) {
    return "图表数据字段无法识别，请检查中文键名是否已加引号";
  }
  if (spec.series.length === 0) {
    return "图表没有可用的数值列";
  }
  // singleStackedBar 两种写法都收：一个数值列时每行是一段；
  // 多个数值列时每行是一条按列堆叠的横条（模型最自然的写法，
  // 如 series=['通过数','失败数']），不再整图报错成空框。
  if (["pie", "donut", "radial"].includes(spec.type) && spec.series.length > 1) {
    return "饼图和径向图只接收一个数值列";
  }
  return null;
}

/** 分类轴专用 key：避免模型把某个系列命名成 category 时互相覆盖。 */
export const CATEGORY_KEY = "__category";

export type CategoryRow = Record<string, string | number | null>;

export function toCategoryRows(spec: ChartSpec): CategoryRow[] {
  return spec.rows.map((row) => {
    const out: CategoryRow = { [CATEGORY_KEY]: label(row, spec.x) };
    for (const series of spec.series) {
      out[series] = row[series] === null ? null : parseChartNumber(row[series]);
    }
    return out;
  });
}

export interface PieRow {
  [key: string]: string | number;
  category: string;
  value: number;
}

export function toPieRows(spec: ChartSpec): PieRow[] {
  const key = spec.series[0];
  return spec.rows.map((row) => ({
    category: label(row, spec.x),
    value: Math.max(0, key ? parseChartNumber(row[key]) : 0),
  }));
}

export interface ScatterDatasetRow {
  name: string;
  data: Array<{ x: number; y: number; z?: number }>;
}

export function toScatterDatasets(spec: ChartSpec): ScatterDatasetRow[] {
  return spec.series.map((series) => ({
    name: series,
    data: spec.rows
      .filter((row) => row[spec.x] !== null && row[series] !== null)
      .map((row) => ({
        x: parseChartNumber(row[spec.x]),
        y: parseChartNumber(row[series]),
        ...(spec.z && row[spec.z] !== null
          ? { z: parseChartNumber(row[spec.z]) }
          : {}),
      })),
  }));
}
