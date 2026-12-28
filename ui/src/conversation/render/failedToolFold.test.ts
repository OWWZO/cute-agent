import { describe, expect, it } from "vitest";

import type { ConversationRow } from "../protocol/rows";
import {
  buildProcessSegments,
  foldConsecutiveFailures,
} from "./failedToolFold";

function toolRow(
  rowId: string,
  toolName: string,
  failed: boolean
): ConversationRow {
  return {
    rowId,
    kind: "toolCall",
    status: failed ? "FAILED" : "COMPLETED",
    payload: { toolName, status: failed ? "error" : "success" },
  } as ConversationRow;
}

describe("foldConsecutiveFailures", () => {
  it("同工具连续失败 ≥2 折成一行", () => {
    const folded = foldConsecutiveFailures([
      toolRow("1", "bash", true),
      toolRow("2", "bash", true),
      toolRow("3", "bash", true),
    ]);
    expect(folded).toHaveLength(1);
    expect(folded[0]).toMatchObject({ type: "failedFold", toolName: "bash" });
    if (folded[0].type === "failedFold") {
      expect(folded[0].rows).toHaveLength(3);
    }
  });

  it("单条失败、成功夹断、不同工具都不折", () => {
    expect(
      foldConsecutiveFailures([toolRow("1", "bash", true)])
    ).toHaveLength(1);
    const mixed = foldConsecutiveFailures([
      toolRow("1", "bash", true),
      toolRow("2", "bash", false),
      toolRow("3", "bash", true),
      toolRow("4", "read", true),
      toolRow("5", "read", true),
    ]);
    expect(mixed.map((item) => item.type)).toEqual([
      "row",
      "row",
      "row",
      "failedFold",
    ]);
  });

  it("失败→思考→同工具再失败的重试跨度收成一段", () => {
    const reasoning = (rowId: string) =>
      ({ rowId, kind: "reasoning", status: "COMPLETED", payload: {} }) as ConversationRow;
    const segments = buildProcessSegments([
      toolRow("1", "exec_command", true),
      reasoning("r1"),
      toolRow("2", "write_stdin", true),
      reasoning("r2"),
      toolRow("3", "exec_command", true),
      toolRow("4", "exec_command", false),
    ]);
    expect(segments.map((item) => item.type)).toEqual(["failedSpan", "rows"]);
    if (segments[0].type === "failedSpan") {
      expect(segments[0].count).toBe(3);
      expect(segments[0].rows).toHaveLength(5);
    }
  });

  it("纯连续失败、单条失败、成功夹断不走跨度折叠", () => {
    const reasoning = (rowId: string) =>
      ({ rowId, kind: "reasoning", status: "COMPLETED", payload: {} }) as ConversationRow;
    expect(
      buildProcessSegments([
        toolRow("1", "exec_command", true),
        toolRow("2", "exec_command", true),
      ]).map((item) => item.type)
    ).toEqual(["rows"]);
    expect(
      buildProcessSegments([
        toolRow("1", "exec_command", true),
        reasoning("r1"),
        toolRow("2", "exec_command", false),
        reasoning("r2"),
        toolRow("3", "exec_command", true),
      ]).map((item) => item.type)
    ).toEqual(["rows"]);
  });
});
