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
}): boolean {
  const {
    workspaceVisible,
    showAction,
    hasLiveTask,
    userClosedWorkspace,
    hasTabs,
  } = params;

  if (workspaceVisible || userClosedWorkspace || hasTabs) {
    return false;
  }
  return showAction && hasLiveTask;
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
