import { describe, expect, it } from "vitest";
import { resolveDataQueryViewModel } from "./dataQueryModel";

function toolTask(params: {
  id: string;
  toolName: string;
  messageType?: "tool_call" | "tool_result";
  status?: string;
  payload?: Record<string, unknown>;
}) {
  return {
    messageId: params.id,
    messageType: params.messageType || "tool_result",
    finish: params.messageType === "tool_result",
    isFinal: params.messageType === "tool_result",
    resultMap: {
      messageType: params.messageType || "tool_result",
      toolName: params.toolName,
      status: params.status || "success",
    },
    ...(params.payload
      ? {
          toolResult: {
            toolName: params.toolName,
            toolResult: JSON.stringify(params.payload),
          },
        }
      : {}),
  } as unknown as CHAT.Task;
}

function runSqlTask(params: {
  id: string;
  status?: string;
  payload?: Record<string, unknown>;
}) {
  return toolTask({
    id: params.id,
    toolName: "run_sql",
    status: params.status,
    payload: params.payload,
  });
}

describe("resolveDataQueryViewModel", () => {
  it("运行中只显示正在执行的阶段", () => {
    const view = resolveDataQueryViewModel(
      toolTask({
        id: "sql-1",
        toolName: "run_sql",
        messageType: "tool_call",
        status: "running",
      })
    );

    expect(view.phases).toEqual([
      { key: "execute_sql", label: "执行查询", status: "running" },
    ]);
    expect(view.loading).toBe(true);
  });

  it("成功结果提供表格、行数、CSV 路径与图表轴", () => {
    const view = resolveDataQueryViewModel(
      runSqlTask({
        id: "sql-1",
        payload: {
          tool: "run_sql",
          ok: true,
          status: "ok",
          sql: "SELECT city, SUM(amount) FROM sales GROUP BY city",
          csvPath: "data/out.csv",
          rowCount: 120,
          truncated: true,
          columns: [
            { name: "city", type: "varchar" },
            { name: "amount", type: "decimal" },
          ],
          rows: [
            { city: "北京", amount: 12 },
            { city: "上海", amount: 8 },
          ],
        },
      })
    );

    expect(view.path).toBe("data/out.csv");
    expect(view.rows).toBe(120);
    expect(view.previewRows).toBe(2);
    expect(view.truncated).toBe(true);
    expect(view.previewTruncated).toBe(true);
    expect(view.chartConfig.dataList).toHaveLength(2);
    expect(view.chartConfig.columnList?.[0]).toMatchObject({
      guid: "city",
      name: "city",
    });
    expect(view.chartConfig.dimCols).toEqual(["city"]);
    expect(view.chartConfig.measureCols).toEqual(["amount"]);
    expect(view.phases.every((phase) => phase.status === "done")).toBe(true);
    expect(view.hasResult).toBe(true);
    expect(view.loading).toBe(false);
  });

  it("阶段条按同一轮工具调用推导，并标出尝试序号", () => {
    const peers = [
      toolTask({ id: "catalog", toolName: "list_data_sources" }),
      toolTask({ id: "recall", toolName: "recall_schema" }),
      toolTask({ id: "schema", toolName: "get_model_schema" }),
      toolTask({
        id: "dry",
        toolName: "run_sql",
        payload: { ok: true, status: "ok", dryRun: true, sql: "SELECT 1" },
      }),
      runSqlTask({
        id: "sql-1",
        payload: { ok: true, status: "ok", sql: "SELECT 1", rowCount: 0 },
      }),
    ];

    const view = resolveDataQueryViewModel(peers[4], peers);

    expect(view.phases.map((phase) => phase.key)).toEqual([
      "list_data_sources",
      "recall_schema",
      "get_model_schema",
      "validate_sql",
      "execute_sql",
    ]);
    expect(view.phases.every((phase) => phase.status === "done")).toBe(true);
    expect(view.attempt).toBe(1);
  });

  it("第二次执行按同一轮里的顺序记为尝试 2", () => {
    const peers = [
      runSqlTask({
        id: "sql-1",
        status: "failed",
        payload: { ok: false, status: "failed", message: "UNKNOWN_COLUMN" },
      }),
      runSqlTask({
        id: "sql-2",
        payload: { ok: true, status: "ok", sql: "SELECT 1", rowCount: 0 },
      }),
    ];

    const view = resolveDataQueryViewModel(peers[1], peers);

    expect(view.attempt).toBe(2);
  });

  it("dry-run 结果不算取数结果", () => {
    const view = resolveDataQueryViewModel(
      runSqlTask({
        id: "dry",
        payload: { ok: true, status: "ok", dryRun: true, sql: "SELECT 1" },
      })
    );

    expect(view.dryRun).toBe(true);
    expect(view.hasResult).toBe(false);
    expect(view.phases).toEqual([
      { key: "validate_sql", label: "校验 SQL", status: "done" },
    ]);
  });

  it("失败但没有错误正文时给出可读兜底，并标红当前阶段", () => {
    const view = resolveDataQueryViewModel(
      toolTask({
        id: "sql-1",
        toolName: "run_sql",
        status: "failed",
      })
    );

    expect(view.error).toBe("取数失败");
    expect(view.phases[0].status).toBe("failed");
    expect(view.hasResult).toBe(false);
  });

  it("错误正文优先读取 resultMap.errorMsg", () => {
    const view = resolveDataQueryViewModel({
      messageId: "sql-1",
      messageType: "tool_result",
      resultMap: {
        toolName: "run_sql",
        status: "failed",
        errorMsg: "查询执行失败：connection reset",
      },
    } as unknown as CHAT.Task);

    expect(view.error).toContain("connection reset");
    expect(view.hasResult).toBe(false);
  });
});
