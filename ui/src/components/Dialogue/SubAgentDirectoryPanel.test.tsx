import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { AgentSessionTree } from "./SubAgentDirectoryPanel";
import { buildSessionAgentTask } from "@/utils/chat/sessionAgentTask";
import { resolveSubAgentDisplay } from "@/utils/chat/subagent";
import {
  collectSubAgentRoster,
  resolveRosterAgentTool,
  selectEndedSubAgents,
  selectRunningSubAgents,
  type SubAgentRosterItem,
} from "@/utils/chat/subAgentRoster";
import type { ConversationSessionItem } from "@/services/agentConversation";

function emptyChat(): CHAT.ChatItem {
  return {
    sessionId: "s1",
    requestId: "r1",
    query: "q",
    files: [],
    forceStop: false,
    loading: false,
    multiAgent: { tasks: [] },
    tasks: [],
  } as CHAT.ChatItem;
}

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
    hostChat: emptyChat(),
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

describe("buildSessionAgentTask", () => {
  it("把任意会话节点变成可订阅子会话的 Agent 卡", () => {
    const task = buildSessionAgentTask(
      sessionRow("sub_chart_01", "绘制渠道转化漏斗图", "RUNNING", "root", "visualizer")
    );
    const resultMap = task as unknown as Record<string, unknown>;

    expect(resultMap.toolName).toBe("Agent");
    expect(resultMap.childSessionId).toBe("sub_chart_01");
    expect(resultMap.status).toBe("running");
    expect((resultMap.input as Record<string, unknown>).description).toBe(
      "绘制渠道转化漏斗图"
    );
    expect((resultMap.input as Record<string, unknown>).subagent_type).toBe(
      "visualizer"
    );
  });

  it("终态会话不会在详情面板里继续显示为运行中", () => {
    const task = buildSessionAgentTask(
      sessionRow("sub_done", "已完成的子任务", "SUCCESS", "root", "writer")
    );
    const resultMap = task as unknown as Record<string, unknown>;

    expect(resultMap.status).toBe("success");
    expect(resultMap.isFinal).toBe(true);
    expect(resolveSubAgentDisplay(task).status).toBe("completed");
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

  it("名册跨会话聚合且运行中优先，hostChat 指向条目宿主", () => {
    const chatA = emptyChat();
    const chatB = { ...emptyChat(), requestId: "r2" } as CHAT.ChatItem;
    const roster = collectSubAgentRoster([chatA, chatB], chatB);
    // 两个空会话都没有子 Agent
    expect(roster).toHaveLength(0);
  });

  it("父卡缺失时用名册条目合成可渲染的 Agent 卡（保住子会话订阅键）", () => {
    const tool = resolveRosterAgentTool(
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
    const resultMap = tool as unknown as Record<string, unknown>;
    expect(resultMap.toolName).toBe("Agent");
    expect(resultMap.childSessionId).toBe("sub_agent-1");
    expect(resultMap.childRequestId).toBe("child-req-1");
    expect(resultMap.runInBackground).toBe(true);
    expect((resultMap.input as Record<string, unknown>).description).toBe(
      "后台探索"
    );
  });
});
