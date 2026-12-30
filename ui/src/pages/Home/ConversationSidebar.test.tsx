import { renderToStaticMarkup } from "react-dom/server";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it } from "vitest";

import ConversationSidebar, {
  applyWaitingTitleBadge,
  areSessionRowPropsEqual,
  sessionStatusDot,
  sidebarRowStateClassName,
} from "./ConversationSidebar";

const baseSession = {
  sessionId: "session-tree-1",
  title: "会话树测试",
  status: "SUCCESS",
  latestQueryText: "测试问题",
  runCount: 1,
  finishedRunCount: 1,
  failedRunCount: 0,
  startedAt: "2026-01-01T00:00:00",
  lastActiveAt: "2026-01-01T00:00:00",
};

function renderSidebarWithSession(
  overrides: Partial<typeof baseSession & { subSessionCount: number | null }>
) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <ConversationSidebar
        activeView="chat"
        recentSessions={[{ ...baseSession, ...overrides }]}
        recentSessionsLoading={false}
        recentSessionsLoadingMore={false}
        recentSessionsHasMore={false}
        searchResults={null}
        searchLoading={false}
        onSearchSessions={() => {}}
        canOpenTaskFiles
        user={null}
        onNewChat={() => {}}
        onSelectSession={() => {}}
        onLoadMoreRecentSessions={() => {}}
        onChangeView={() => {}}
        onManageFeaturedConversation={() => {}}
        onLogout={() => {}}
      />
    </MemoryRouter>
  );
}

function hasNestedButton(html: string): boolean {
  let depth = 0;
  for (const match of html.matchAll(/<(\/?)button\b[^>]*>/g)) {
    depth += match[1] ? -1 : 1;
    if (depth > 1) {
      return true;
    }
  }
  return false;
}

describe("applyWaitingTitleBadge", () => {
  it("prefixes the waiting count and restores the base title at zero", () => {
    expect(applyWaitingTitleBadge("Cute", 2)).toBe("(2) Cute");
    expect(applyWaitingTitleBadge("(2) Cute", 3)).toBe("(3) Cute");
    expect(applyWaitingTitleBadge("(3) Cute", 0)).toBe("Cute");
    expect(applyWaitingTitleBadge("Cute", 0)).toBe("Cute");
  });
});

describe("sessionStatusDot", () => {
  it("完成态是空心绿圈且不带 bg-transparent（防 rail 灰覆盖）", () => {
    for (const status of ["SUCCESS", "COMPLETED"]) {
      const dot = sessionStatusDot({ ...baseSession, status });
      expect(dot.className).toBe("border-success/70");
      expect(dot.className).not.toContain("bg-transparent");
    }
  });

  it("停止/取消/超时是空心橙圈且不带 bg-transparent", () => {
    for (const status of ["CANCELLED", "STOPPED", "TIMEOUT"]) {
      const dot = sessionStatusDot({ ...baseSession, status });
      expect(dot.className).toBe("border-warning/80");
      expect(dot.className).not.toContain("bg-transparent");
    }
    expect(sessionStatusDot({ ...baseSession, status: "TIMEOUT" }).label).toBe(
      "已超时"
    );
  });

  it("PROCESSING 与 RUNNING 同为运行态，空闲保持透明", () => {
    const processing = sessionStatusDot({
      ...baseSession,
      status: "PROCESSING",
    });
    const running = sessionStatusDot({ ...baseSession, status: "RUNNING" });
    expect(processing).toEqual(running);
    expect(processing.label).toBe("运行中");
    expect(sessionStatusDot({ ...baseSession, status: "" }).className).toBe(
      "border-transparent bg-transparent"
    );
  });
});

