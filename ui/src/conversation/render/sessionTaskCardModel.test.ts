import { describe, expect, it } from "vitest";

import type { ConversationRow, SystemNoticePayload } from "../protocol/rows";
import { toSessionTaskCardModel } from "./sessionTaskCardModel";

function row(
  payload: SystemNoticePayload
): Extract<ConversationRow, { kind: "systemNotice" }> {
  return {
    protocolVersion: "1.0",
    rowId: "item:todo-1",
    entityId: "item:todo-1",
    sessionId: "session-1",
    runId: "run-1",
    turnId: "turn-1",
    kind: "systemNotice",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-11T00:00:00Z",
    updatedAt: "2026-12-11T00:00:00Z",
    payload,
  };
}

describe("sessionTaskCardModel", () => {
  it("从 stage 读取当前 Todo 快照", () => {
    const model = toSessionTaskCardModel(
      row({
        messageType: "session_tasks",
        stage: {
          tasks: [
            { id: "t1", subject: "写报告", status: "completed" },
            { id: "t2", subject: "自测", status: "pending" },
          ],
          total: 2,
          completed: 1,
          inProgress: 0,
        },
      })
    );

    expect(model?.current).toMatchObject({
      total: 2,
      completed: 1,
      inProgress: 0,
    });
    expect(model?.current.tasks).toHaveLength(2);
    expect(model?.previous).toBeNull();
  });

  it("没有 stage 快照时返回 null", () => {
    expect(
      toSessionTaskCardModel(row({ messageType: "session_tasks" }))
    ).toBeNull();
  });
});
