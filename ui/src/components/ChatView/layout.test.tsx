import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

import ChatView from "./index";

const controlState = vi.hoisted(() => ({
  hasControl: false,
  canStop: false,
  loading: false,
  stop: vi.fn(),
}));

vi.mock("motion/react", () => {
  // motion 专有 prop 不透传到 DOM，避免 React 未知属性警告淹没真失败。
  const stripMotionProps = (props: any) => {
    const next = { ...props };
    for (const key of [
      "layout",
      "layoutId",
      "layoutScroll",
      "initial",
      "animate",
      "exit",
      "transition",
    ]) {
      delete next[key];
    }
    return next;
  };
  return {
    motion: {
      div: ({ children, ...props }: any) => (
        <div {...stripMotionProps(props)}>{children}</div>
      ),
      span: ({ children, ...props }: any) => (
        <span {...stripMotionProps(props)}>{children}</span>
      ),
    },
    AnimatePresence: ({ children }: any) => <>{children}</>,
  };
});

vi.mock("@/utils/querySSE", () => ({default: vi.fn(),}));

const generalInputMock = vi.fn((props: any) => (
  <div
    data-general-input="true"
    data-session-id={props?.sessionId || ""}
  >
    input
  </div>
));

vi.mock("@/components/GeneralInput", () => ({default: (props: any) => generalInputMock(props),}));

vi.mock("@/components/ActionView", () => ({
  default: Object.assign(
    () => <div data-action-view="true">action-view</div>,
    {
      // 真实 ref 的 API：工作区已无「切模式」（changeActionView）这一说，
      // 内容区完全由选中的 tab 决定。
      useActionView: () => ({
        current: {
          setFilePreview: vi.fn(),
          openPlanView: vi.fn(),
          openSourceTab: vi.fn(),
          openAgentTab: vi.fn(),
          openAgentDirectoryTab: vi.fn(),
          openTaskTab: vi.fn(),
          openDesktopTab: vi.fn(),
          closeWorkspaceTab: vi.fn(),
        },
      }),
    }
  ),
}));

vi.mock("@/utils/constants", () => {
  const dataAgentProduct = {
    type: "dataAgent",
    name: "数据分析",
    placeholder: "请输入问题",
    img: "icon-data",
    color: "text-brand",
  };
  const taskProduct = {
    type: "task",
    name: "通用任务",
    placeholder: "请输入问题",
    img: "icon-task",
    color: "text-brand",
  };

  return {
    defaultProduct: taskProduct,
    productList: [taskProduct, dataAgentProduct],
    getProductByType: (type?: string) => {
      return type === "dataAgent" ? dataAgentProduct : taskProduct;
    },
  };
});

vi.mock("ahooks", () => ({useMemoizedFn: (fn: unknown) => fn,}));

vi.mock("@/components/cuteui/CuteUiMarkdown", () => ({
  CuteUiMarkdown: ({ streaming }: { streaming?: boolean }) => (
    <div data-cute-ui-streaming={String(Boolean(streaming))}>cute-ui</div>
  ),
}));

const workspaceLayoutState = vi.hoisted(() => ({
  rightCollapsed: false,
  showAction: false,
}));

/** canonical 行投影夹具：HITL dock / 轮次列表只认这一份事实。 */
const projectionState = vi.hoisted(() => ({
  ready: false,
  turns: [] as unknown[],
  sessionState: null as unknown,
  streaming: false,
}));

vi.mock("@/components/ai-elements/conversation", () => ({
  Conversation: ({ className, children }: any) => (
    <div className={className}>{children}</div>
  ),
  ConversationContent: ({ className, children }: any) => (
    <div className={className}>{children}</div>
  ),
  ConversationScrollButton: () => <div data-scroll-button="true">scroll</div>,
}));