describe("ConversationSidebar", () => {
  it("renders the featured conversations navigation entry", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ConversationSidebar
          activeView="chat"
          recentSessions={[]}
          recentSessionsLoading={false}
          recentSessionsLoadingMore={false}
          recentSessionsHasMore={false}
          searchResults={null}
          searchLoading={false}
          onSearchSessions={() => {}}
          canOpenTaskFiles
          user={null}
          onNewChat={() => {}}
          onSelectSession={() => {}}
          onLoadMoreRecentSessions={() => {}}
          onChangeView={() => {}}
          onManageFeaturedConversation={() => {}}
          onLogout={() => {}}
        />
      </MemoryRouter>
    );

    expect(html).toContain("精品对话");
    expect(html).toContain("子 Agent");
    expect(html).toContain("工具");
    expect(html).toContain("AI热点");
    expect(html).toContain('href="/hotspot"');
    expect(html).toContain("查看当前会话的文件");
  });

  it("marks WAITING_INPUT sessions with an orange dot, badge and count", () => {
    const html = renderSidebarWithSession({ status: "WAITING_INPUT" });

    expect(html).toContain("会话状态：待处理");
    expect(html).toContain("bg-warning");
    expect(html).toContain("1 待处理");
  });

  it("renders task file panel with back action", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ConversationSidebar
          activeView="chat"
          recentSessions={[]}
          recentSessionsLoading={false}
          recentSessionsLoadingMore={false}
          recentSessionsHasMore={false}
          searchResults={null}
          searchLoading={false}
          onSearchSessions={() => {}}
          canOpenTaskFiles
          user={null}
          sidebarPanel="task-files"
          taskFiles={[]}
          onNewChat={() => {}}
          onSelectSession={() => {}}
          onLoadMoreRecentSessions={() => {}}
          onChangeView={() => {}}
          onManageFeaturedConversation={() => {}}
          onLogout={() => {}}
          onCloseTaskFiles={() => {}}
        />
      </MemoryRouter>
    );

    expect(html).toContain("文件");
    expect(html).toContain("返回");
    expect(html).toContain("当前会话暂无文件");
  });

  it("没有子会话时不展示展开入口", () => {
    const html = renderSidebarWithSession({ subSessionCount: 0 });

    expect(html).not.toContain("展开子会话");
  });

  it("新建会话没有内容时隐藏文件入口", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ConversationSidebar
          activeView="chat"
          recentSessions={[]}
          recentSessionsLoading={false}
          recentSessionsLoadingMore={false}
          recentSessionsHasMore={false}
          searchResults={null}
          searchLoading={false}
          onSearchSessions={() => {}}
          canOpenTaskFiles={false}
          user={null}
          onNewChat={() => {}}
          onSelectSession={() => {}}
          onLoadMoreRecentSessions={() => {}}
          onChangeView={() => {}}
          onManageFeaturedConversation={() => {}}
          onLogout={() => {}}
        />
      </MemoryRouter>
    );

    expect(html).not.toContain("查看当前会话的文件");
  });

  it("有子会话时保留展开入口", () => {
    const html = renderSidebarWithSession({ subSessionCount: 1 });

    expect(html).toContain("展开子会话");
  });

  it("会话行不产生嵌套 button", () => {
    const html = renderSidebarWithSession({ subSessionCount: 1 });

    expect(hasNestedButton(html)).toBe(false);
  });

  it("会话行主体是真 button、展开是兄弟 button，不再 role=button 套娃", () => {
    const html = renderSidebarWithSession({ subSessionCount: 1 });

    expect(html).not.toContain('role="button"');
    expect(html).toMatch(/<button[^>]*aria-label="展开子会话"/);
    expect(html).toMatch(/<button[^>]*aria-label="会话操作"/);
  });

  it("选中会话行带 aria-current，未选中不带", () => {
    const html = renderSidebarWithSessions(
      makeSessions(3),
      "session-virtual-1"
    );

    expect(html.match(/aria-current="true"/g) ?? []).toHaveLength(1);
  });

  it("子会话数量未知时默认不展示展开入口", () => {
    const html = renderSidebarWithSession({ subSessionCount: null });

    expect(html).not.toContain("展开子会话");
  });
});

function makeSessions(count: number) {
  return Array.from({ length: count }, (_, index) => ({
    ...baseSession,
    sessionId: `session-virtual-${index}`,
    title: `虚拟会话-${index}`,
  }));
}

