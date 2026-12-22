import { describe, expect, it } from "vitest";

import type { ConversationRow } from "../protocol/rows";
import { foldConsecutiveFailures } from "./failedToolFold";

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
});