// 部分 mock：只把本用例断言用到的图标换成文本，其余图标走真实实现。
// Glyph 的静态图标表按需从 lucide-react 具名导入，整体替换会让它取到 undefined。
vi.mock("lucide-react", async (importOriginal) => ({
  ...(await importOriginal<typeof import("lucide-react")>()),
  Loader2Icon: () => <span>spinner</span>,
  Box: () => <span>box</span>,
  ExternalLink: () => <span>external</span>,
  CircleAlert: () => <span>alert</span>,
  Expand: () => <span>expand</span>,
  FileArchive: () => <span>archive</span>,
  FileCode: () => <span>code</span>,
  FileSpreadsheet: () => <span>spreadsheet</span>,
  FileText: () => <span>text</span>,
  Info: () => <span>info</span>,
  Presentation: () => <span>presentation</span>,
  TriangleAlert: () => <span>warn</span>,
  FolderOpen: () => <span>folder</span>,
  Monitor: () => <span>monitor</span>,
  MonitorIcon: () => <span>monitor-icon</span>,
  CircleHelpIcon: () => <span>help-icon</span>,
  PanelLeftClose: () => <span>left</span>,
  PanelRightClose: () => <span>right</span>,
  PanelRightOpen: () => <span>right-open</span>,
  ClipboardCheck: () => <span>review</span>,
  Bot: () => <span>bot</span>,
  BotIcon: () => <span>bot-icon</span>,
  GitBranchIcon: () => <span>git-branch-icon</span>,
  Minimize2Icon: () => <span>minimize-icon</span>,
  PanelRightIcon: () => <span>panel-right-icon</span>,
  ChartColumn: () => <span>chart-column</span>,
  ChartLine: () => <span>chart-line</span>,
  BarChart3: () => <span>bar-chart</span>,
  ChartPie: () => <span>chart-pie</span>,
  ChevronDown: () => <span>chevron-down</span>,
  ChevronRight: () => <span>chevron-right</span>,
  ChevronRightIcon: () => <span>chevron-right-icon</span>,
  ChevronUp: () => <span>chevron-up</span>,
  Table2: () => <span>table</span>,
  CheckCircle2: () => <span>check-circle</span>,
  Circle: () => <span>circle</span>,
  LoaderCircle: () => <span>loader</span>,
  XCircle: () => <span>x-circle</span>,
  CodeXml: () => <span>code-xml</span>,
  Lightbulb: () => <span>lightbulb</span>,
  ListChecks: () => <span>list-checks</span>,
  ListTodo: () => <span>list-todo</span>,
  MessageCircleQuestion: () => <span>message-question</span>,
  MonitorSmartphone: () => <span>monitor-smartphone</span>,
  Search: () => <span>search</span>,
  Wrench: () => <span>wrench</span>,
}));

vi.mock("./useConversationStream", () => ({
  createConversationDraftController: vi.fn(),
  createDraftConversation: vi.fn(),
  useConversationStream: () => ({
    taskList: [],
    workspaceStreamTask: undefined,
    workspaceCaption: undefined,
    setActiveRunState: vi.fn(),
    plan: undefined,
    showAction: workspaceLayoutState.showAction,
    changeActionStatus: vi.fn(),
    loading: controlState.loading,
    pendingSubmitText: vi.fn(() => ""),
    streamingThoughtMap: {},
    sendMessage: vi.fn(),
    stopActiveRun: controlState.stop,
    injectActiveRun: vi.fn(),
    regenerateLastMessage: vi.fn(),
  }),
}));

vi.mock("@/conversation/data/useConversationProjection", () => ({
  useConversationProjection: () => ({
    sessionId: "",
    rows: [],
    turns: projectionState.turns,
    ready: projectionState.ready,
    hasRows: projectionState.turns.length > 0,
    streaming: projectionState.streaming,
    connection: "idle",
    error: null,
    sessionState: controlState.hasControl
      ? { control: { canStop: controlState.canStop } }
      : projectionState.sessionState,
    hasOlder: false,
    loadingOlder: false,
    reload: vi.fn(),
    loadOlder: vi.fn(),
  }),
  useExistingConversationProjection: () => ({
    sessionId: "",
    rows: [],
    turns: projectionState.turns,
    ready: projectionState.ready,
    hasRows: projectionState.turns.length > 0,
    streaming: projectionState.streaming,
    connection: "idle",
    error: null,
    sessionState: controlState.hasControl
      ? { control: { canStop: controlState.canStop } }
      : projectionState.sessionState,
    hasOlder: false,
    loadingOlder: false,
    reload: vi.fn(),
    loadOlder: vi.fn(),
  }),
}));

vi.mock("./useWorkspacePanels", () => ({
  MIN_LEFT_WIDTH: 24,
  MAX_LEFT_WIDTH: 56,
  // 库把裸数字当像素，尺寸 prop 必须是百分比字符串；这里照搬真实实现。
  panelPercent: (percent: number) => `${percent}%`,
  // defaultSize 必须是常量：绑定拖拽中的宽度会让布局被重置、分隔条拖不动。
  CHAT_PANEL_DEFAULT_SIZE: "50%",
  useWorkspacePanels: () => ({
    leftPanelWidth: 50,
    isLeftCollapsed: false,
    isRightCollapsed: workspaceLayoutState.rightCollapsed,
    isFocusMode: false,
    setIsLeftCollapsed: vi.fn(),
    setIsRightCollapsed: vi.fn(),
    setIsFocusMode: vi.fn(),
    toggleLeftPanel: vi.fn(),
    toggleRightPanel: vi.fn(),
    toggleFocusMode: vi.fn(),
    exitFocusMode: vi.fn(),
    handleLayoutChange: vi.fn(),
    notifyResizeEnd: vi.fn(),
  }),
}));