function renderSidebarWithSessions(
  sessions: ReturnType<typeof makeSessions>,
  selectedSessionId?: string
) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <ConversationSidebar
        activeView="chat"
        recentSessions={sessions}
        recentSessionsLoading={false}
        recentSessionsLoadingMore={false}
        recentSessionsHasMore={false}
        searchResults={null}
        searchLoading={false}
        onSearchSessions={() => {}}
        selectedSessionId={selectedSessionId}
        canOpenTaskFiles
        user={null}
        onNewChat={() => {}}
        onSelectSession={() => {}}
        onLoadMoreRecentSessions={() => {}}
        onChangeView={() => {}}
        onManageFeaturedConversation={() => {}}
        onLogout={() => {}}
      />
    </MemoryRouter>
  );
}

describe("ConversationSidebar 收缩/展开双层", () => {
  it("桌面双层常驻交叉淡入：完整栏固定宽裁剪、非激活层 inert", () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ConversationSidebar
          activeView="chat"
          recentSessions={makeSessions(3)}
          recentSessionsLoading={false}
          recentSessionsLoadingMore={false}
          recentSessionsHasMore={false}
          searchResults={null}
          searchLoading={false}
          onSearchSessions={() => {}}
          canOpenTaskFiles
          user={null}
          collapsed
          onToggleCollapsed={() => {}}
          onNewChat={() => {}}
          onSelectSession={() => {}}
          onLoadMoreRecentSessions={() => {}}
          onChangeView={() => {}}
          onManageFeaturedConversation={() => {}}
          onLogout={() => {}}
        />
      </MemoryRouter>
    );

    // 图标栏与完整栏同时在 DOM（交叉淡入 + 列表不卸载保 scrollTop），
    // 完整栏内层固定宽、收缩走 panelClose + ease-drawer。
    expect(html).toContain('data-sidebar-layer="full"');
    expect(html).toContain('data-sidebar-layer="rail"');
    expect(html).toContain("w-[var(--apple-sidebar-width)]");
    expect(html).toContain("duration-[var(--duration-sidebar)]");
    // Tailwind translate-x 走 translate 属性，过渡清单必须包含它，
    // 否则双层偏移瞬跳、只有 opacity 在动（动效计划 6.2）。
    expect(html).toContain("transition-[opacity,transform,translate]");
    expect(html).toContain("ease-[var(--ease-sidebar)]");
    expect(html).toContain('aria-hidden="true"');
  });
});

describe("ConversationSidebar 虚拟化", () => {
  it("会话少时全量渲染，行为与改造前一致", () => {
    const html = renderSidebarWithSessions(
      makeSessions(3),
      "session-virtual-1"
    );

    expect(html).toContain("虚拟会话-0");
    expect(html).toContain("虚拟会话-1");
    expect(html).toContain("虚拟会话-2");
    // 全量模式没有虚拟窗口的绝对定位 wrapper
    expect(html).not.toContain("translateY(");
    // Glide hover 滑块与参考手感行高/按压缩放
    expect(html).toContain('data-sidebar-glide="true"');
    expect(html).toContain("active:scale-[0.98]");
    // 选中高亮直接出现在目标行，只挂一块静态高亮、无平移定位
    expect(html.match(/data-sidebar-active="true"/g) ?? []).toHaveLength(1);
  });

  it("会话多时只渲染可见窗口附近的行", () => {
    const html = renderSidebarWithSessions(makeSessions(200));

    expect(html).toContain("虚拟会话-0");
    // 窗口外（远离首屏）的行不进 DOM
    expect(html).not.toContain("虚拟会话-100");
    expect(html).not.toContain("虚拟会话-199");
    const renderedRows = html.match(/data-session-id=/g) ?? [];
    expect(renderedRows.length).toBeLessThan(60);
    expect(renderedRows.length).toBeGreaterThan(0);
  });

  it("虚拟化选中高亮是容器内单块，不再每行挂块", () => {
    const html = renderSidebarWithSessions(
      makeSessions(200),
      "session-virtual-3"
    );

    expect(
      html.match(/data-sidebar-virtual-active="true"/g) ?? []
    ).toHaveLength(1);
    expect(html).toContain("bg-sidebar-selected");
    // 虚拟选中块以 transform 直接定位，不做平移动画
    expect(html).toMatch(
      /data-sidebar-virtual-active="true"[^>]*style="transform:translateY\(\d+(\.\d+)?px\)"/
    );
  });

  it("选中行在窗口外也被钉住渲染，选中态不丢", () => {
    const html = renderSidebarWithSessions(
      makeSessions(200),
      "session-virtual-199"
    );

    expect(html).toContain("虚拟会话-199");
    expect(html).not.toContain("虚拟会话-100");
  });
});

