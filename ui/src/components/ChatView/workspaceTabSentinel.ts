/**
 * 工作区是否可以安全占位。
 *
 * `workspaceOpenRequested` 不能丢：用户点击文件后，父级会先清掉 pending，
 * ActionView 随后才异步上报 `openTabs > 0`。这中间必须继续挂载工作区，
 * 否则 ActionView 会被卸载，刚消费掉的文件 tab 也一起消失。
 */
export function hasWorkspaceSurface(params: {
  workspaceHasTabs: boolean;
  hasPendingOpenIntent: boolean;
  workspaceOpenRequested: boolean;
  hasOpenRequestedPlan: boolean;
}): boolean {
  return (
    params.workspaceHasTabs ||
    params.hasPendingOpenIntent ||
    params.workspaceOpenRequested ||
    params.hasOpenRequestedPlan
  );
}

/**
 * 流式「自动跟随」（原「动态」模式）是否应当展开工作区并开一个真实任务 tab。
 *
 * 工作区没有预览 tab 时展示工作区首页兜底，但旧的 `showAction`（流里出现了值得
 * 看的任务）仍不能单独当展开条件 —— 自动跟随必须**同时**开一个真实 tab。
 * 而开 tab 有代价（抢焦点、堆 tab），所以闸门要写清楚：
 *
 * - `workspaceVisible`：工作区已经可见 → 不动（不抢用户正在看的 tab，也不堆 tab）；
 * - `userClosedWorkspace`：本轮用户手动关过 → 不弹回；
 * - `hasTabs`：还有 tab → 工作区本来就该在，不需要自动跟随兜底；
 * - `showAction` / `hasLiveTask`：流式意图 + 真的拿到了可渲染任务。
 */
export function shouldAutoFollowWorkspaceTask(params: {
  workspaceVisible: boolean;
  showAction: boolean;
  hasLiveTask: boolean;
  userClosedWorkspace: boolean;
  hasTabs: boolean;
  /** 只有本轮流式运行中才自动跟随；历史会话靠文件清单预览入口，不抢面板。 */
  streamLoading: boolean;
  /** 任务属于当前（最后一）轮；旧轮任务在切会话/新一轮未投影时不自动开。 */
  isCurrentTurn: boolean;
  /** 内容已就绪（见 isWorkspaceTaskContentReady），没就绪先不开空面板。 */
  contentReady: boolean;
}): boolean {
  const {
    workspaceVisible,
    showAction,
    hasLiveTask,
    userClosedWorkspace,
    hasTabs,
    streamLoading,
    isCurrentTurn,
    contentReady,
  } = params;

  if (workspaceVisible || userClosedWorkspace || hasTabs) {
    return false;
  }
  if (!streamLoading || !isCurrentTurn || !contentReady) {
    return false;
  }
  return showAction && hasLiveTask;
}

/**
 * 自动跟随的内容就绪判定：面板打开时里面必须已有可看的东西。
 *
 * - 主产物文件已进 catalog → 开文件 tab，内容确定；
 * - 任务已成功且 display 有内容 → 开任务 tab；
 * - 深搜 / 浏览器是过程型面板，运行中 display 有内容即可开（回归保护，
 *   不能等终态才开，否则过程面板失去意义）。
 */
export function isWorkspaceTaskContentReady(params: {
  status: string;
  kind?: string;
  displayKind?: string;
  hasPrimaryFile: boolean;
  hasDisplayContent: boolean;
}): boolean {
  if (params.hasPrimaryFile) {
    return true;
  }
  if (!params.hasDisplayContent) {
    return false;
  }
  if (params.status === "ok") {
    return true;
  }
  return params.kind === "deep_search" || params.displayKind === "browser";
}

/**
 * intent 被消费后，工作区是否应清掉粘性打开标志并收起。
 *
 * 必须等 ActionView 在 intent 消费之后上报过一次真实 tab 数
 * （`awaitingTabReport` 为 false 且 `reportedTabCount` 非 null）才判定，
 * 否则会在 tab 还没上报时误收刚打开的面板。tab 为 0 或只剩工作区首页
 * 都算没有内容；用户显式打开的首页除外。
 */
export function shouldCollapseWorkspaceAfterIntent(params: {
  hasPendingOpenIntent: boolean;
  workspaceOpenRequested: boolean;
  explicitHome: boolean;
  awaitingTabReport: boolean;
  reportedTabCount: number | null;
  onlyHomeTab: boolean;
}): boolean {
  if (
    params.hasPendingOpenIntent ||
    !params.workspaceOpenRequested ||
    params.explicitHome ||
    params.awaitingTabReport ||
    params.reportedTabCount === null
  ) {
    return false;
  }
  return params.reportedTabCount === 0 || params.onlyHomeTab;
}

/** 深度研究任务的 messageType：过程阶段开任务 tab，最终报告有文件时开文件 tab。 */
export const DEEP_SEARCH_MESSAGE_TYPE = "deep_search";

/**
 * 自动跟随该开哪种 tab。
 *
 * 「跟随」跟的是**这个任务在展示什么**，不是任务的类型名：
 *
 * - 任务有可预览的主产物（工具写出的文件）→ **文件 tab**。它与任务 tab 渲染的是
 *   同一份内容（`openFileInTab` 用的 `task` 就是产出这个文件的那个任务），但 tab
 *   上显示的是文件名 + 文件类型角标 —— 这正是用户认的那个东西，也正是用户点
 *   「打开文件」会得到的那一个（身份键一致，天然不会出现两个一样的预览）。
 *   开成任务 tab 的话，tab 上会是工具名（比如 `bash`），用户会以为名字错了。
 * - 没有产物（纯工具输出）→ **任务 tab**，标题用工具名。
 *
 * `deep_search` 只有最终 `report` 阶段以产物文件为主体；search / chapter_summary
 * 仍使用自己的过程面板，不能因为中途存在内部检索文件就抢占文件 tab。
 */
export function resolveAutoFollowTabKind(params: {
  messageType?: string;
  resultMessageType?: string;
  toolName?: string;
  hasPrimaryFile: boolean;
}): "file" | "task" {
  // run_sql 的 CSV 是面板内的下载产物，不是主视图；自动打开和点击工具卡
  // 都必须进入问数任务 tab，否则会绕过阶段条与图表。
  if (params.toolName === "run_sql") {
    return "task";
  }
  if (params.messageType === DEEP_SEARCH_MESSAGE_TYPE) {
    return params.resultMessageType === "report" && params.hasPrimaryFile
      ? "file"
      : "task";
  }
  return params.hasPrimaryFile ? "file" : "task";
}

/** 点击任务卡时与自动跟随共用同一条目标判定，避免同一报告打开两种 tab。 */
export function resolveTaskWorkspaceTarget(params: {
  messageType?: string;
  resultMessageType?: string;
  toolName?: string;
  hasPrimaryFile: boolean;
}): "file" | "task" {
  return resolveAutoFollowTabKind(params);
}
