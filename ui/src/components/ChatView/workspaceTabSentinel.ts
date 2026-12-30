import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import {
  findWorkspaceFileByPath,
  workspaceFileKey,
} from "@/components/ActionView/workspaceFiles";
import { normalizeToolDisplayFile } from "@/utils/taskArtifacts";

/**
 * 工作区是否可以安全占位。
 *
 * `workspaceOpenRequested` 不能丢：用户点击文件后，父级会先清掉 pending，
 * ActionView 随后才异步上报 `openTabs > 0`。这中间必须继续挂载工作区，
 * 否则 ActionView 会被卸载，刚消费掉的文件 tab 也一起消失。
 */
export type WorkspacePanelOpenOrigin = "auto" | "explicit" | null;

/**
 * 切会话首帧的面板打开状态。打开状态 state 还停在上一会话时
 * （effect 尚未同步），必须按新会话存档派生，否则上一会话的
 * open 会让新会话 ActionView 以 active 挂载并自动补首页标签，
 * 右侧被文件树顶替、原标签看似消失。同会话沿用当前状态。
 */
export function resolveSessionWorkspaceOpenState(params: {
  stateSessionKey: string;
  sessionKey: string;
  openRequested: boolean;
  homeExplicit: boolean;
  origin: WorkspacePanelOpenOrigin;
  storedOpen: boolean;
}): {
  openRequested: boolean;
  homeExplicit: boolean;
  origin: WorkspacePanelOpenOrigin;
} {
  if (params.stateSessionKey === params.sessionKey) {
    return {
      openRequested: params.openRequested,
      homeExplicit: params.homeExplicit,
      origin: params.origin,
    };
  }
  return {
    openRequested: params.storedOpen,
    homeExplicit: params.storedOpen,
    origin: params.storedOpen ? "explicit" : null,
  };
}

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
  /**
   * 生图/改图产出了新图：即使工作区已可见、已有 tab，也自动切到新图
   * （用户改图就是为了看新图，停在旧图上等于没反馈）。用户手动关过
   * 工作区仍不弹回。
   */
  switchToNewImage?: boolean;
  /**
   * 运行中是否允许自动跟随：只有视觉抢切（生图新图、深搜报告）与
   * 过程面板（深搜过程、浏览器）为 true；普通工具文件运行中不跟随，
   * 等终态展开最终回复文件块第一个文件。
   */
  allowDuringStream?: boolean;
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

  if (userClosedWorkspace) {
    return false;
  }
  if ((workspaceVisible || hasTabs) && !params.switchToNewImage) {
    return false;
  }
  if (!streamLoading || !isCurrentTurn || !contentReady) {
    return false;
  }
  if (!params.allowDuringStream) {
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
 * ActionView 的一次 tab 数上报该如何被宿主采信。
 *
 * 上报必须带 intent 序号，否则无法区分「intent 消费前、tab 还没开出来时
 * 的旧 count」和「消费后的真实 count」：旧 count=0 若在 awaiting 被清掉
 * 之后才被采信，收起闸门会把刚打开的面板收起，用户看到第一次点击
 * 没反应、点第二下才打开。
 *
 * - `pending`：上报生成时 intent 还没被消费，count 是消费前的旧值，
 *   宿主不得采信、不得清 awaiting；
 * - `consumed`：上报生成时该序号的 intent 已被消费，count 是消费后的
 *   真实值，宿主采信并清 awaiting；
 * - `stale`：序号比正在等待的 intent 还旧（或等待中却没有任何序号），
 *   是过期上报，宿主整份忽略；
 * - `untagged`：从未写过 intent 时的普通上报（初始挂载等），采信。
 */
export type WorkspaceTabReportVerdict =
  | "pending"
  | "consumed"
  | "stale"
  | "untagged";

export function resolveWorkspaceTabReport(params: {
  /** 宿主正在等待消费后上报的 intent 序号；0 表示没有在等。 */
  awaitingSeq: number;
  /** 上报生成时 ActionView 仍挂着的 pending intent 序号；无则 0。 */
  pendingIntentSeq: number;
  /** 上报生成时 ActionView 最近已消费的 intent 序号；无则 0。 */
  consumedIntentSeq: number;
}): WorkspaceTabReportVerdict {
  const { awaitingSeq, pendingIntentSeq, consumedIntentSeq } = params;
  if (pendingIntentSeq > 0) {
    return pendingIntentSeq >= awaitingSeq ? "pending" : "stale";
  }
  if (consumedIntentSeq > 0) {
    return consumedIntentSeq >= awaitingSeq ? "consumed" : "stale";
  }
  return awaitingSeq > 0 ? "stale" : "untagged";
}

/**
 * intent 被消费后，工作区是否应清掉粘性打开标志并收起。
 *
 * 必须等 ActionView 在 intent 消费之后上报过一次真实 tab 数
 * （`awaitingTabReport` 为 false 且 `reportedTabCount` 非 null）才判定，
 * 否则会在 tab 还没上报时误收刚打开的面板。宿主只采信带消费序号的
 * 上报（见 `resolveWorkspaceTabReport`），所以这里读到的 count 必然是
 * 消费后的真实值。tab 为 0 或只剩工作区首页都算没有内容；用户显式
 * 打开的首页除外。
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

/** 任务主产物的解析结果：能开文件 tab 的文件对象 + 跨类型去重身份。 */
export type TaskPrimaryFile = {
  /** 可直接开文件 tab 的产物；catalog 未命中且没有可读 URL 时为 undefined。 */
  file?: CHAT.TFile;
  /**
   * 主产物身份，口径与文件 tab 的 `workspaceFileKey` 一致：优先 catalog
   * 命中文件的 key；catalog 未命中时退回工具声明路径的归一结果，与点
   * 产物图片走 `normalizeToolDisplayFile` 得到的相对路径同口径。
   */
  primaryFileKey?: string;
  /** deep_search 阶段（display 未给时按运行态推导）；非深搜为 undefined。 */
  deepSearchStage?: string;
};

/**
 * 解析一个任务的主产物：点击工具卡与流式自动跟随共用。
 *
 * - artifacts 类（生图 / canvas_publish / 文件生成）：`item.files[0]`；
 * - table 类（run_sql 问数）：`display.file` 的 CSV，它是面板内下载
 *   产物，任务 tab 仍是主视图（见 `resolveTaskWorkspaceTarget`），但
 *   身份要记录，否则再开 CSV 文件 tab 会与任务 tab 重复；
 * - deep_search：只有最终 `report` 阶段以报告文件为主体，过程阶段
 *   不认主产物，避免内部检索文件抢占过程面板；报告文件由宿主按
 *   rowId 匹配后传入（`deepSearchReportFile`）。
 *
 * display.path 是 homePath 身份，经 `findWorkspaceFileByPath` 在
 * 会话产物 catalog 里精确命中；宿主绝对路径 / cwd 相对旧路径不猜。
 */
export function resolveTaskPrimaryFile(params: {
  item: WorkspaceItem;
  catalogFiles: CHAT.TFile[];
  deepSearchReportFile?: CHAT.TFile;
}): TaskPrimaryFile {
  const { item, catalogFiles, deepSearchReportFile } = params;
  const display = item.display;
  const deepSearchStage =
    display.kind === "deep_search"
      ? display.stage || (item.status === "running" ? "extend" : "report")
      : undefined;

  if (display.kind === "deep_search") {
    if (deepSearchStage !== "report" || !deepSearchReportFile) {
      return { deepSearchStage };
    }
    const catalogHit = findWorkspaceFileByPath(
      catalogFiles,
      deepSearchReportFile.relativePath ||
        deepSearchReportFile.originFileName ||
        deepSearchReportFile.name
    ) as CHAT.TFile | undefined;
    const file =
      catalogHit && !catalogHit.missing ? catalogHit : deepSearchReportFile;
    return {
      file,
      primaryFileKey: workspaceFileKey(file) || undefined,
      deepSearchStage,
    };
  }

  const declaredPath =
    item.files[0]?.path ||
    item.files[0]?.name ||
    (display.kind === "table"
      ? display.file?.relativePath || display.file?.path || display.file?.name
      : undefined);
  if (!declaredPath) {
    return { deepSearchStage };
  }

  const catalogHit = findWorkspaceFileByPath(catalogFiles, declaredPath) as
    | CHAT.TFile
    | undefined;
  if (catalogHit && !catalogHit.missing) {
    return {
      file: catalogHit,
      primaryFileKey: workspaceFileKey(catalogHit) || undefined,
      deepSearchStage,
    };
  }

  // catalog 还没追上：table 的 display.file 自带可读 URL，可以直接开
  // 文件 tab；artifacts 的 item.files 已剥掉 URL，只能先开任务 tab，
  // 但 primaryFileKey 必须照常记录，之后点产物图片开出的文件 tab
  // 才能靠 upsertWorkspaceTab 顶替它，而不是并存两个。
  const fallbackFile =
    display.kind === "table" && display.file?.url
      ? normalizeToolDisplayFile(display.file) ?? undefined
      : undefined;
  return {
    file: fallbackFile,
    primaryFileKey:
      (fallbackFile
        ? workspaceFileKey(fallbackFile)
        : workspaceFileKey({
            relativePath: declaredPath,
            name: declaredPath,
            url: "",
            downloadUrl: "",
          })) || undefined,
    deepSearchStage,
  };
}