const PRODUCT: CHAT.Product = {
  type: "task",
  name: "通用任务",
  placeholder: "请输入问题",
  img: "icon-task",
  color: "text-brand",
};

function createConversation(): CHAT.ConversationHistory {
  return {
    id: "conversation-control",
    sessionId: "session-control",
    title: "控制态会话",
    productType: "task",
    collaborationMode: "normal",
    createdAt: Date.now(),
    updatedAt: Date.now(),
    chatTitle: "",
  } as unknown as CHAT.ConversationHistory;
}

describe("ChatView layout", () => {
  beforeEach(() => {
    controlState.hasControl = false;
    controlState.canStop = false;
    controlState.loading = false;
    controlState.stop.mockClear();
    projectionState.ready = false;
    projectionState.turns = [];
    projectionState.sessionState = null;
    projectionState.streaming = false;
  });

  it("deep think conversation keeps structured input mode props in chat view", () => {
    generalInputMock.mockClear();

    const product: CHAT.Product = {
      type: "task",
      name: "通用任务",
      placeholder: "请输入问题",
      img: "icon-html",
      color: "text-[#29CC29]",
    };

    const conversation = {
      id: "conversation-2",
      sessionId: "session-2",
      title: "深度思考会话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal"
        }}
        product={product}
        conversation={conversation}
        onConversationChange={vi.fn()}
      />
    );

    const lastCall = generalInputMock.mock.calls[generalInputMock.mock.calls.length - 1]?.[0];
    expect(lastCall).toMatchObject({
      product: expect.objectContaining({ type: "task" }),
      collaborationMode: "normal",
      showBtn: false,
    });
  });

  it("deep research conversation keeps isClusterMode flag in chat view input", () => {
    generalInputMock.mockClear();

    const product: CHAT.Product = {
      type: "task",
      name: "通用任务",
      placeholder: "请输入问题",
      img: "icon-docs",
      color: "text-brand",
    };

    const conversation = {
      id: "conversation-3",
      sessionId: "session-3",
      title: "深度研究会话",
      productType: "task",
      collaborationMode: "cluster",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal"
        }}
        product={product}
        conversation={conversation}
        onConversationChange={vi.fn()}
      />
    );

    const lastCall = generalInputMock.mock.calls[generalInputMock.mock.calls.length - 1]?.[0];
    expect(lastCall).toMatchObject({
      product: expect.objectContaining({ type: "task" }),
      collaborationMode: "cluster",
      showBtn: false,
    });
  });

  it("single panel chat layout keeps the input inside a locked viewport shell", () => {
    generalInputMock.mockClear();

    const product: CHAT.Product = {
      type: "task",
      name: "通用任务",
      placeholder: "请输入问题",
      img: "icon-chat",
      color: "text-brand",
    };

    const conversation = {
      id: "conversation-1",
      sessionId: "session-1",
      title: "测试会话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    const html = renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal"
        }}
        product={product}
        conversation={conversation}
        onConversationChange={vi.fn()}
      />
    );

    expect(html).toContain(
      'class="flex h-full min-h-0 w-full max-w-[980px] flex-col overflow-hidden" id="chat-view"'
    );
    expect(html).toContain(
      'class="shrink-0 bg-cute-bg motion-reduce:translate-none px-4 pb-5 pt-4"'
    );
    expect(html).toContain('max-w-[var(--container-composer)]');
    expect(html).toContain('data-general-input="true"');
    expect(html).toContain('aria-label="展开工作区"');
    expect(html).not.toContain("sticky bottom-0");
  });

  it("首发 FLIP 窗口内底部输入框带 shared layout 身份，窗口外不带", () => {
    const flipHtml = renderToStaticMarkup(
      <ChatView
        inputInfo={{ message: "", collaborationMode: "normal" }}
        product={PRODUCT}
        conversation={createConversation()}
        composerFlipLayoutId="composer-session-control"
        onConversationChange={vi.fn()}
      />
    );
    expect(flipHtml).toContain(
      'data-composer-layout-id="composer-session-control"'
    );

    const plainHtml = renderToStaticMarkup(
      <ChatView
        inputInfo={{ message: "", collaborationMode: "normal" }}
        product={PRODUCT}
        conversation={createConversation()}
        onConversationChange={vi.fn()}
      />
    );
    expect(plainHtml).not.toContain("data-composer-layout-id");
  });

  it("new conversation hides the session files entry until content exists", () => {
    const product: CHAT.Product = {
      type: "task",
      name: "通用任务",
      placeholder: "请输入问题",
      img: "icon-chat",
      color: "text-brand",
    };
    const conversation = {
      id: "conversation-empty",
      sessionId: "session-empty",
      title: "新对话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    const html = renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal",
        }}
        product={product}
        conversation={conversation}
        onConversationChange={vi.fn()}
      />
    );

    expect(html).not.toContain('aria-label="查看当前会话的文件"');
    expect(html).toContain('aria-label="展开工作区"');
  });

  it("collapsed right workspace returns to centered single-chat shell", () => {
    workspaceLayoutState.rightCollapsed = true;
    workspaceLayoutState.showAction = true;

    try {
      const product: CHAT.Product = {
        type: "task",
        name: "通用任务",
        placeholder: "请输入问题",
        img: "icon-chat",
        color: "text-brand",
      };

      const conversation = {
        id: "conversation-collapsed-workspace",
        sessionId: "session-collapsed-workspace",
        title: "折叠工作区会话",
        productType: "task",
        collaborationMode: "normal",
        createdAt: Date.now(),
        updatedAt: Date.now(),
        chatTitle: "",
      } as unknown as CHAT.ConversationHistory;

      const html = renderToStaticMarkup(
        <ChatView
          inputInfo={{
            message: "",
            collaborationMode: "normal",
          }}
          product={product}
          conversation={conversation}
          onConversationChange={vi.fn()}
        />
      );

      expect(html).toContain('data-workspace-open="false"');
      expect(html).toContain("cute-single-chat-shell");
      // 工作区实例要跨会话保活，所以即使当前收敛为单栏，面板节点也只折叠、
      // 不卸载；居中的视觉断言仍落在会话列自身上。
      expect(html).toMatch(/class="[^"]*max-w-\[980px\][^"]*" id="chat-view"/);
      expect(html).toContain('data-workspace-collapsed="true"');
    } finally {
      workspaceLayoutState.rightCollapsed = false;
      workspaceLayoutState.showAction = false;
    }
  });

  it("keeps desktop actions in chat and leaves the live preview to the workspace tab model", () => {
    const desktopUrl = "https://desktop.test/vnc.html?autoconnect=1";
    projectionState.ready = true;
    projectionState.turns = [
      {
        key: "turn-desktop-control",
        turnId: "turn-desktop-control",
        runId: "request-desktop-control",
        rows: [
          {
            protocolVersion: "3.0",
            rowId: "hitl:control-1",
            entityId: "hitl:control-1",
            sessionId: "session-desktop-control",
            runId: "request-desktop-control",
            turnId: "turn-desktop-control",
            kind: "hitl",
            status: "WAITING_INPUT",
            orderKey: 1,
            createdAt: "2026-12-17T09:00:00Z",
            updatedAt: "2026-12-17T09:00:00Z",
            payload: {
              interactionType: "desktop_control",
              controlId: "control-1",
              reason: "请检查桌面页面",
              streamUrl: desktopUrl,
              hitlStatus: "pending",
            },
          },
        ],
        runStatus: "WAITING_INPUT",
        status: "WAITING_INPUT",
        outcome: "waiting_input",
      },
    ];
    projectionState.sessionState = {
      control: { canStop: false },
      pendingInteractions: [
        {
          rowId: "hitl:control-1",
          interactionType: "desktop_control",
          runId: "request-desktop-control",
          turnId: "turn-desktop-control",
          createdAt: "2026-12-17T09:00:00Z",
        },
      ],
    };
    const conversation = {
      id: "conversation-desktop-control",
      sessionId: "session-desktop-control",
      title: "桌面控制会话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    const html = renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal",
        }}
        conversation={conversation}
        onConversationChange={vi.fn()}
      />
    );

    const actionsIndex = html.indexOf('data-testid="hitl-dock-desktop"');

    expect(actionsIndex).toBeGreaterThanOrEqual(0);
    expect(html).toContain("在工作区查看");
    expect(html).toContain("我已完成");
    expect(html.match(/data-testid="desktop-control-card"/g)).toHaveLength(1);
    // 审批交接只保留 HeightTransition 高度+淡入，不叠加升起动画（动效计划 5.3）。
    expect(html).not.toContain("cute-approval-enter");
    expect(html).toContain('data-testid="desktop-control-tool-row"');
    // 桌面预览不再由 ChatView 以绝对定位 iframe 覆盖 ActionView；
    // 真正的预览由 ActionView 的 desktop tab 承载。
    expect(html).not.toContain('data-testid="desktop-preview-panel"');
    expect(html).not.toContain('title="E2B 桌面实时预览"');
    expect(html).not.toContain(`src="${desktopUrl}"`);
  });

  it("passes projection streaming state through to an unfinished cute-ui block", () => {
    projectionState.ready = true;
    projectionState.streaming = true;
    projectionState.turns = [
      {
        key: "turn-streaming-cute-ui",
        turnId: "turn-streaming-cute-ui",
        runId: "request-streaming-cute-ui",
        rows: [
          {
            protocolVersion: "3.0",
            rowId: "assistant:streaming-cute-ui",
            entityId: "assistant:streaming-cute-ui",
            sessionId: "session-streaming-cute-ui",
            runId: "request-streaming-cute-ui",
            turnId: "turn-streaming-cute-ui",
            kind: "assistantText",
            status: "RUNNING",
            orderKey: 1,
            createdAt: "2026-12-17T09:00:00Z",
            updatedAt: "2026-12-17T09:00:00Z",
            payload: {
              text: "```cute-ui\n<div>",
              phase: "answer",
            },
          },
        ],
        runStatus: "RUNNING",
        status: "RUNNING",
        outcome: "running",
      },
    ];

    const html = renderToStaticMarkup(
      <ChatView
        inputInfo={{ message: "", collaborationMode: "normal" }}
        conversation={
          {
            id: "conversation-streaming-cute-ui",
            sessionId: "session-streaming-cute-ui",
            title: "流式智能界面",
            productType: "task",
            collaborationMode: "normal",
            createdAt: Date.now(),
            updatedAt: Date.now(),
            chatTitle: "",
          } as unknown as CHAT.ConversationHistory
        }
        onConversationChange={vi.fn()}
      />
    );

    expect(html).toContain('data-cute-ui-streaming="true"');
  });

  it("read-only chat view hides the input while keeping the transcript shell", () => {
    generalInputMock.mockClear();

    const product: CHAT.Product = {
      type: "task",
      name: "通用任务",
      placeholder: "请输入问题",
      img: "icon-chat",
      color: "text-brand",
    };

    const conversation = {
      id: "conversation-readonly-1",
      sessionId: "session-readonly-1",
      title: "只读会话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
    } as unknown as CHAT.ConversationHistory;

    const html = renderToStaticMarkup(
      <ChatView
        inputInfo={{
          message: "",
          collaborationMode: "normal"
        }}
        product={product}
        conversation={conversation}
        readOnly
        onConversationChange={vi.fn()}
      />
    );

    expect(html).toContain('id="chat-view"');
    expect(html).toContain("正在加载会话轨迹");
    expect(html).not.toContain('<div data-general-input="true">input</div>');
    expect(generalInputMock).not.toHaveBeenCalled();
  });

  it("control.canStop=true 时即使已有助手正文也保留停止按钮", () => {
    controlState.hasControl = true;
    controlState.canStop = true;
    controlState.loading = false;
    generalInputMock.mockClear();

    renderToStaticMarkup(
      <ChatView
        inputInfo={{ message: "", collaborationMode: "normal" }}
        product={PRODUCT}
        conversation={createConversation()}
        onConversationChange={vi.fn()}
      />
    );

    const lastCall =
      generalInputMock.mock.calls[generalInputMock.mock.calls.length - 1]?.[0];
    expect(lastCall).toMatchObject({ busy: true });
    expect(typeof lastCall?.onStop).toBe("function");
    expect(typeof lastCall?.onInject).toBe("function");
  });

  it("control.canStop=false 时停止按钮消失，不被 streamLoading 拉回 busy", () => {
    controlState.hasControl = true;
    controlState.canStop = false;
    controlState.loading = true;
    generalInputMock.mockClear();

    renderToStaticMarkup(
      <ChatView
        inputInfo={{ message: "", collaborationMode: "normal" }}
        product={PRODUCT}
        conversation={createConversation()}
        onConversationChange={vi.fn()}
      />
    );

    const lastCall =
      generalInputMock.mock.calls[generalInputMock.mock.calls.length - 1]?.[0];
    expect(lastCall).toMatchObject({ busy: false });
    expect(lastCall?.onStop).toBeUndefined();
    expect(lastCall?.onInject).toBeUndefined();
  });
});
