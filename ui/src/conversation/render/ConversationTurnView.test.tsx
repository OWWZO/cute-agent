import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import type { ConversationRow } from "../protocol/rows";
import { buildTurnRenderUnits } from "./buildTurnRenderUnits";
import {
  ConversationTurnView,
  hasHiddenTrajectory,
} from "./ConversationTurnView";
import { finalAssistantRow } from "./finalAssistantRow";
import {
  resetToolCardOpenState,
  setToolCardOpen,
} from "@/components/Dialogue/tools/toolCardOpenState";

function row(overrides: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "1.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-08T09:00:00Z",
    updatedAt: "2026-12-08T09:00:00Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

function unit() {
  return buildTurnRenderUnits([
    row({
      rowId: "turn:req-1:header",
      kind: "turnHeader",
      orderKey: 1,
      payload: {
        title: "读附件",
        startedAt: "2026-12-08T09:00:00Z",
        runIds: ["req-1"],
      },
    }),
    row({
      rowId: "turn:req-1",
      kind: "userInput",
      orderKey: 2,
      payload: {
        text: "读一下附件",
        attachments: [
          {
            name: "需求.md",
            url: "https://files.example.com/req",
            type: "text/markdown",
            size: 12,
          },
        ],
      },
    }),
    row({
      rowId: "llm:1",
      kind: "assistantText",
      orderKey: 3,
      payload: { text: "读完了", phase: "final" },
    }),
  ])[0];
}

function toolGroupUnit() {
  return buildTurnRenderUnits([
    row({
      rowId: "turn:req-1:header",
      kind: "turnHeader",
      orderKey: 1,
      payload: { runIds: ["req-1"], startedAt: "2026-12-08T09:00:00Z" },
    }),
    row({
      rowId: "turn:req-1",
      kind: "userInput",
      orderKey: 2,
      payload: { text: "写两个文件" },
    }),
    row({
      rowId: "tool:write",
      kind: "toolCall",
      orderKey: 3,
      payload: {
        toolName: "Write",
        toolCallId: "write",
        messageType: "tool_result",
        input: { file_path: "a.txt" },
      },
    }),
    row({
      rowId: "tool:bash",
      kind: "toolCall",
      orderKey: 4,
      payload: {
        toolName: "Bash",
        toolCallId: "bash",
        messageType: "tool_result",
        input: { command: "echo ok" },
      },
    }),
  ])[0];
}

describe("ConversationTurnView", () => {
  it("detects a summary turn whose trajectory still needs loading", () => {
    const summary = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        payload: { runIds: ["req-1"], hasTrajectory: true, toolCount: 4 },
      }),
      row({
        rowId: "turn:req-1",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "查一下" },
      }),
      row({
        rowId: "llm:final",
        kind: "assistantText",
        orderKey: 3,
        payload: { text: "完成了", phase: "final" },
      }),
    ])[0];
    expect(hasHiddenTrajectory(summary)).toBe(true);

    const loaded = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        payload: { runIds: ["req-1"], hasTrajectory: true, toolCount: 1 },
      }),
      row({
        rowId: "turn:req-1",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "查一下" },
      }),
      row({
        rowId: "tool:1",
        kind: "toolCall",
        orderKey: 3,
        payload: { messageType: "tool_result", toolName: "Read" },
      }),
      row({
        rowId: "llm:final",
        kind: "assistantText",
        orderKey: 4,
        payload: { text: "完成了", phase: "final" },
      }),
    ])[0];
    expect(hasHiddenTrajectory(loaded)).toBe(false);
  });

  it("renders prompt, attachment, final text and turn actions from rows", () => {
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={unit()}
        sessionId="session-1"
        onUndo={vi.fn()}
        onReview={vi.fn()}
      />
    );

    expect(html).toContain("读一下附件");
    expect(html).toContain("需求.md");
    expect(html).toContain("读完了");
    expect(html).toContain("撤销并编辑");
    expect(html).toContain("复盘这次任务");
    expect(html).toContain('data-conversation-turn="req-1"');
  });

  it("回放模式下复用同一轮组件并展示回放控制条与触发生成入口", () => {
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={unit()}
        sessionId="session-1"
        onReplayTurn={vi.fn()}
        replayInstanceId="replay-1"
        replayControls={<div data-testid="replay-controls-stub" />}
      />
    );

    expect(html).toContain('data-conversation-turn="req-1"');
    expect(html).toContain("回放本轮执行轨迹");
    expect(html).toContain('data-testid="replay-controls-stub"');
    expect(html).toContain("读完了");
  });

  it("历史轮首开不播气泡/回复进场，在跑轮才播", () => {
    // 历史轮（终态、终答已在）首次打开：去重表是空的也必须不播，
    // 否则首开历史会话整屏气泡升起、回复浮现一遍。
    const history = renderToStaticMarkup(
      <ConversationTurnView unit={unit()} sessionId="session-1" />
    );
    expect(history).not.toContain("user-message-enter");
    expect(history).not.toContain("assistant-reply-enter");

    // 本轮正在跑（刚发送/终答刚出现）才播发送升起与回复打开。
    // 用独立 turn/row id，避免与同文件其它用例的去重表记录串扰。
    const liveUnit = buildTurnRenderUnits([
      row({
        rowId: "turn:req-live:header",
        kind: "turnHeader",
        turnId: "req-live",
        runId: "req-live",
        orderKey: 1,
        status: "RUNNING",
        payload: {
          runIds: ["req-live"],
          state: "RUNNING",
          closed: true,
          conclusionRowId: "llm:live",
        },
      }),
      row({
        rowId: "turn:req-live",
        kind: "userInput",
        turnId: "req-live",
        runId: "req-live",
        orderKey: 2,
        payload: { text: "刚发送" },
      }),
      row({
        rowId: "llm:live",
        kind: "assistantText",
        turnId: "req-live",
        runId: "req-live",
        orderKey: 3,
        payload: { text: "刚回复", phase: "final" },
      }),
    ])[0];
    expect(liveUnit.status).toBe("RUNNING");
    const live = renderToStaticMarkup(
      <ConversationTurnView unit={liveUnit} sessionId="session-1" streaming />
    );
    expect(live).toContain("user-message-enter");
    expect(live).toContain("assistant-reply-enter");
  });

  it("does not render turn actions when callbacks are absent", () => {
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={unit()} sessionId="session-1" />
    );

    expect(html).not.toContain("撤销并编辑");
    expect(html).not.toContain("复盘这次任务");
  });

  it("详情预览默认展开已完成轮次的工具组", () => {
    const collapsed = renderToStaticMarkup(
      <ConversationTurnView unit={toolGroupUnit()} sessionId="session-1" />
    );
    expect(collapsed).toContain("执行了 2 个步骤 · 写入、命令");
    expect(collapsed).not.toContain("cute-tool-row-glyph");

    const expanded = renderToStaticMarkup(
      <ConversationTurnView
        unit={toolGroupUnit()}
        sessionId="session-1"
        defaultToolGroupsOpen
      />
    );
    expect(expanded).toContain("执行了 2 个步骤");
    expect(expanded).toContain("写入");
    expect(expanded).toContain("命令");
  });

  it("检查视图使用独立工具组状态，不被聊天区折叠态影响", () => {
    resetToolCardOpenState();
    setToolCardOpen("tool-group:session-1:tool:write", false);

    const chatCollapsed = renderToStaticMarkup(
      <ConversationTurnView unit={toolGroupUnit()} sessionId="session-1" />
    );
    expect(chatCollapsed).toContain("执行了 2 个步骤 · 写入、命令");
    expect(chatCollapsed).not.toContain("cute-tool-row-glyph");

    const inspectExpanded = renderToStaticMarkup(
      <ConversationTurnView
        unit={toolGroupUnit()}
        sessionId="session-1"
        defaultToolGroupsOpen
      />
    );
    expect(inspectExpanded).toContain("写入");
    resetToolCardOpenState();
  });

  it("uses fallback user text only when the row has no prompt yet", () => {
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={unit()}
        sessionId="session-1"
        fallbackUserText="投影还没落行的提示词"
      />
    );

    expect(html).toContain("读一下附件");
    expect(html).not.toContain("投影还没落行的提示词");
  });

  it("renders fallback user text before the userInput row arrives", () => {
    const [pending] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "新消息", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({ rowId: "llm:1", kind: "assistantText", orderKey: 2, payload: { text: "思考中" } }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={pending}
        sessionId="session-1"
        fallbackUserText="投影还没落行的提示词"
      />
    );

    expect(html).toContain("投影还没落行的提示词");
  });

  it("renders the final answer through ConclusionSection and strips $$$", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "写文件", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 2,
        payload: {
          text: "已整理完成。\n\n$$$\ndocs/素材收集.md",
          phase: "final",
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={turn}
        sessionId="session-1"
        sessionArtifactFiles={[
          {
            name: "素材收集.md",
            relativePath: "docs/素材收集.md",
            url: "https://files.example.com/report",
            type: "text/markdown",
            size: 12,
          },
        ]}
      />
    );

    expect(html).toContain("已整理完成。");
    expect(html).toContain("素材收集.md");
    expect(html).not.toContain("$$$");
  });

  it("does not promote an intermediate reply while the turn is running", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "RUNNING",
        payload: { title: "继续执行", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 2,
        status: "COMPLETED",
        payload: { text: "我先确认一下目录", phase: "intermediate" },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 3,
        status: "RUNNING",
        payload: { toolName: "Read", toolCallId: "call-1" },
      }),
      row({
        rowId: "llm:2",
        kind: "assistantText",
        orderKey: 4,
        status: "RUNNING",
        payload: { text: "正在继续整理素材", phase: "intermediate" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("我先确认一下目录");
    expect(html).toContain("正在继续整理素材");
    expect(html).not.toContain("conclusion-markdown");
    expect(html).toContain('data-conversation-row="llm:2"');
  });

  it("does not promote the final row before the turn settles", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "RUNNING",
        payload: { title: "写文件", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 2,
        status: "RUNNING",
        payload: { text: "最终答案仍在生成", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("最终答案仍在生成");
    expect(html).not.toContain("conclusion-markdown");
    expect(html).toContain('data-conversation-row="llm:1"');
  });

  it("shows the stopped notice instead of the missing-final-answer copy", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "CANCELLED",
        payload: {
          title: "停止本轮",
          state: "CANCELLED",
          runOutcome: "stopped",
          startedAt: "2026-12-08T09:00:00Z",
        },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 2,
        status: "CANCELLED",
        payload: {
          text: "任务已执行完成，但未能生成面向用户的最终说明。请补充问题后重试，或查看过程中的工具结果。",
          phase: "final",
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("已停止。你可以继续发送新消息。");
    expect(html).not.toContain("未能生成面向用户的最终说明");
    expect(html).toContain('data-turn-outcome="stopped"');
  });

  it("keeps the stopped status line expandable when summary has no process rows", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "CANCELLED",
        payload: {
          title: "派发多个 Agent",
          state: "CANCELLED",
          runOutcome: "stopped",
          startedAt: "2026-12-08T09:00:00Z",
        },
      }),
      row({
        rowId: "turn:req-1",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "你派发多个 Agent 深度调研一下" },
      }),
      row({
        rowId: "run:req-1:final",
        kind: "assistantText",
        orderKey: 3,
        status: "CANCELLED",
        payload: { text: "已停止。你可以继续发送新消息。", phase: "final" },
      }),
    ]);

    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={turn}
        sessionId="session-1"
        onLoadTrajectory={vi.fn()}
      />
    );

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).toContain('data-testid="replay-chevron"');
    expect(html).toContain('data-process-open="true"');
    expect(html).toContain("折叠过程");
  });

  it("does not make a successful turn with no process rows expandable", () => {
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={unit()} sessionId="session-1" />
    );

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).not.toContain('data-testid="replay-chevron"');
  });

  it("shows an incomplete notice when a completed run has no final answer", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: {
          title: "执行完但没终答",
          state: "COMPLETED",
          runOutcome: "incomplete",
          startedAt: "2026-12-08T09:00:00Z",
        },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 2,
        payload: { toolName: "Read", toolCallId: "call-1" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("本轮已结束，但没有生成面向用户的最终说明");
    expect(html).toContain('data-turn-outcome="incomplete"');
  });

  it("shows a failure card with the server reason and recovery actions", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "FAILED",
        payload: {
          title: "跑脚本",
          state: "FAILED",
          runOutcome: "failed",
          startedAt: "2026-12-08T09:00:00Z",
        },
      }),
      row({
        rowId: "turn:req-1",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "跑一下脚本" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView
        unit={turn}
        sessionId="session-1"
        failureReason="模型服务超时（504）"
        onContinueFailedTurn={vi.fn()}
      />
    );

    expect(html).toContain('data-testid="turn-failure-card"');
    expect(html).toContain("本轮执行失败");
    expect(html).toContain("模型服务超时（504）");
    expect(html).not.toContain("重试本轮");
    expect(html).toContain("接着已完成步骤做");
  });

  it("shows a generic failure card without actions when no reason is known", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "FAILED",
        payload: {
          state: "FAILED",
          runOutcome: "failed",
          startedAt: "2026-12-08T09:00:00Z",
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain('data-testid="turn-failure-card"');
    expect(html).toContain("已完成的步骤保留在上方");
    expect(html).not.toContain("重试本轮");
    expect(html).not.toContain("接着已完成步骤做");
  });

  it("only the last run final is moved to the conclusion slot", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "多段续跑", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "llm:first",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "第一段终答", phase: "final" },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 3,
        payload: { toolName: "Read", toolCallId: "call-1" },
      }),
      row({
        rowId: "llm:second",
        kind: "assistantText",
        orderKey: 4,
        payload: { text: "第二段终答", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(finalAssistantRow(turn)?.rowId).toBe("llm:second");
    expect(html).not.toContain('data-conversation-row="llm:second"');
    expect(html).toContain("conclusion-markdown");
    expect(html).toContain("第二段终答");
  });

  it("keeps an earlier run final in place when the latest run has no final", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "续跑中", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "llm:first",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "上一轮终答", phase: "final" },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 3,
        payload: { toolName: "Read", toolCallId: "call-1" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("上一轮终答");
    expect(html).toContain('data-conversation-row="llm:first"');
    expect(html).not.toContain("conclusion-markdown");
  });

  it("does not raise a final row that is followed by a later run card", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "多段续跑", startedAt: "2026-12-08T09:00:00Z" },
      }),
      row({
        rowId: "run:req-1:final",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "第一段结论", phase: "final" },
      }),
      row({
        rowId: "subagent:sub_1",
        kind: "subagent",
        orderKey: 3,
        payload: { childSessionId: "sub_1", subAgentDescription: "继续调研" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(finalAssistantRow(turn)).toBeUndefined();
    expect(html).toContain('data-conversation-row="run:req-1:final"');
    expect(html).toContain("第一段结论");
    expect(html).not.toContain("conclusion-markdown");
  });

  it("trusts the server closed flag over the last final row", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { title: "续跑中", closed: false, conclusionRowId: null },
      }),
      row({
        rowId: "run:req-1:final",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "上一段结论", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(finalAssistantRow(turn)).toBeUndefined();
    expect(html).not.toContain("conclusion-markdown");
  });

  it("uses the server conclusion row identity", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: {
          title: "已收口",
          closed: true,
          conclusionRowId: "run:req-1:final",
        },
      }),
      row({
        rowId: "llm:mid",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "中间过程", phase: "intermediate" },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 3,
        payload: { toolName: "Read", toolCallId: "call-1" },
      }),
      row({
        rowId: "run:req-1:final",
        kind: "assistantText",
        orderKey: 4,
        payload: { text: "权威结论", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(finalAssistantRow(turn)?.rowId).toBe("run:req-1:final");
    expect(html).toContain("conclusion-markdown");
    expect(html).toContain("权威结论");
    expect(html).not.toContain('data-conversation-row="run:req-1:final"');
  });

  it("extracts the server conclusion even when reasoning sorts after it", () => {
    // 实时/冷号混排时思考行可能暂时排在终答之后；终答身份由服务端
    // closed + conclusionRowId 裁决，不能因不是最后一行就放弃抽取，
    // 否则整轮退化成正文在上、思考在下。
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: {
          title: "已收口",
          closed: true,
          conclusionRowId: "run:req-1:final",
        },
      }),
      row({
        rowId: "run:req-1:final",
        kind: "assistantText",
        orderKey: 2,
        payload: { text: "权威结论", phase: "final" },
      }),
      row({
        rowId: "llm:1:reasoning",
        kind: "reasoning",
        orderKey: 3,
        payload: { text: "先想再答。" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("conclusion-markdown");
    expect(html).toContain("权威结论");
    expect(html).not.toContain('data-conversation-row="run:req-1:final"');
    expect(html).toContain("已完成");
  });

  it("renders reasoning with the shared ThinkingBlock", () => {
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      row({
        rowId: "llm:1:reasoning",
        kind: "reasoning",
        orderKey: 2,
        payload: { text: "先读附件，再总结。" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("cute-thinking");
    expect(html).not.toContain("思考过程");
  });

  it("folds consecutive tool rows into a step group", () => {
    const tool = (id: string, orderKey: number) =>
      row({
        rowId: `tool:${id}`,
        kind: "toolCall",
        orderKey,
        payload: {
          toolName: "web_search",
          toolCallId: id,
          input: { query: id },
        },
      });
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      tool("call-1", 2),
      tool("call-2", 3),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("执行了 2 个步骤");
  });

  it("collapses completed process behind the worked-for disclosure", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: { startedAt: "2026-12-08T09:00:00Z", durationMs: 65_000 },
      }),
      row({
        rowId: "tool:call-1",
        kind: "toolCall",
        orderKey: 2,
        payload: { toolName: "web_search", toolCallId: "call-1" },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 3,
        payload: { text: "已完成", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).toContain("用时 1 分 5 秒");
    expect(html).not.toContain("工具 · 共");
  });

  it("hides file-list-only artifact rows that duplicate the tool card", () => {
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      row({
        rowId: "artifact:1",
        kind: "artifact",
        orderKey: 2,
        payload: {
          title: "素材收集.md",
          path: "docs/素材收集.md",
          fileListOnly: true,
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).not.toContain("素材收集.md");
  });

  it("renders deep search with the legacy timeline card", () => {
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      row({
        rowId: "tool:call-ds",
        kind: "toolCall",
        orderKey: 2,
        payload: {
          toolName: "deep_search",
          toolCallId: "call-ds",
          status: "running",
          output: {
            text: "",
            display: {
              kind: "deep_search",
              query: "新能源汽车",
              stage: "extend",
              queries: ["新能源汽车"],
            },
          },
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("正在搜索");
    expect(html).toContain("新能源汽车");
  });

  it("renders browser steps with the legacy tool card", () => {
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      row({
        rowId: "tool:call-browser",
        kind: "toolCall",
        orderKey: 2,
        payload: {
          toolName: "browser",
          toolCallId: "call-browser",
          status: "running",
          output: {
            text: "",
            display: {
              kind: "browser",
              summary: "打开官网",
              steps: [{ status: "running", goal: "打开官网" }],
            },
          },
        },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("打开官网");
  });

  it("renders session task transitions with the legacy todo list", () => {
    const todo = (rowId: string, status: string, orderKey: number) =>
      row({
        rowId,
        kind: "systemNotice",
        orderKey,
        payload: {
          messageType: "session_tasks",
          stage: {
            tasks: [{ id: "task-1", subject: "写报告", status }],
          },
        },
      });
    const [turn] = buildTurnRenderUnits([
      row({ rowId: "turn:req-1:header", kind: "turnHeader", orderKey: 1 }),
      todo("item:todo-1", "pending", 2),
      todo("item:todo-2", "in_progress", 3),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("开始");
    expect(html).toContain("写报告");
  });

  it("renders background result turns with typed origin meta instead of a user bubble", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:wake-1:header",
        kind: "turnHeader",
        turnId: "wake-1",
        orderKey: 1,
        payload: {
          startedAt: "2026-12-08T09:00:00Z",
          origin: "backgroundResult",
          originMeta: {
            backgroundSource: "subagent",
            workId: "task-1",
            title: "调研模块 A 完成",
          },
        },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        turnId: "wake-1",
        orderKey: 3,
        payload: { text: "继续完成", phase: "final" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).toContain("调研模块 A 完成");
    expect(html).not.toContain("data-user-message-anchor");
    expect(html).not.toContain("后台任务已完成，正在继续处理");
  });

  it("does not render a settled tool group as running", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "COMPLETED",
        payload: { state: "COMPLETED" },
      }),
      row({
        rowId: "tool:1",
        kind: "toolCall",
        orderKey: 2,
        status: "RUNNING",
        payload: { toolName: "Read", toolCallId: "1" },
      }),
      row({
        rowId: "tool:2",
        kind: "toolCall",
        orderKey: 3,
        status: "RUNNING",
        payload: { toolName: "Read", toolCallId: "2" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" streaming />
    );

    expect(html).toContain("执行了 2 个步骤");
    expect(html).not.toContain("正在执行");
  });

  it("refresh recovery: running turn with unclosed cute-ui fence stays on partial rendering", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "RUNNING",
        payload: {
          state: "RUNNING",
          startedAt: "2026-12-08T09:00:00Z",
          runIds: ["req-1"],
          closed: false,
        },
      }),
      row({
        rowId: "turn:req-1",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "画个界面" },
      }),
      row({
        rowId: "llm:1",
        kind: "assistantText",
        orderKey: 3,
        // 快照里行状态可能已不是 RUNNING，但轮次仍在跑。
        status: "COMPLETED",
        payload: {
          text: "```cute-ui\nfunction Block() { return <Stack><Text>半截界面</Text>",
          phase: "intermediate",
        },
      }),
    ]);
    // 刷新回来 streaming prop 尚未建立（false），只靠快照轮次状态。
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" />
    );

    expect(html).not.toContain("data-cute-interrupted");
    expect(html).not.toContain("function Block()");
    expect(html).not.toContain("正在恢复");
  });

  it("does not stream rows of a settled turn", () => {
    const [turn] = buildTurnRenderUnits([
      row({
        rowId: "turn:req-1:header",
        kind: "turnHeader",
        orderKey: 1,
        status: "COMPLETED",
        payload: { state: "COMPLETED" },
      }),
      row({
        rowId: "llm:1:reasoning",
        kind: "reasoning",
        orderKey: 2,
        status: "RUNNING",
        payload: { text: "先读附件，再总结。" },
      }),
    ]);
    const html = renderToStaticMarkup(
      <ConversationTurnView unit={turn} sessionId="session-1" streaming />
    );

    expect(html).toContain('data-streaming="false"');
    expect(html).not.toContain("thinking-shimmer");
  });
});
