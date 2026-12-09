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
  attempt: number;
  dryRun: boolean;
};

const RUN_SQL = "run_sql";

type StageDefinition = {
  key: string;
  label: string;
  tool: string;
  dryRun?: boolean;
};

const STAGE_DEFINITIONS: StageDefinition[] = [
  { key: "list_data_sources", label: "选择数据源", tool: "list_data_sources" },
  { key: "recall_schema", label: "召回数据", tool: "recall_schema" },
  { key: "get_model_schema", label: "查看表结构", tool: "get_model_schema" },
  { key: "validate_sql", label: "校验 SQL", tool: RUN_SQL, dryRun: true },
  { key: "execute_sql", label: "执行查询", tool: RUN_SQL, dryRun: false },
];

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

const NUMERIC_TYPE = /int|decimal|double|float|number|numeric|real|money/i;
const TIME_TYPE = /date|time/i;

type TaskLike = Partial<CHAT.Task> | Partial<MESSAGE.Task> | Record<string, unknown>;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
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

function readTaskRecord(task: TaskLike | undefined): Record<string, unknown> {
  return isRecord(task) ? (task as Record<string, unknown>) : {};
}

function resolveToolName(task?: TaskLike): string {
  const record = readTaskRecord(task);
  const toolResult = resolveTaskToolResult(task as CHAT.Task);
  const resultMap = resolveTaskResultMap(task as CHAT.Task) as Record<string, unknown>;
  return (
    toolResult?.toolName ||
    pickFirstText(resultMap.toolName, record.toolName)
  );
}

function resolveTaskPayload(task?: TaskLike): Record<string, unknown> {
  const toolResult = resolveTaskToolResult(task as CHAT.Task);
  return parseToolResult(toolResult?.toolResult) || {};
}

function resolveTaskStatus(task?: TaskLike): string {
  const record = readTaskRecord(task);
  const resultMap = resolveTaskResultMap(task as CHAT.Task) as Record<string, unknown>;
  return String(resultMap.status || record.status || "").toLowerCase();
}

function isDryRunTask(task?: TaskLike): boolean {
  return resolveTaskPayload(task).dryRun === true;
}

function matchesStage(task: TaskLike | undefined, stage: StageDefinition) {
  if (resolveToolName(task) !== stage.tool) {
    return false;
  }
  if (stage.tool !== RUN_SQL) {
    return true;
  }
  return isDryRunTask(task) === (stage.dryRun === true);
}

function taskIdentity(task: TaskLike): string {
  const record = readTaskRecord(task);
  const toolResult = resolveTaskToolResult(task as CHAT.Task);
  return pickFirstText(
    toolResult?.toolCallId,
    record.toolCallId,
    record.messageId,
    record.taskId,
    record.id
  );
}

function buildPhases(params: {
  task: TaskLike;
  peers: TaskLike[];
  status: string;
  failed: boolean;
  settled: boolean;
}): DataQueryPhaseView[] {
  const { task, peers, status, failed, settled } = params;
  const currentKey = taskIdentity(task);
  const ordered =
    currentKey && peers.some((peer) => taskIdentity(peer) === currentKey)
      ? peers.slice(0, peers.findIndex((peer) => taskIdentity(peer) === currentKey) + 1)
      : peers;

  return STAGE_DEFINITIONS.flatMap((stage) => {
    const matched = ordered.filter((peer) => matchesStage(peer, stage));
    const current = matchesStage(task, stage);
    if (!matched.length && !current) {
      return [];
    }
    let phaseStatus: DataQueryPhaseStatus = "done";
    if (current && failed) {
      phaseStatus = "failed";
    } else if (current && !settled) {
      phaseStatus = "running";
    } else if (current && TERMINAL_STATUSES.has(status) && !failed) {
      phaseStatus = "done";
    }
    return [{ key: stage.key, label: stage.label, status: phaseStatus }];
  });
}

