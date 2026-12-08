import type { DataChatSourceConfig } from "@/components/DataChat/chartConfig";
import {
  pickFirstText,
  resolveTaskResultMap,
  resolveTaskToolResult,
} from "@/utils/chat/toolCalls";

export type DataQueryPhaseStatus = "pending" | "running" | "done" | "failed";

export type DataQueryPhaseView = {
  key: string;
  label: string;
  status: DataQueryPhaseStatus;
};

export type DataQueryViewModel = {
  phases: DataQueryPhaseView[];
  think: string;
  sql: string;
  chartConfig: DataChatSourceConfig;
  path: string;
  rows: number;
  previewRows: number;
  truncated: boolean;
  previewTruncated: boolean;
  error: string;
  loading: boolean;
  hasResult: boolean;
};

const PHASE_DEFINITIONS = [
  { key: "prepare", label: "准备取数" },
  { key: "generate_sql", label: "生成 SQL" },
  { key: "execute_sql", label: "执行查询" },
  { key: "write_csv", label: "写入 CSV" },
] as const;

const TERMINAL_STATUSES = new Set([
  "success",
  "completed",
  "done",
  "failed",
  "error",
  "cancelled",
  "canceled",
  "stopped",
]);

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function readObject(value: unknown): Record<string, unknown> | undefined {
  return isRecord(value) ? value : undefined;
}

function readNumber(value: unknown): number {
  return typeof value === "number" && Number.isFinite(value) ? value : 0;
}

function parseToolResult(value: unknown): Record<string, unknown> | undefined {
  if (isRecord(value)) {
    return value;
  }
  if (typeof value !== "string" || !value.trim()) {
    return undefined;
  }
  try {
    const parsed = JSON.parse(value);
    return isRecord(parsed) ? parsed : undefined;
  } catch {
    return undefined;
  }
}

function buildPhases(input: {
  phase?: string;
  failedPhase?: string;
  status: string;
  final: boolean;
}): DataQueryPhaseView[] {
  const { phase, failedPhase, status, final } = input;
  const failed =
    status === "failed" ||
    status === "error" ||
    status === "cancelled" ||
    status === "stopped" ||
    phase === "failed" ||
    Boolean(failedPhase);
  const activeKey = failed ? failedPhase || phase || "prepare" : phase || "prepare";
  const activeIndex = Math.max(
    0,
    PHASE_DEFINITIONS.findIndex((item) => item.key === activeKey)
  );
  const complete = (final || phase === "done") && !failed;

  return PHASE_DEFINITIONS.map((item, index) => {
    let phaseStatus: DataQueryPhaseStatus = "pending";
    if (failed && index === activeIndex) {
      phaseStatus = "failed";
    } else if (complete || index < activeIndex) {
      phaseStatus = "done";
    } else if (index === activeIndex) {
      phaseStatus = "running";
    }
    return { ...item, status: phaseStatus };
  });
}

function deriveColumns(
  payload: Record<string, unknown>
): Array<Record<string, unknown>> {
  const columns = Array.isArray(payload.columnList) ? payload.columnList : [];
  return columns.filter(isRecord);
}

/**
 * 把运行中的 dataQuery 和最终 tool_result 合成面板视图。
 *
 * 运行期只依赖 dataQuery.think/sql；最终结果以 tool_result 的结构化预览为准。
 * 两者都不存在时返回 loading 空态，不能白屏。
 */
export function resolveDataQueryViewModel(
  task?: Partial<CHAT.Task> | Partial<MESSAGE.Task> | Record<string, unknown>
): DataQueryViewModel {
  if (!task) {
    return {
      phases: buildPhases({ status: "", final: false }),
      think: "",
      sql: "",
      chartConfig: {},
      path: "",
      rows: 0,
      previewRows: 0,
      truncated: false,
      previewTruncated: false,
      error: "",
      loading: true,
      hasResult: false,
    };
  }

  const resultMap = resolveTaskResultMap(task as CHAT.Task) as Record<
    string,
    unknown
  >;
  const live = readObject(resultMap.dataQuery) || {};
  const toolResult = resolveTaskToolResult(task as CHAT.Task);
  const payload = parseToolResult(toolResult?.toolResult) || {};
  const status = String(
    resultMap.status || (task as { status?: unknown }).status || ""
  ).toLowerCase();
  const terminal = TERMINAL_STATUSES.has(status);
  const final = Boolean(
    (task as { finish?: boolean }).finish ||
      (task as { isFinal?: boolean }).isFinal ||
      resultMap.isFinal ||
      terminal
  );
  const phase = String(live.phase || "").toLowerCase();
  const failedPhase = String(live.failedPhase || "").toLowerCase();
  const failed =
    status === "failed" ||
    status === "error" ||
    status === "cancelled" ||
    status === "stopped" ||
    phase === "failed" ||
    Boolean(failedPhase);
  const error = pickFirstText(
    resultMap.errorMsg,
    payload.message,
    payload.errorMsg,
    payload.error
  ) || (failed ? "取数失败" : "");
  const dataList = Array.isArray(payload.dataList) ? payload.dataList : [];
  const columnList = deriveColumns(payload);
  const think = pickFirstText(live.think, payload.think);
  const sql = pickFirstText(payload.sql, live.sql);
  const path = pickFirstText(payload.path);
  const rows = readNumber(payload.rows);
  const previewRows = readNumber(payload.previewRows) || dataList.length;
  const truncated = Boolean(payload.truncated);
  const previewTruncated = Boolean(payload.previewTruncated);
  const hasResult = dataList.length > 0 || columnList.length > 0;
  const loading = !final && !error && !hasResult;

  return {
    phases: buildPhases({
      phase,
      failedPhase,
      status,
      final,
    }),
    think,
    sql,
    chartConfig: {
      columnList: columnList as unknown as DataChatSourceConfig["columnList"],
      dataList: dataList as unknown as DataChatSourceConfig["dataList"],
      filters: Array.isArray(payload.filters)
        ? (payload.filters as DataChatSourceConfig["filters"])
        : [],
      dimCols: Array.isArray(payload.dimCols)
        ? payload.dimCols.map(String)
        : [],
      measureCols: Array.isArray(payload.measureCols)
        ? payload.measureCols.map(String)
        : [],
    },
    path,
    rows,
    previewRows,
    truncated,
    previewTruncated,
    error,
    loading,
    hasResult,
  };
}
