import { describe, expect, it } from "vitest";

import {
  mergeSubAgentProjection,
  type SubAgentRosterItem,
} from "./subAgentRoster";

const hostSessionId = "session-1";

function item(id: string, childSessionId: string): SubAgentRosterItem {
  return {
    id,
    name: `Agent ${childSessionId}`,
    kind: "subagent",
    state: "done",
    timing: "",
    childSessionId,
    toolCallId: id,
    hostSessionId,
  };
}

describe("mergeSubAgentProjection", () => {
  it("会话投影说有几个就显示几个，不受历史行是否加载完整影响", () => {
    const merged = mergeSubAgentProjection(
      [item("tool-1", "child-1"), item("tool-2", "child-2")],
      {
        childSessionIds: ["child-1", "child-2", "child-3", "child-4", "child-5"],
        running: [
          {
            childSessionId: "child-5",
            subagentType: "general-purpose",
            title: "Child 5",
            status: "running",
          },
        ],
        endedTotal: 4,
      },
      hostSessionId
    );

    expect(merged).toHaveLength(5);
    expect(merged[0].childSessionId).toBe("child-5");
    expect(merged[0].state).toBe("run");
  });

  it("投影为空时保留名册兜底，旧服务端不会因此把入口藏掉", () => {
    const roster = [item("tool-1", "child-1")];

    expect(mergeSubAgentProjection(roster, null, hostSessionId)).toBe(roster);
    expect(
      mergeSubAgentProjection(
        roster,
        { childSessionIds: [], running: [], endedTotal: 0 },
        hostSessionId
      )
    ).toBe(roster);
  });

  it("投影有身份但名册缺父卡时仍生成可下钻条目", () => {
    const merged = mergeSubAgentProjection(
      [],
      {
        childSessionIds: ["child-9"],
        running: [],
        endedTotal: 1,
      },
      hostSessionId
    );

    expect(merged).toHaveLength(1);
    expect(merged[0].childSessionId).toBe("child-9");
    expect(merged[0].hostSessionId).toBe(hostSessionId);
  });

  it("已有条目按投影运行态校正，已结束原因保留", () => {
    const failed = { ...item("tool-failed", "child-failed"), state: "fail" as const };
    const merged = mergeSubAgentProjection(
      [item("tool-1", "child-1"), failed],
      {
        childSessionIds: ["child-1", "child-failed"],
        running: [
          {
            childSessionId: "child-1",
            subagentType: "general-purpose",
            title: "Child 1",
            status: "running",
          },
        ],
        endedTotal: 0,
      },
      hostSessionId
    );

    expect(merged.find((entry) => entry.childSessionId === "child-1")?.state).toBe("run");
    expect(merged.find((entry) => entry.childSessionId === "child-failed")?.state).toBe("fail");

    const finished = mergeSubAgentProjection(
      [{ ...item("tool-2", "child-2"), state: "run" }],
      { childSessionIds: ["child-2"], running: [], endedTotal: 1 },
      hostSessionId
    );
    expect(finished[0].state).toBe("done");
  });
});


