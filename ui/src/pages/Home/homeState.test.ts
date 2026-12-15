import { describe, expect, it } from "vitest";

import {
  deriveConversationMetaFromInput,
  canReuseCompletedSessionSnapshot,
  getConversationPendingFiles,
  getConversationDraft,
  isConversationDraftEmpty,
  mergeLocalRecentConversations,
  mergeRecentSessions,
  resolveLocalSessionSelection,
  setConversationDraft,
  setConversationPendingFiles,
  shouldApplyConversationToView,
  shouldHydrateConversationHistory,
  toRecentSessionItem,
} from "./homeState";

describe("homeState", () => {
  it("仅当前会话的流式更新才写入主视图", () => {
    expect(shouldApplyConversationToView("conv-a", "conv-a")).toBe(true);
    expect(shouldApplyConversationToView("conv-a", "conv-b")).toBe(false);
    expect(shouldApplyConversationToView(undefined, "conv-a")).toBe(false);
  });

  it("普通模式保留当前 Agent 和协作模式", () => {
    expect(
      deriveConversationMetaFromInput(
        {
          collaborationMode: "cluster",
          agentKey: "data-analysis",
        },
        {
          productType: "task",
        }
      )
    ).toMatchObject({
      productType: "task",
      collaborationMode: "cluster",
      mainAgentKey: null,
    });
  });

  it("仅在未 hydrate 且没有内容时才恢复历史", () => {
    expect(
      shouldHydrateConversationHistory({
        conversation: {
          sessionId: "session-1",
          chatList: [],
          dataChatList: [],
        } as unknown as CHAT.ConversationHistory,
        hydratedSessionIds: new Set<string>(),
      })
    ).toBe(true);

    expect(
      shouldHydrateConversationHistory({
        conversation: {
          sessionId: "session-1",
          chatList: [{} as CHAT.ChatItem],
          dataChatList: [],
        } as unknown as CHAT.ConversationHistory,
        hydratedSessionIds: new Set<string>(),
      })
    ).toBe(false);
  });

  it("把用户主动创建的空会话转换成最近会话入口", () => {
    const session = toRecentSessionItem({
      sessionId: "session-new",
      title: "新对话",
      chatTitle: "",
      chatList: [],
      dataChatList: [],
      createdAt: 1000,
      updatedAt: 2000,
    } as unknown as CHAT.ConversationHistory);

    expect(session).toMatchObject({
      sessionId: "session-new",
      title: "新对话",
      status: "RUNNING",
      subSessionCount: 0,
      latestQueryText: "",
      runCount: 0,
    });
    expect(session?.lastActiveAt).toBe(new Date(2000).toISOString());
  });

  it("选择尚未持久化的空会话时应直接使用本地快照", () => {
    const localDraft = {
      sessionId: "session-new",
      chatList: [],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;

    expect(
      resolveLocalSessionSelection([localDraft], "session-new")
    ).toEqual({
      localConversation: localDraft,
      shouldLoadRemote: false,
    });
    expect(resolveLocalSessionSelection([], "session-new")).toEqual({
      localConversation: undefined,
      shouldLoadRemote: true,
    });
  });

  it("AI 标题生成后侧栏优先展示服务端标题而不是首条问题", () => {
    const session = toRecentSessionItem({
      sessionId: "session-generated",
      title: "订单接口超时排查",
      chatTitle: "帮我分析一下订单接口为什么超时",
      titleSource: "generated",
      chatList: [],
      createdAt: 1000,
      updatedAt: 2000,
    } as unknown as CHAT.ConversationHistory);

    expect(session?.title).toBe("订单接口超时排查");
    expect(session?.titleSource).toBe("generated");
  });

  it("未更新的已完成会话可复用本地快照，运行中或已变化时仍需刷新", () => {
    const session = {
      sessionId: "session-1",
      lastActiveAt: "2026-11-17T10:00:00.000Z",
      status: "SUCCESS",
    } as unknown as CHAT.ConversationSessionItem;
    const localConversation = {
      sessionId: "session-1",
      updatedAt: Date.parse(session.lastActiveAt),
    } as unknown as CHAT.ConversationHistory;

    expect(
      canReuseCompletedSessionSnapshot(localConversation, session)
    ).toBe(true);
    expect(
      canReuseCompletedSessionSnapshot(undefined, session)
    ).toBe(false);
    expect(
      canReuseCompletedSessionSnapshot(localConversation, {
        ...session,
        status: "RUNNING",
      })
    ).toBe(false);
    expect(
      canReuseCompletedSessionSnapshot(
        { ...localConversation, updatedAt: Date.parse(session.lastActiveAt) - 1 },
        session
      )
    ).toBe(false);
    // 本地刚发生过变化（例如刚发送、还在等 run 落库）：即使时间戳看起来可复用，
    // 也必须重新拉服务端，否则切回时会看不到刚发起的那一轮。
    expect(
      canReuseCompletedSessionSnapshot(localConversation, session, {
        locallyMutated: true,
      })
    ).toBe(false);
  });

  it("输入草稿按会话保存，切换会话后仍可恢复", () => {
    const drafts = setConversationDraft({}, "session-new", "你好");
    const draftsAfterSwitch = setConversationDraft(drafts, "session-other", "");

    expect(getConversationDraft(draftsAfterSwitch, "session-new")).toBe("你好");
    expect(getConversationDraft(draftsAfterSwitch, "session-other")).toBe("");

    const draftsAfterSubmit = setConversationDraft(
      draftsAfterSwitch,
      "session-new",
      ""
    );
    expect(getConversationDraft(draftsAfterSubmit, "session-new")).toBe("");
  });

  it("工具任务附件绑定到各自的新会话，并可单独清理", () => {
    const fileA = { name: "a.png" } as File;
    const fileB = { name: "b.png" } as File;
    const pendingFiles = setConversationPendingFiles(
      setConversationPendingFiles({}, "session-a", [fileA]),
      "session-b",
      [fileB]
    );

    expect(getConversationPendingFiles(pendingFiles, "session-a")).toEqual([
      fileA,
    ]);
    expect(getConversationPendingFiles(pendingFiles, "session-b")).toEqual([
      fileB,
    ]);

    const afterSend = setConversationPendingFiles(pendingFiles, "session-a", []);
    expect(getConversationPendingFiles(afterSend, "session-a")).toBeUndefined();
    expect(getConversationPendingFiles(afterSend, "session-b")).toEqual([
      fileB,
    ]);
  });

  it("附件引用未变化时返回原 state，避免无意义重渲染", () => {
    const files = [{ name: "a.png" } as File];
    const pendingFiles = setConversationPendingFiles({}, "session-a", files);

    expect(setConversationPendingFiles(pendingFiles, "session-a", files)).toBe(
      pendingFiles
    );
    expect(setConversationPendingFiles(pendingFiles, "session-b", [])).toBe(
      pendingFiles
    );
  });

  it("本地当前会话应置顶并按 sessionId 覆盖服务端旧条目", () => {
    const merged = mergeRecentSessions(
      [
        {
          sessionId: "session-existing",
          title: "服务端旧标题",
          status: "SUCCESS",
          latestQueryText: "旧问题",
          runCount: 1,
          finishedRunCount: 1,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:10:00.000Z",
        },
        {
          sessionId: "session-other",
          title: "其它会话",
          status: "SUCCESS",
          latestQueryText: "其它问题",
          runCount: 1,
          finishedRunCount: 1,
          failedRunCount: 0,
          startedAt: "2026-05-08T08:00:00.000Z",
          lastActiveAt: "2026-05-08T08:10:00.000Z",
        },
      ],
      [
        {
          sessionId: "session-existing",
          title: "本地新标题",
          status: "RUNNING",
          latestQueryText: "",
          runCount: 0,
          finishedRunCount: 0,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:20:00.000Z",
        },
      ]
    );

    expect(merged.map((item) => item.sessionId)).toEqual([
      "session-existing",
      "session-other",
    ]);
    expect(merged[0].title).toBe("本地新标题");
  });

  it("本地会话覆盖时保留服务端的渠道身份字段", () => {
    const merged = mergeRecentSessions(
      [
        {
          sessionId: "qq-session",
          title: "QQ 会话",
          status: "SUCCESS",
          latestQueryText: "",
          runCount: 1,
          finishedRunCount: 1,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:10:00.000Z",
          bindingId: 12,
          channelChatType: "C2C",
          visitorLabel: "访客 a1b2",
        },
      ],
      [
        {
          sessionId: "qq-session",
          title: "本地标题",
          status: "RUNNING",
          latestQueryText: "",
          runCount: 0,
          finishedRunCount: 0,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:20:00.000Z",
        },
      ]
    );

    expect(merged[0]).toMatchObject({
      title: "本地标题",
      bindingId: 12,
      channelChatType: "C2C",
      visitorLabel: "访客 a1b2",
    });
  });

  it("本地会话覆盖时保留服务端的子会话计数", () => {
    const merged = mergeRecentSessions(
      [
        {
          sessionId: "session-parent",
          title: "父会话",
          status: "SUCCESS",
          subSessionCount: 2,
          latestQueryText: "",
          runCount: 1,
          finishedRunCount: 1,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:10:00.000Z",
        },
      ],
      [
        {
          sessionId: "session-parent",
          title: "本地标题",
          status: "RUNNING",
          subSessionCount: 0,
          latestQueryText: "",
          runCount: 0,
          finishedRunCount: 0,
          failedRunCount: 0,
          startedAt: "2026-05-08T09:00:00.000Z",
          lastActiveAt: "2026-05-08T09:20:00.000Z",
        },
      ]
    );

    expect(merged[0].subSessionCount).toBe(2);
    expect(merged[0].title).toBe("本地标题");
  });

  it("分页加载的服务端会话超过二十条后仍全部保留", () => {
    const sessions = Array.from({ length: 25 }, (_, index) => ({
      sessionId: `session-${index + 1}`,
      title: `会话 ${index + 1}`,
      status: "SUCCESS",
      latestQueryText: "",
      runCount: 1,
      finishedRunCount: 1,
      failedRunCount: 0,
      startedAt: "2026-05-08T09:00:00.000Z",
      lastActiveAt: "2026-05-08T09:10:00.000Z",
    })) as CHAT.ConversationSessionItem[];

    expect(mergeRecentSessions(sessions, [])).toHaveLength(25);
  });

  it("连续新建空会话时本地最近只保留一个空白入口", () => {
    const oldEmpty = {
      sessionId: "session-empty-old",
      title: "新对话",
      chatList: [],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;
    const existingConversation = {
      sessionId: "session-existing",
      title: "已有内容",
      chatList: [{ query: "已有问题" } as CHAT.ChatItem],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;
    const nextEmpty = {
      sessionId: "session-empty-next",
      title: "新对话",
      chatList: [],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;

    const merged = mergeLocalRecentConversations(
      [oldEmpty, existingConversation],
      nextEmpty
    );

    expect(merged.map((item) => item.sessionId)).toEqual([
      "session-empty-next",
      "session-existing",
    ]);
  });

  it("空草稿可被识别并从最近会话列表过滤", () => {
    expect(
      isConversationDraftEmpty({
        sessionId: "session-empty",
        chatList: [],
        dataChatList: [],
      } as unknown as CHAT.ConversationHistory)
    ).toBe(true);
    expect(
      isConversationDraftEmpty({
        sessionId: "session-sent",
        chatList: [{ query: "你好" } as CHAT.ChatItem],
        dataChatList: [],
      } as unknown as CHAT.ConversationHistory)
    ).toBe(false);
  });

  it("同轮流式增量不置顶，避免双会话并发时侧边栏来回跳", () => {
    const sessionA = {
      sessionId: "session-a",
      title: "任务 A",
      chatList: [{ query: "A", loading: true } as CHAT.ChatItem],
      dataChatList: [],
      updatedAt: 1,
    } as unknown as CHAT.ConversationHistory;
    const sessionB = {
      sessionId: "session-b",
      title: "任务 B",
      chatList: [{ query: "B", loading: true } as CHAT.ChatItem],
      dataChatList: [],
      updatedAt: 2,
    } as unknown as CHAT.ConversationHistory;

    const afterBOnTop = mergeLocalRecentConversations([sessionA], sessionB);
    expect(afterBOnTop.map((item) => item.sessionId)).toEqual([
      "session-b",
      "session-a",
    ]);

    const streamUpdateA = {
      ...sessionA,
      chatList: [
        {
          query: "A",
          loading: true,
          thought: "继续思考",
        } as CHAT.ChatItem,
      ],
      updatedAt: 3,
    } as unknown as CHAT.ConversationHistory;

    const afterStreamA = mergeLocalRecentConversations(
      afterBOnTop,
      streamUpdateA
    );
    expect(afterStreamA.map((item) => item.sessionId)).toEqual([
      "session-b",
      "session-a",
    ]);
    expect(afterStreamA[1].chatList[0].thought).toBe("继续思考");
  });

  it("新一轮 run 仍置顶", () => {
    const sessionA = {
      sessionId: "session-a",
      title: "任务 A",
      chatList: [{ query: "A1" } as CHAT.ChatItem],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;
    const sessionB = {
      sessionId: "session-b",
      title: "任务 B",
      chatList: [{ query: "B" } as CHAT.ChatItem],
      dataChatList: [],
    } as unknown as CHAT.ConversationHistory;
    const sessionANewRun = {
      ...sessionA,
      chatList: [
        { query: "A1" } as CHAT.ChatItem,
        { query: "A2", loading: true } as CHAT.ChatItem,
      ],
    } as unknown as CHAT.ConversationHistory;

    const merged = mergeLocalRecentConversations(
      [sessionB, sessionA],
      sessionANewRun
    );
    expect(merged.map((item) => item.sessionId)).toEqual([
      "session-a",
      "session-b",
    ]);
  });

  it("远端 generated 标题覆盖本地 first_input 占位标题", () => {
    const merged = mergeRecentSessions(
      [
        sessionItem("session-title", "订单接口超时排查", "generated"),
      ],
      [sessionItem("session-title", "帮我分析一下订单接口为什么超时", "first_input")]
    );

    expect(merged[0].title).toBe("订单接口超时排查");
    expect(merged[0].titleSource).toBe("generated");
  });

  it("本地 custom 标题不被远端 generated 覆盖", () => {
    const merged = mergeRecentSessions(
      [sessionItem("session-title", "AI 标题", "generated")],
      [sessionItem("session-title", "我的自定义标题", "custom")]
    );

    expect(merged[0].title).toBe("我的自定义标题");
    expect(merged[0].titleSource).toBe("custom");
  });

  it("远端 delegated 标题覆盖本地 first_input，且不被 generated 覆盖", () => {
    const fromDelegated = mergeRecentSessions(
      [sessionItem("sub-session", "探索前端", "delegated")],
      [sessionItem("sub-session", "你是前端专家请调研", "first_input")]
    );
    expect(fromDelegated[0].title).toBe("探索前端");
    expect(fromDelegated[0].titleSource).toBe("delegated");

    const keepDelegated = mergeRecentSessions(
      [sessionItem("sub-session", "AI 重新命名", "generated")],
      [sessionItem("sub-session", "探索前端", "delegated")]
    );
    expect(keepDelegated[0].title).toBe("探索前端");
  });

  it("来源相同时保留本地标题，但占位标题可被远端有效标题替换", () => {
    const sameSource = mergeRecentSessions(
      [sessionItem("session-title", "远端标题", "first_input")],
      [sessionItem("session-title", "本地标题", "first_input")]
    );
    expect(sameSource[0].title).toBe("本地标题");

    const placeholder = mergeRecentSessions(
      [sessionItem("session-title", "远端标题", "first_input")],
      [sessionItem("session-title", "新对话", "default")]
    );
    expect(placeholder[0].title).toBe("远端标题");
  });

  it("远端仍是占位标题时，即使来源更高也不覆盖本地有效标题", () => {
    const merged = mergeRecentSessions(
      [sessionItem("session-title", "新对话", "generated")],
      [sessionItem("session-title", "本地标题", "first_input")]
    );

    expect(merged[0].title).toBe("本地标题");
    expect(merged[0].titleSource).toBe("first_input");
  });
});

function sessionItem(
  sessionId: string,
  title: string,
  titleSource: "default" | "first_input" | "generated" | "delegated" | "custom"
) {
  return {
    sessionId,
    title,
    titleSource,
    status: "SUCCESS",
    latestQueryText: "",
    runCount: 1,
    finishedRunCount: 1,
    failedRunCount: 0,
    startedAt: "2026-05-08T09:00:00.000Z",
    lastActiveAt: "2026-05-08T09:10:00.000Z",
  };
}
