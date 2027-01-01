import { useEffect, useMemo, useRef, useState } from "react";
import { cn } from "@/lib/utils";
import { EmptyState } from "@/components/ui/empty-state";
import type { DataChatRow, DataChatTableColumn } from "./chartConfig";

const ROW_HEIGHT_PX = 28;
const VISIBLE_OVERSCAN = 10;
const DEFAULT_VIEWPORT_PX = 420;
/** 小表直接全量渲染，避免为几行数据引入窗口计算。 */
const WINDOW_THRESHOLD = 80;

export function resolveVisibleRowRange(
  total: number,
  scrollTop: number,
  viewportHeight: number
): { start: number; end: number } {
  if (total <= WINDOW_THRESHOLD) {
    return {
      start: 0,
      end: total,
    };
  }
  const start = Math.min(
    Math.max(0, Math.floor(scrollTop / ROW_HEIGHT_PX) - VISIBLE_OVERSCAN),
    Math.max(0, total - 1)
  );
  const end = Math.max(
    start,
    Math.min(
      total,
      Math.ceil((scrollTop + viewportHeight) / ROW_HEIGHT_PX) + VISIBLE_OVERSCAN
    )
  );
  return {
    start,
    end,
  };
}

interface SimpleTableProps {
  data: {
    columnList?: DataChatTableColumn[];
    dataList?: DataChatRow[];
  };
}

const toColumnLetter = (index: number): string => {
  // 使用 26 进制把列索引转换成类似 Excel 的 A、Z、AA 标识。
  let n = index + 1;
  let label = "";
  while (n > 0) {
    const rem = (n - 1) % 26;
    label = String.fromCharCode(65 + rem) + label;
    n = Math.floor((n - 1) / 26);
  }
  return label;
};

const isNumericLike = (value: unknown) => {
  if (typeof value === "number") return Number.isFinite(value);
  if (typeof value !== "string") return false;
  const t = value.trim();
  if (!t) return false;
  return /^-?\d+(\.\d+)?%?$/.test(t);
};