function deriveColumns(payload: Record<string, unknown>) {
  const source = Array.isArray(payload.columns)
    ? payload.columns
    : Array.isArray(payload.columnList)
      ? payload.columnList
      : [];
  return source.filter(isRecord).map((column) => {
    const name = pickFirstText(column.name, column.guid, column.col);
    const type = pickFirstText(column.type, column.dataType).toUpperCase();
    return {
      name,
      guid: name,
      col: name,
      dataType: TIME_TYPE.test(type) ? "DATE" : type,
      type,
    };
  }).filter((column) => Boolean(column.name));
}

function deriveRows(payload: Record<string, unknown>) {
  if (Array.isArray(payload.rows)) {
    return payload.rows.filter(isRecord);
  }
  return Array.isArray(payload.dataList) ? payload.dataList.filter(isRecord) : [];
}

function inferAxes(columns: Array<{ guid: string; type: string }>) {
  const measures = columns
    .filter((column) => NUMERIC_TYPE.test(column.type))
    .map((column) => column.guid);
  const dims = columns
    .filter((column) => !NUMERIC_TYPE.test(column.type))
    .map((column) => column.guid);
  return {
    dimCols: dims.length === 1 ? dims : [],
    measureCols: measures,
  };
}

function resolveAttempt(task: TaskLike, peers: TaskLike[]) {
  const executable = peers.filter(
    (peer) => resolveToolName(peer) === RUN_SQL && !isDryRunTask(peer)
  );
  const key = taskIdentity(task);
  const index = key
    ? executable.findIndex((peer) => taskIdentity(peer) === key)
    : -1;
  return index >= 0 ? index + 1 : executable.length + 1;
}

/**
 * 把单次 `run_sql` 工具结果合成面板视图。
 *
 * 阶段条来自同一轮的工具调用记录：目录、召回、表结构、校验、执行各占一格，
 * 只展示发生过的阶段；当前任务决定 running / done / failed。
 */
export function resolveDataQueryViewModel(
  task?: TaskLike,
  peerTasks?: TaskLike[]
): DataQueryViewModel {
  const peers = (peerTasks || []).filter(Boolean);
  const empty: DataQueryViewModel = {
    phases: [],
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
    attempt: 1,
    dryRun: false,
  };
  if (!task) {
    return empty;
  }

  const payload = resolveTaskPayload(task);
  const status = resolveTaskStatus(task);
  const resultMap = resolveTaskResultMap(task as CHAT.Task) as Record<string, unknown>;
  const record = readTaskRecord(task);
  const settled = Boolean(
    record.finish ||
      record.isFinal ||
      resultMap.isFinal ||
      TERMINAL_STATUSES.has(status) ||
      typeof payload.status === "string"
  );
  const failed = Boolean(
    payload.ok === false ||
      payload.status === "failed" ||
      payload.status === "error" ||
      status === "failed" ||
      status === "error" ||
      status === "cancelled" ||
      status === "stopped"
  );
  const error = pickFirstText(
    resultMap.errorMsg,
    payload.errorMsg,
    payload.message,
    payload.error
  ) || (failed ? "取数失败" : "");
  const dryRun = isDryRunTask(task);
  const sql = pickFirstText(payload.sql);
  const columns = deriveColumns(payload);
  const dataList = deriveRows(payload);
  const rows = readNumber(payload.rowCount) || dataList.length;
  const previewRows = dataList.length;
  const path = pickFirstText(payload.csvPath, payload.path);
  const truncated = Boolean(payload.truncated);
  const previewTruncated = Boolean(payload.previewTruncated) || rows > previewRows;
  const hasResult = dataList.length > 0 || columns.length > 0;
  const loading = !settled && !error && !hasResult;
  const axes = inferAxes(columns);

  return {
    phases: buildPhases({ task, peers, status, failed, settled }),
    sql,
    chartConfig: {
      columnList: columns as unknown as DataChatSourceConfig["columnList"],
      dataList: dataList as unknown as DataChatSourceConfig["dataList"],
      dimCols: axes.dimCols,
      measureCols: axes.measureCols,
      filters: [],
    },
    path,
    rows,
    previewRows,
    truncated,
    previewTruncated,
    error,
    loading,
    hasResult,
    attempt: resolveAttempt(task, peers),
    dryRun,
  };
}
