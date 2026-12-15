import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";

import ChatView from "./index";

const controlState = vi.hoisted(() => ({
  hasControl: false,
  canStop: false,
  loading: false,
  stop: vi.fn(),
}));

vi.mock("motion/react", () => ({
  motion: {div: ({ children, ...props }: any) => <div {...props}>{children}</div>,},
  AnimatePresence: ({ children }: any) => <>{children}</>,
}));

vi.mock("@/utils/querySSE", () => ({default: vi.fn(),}));

vi.mock("@/components/Dialogue/Timeline", () => ({
  ToolItem: () => null,
}));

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

const workspaceLayoutState = vi.hoisted(() => ({
  rightCollapsed: false,
  showAction: false,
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

vi.mock("lucide-react", () => ({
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
    turns: [],
    ready: false,
    hasRows: false,
    streaming: false,
    connection: "idle",
    error: null,
    sessionState: controlState.hasControl
      ? { control: { canStop: controlState.canStop } }
      : null,
    hasOlder: false,
    loadingOlder: false,
    reload: vi.fn(),
    loadOlder: vi.fn(),
  }),
  useExistingConversationProjection: () => ({
    sessionId: "",
    rows: [],
    turns: [],
    ready: false,
    hasRows: false,
    streaming: false,
    connection: "idle",
    error: null,
    sessionState: controlState.hasControl
      ? { control: { canStop: controlState.canStop } }
      : null,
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

function createConversationWithResponse(
  response: string
): CHAT.ConversationHistory {
  return {
    id: "conversation-control",
    sessionId: "session-control",
    title: "控制态会话",
    productType: "task",
    collaborationMode: "normal",
    createdAt: Date.now(),
    updatedAt: Date.now(),
    chatTitle: "",
    chatList: [
      {
        sessionId: "session-control",
        requestId: "req-control",
        query: "继续执行",
        files: [],
        forceStop: false,
        multiAgent: {},
        loading: false,
        tasks: [],
        response,
      },
    ],
    dataChatList: [],
  } as unknown as CHAT.ConversationHistory;
}

describe("ChatView layout", () => {
  beforeEach(() => {
    controlState.hasControl = false;
    controlState.canStop = false;
    controlState.loading = false;
    controlState.stop.mockClear();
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
      chatList: [
        {
          sessionId: "session-2",
          requestId: "req-2",
          query: "帮我分析这个需求",
          files: [],
          forceStop: false,
          multiAgent: {},
          loading: false,
          tasks: [],
          response: "好的",
        },
      ],
      dataChatList: [],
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
      chatList: [
        {
          sessionId: "session-3",
          requestId: "req-3",
          query: "帮我做行业调研",
          files: [],
          forceStop: false,
          multiAgent: {},
          loading: false,
          tasks: [],
          response: "好的",
        },
      ],
      dataChatList: [],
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
      chatList: [
        {
          sessionId: "session-1",
          requestId: "req-1",
          query: "你好",
          files: [],
          forceStop: false,
          multiAgent: {},
          loading: false,
          tasks: [],
          response: "你好",
        },
      ],
      dataChatList: [],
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
      'class="shrink-0 bg-[var(--color-bg)] motion-reduce:translate-none pb-5 pt-4"'
    );
    expect(html).toContain('data-general-input="true"');
    expect(html).toContain('aria-label="展开工作区"');
    expect(html).not.toContain("sticky bottom-0");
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
      chatList: [],
      dataChatList: [],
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
        chatList: [],
        dataChatList: [],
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
    const conversation = {
      id: "conversation-desktop-control",
      sessionId: "session-desktop-control",
      title: "桌面控制会话",
      productType: "task",
      collaborationMode: "normal",
      createdAt: Date.now(),
      updatedAt: Date.now(),
      chatTitle: "",
      chatList: [
        {
          sessionId: "session-desktop-control",
          requestId: "request-desktop-control",
          query: "在桌面中打开页面",
          files: [],
          forceStop: false,
          multiAgent: {},
          loading: false,
          tasks: [[
            {
              id: "desktop-task-1",
              messageId: "control-1",
              messageType: "desktop_control",
              reason: "请检查桌面页面",
              controlId: "control-1",
              streamUrl: desktopUrl,
              status: "pending",
            },
          ]],
          response: "",
        },
      ],
      dataChatList: [],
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
    // 桌面预览不再由 ChatView 以绝对定位 iframe 覆盖 ActionView；
    // 真正的预览由 ActionView 的 desktop tab 承载。
    expect(html).not.toContain('data-testid="desktop-preview-panel"');
    expect(html).not.toContain('title="E2B 桌面实时预览"');
    expect(html).not.toContain(`src="${desktopUrl}"`);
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
      chatList: [
        {
          sessionId: "session-readonly-1",
          requestId: "req-readonly-1",
          query: "展示历史消息",
          files: [],
          forceStop: false,
          multiAgent: {},
          loading: false,
          tasks: [],
          response: "这是历史回复",
        },
      ],
      dataChatList: [],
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
        conversation={createConversationWithResponse("中间回复")}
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
        conversation={createConversationWithResponse("最终回复")}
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
