/**
 * 问数面板模型：只读 canonical `WorkspaceItem` 的入参/出参与 display。
 */

import type { DataChatSourceConfig } from "@/components/DataChat/chartConfig";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";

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

const NUMERIC_TYPE = /int|decimal|double|float|number|numeric|real|money/i;
const TIME_TYPE = /date|time/i;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function pickFirstText(...values: unknown[]): string {
  for (const value of values) {
    if (typeof value === "string" && value.trim()) {
      return value.trim();
    }
  }
  return "";
}

function readNumber(value: unknown): number {
  return typeof value === "number" && Number.isFinite(value) ? value : 0;
}

/** 入参 JSON 文本 → 对象；问数的 dryRun / sql 都在入参里。 */
function parseInput(text: string): Record<string, unknown> {
  const trimmed = text.trim();
  if (!trimmed.startsWith("{")) {
    return {};
  }
  try {
    const parsed = JSON.parse(trimmed);
    return isRecord(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

/** 出参 JSON 文本 → 对象；列/行/路径只从结果读。 */
function parseOutput(text: string): Record<string, unknown> {
  const trimmed = text.trim();
  if (!trimmed.startsWith("{")) {
    return {};
  }
  try {
    const parsed = JSON.parse(trimmed);
    return isRecord(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function isDryRun(item: WorkspaceItem): boolean {
  return parseInput(item.inputText).dryRun === true;
}

function matchesStage(item: WorkspaceItem, stage: StageDefinition): boolean {
  if (item.toolName.toLowerCase() !== stage.tool) {
    return false;
  }
  if (stage.tool !== RUN_SQL) {
    return true;
  }
  return isDryRun(item) === (stage.dryRun === true);
}

function buildPhases(params: {
  item: WorkspaceItem;
  peers: WorkspaceItem[];
}): DataQueryPhaseView[] {
  const { item, peers } = params;
  const index = peers.indexOf(item);
  // 没有传同轮 peers（或 peers 里没有当前项）时，至少要把当前项算进去，
  // 否则阶段条会整段消失。
  const ordered = index >= 0 ? peers.slice(0, index + 1) : [...peers, item];
  return STAGE_DEFINITIONS.flatMap((stage) => {
    if (!ordered.some((peer) => matchesStage(peer, stage))) {
      return [];
    }
    let status: DataQueryPhaseStatus = "done";
    if (matchesStage(item, stage)) {
      status =
        item.status === "error"
          ? "failed"
          : item.status === "running"
            ? "running"
            : "done";
    }
    return [{ key: stage.key, label: stage.label, status }];
  });
}

function deriveColumns(payload: Record<string, unknown>) {
  const source = Array.isArray(payload.columns)
    ? payload.columns
    : Array.isArray(payload.columnList)
      ? payload.columnList
      : [];
  return source
    .filter(isRecord)
    .map((column) => {
      const name = pickFirstText(column.name, column.guid, column.col);
      const type = pickFirstText(column.type, column.dataType).toUpperCase();
      return {
        name,
        guid: name,
        col: name,
        dataType: TIME_TYPE.test(type) ? "DATE" : type,
        type,
      };
    })
    .filter((column) => Boolean(column.name));
}

function deriveRows(payload: Record<string, unknown>) {
  if (Array.isArray(payload.rows)) {
    return payload.rows.filter(isRecord);
  }
  return Array.isArray(payload.dataList)
    ? payload.dataList.filter(isRecord)
    : [];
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

function resolveAttempt(item: WorkspaceItem, peers: WorkspaceItem[]) {
  const executable = peers.filter(
    (peer) => peer.toolName.toLowerCase() === RUN_SQL && !isDryRun(peer)
  );
  const index = executable.indexOf(item);
  return index >= 0 ? index + 1 : executable.length + 1;
}

export function resolveDataQueryViewModel(
  item?: WorkspaceItem,
  peerItems?: WorkspaceItem[]
): DataQueryViewModel {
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
  if (!item) {
    return empty;
  }

  const peers = (peerItems || []).filter(Boolean);
  const payload = parseOutput(item.outputText);
  const dryRun = isDryRun(item);
  const sql = pickFirstText(payload.sql);
  const columns = deriveColumns(payload);
  const dataList = deriveRows(payload);
  const rows = readNumber(payload.rowCount) || dataList.length;
  const previewRows = dataList.length;
  const path = pickFirstText(payload.csvPath, payload.path);
  const truncated = Boolean(payload.truncated);
  const previewTruncated =
    Boolean(payload.previewTruncated) || rows > previewRows;
  const hasResult = dataList.length > 0 || columns.length > 0;
  const failed = item.status === "error";
  const error = failed ? item.errorMessage || "取数失败" : "";
  const loading = item.status === "running" && !error && !hasResult;
  const axes = inferAxes(columns);

  return {
    phases: buildPhases({ item, peers }),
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
    attempt: resolveAttempt(item, peers),
    dryRun,
  };
}