describe("ConversationSidebar 日期分组与状态圆点", () => {
  it("渲染日期组头、状态圆点，且新建任务入口只剩整行一个", () => {
    const html = renderSidebarWithSession({ subSessionCount: 0 });
    expect(html).toContain("更早");
    expect(html).toContain("会话状态：已完成");
    expect(html.match(/新建任务/g) ?? []).toHaveLength(1);
  });
});

describe("ConversationSidebar hover 底色走 JS 状态", () => {
  it("非选中 hover 上底色，选中态层级不被 hover 覆盖", () => {
    expect(
      sidebarRowStateClassName({ isActive: false, isHovered: true })
    ).toContain("bg-sidebar-hover");
    expect(
      sidebarRowStateClassName({ isActive: false, isHovered: false })
    ).not.toContain("bg-sidebar-hover");
    expect(
      sidebarRowStateClassName({ isActive: true, isHovered: true })
    ).toContain("bg-sidebar-selected");
    expect(
      sidebarRowStateClassName({ isActive: true, isHovered: true })
    ).not.toContain("bg-sidebar-hover");
    // 会话行选中底色由滑动块承担，行本身 hover 也不上底色。
    expect(
      sidebarRowStateClassName({
        isActive: true,
        isHovered: true,
        selectedOnRow: false,
      })
    ).not.toContain("bg-sidebar-");
  });

  it("渲染产物不再依赖被 @media (hover: hover) 门控的 CSS hover 底色", () => {
    const html = renderSidebarWithSessions(makeSessions(3));
    expect(html).not.toContain("hover:bg-sidebar-hover");
  });
});

describe("ConversationSidebar 行 memo 与菜单懒挂载", () => {
  it("右键/更多菜单首次交互前不挂载，行操作按钮仍在", () => {
    const html = renderSidebarWithSessions(makeSessions(3));
    expect(html).not.toContain('data-slot="context-menu"');
    expect(html).not.toContain('data-slot="dropdown-menu"');
    expect(html).not.toContain("设为精品");
    expect(html).toMatch(/<button[^>]*aria-label="会话操作"/);
  });

  it("会话对象换引用但字段不变时行 props 判等，字段变化判不等", () => {
    const sessionTree = {
      expandedIds: new Set<string>(),
      loadingIds: new Set<string>(),
      treeByNode: {},
      isExpanded: () => false,
      isLoading: () => false,
      childrenOf: () => [],
      toggle: () => {},
    };
    const noop = () => {};
    const emptyChildren: never[] = [];
    const makeProps = (session: typeof baseSession) => ({
      session,
      virtualized: false,
      isActive: false,
      isExpanded: false,
      treeOpen: false,
      treeLoading: false,
      treeChildren: emptyChildren,
      renamingDraft: null,
      renameSubmitting: false,
      sessionTree,
      onSelectSession: noop,
      onToggleTree: noop,
      onExpandedChange: noop,
      onManageFeatured: noop,
      onRename: noop,
      onPin: noop,
      onDelete: noop,
      onRenameDraftChange: noop,
      onCommitRename: noop,
      onCancelRename: noop,
    });
    const previous = makeProps({ ...baseSession });
    // 刷新整页替换产生的新对象：字段全同 → 跳过行重渲染。
    expect(
      areSessionRowPropsEqual(previous, makeProps({ ...baseSession }))
    ).toBe(true);
    expect(
      areSessionRowPropsEqual(
        previous,
        makeProps({ ...baseSession, title: "新标题" })
      )
    ).toBe(false);
    expect(
      areSessionRowPropsEqual(
        previous,
        makeProps({ ...baseSession, status: "RUNNING" })
      )
    ).toBe(false);
  });
});
