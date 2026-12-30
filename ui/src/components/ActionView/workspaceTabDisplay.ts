import {
  fileKindBadge,
  resolveFileExtension,
  resolveFileKind,
} from "@/utils/fileKind";
import {
  formatDiffStats,
  patchDiffStats,
} from "@/components/Dialogue/tools/toolDiff";
import { sourceTabMeta, type CodeViewerSource } from "@/lib/codeViewerSource";
import {
  isAgentTab,
  isDesktopTab,
  isSessionTab,
  isSessionTreeTab,
  isSourceTab,
  isTaskTab,
  isWorkspaceHomeTab,
  workspaceTabKey,
  type WorkspaceFileItem,
  type WorkspaceTab,
} from "./workspaceFiles";

/**
 * tab 的展示解析 —— **tab 条与「标签页列表」浮层共用这一份**。
 *
 * 两处各写一遍是上一版的隐患：条上是「徽章 + 标题」，浮层里如果自己再判一次
 * `isAgentTab`，加一种 tab 类型时就会漏改一处（条上有图标、列表里没有）。
 *
 * 这里是**纯数据**（图标只出 spec，不渲染 JSX），渲染在 `WorkspaceTabIcon.tsx`：
 * 文件既导出组件又导出普通函数会让 react-refresh 失效。
 */

/** 图标规格：文件类型角标，或 lucide 字形 */
export type WorkspaceTabIconSpec =
  | { kind: "badge"; badge: string }
  | {
      kind: "glyph";
      glyph: "bot" | "list-tree" | "activity" | "monitor" | "folder";
    };

export type WorkspaceTabDisplay = {
  key: string;
  title: string;
  icon: WorkspaceTabIconSpec;
  /** 搜索兜底：路径 / 副标题（权重 40） */
  hint?: string;
  /**
   * 同名消歧的目录段（仅同名时有）：渲染在标题**前**且 shrink-0，
   * 已按文字预算做尾部截断（`…30b`）。旧版把目录拼成标题后缀
   * （report.md · docs），tab 一截断区分信息先没，等于没区分。
   */
  directory?: string;
  /** 搜索兜底：类型词（权重 20） */
  typeHint?: string;
  /** patch tab 的 `+A −B`；无则空串 */
  diffBadge?: string;
};

/** source tab 的类型词，供搜索时按「补丁 / 文本」找 */
const SOURCE_TYPE_LABEL: Record<CodeViewerSource["type"], string> = {
  file: "文件",
  patch: "补丁",
  text: "文本",
  image: "图片",
};

export function resolveWorkspaceTabDisplay(tab: WorkspaceTab): WorkspaceTabDisplay {
  const key = workspaceTabKey(tab);

  if (isWorkspaceHomeTab(tab)) {
    return {
      key,
      title: "工作区",
      icon: {
        kind: "glyph",
        glyph: "folder",
      },
      typeHint: "工作区",
      diffBadge: "",
    };
  }

  if (isSessionTreeTab(tab)) {
    return {
      key,
      title: "会话树",
      icon: {
        kind: "glyph",
        glyph: "list-tree",
      },
      typeHint: "会话树",
      diffBadge: "",
    };
  }

  if (isSessionTab(tab)) {
    return {
      key,
      title: tab.title || "会话预览",
      icon: {
        kind: "glyph",
        glyph: "list-tree",
      },
      typeHint: "会话轨迹",
      diffBadge: "",
    };
  }

  if (isAgentTab(tab)) {
    return {
      key,
      title: tab.title || "子智能体",
      icon: {
        kind: "glyph",
        glyph: "bot",
      },
      hint: tab.subagentType,
      typeHint: "子智能体",
      diffBadge: "",
    };
  }

  if (isDesktopTab(tab)) {
    return {
      key,
      title: tab.title || "桌面预览",
      icon: {
        kind: "glyph",
        glyph: "monitor",
      },
      typeHint: "桌面",
      diffBadge: "",
    };
  }

  if (isSourceTab(tab)) {
    const meta = sourceTabMeta(tab.source);
    // 图标按**文件类型**取（patch 是 `foo.ts` 的补丁，就还显示 ts 的角标），
    // 变更量单独走 diffBadge —— 对齐 ZCode `SidePaneTabTrigger.tsx:250-254`。
    const kind = resolveFileKind(undefined, meta.title);
    const stats =
      tab.source.type === "patch" ? patchDiffStats(tab.source.patch) : null;
    return {
      key,
      title: meta.title,
      icon: {
        kind: "badge",
        badge: fileKindBadge(kind),
      },
      hint: meta.subtitle,
      typeHint: SOURCE_TYPE_LABEL[tab.source.type],
      diffBadge: stats ? formatDiffStats(stats) : "",
    };
  }

  // 任务预览 tab：它没有文件身份，**不能**落到下面的文件分支被当成无扩展名文件。
  // 图标用 activity 字形（执行过程），工具名进 hint 供浮层搜索。
  if (isTaskTab(tab)) {
    return {
      key,
      title: tab.title || "任务预览",
      icon: {
        kind: "glyph",
        glyph: "activity",
      },
      hint: tab.fallbackItem.toolName || undefined,
      typeHint: "任务",
      diffBadge: "",
    };
  }

  const file = tab as WorkspaceFileItem;
  const kind = resolveFileKind(file.type, file.name);
  return {
    key,
    title: file.name || "未命名文件",
    icon: {
      kind: "badge",
      badge: fileKindBadge(kind),
    },
    hint: file.relativePath || file.originFileName,
    typeHint: resolveFileExtension(file.type, file.name),
    diffBadge: "",
  };
}