const SimpleTable: CuteType.FC<SimpleTableProps> = ({ data }) => {
  const { columnList = [], dataList = [] } = data || {};
  const [selected, setSelected] = useState<{ row: number; col: number } | null>(
    null
  );
  const [scrollTop, setScrollTop] = useState(0);
  const [viewportHeight, setViewportHeight] = useState(DEFAULT_VIEWPORT_PX);
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const scrollFrameRef = useRef<number | null>(null);

  useEffect(
    () => () => {
      if (scrollFrameRef.current !== null) {
        cancelAnimationFrame(scrollFrameRef.current);
      }
    },
    []
  );

  const handleScroll = () => {
    const element = scrollRef.current;
    if (!element || scrollFrameRef.current !== null) {
      return;
    }
    scrollFrameRef.current = requestAnimationFrame(() => {
      scrollFrameRef.current = null;
      setScrollTop(element.scrollTop);
      if (element.clientHeight > 0 && element.clientHeight !== viewportHeight) {
        setViewportHeight(element.clientHeight);
      }
    });
  };

  const columns = useMemo(
    // 为缺少 key 的列补稳定标识，并保留用户可见列字母。
    () =>
      columnList.map((col, index) => ({
        ...col,
        key: col.key || col.dataIndex || String(index),
        letter: toColumnLetter(index),
      })),
    [columnList]
  );

  const visibleRange = resolveVisibleRowRange(
    dataList.length,
    scrollTop,
    viewportHeight
  );
  const visibleRows = dataList.slice(visibleRange.start, visibleRange.end);
  const topSpacerHeight = visibleRange.start * ROW_HEIGHT_PX;
  const bottomSpacerHeight =
    (dataList.length - visibleRange.end) * ROW_HEIGHT_PX;

  if (!columns.length) {
    return (
      <EmptyState
        variant="compact"
        title="暂无表格数据"
        className="h-[200px] w-full"
      />
    );
  }

  const selectedValue =
    selected && dataList[selected.row]
      ? String(dataList[selected.row][columns[selected.col]?.dataIndex] ?? "")
      : "";
  const selectedRef = selected
    ? `${columns[selected.col]?.letter || ""}${selected.row + 1}`
    : "";

  return (
    <div className="flex w-full flex-col overflow-hidden rounded-lg border border-line bg-surface-raised text-ui-caption">
      <div className="flex shrink-0 items-center gap-2 border-b border-line bg-surface-sunken px-2 py-1.5">
        <div className="flex h-7 w-[64px] shrink-0 items-center justify-center rounded border border-line-strong bg-surface-raised font-mono text-ui-sm text-text">
          {selectedRef || "—"}
        </div>
        <div className="flex h-7 min-w-0 flex-1 items-center overflow-hidden rounded border border-line-strong bg-surface-raised px-2 text-ui-sm text-text">
          <span className="truncate">
            {selectedValue || `${dataList.length} 行 · ${columns.length} 列`}
          </span>
        </div>
      </div>

      <div
        ref={scrollRef}
        className="max-h-[420px] overflow-auto"
        onScroll={handleScroll}
      >
        <table className="w-full border-separate border-spacing-0">
          <thead>
            <tr>
              <th className="sticky left-0 top-0 z-30 h-7 w-10 min-w-10 border-b border-r border-line bg-surface-sunken" />
              {columns.map((col, colIndex) => (
                <th
                  key={col.key}
                  className={cn(
                    "sticky top-0 z-20 h-7 min-w-[96px] border-b border-r border-line bg-surface-sunken px-2 text-left text-ui-sm font-semibold text-text",
                    selected?.col === colIndex && "bg-success-soft text-success-text"
                  )}
                  title={col.title}
                >
                  <span className="mr-1 font-mono text-ui-sm font-normal text-text-muted">
                    {col.letter}
                  </span>
                  {col.title}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {topSpacerHeight > 0 ? (
              <tr aria-hidden="true">
                <td colSpan={columns.length + 1} style={{ height: topSpacerHeight }} />
              </tr>
            ) : null}
            {visibleRows.map((row, visibleIndex) => {
              const rowIndex = visibleRange.start + visibleIndex;
              return (
                <tr
                  key={rowIndex}
                  className={rowIndex % 2 === 0 ? "bg-surface-raised" : "bg-surface"}
                >
                  <th
                    className={cn(
                      "sticky left-0 z-10 h-7 w-10 min-w-10 border-b border-r border-line bg-surface-sunken text-center text-ui-sm font-normal text-text-muted",
                      selected?.row === rowIndex && "bg-success-soft text-success-text"
                    )}
                  >
                    {rowIndex + 1}
                  </th>
                  {columns.map((col, colIndex) => {
                    const raw = row?.[col.dataIndex];
                    const value = raw == null ? "" : String(raw);
                    // 数值单元格右对齐，选中单元格同时展示坐标和完整值。
                    const numeric = isNumericLike(raw);
                    const isSelected =
                      selected?.row === rowIndex && selected?.col === colIndex;
                    return (
                      <td
                        key={`${rowIndex}-${col.key}`}
                        onClick={() => setSelected({ row: rowIndex, col: colIndex })}
                        className={cn(
                          "h-7 max-w-[240px] min-w-[96px] cursor-default truncate border-b border-r border-[var(--apple-separator)] px-2 text-ui-sm leading-[26px] text-[var(--apple-label)]",
                          numeric && "text-right tabular-nums",
                          isSelected &&
                            "relative z-[1] bg-[var(--apple-success-soft)] outline outline-2 outline-[var(--apple-success)] -outline-offset-1"
                        )}
                        title={value || undefined}
                      >
                        {value}
                      </td>
                    );
                  })}
                </tr>
              );
            })}
            {bottomSpacerHeight > 0 ? (
              <tr aria-hidden="true">
                <td
                  colSpan={columns.length + 1}
                  style={{ height: bottomSpacerHeight }}
                />
              </tr>
            ) : null}
            {!dataList.length ? (
              <tr>
                <td
                  colSpan={columns.length + 1}
                  className="px-3 py-8 text-center text-ui-sm text-text-muted"
                >
                  暂无数据行
                </td>
              </tr>
            ) : null}
          </tbody>
        </table>
      </div>
    </div>
  );
};

export default SimpleTable;
