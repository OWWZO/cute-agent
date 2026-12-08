import { describe, expect, it } from "vitest";
import {
  resolveDataQueryViewModel,
  type DataQueryViewModel,
} from "./dataQueryModel";

function task(overrides: Record<string, unknown> = {}) {
  return {
    messageType: "tool_call",
    finish: false,
    isFinal: false,
    resultMap: {
      toolName: "get_data",
      status: "running",
      dataQuery: {
        phase: "prepare",
        phaseLabel: "准备取数",
        think: "",
        sql: "",
      },
    },
    ...overrides,
  } as unknown as CHAT.Task;
}

describe("resolveDataQueryViewModel", () => {
  it("运行中按 dataQuery 推进阶段，不伪造后续完成态", () => {
    const view = resolveDataQueryViewModel(
      task({
        resultMap: {
          toolName: "get_data",
          status: "running",
          dataQuery: {
            phase: "generate_sql",
            think: "先确认渠道",
            sql: "",
          },
        },
      })
    );

    expect(view.think).toBe("先确认渠道");
    expect(view.phases.map((phase) => phase.status)).toEqual([
      "done",
      "running",
      "pending",
      "pending",
    ]);
    expect(view.loading).toBe(true);
  });

  it("最终 tool_result 提供图表预览和完整 CSV 元数据", () => {
    const view = resolveDataQueryViewModel(
      task({
        messageType: "tool_result",
        finish: true,
        isFinal: true,
        resultMap: {
          toolName: "get_data",
          status: "success",
          isFinal: true,
          dataQuery: {
            phase: "done",
            think: "生成完成",
            sql: "SELECT city, SUM(amount) FROM sales GROUP BY city",
          },
        },
        toolResult: {
          toolName: "get_data",
          toolResult: JSON.stringify({
            tool: "get_data",
            ok: true,
            path: "sales/out.csv",
            rows: 120,
            previewRows: 2,
            truncated: true,
            previewTruncated: true,
            sql: "SELECT city, SUM(amount) FROM sales GROUP BY city",
            dataList: [
              { city: "北京", amount: 12 },
              { city: "上海", amount: 8 },
            ],
            columnList: [
              { guid: "city", name: "城市", dataType: "string" },
              { guid: "amount", name: "销售额", dataType: "decimal" },
            ],
            dimCols: ["city"],
            measureCols: ["amount"],
            filters: [],
            phases: [
              { key: "prepare", label: "准备取数", status: "done" },
              { key: "generate_sql", label: "生成 SQL", status: "done" },
              { key: "execute_sql", label: "执行查询", status: "done" },
              { key: "write_csv", label: "写入 CSV", status: "done" },
            ],
          }),
        },
      })
    );

    expect(view.path).toBe("sales/out.csv");
    expect(view.rows).toBe(120);
    expect(view.previewRows).toBe(2);
    expect(view.truncated).toBe(true);
    expect(view.previewTruncated).toBe(true);
    expect(view.chartConfig.dataList).toHaveLength(2);
    expect(view.chartConfig.columnList?.[0]?.guid).toBe("city");
    expect(view.phases.every((phase) => phase.status === "done")).toBe(true);
    expect(view.hasResult).toBe(true);
  });

  it("done 阶段帧不会把已完成的时间线退回准备取数", () => {
    const view = resolveDataQueryViewModel(
      task({
        resultMap: {
          toolName: "get_data",
          status: "running",
          dataQuery: {
            phase: "done",
            think: "已写完 CSV",
            sql: "SELECT city, SUM(amount) FROM sales GROUP BY city",
          },
        },
      })
    );

    expect(view.phases.map((phase) => phase.status)).toEqual([
      "done",
      "done",
      "done",
      "done",
    ]);
  });

  it("运行中的 failed 阶段帧按 failedPhase 标出失败节点", () => {
    const view = resolveDataQueryViewModel(
      task({
        resultMap: {
          toolName: "get_data",
          status: "running",
          dataQuery: {
            phase: "failed",
            phaseLabel: "失败",
            failedPhase: "execute_sql",
            think: "已生成 SQL",
            sql: "SELECT * FROM sales",
          },
        },
      })
    );

    expect(view.phases.map((phase) => phase.status)).toEqual([
      "done",
      "done",
      "failed",
      "pending",
    ]);
  });

  it("终态结果即使没有 finish 标志也按完成态展示", () => {
    const view = resolveDataQueryViewModel(
      task({
        messageType: "tool_result",
        resultMap: {
          toolName: "get_data",
          status: "success",
        },
        toolResult: {
          toolName: "get_data",
          toolResult: JSON.stringify({
            ok: true,
            path: "sales/out.csv",
            rows: 2,
            sql: "SELECT city FROM sales",
            dataList: [{ city: "北京" }],
            columnList: [{ guid: "city", name: "城市", dataType: "string" }],
          }),
        },
      })
    );

    expect(view.phases.every((phase) => phase.status === "done")).toBe(true);
    expect(view.loading).toBe(false);
  });

  it("失败但没有错误正文时给出可读兜底，不显示已完成", () => {
    const view = resolveDataQueryViewModel(
      task({
        messageType: "tool_result",
        resultMap: {
          toolName: "get_data",
          status: "failed",
        },
      })
    );

    expect(view.error).toBe("取数失败");
    expect(view.phases[0].status).toBe("failed");
  });

  it("失败时把错误阶段标在时间线上，不显示成功图表", () => {
    const view: DataQueryViewModel = resolveDataQueryViewModel(
      task({
        messageType: "tool_result",
        resultMap: {
          toolName: "get_data",
          status: "failed",
          errorMsg: "查询执行失败：connection reset",
          dataQuery: {
            phase: "failed",
            failedPhase: "execute_sql",
            think: "已生成 SQL",
            sql: "SELECT * FROM sales",
          },
        },
      })
    );

    expect(view.error).toContain("connection reset");
    expect(view.phases.map((phase) => phase.status)).toEqual([
      "done",
      "done",
      "failed",
      "pending",
    ]);
    expect(view.hasResult).toBe(false);
  });
});
