import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { AgentSessionTree } from "./SubAgentDirectoryPanel";
import {
  collectSubAgentRoster,
  selectEndedSubAgents,
  selectRunningSubAgents,
  type SubAgentRosterItem,
} from "@/utils/chat/subAgentRoster";
import type { ConversationSessionItem } from "@/services/agentConversation";
import { rosterItemToAgentCardModel } from "@/components/ChatView/rosterAgentModel";

function sessionRow(
  sessionId: string,
  title: string,
  status: string,
  parentSessionId?: string,
  subAgentType?: string
): ConversationSessionItem {
  return {
    sessionId,
    title,
    status,
    parentSessionId,
    rootSessionId: parentSessionId ? "root" : sessionId,
    sessionKind: parentSessionId ? "subagent" : "conversation",
    subAgentType,
    latestQueryText: "",
    runCount: 0,
    finishedRunCount: 0,
    failedRunCount: 0,
    startedAt: "2026-11-22T10:00:00",
    lastActiveAt: "2026-11-22T10:30:00",
  };
}

function rosterItem(
  overrides: Partial<SubAgentRosterItem> & { id: string }
): SubAgentRosterItem {
  return {
    name: "子智能体",
    kind: "subagent",
    state: "run",
    timing: "",
    toolCallId: overrides.id,
    hostSessionId: "session-1",
    ...overrides,
  } as SubAgentRosterItem;
}

describe("AgentSessionTree", () => {
  it("空会话树显示空态", () => {
    const html = renderToStaticMarkup(
      createElement(AgentSessionTree, { rows: [] })
    );
    expect(html).toContain("暂无会话");
  });

  it("按会话树渲染，只让当前子树保持正常亮度", () => {
    const rows = [
      sessionRow("root", "根会话", "SUCCESS"),
      sessionRow("a", "分支 A", "SUCCESS", "root", "analyst"),
      sessionRow("a1", "A 的子任务", "RUNNING", "a", "writer"),
      sessionRow("b", "分支 B", "FAILED", "root", "critic"),
    ];
    const html = renderToStaticMarkup(
      createElement(AgentSessionTree, {
        rows,
        currentSessionId: "a",
      })
    );

    expect(html).toContain("共 4 个会话 · 当前子树 2 个");
    expect(html).toContain("根会话");
    expect(html).toContain("分支 A");
    expect(html).toContain("A 的子任务");
    expect(html).toContain("分支 B");
    expect(html).toContain("当前");
    expect(html.match(/data-focused="true"/g)).toHaveLength(2);
    expect(html.match(/data-focused="false"/g)).toHaveLength(2);
    expect(html.match(/opacity-50 hover:opacity-100/g)).toHaveLength(2);
  });

  it("当前会话不在返回结果里时不做变暗", () => {
    const rows = [
      sessionRow("root", "根会话", "SUCCESS"),
      sessionRow("a", "分支 A", "SUCCESS", "root"),
    ];
    const html = renderToStaticMarkup(
      createElement(AgentSessionTree, {
        rows,
        currentSessionId: "missing",
      })
    );

    expect(html.match(/data-focused="true"/g)).toHaveLength(2);
    expect(html).not.toContain("opacity-50 hover:opacity-100");
  });
});

describe("sub-agent roster selectors", () => {
  it("运行中 / 已结束分组互斥，已结束按结束时间倒序", () => {
    const items = [
      rosterItem({ id: "a", state: "run", startedAtMs: 100 }),
      rosterItem({ id: "b", state: "done", endedAtMs: 1_000 }),
      rosterItem({ id: "c", state: "fail", endedAtMs: 2_000 }),
    ];
    expect(selectRunningSubAgents(items).map((i) => i.id)).toEqual(["a"]);
    expect(selectEndedSubAgents(items).map((i) => i.id)).toEqual(["c", "b"]);
  });

  it("没有 canonical 子 Agent 行时名册为空", () => {
    expect(collectSubAgentRoster([], "session-1")).toHaveLength(0);
    expect(collectSubAgentRoster(undefined, "session-1")).toHaveLength(0);
  });

  it("父卡缺失时用名册条目直接生成 Agent 卡（保住子会话订阅键）", () => {
    const model = rosterItemToAgentCardModel(
      rosterItem({
        id: "tc-bg",
        name: "后台探索",
        meta: "Explore",
        state: "done",
        runInBackground: true,
        childSessionId: "sub_agent-1",
        childRequestId: "child-req-1",
      })
    );
    expect(model.toolName).toBe("Agent");
    expect(model.presentation.view.childSessionId).toBe("sub_agent-1");
    expect(model.presentation.view.childRequestId).toBe("child-req-1");
    expect(model.presentation.view.runInBackground).toBe(true);
    expect(model.inputText).toContain("后台探索");
  });
});