/** 目录段的文字预算：先给图标、关闭区与文件名留位，目录只占这一截。 */
export const TAB_DIRECTORY_MAX_LENGTH = 14;

/**
 * 长目录按尾部截断：区分信息通常在尾部（`…30b` / `…30c`），
 * 从头截断（CSS ellipsis）恰好把区分段切掉。尾部先对齐到
 * 分隔符边界，避免留下半个词。
 */
export function truncateTabDirectory(
  directory: string,
  maxLength: number = TAB_DIRECTORY_MAX_LENGTH
): string {
  if (directory.length <= maxLength) {
    return directory;
  }
  const tail = directory.slice(-(maxLength - 1));
  const separator = tail.search(/[-_/]/);
  const kept =
    separator >= 0 && tail.length - separator - 1 >= 2
      ? tail.slice(separator + 1)
      : tail;
  return `…${kept}`;
}

/**
 * 标题拆主干 / 扩展名：渲染时扩展名 shrink-0 保留，
 * 截断只吃主干，`report.md` 不会被截成 `repo…` 丢掉类型。
 */
export function splitWorkspaceTabTitle(title: string): {
  stem: string;
  extension: string;
} {
  const dot = title.lastIndexOf(".");
  if (dot <= 0) {
    return { stem: title, extension: "" };
  }
  const extension = title.slice(dot);
  if (extension.length > 12 || /\s/.test(extension)) {
    return { stem: title, extension: "" };
  }
  return { stem: title.slice(0, dot), extension };
}

/**
 * 同名标签目录区分：两个 report.md 并排时目录单独成段前置
 * （docs/report.md 的 docs 段完整可见、文件名尾部可截断），
 * 唯一标题不带目录段。hint 保留完整路径供 tooltip / 搜索。
 * 父目录仍撞名时目录段退到更完整的父路径（a/docs vs b/docs），
 * 路径也相同时加序号。
 */
export function disambiguateWorkspaceTabDisplays(
  displays: WorkspaceTabDisplay[]
): WorkspaceTabDisplay[] {
  const titleCounts = new Map<string, number>();
  for (const display of displays) {
    const key = display.title.toLowerCase();
    titleCounts.set(key, (titleCounts.get(key) ?? 0) + 1);
  }
  // 同名组内先算各自父路径段，目录段取能区分同组的最短后缀。
  const parentParts = displays.map((display) => {
    const hintPath = (display.hint || "").replace(/\\/g, "/");
    const parts = hintPath.split("/").filter(Boolean);
    if (parts.length && parts[parts.length - 1] === display.title) {
      parts.pop();
    }
    return parts;
  });
  const rawDirectories = displays.map((display, index) => {
    if ((titleCounts.get(display.title.toLowerCase()) ?? 0) < 2) {
      return "";
    }
    const parts = parentParts[index];
    const siblings = displays
      .map((other, otherIndex) => ({ other, otherIndex }))
      .filter(
        ({ other, otherIndex }) =>
          otherIndex !== index &&
          other.title.toLowerCase() === display.title.toLowerCase()
      );
    let directory = "";
    for (let depth = 1; depth <= parts.length; depth += 1) {
      const candidate = parts.slice(-depth).join("/");
      const collides = siblings.some(({ otherIndex }) => {
        const otherParts = parentParts[otherIndex];
        return (
          otherParts.slice(-depth).join("/").toLowerCase() ===
          candidate.toLowerCase()
        );
      });
      directory = candidate;
      if (!collides) break;
    }
    return directory || "根目录";
  });
  // 文字预算：目录段按尾部截断，不许把文件名挤没；尾部仍撞名时
  // 补上首段（alpha…shared-tail），而不是只靠序号区分。
  const labels = rawDirectories.map((raw) =>
    raw ? truncateTabDirectory(raw) : ""
  );
  const colliding = new Set(
    displays
      .map((display, index) => ({ display, index }))
      .filter(
        ({ display, index }) =>
          labels[index].startsWith("…") &&
          displays.some(
            (other, otherIndex) =>
              otherIndex !== index &&
              other.title.toLowerCase() === display.title.toLowerCase() &&
              labels[otherIndex].toLowerCase() ===
                labels[index].toLowerCase()
          )
      )
      .map(({ index }) => index)
  );
  displays.forEach((_display, index) => {
    const raw = rawDirectories[index];
    if (!raw || !colliding.has(index)) {
      return;
    }
    const head = raw.split(/[-_/]/)[0];
    if (head && !labels[index].includes(head)) {
      labels[index] = `${head}${labels[index]}`;
    }
  });
  const used = new Set<string>();
  return displays.map((display, index) => {
    if ((titleCounts.get(display.title.toLowerCase()) ?? 0) < 2) {
      return display;
    }
    const baseLabel = labels[index];
    let unique = baseLabel;
    let suffix = 2;
    while (used.has(`${display.title}|${unique}`.toLowerCase())) {
      unique = `${baseLabel} · ${suffix}`;
      suffix += 1;
    }
    used.add(`${display.title}|${unique}`.toLowerCase());
    return { ...display, directory: unique };
  });
}
