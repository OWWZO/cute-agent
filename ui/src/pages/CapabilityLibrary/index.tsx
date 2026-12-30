import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { SPRING_SOFT, useMotionConfig } from "@/lib/motion";
import { SearchField } from "@/components/ui/search-field";
import { HighlightText } from "@/components/ui/highlight-text";
import { Spinner } from "@/components/ui/spinner";
import { Skeleton } from "@/components/ui/skeleton";
import { ContentSwap, useListItemMotion } from "@/components/ui/content-swap";
import { Blocks, FileText, FileArchive, Link2, MoreHorizontal, Plus, Pencil, Puzzle, RefreshCcw, Trash2, Upload } from "lucide-react";
import { Switch } from "@/components/ui/switch";
import { confirm } from "@/components/ui/confirm-dialog";
import { InlineError } from "@/components/ui/alert";
import { focusFirstInvalidField, isFormDirty } from "@/lib/formGovernance";
import { handleTablistKeyDown } from "@/lib/tablistKeyboard";
import { toastDeletedWithUndo, toastErrorWithRetry } from "@/lib/toastActions";

import WorkspaceAdminHeader from "@/components/WorkspaceAdminHeader";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import {
  Dialog,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { catalogApi } from "@/services/catalog";
import {
  mcpAdminApi,
  type McpPromptInfo,
  type McpPromptResult,
  type McpRecord,
  type McpRuntimeStatus,
} from "@/services/mcpAdmin";
import {
  skillAdminApi,
  type SkillPackagePreview,
  type SkillRow,
} from "@/services/skillAdmin";
import { toast } from "sonner";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { isAdminUser, useAuth } from "@/stores/auth";

type Props = { embedded?: boolean };

/**
 * 列表缓存（stale-while-revalidate）：切走再回来先画上次数据、后台刷新，
 * 不再每次进能力库都从空白 + 转圈开始。按 readOnly 分开存，权限变了不串。
 */
let capabilityCache: {
  readOnly: boolean;
  skills: SkillRow[];
  mcps: McpRecord[];
} | null = null;

/**
 * 首屏骨架行（P1 同构）：图标 + 两行文本 + 标签行，与真实资源卡同尺寸，
 * 数据回来直接替换不跳版。shimmer 1.2s 走 Skeleton 原语。
 */
function CapabilitySkeletonRows() {
  return (
    <>
      {[72, 56, 64, 48, 68, 52].map((width, index) => (
        <div
          key={index}
          className="workspace-admin-resource-row"
          aria-hidden="true"
        >
          <div className="workspace-admin-resource-main">
            <Skeleton className="workspace-admin-resource-icon shrink-0" />
            <div className="min-w-0 flex-1">
              <Skeleton className="h-3.5" style={{ width: `${width}%` }} />
              <Skeleton className="mt-2 h-3 w-11/12" />
              <div className="mt-2 flex gap-2">
                <Skeleton className="h-5 w-14 rounded-full" />
                <Skeleton className="h-5 w-20 rounded-full" />
              </div>
            </div>
          </div>
        </div>
      ))}
    </>
  );
}

function createDefaultMcpForm(): McpRecord {
  return {
    mcpId: "",
    mcpName: "",
    transportType: "streamable_http",
    transportConfig: '{"baseUri":"http://127.0.0.1:8080/mcp"}',
    clientScope: "SHARED",
    requiredCapabilities: ["TOOLS"],
    cooldownSeconds: 60,
    requestTimeout: 5,
    status: 1,
  };
}

const CapabilityLibrary: CuteType.FC<Props> = ({ embedded }) => {
  const auth = useAuth();
  const readOnly = !isAdminUser(auth.user);
  const [tab, setTab] = useState("skills");
  const [query, setQuery] = useState("");
  const [mcpStatusFilter, setMcpStatusFilter] = useState<
    "all" | "enabled" | "disabled"
  >("all");
  const [togglingMcpId, setTogglingMcpId] = useState<string | null>(null);
  // 最新请求守卫：连点刷新/切换 MCP 时旧响应不覆盖当前列表与 Prompt。
  const refreshSeqRef = useRef(0);
  const promptSeqRef = useRef(0);
  const searchWrapRef = useRef<HTMLDivElement>(null);
  const clearSearchAndFocus = () => {
    setQuery("");
    // 清除按钮随零结果一起消失，焦点回搜索框不落 body。
    requestAnimationFrame(() =>
      searchWrapRef.current?.querySelector("input")?.focus()
    );
  };
  const { reduce } = useMotionConfig();
  const listItem = useListItemMotion();
  const cached =
    capabilityCache?.readOnly === readOnly ? capabilityCache : null;
  const [skills, setSkills] = useState<SkillRow[]>(cached?.skills ?? []);
  const [mcps, setMcps] = useState<McpRecord[]>(cached?.mcps ?? []);
  // 无缓存时首帧就是加载态（骨架），不要先闪一帧「0 个 + 空列表」。
  const [loading, setLoading] = useState(!cached);
  // 加载失败与真空分开：失败保留已有列表/缓存并给重试，不写空缓存。
  const [loadError, setLoadError] = useState<string | null>(null);
  // 搜索筛选：技能按名称/说明/来源，MCP 按名称/id/传输方式；空词全量。
  const filteredSkills = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return skills;
    return skills.filter((s) =>
      [s.name, s.description, s.source].some((field) =>
        field?.toLowerCase().includes(q)
      )
    );
  }, [skills, query]);
  const filteredMcps = useMemo(() => {
    const q = query.trim().toLowerCase();
    return mcps.filter((m) => {
      const enabled = (m.status ?? 1) === 1;
      if (mcpStatusFilter === "enabled" && !enabled) return false;
      if (mcpStatusFilter === "disabled" && enabled) return false;
      if (!q) return true;
      return [m.mcpName, m.mcpId, m.transportType].some((field) =>
        field?.toLowerCase().includes(q)
      );
    });
  }, [mcps, query, mcpStatusFilter]);

  // skill dialogs
  const [pasteOpen, setPasteOpen] = useState(false);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [urlOpen, setUrlOpen] = useState(false);
  const [pasteName, setPasteName] = useState("");
  const [pasteDesc, setPasteDesc] = useState("");
  const [pasteContent, setPasteContent] = useState("");
  const [importUrl, setImportUrl] = useState("");
  const [zipFile, setZipFile] = useState<File | null>(null);
  const [zipPreview, setZipPreview] = useState<SkillPackagePreview | null>(
    null,
  );
  const [parsing, setParsing] = useState(false);
  const [saving, setSaving] = useState(false);

  // mcp form
  const [mcpOpen, setMcpOpen] = useState(false);
  const [mcpForm, setMcpForm] = useState<McpRecord>(createDefaultMcpForm);
  const [mcpSnapshot, setMcpSnapshot] = useState<McpRecord | null>(null);
  const [fieldErrors, setFieldErrors] = useState<
    Partial<Record<"pasteContent" | "importUrl" | "mcpId" | "mcpName", string>>
  >({});
  const pasteDirty = Boolean(pasteName || pasteDesc || pasteContent);
  const mcpDirty = mcpOpen && isFormDirty(mcpForm, mcpSnapshot);
  const confirmDiscard = (dirty: boolean, onDiscard: () => void) => {
    if (!dirty) {
      onDiscard();
      return;
    }
    confirm({
      title: "放弃未保存修改？",
      content: "当前表单有未保存的修改，继续将丢弃这些修改。",
      okText: "放弃修改",
      danger: true,
      onOk: onDiscard,
    });
  };
  const mcpFormLocked = readOnly && mcpForm.id != null;
  const [promptOpen, setPromptOpen] = useState(false);
  const [promptMcpId, setPromptMcpId] = useState("");
  const [prompts, setPrompts] = useState<McpPromptInfo[]>([]);
  const [promptRuntime, setPromptRuntime] = useState<McpRuntimeStatus | null>(
    null,
  );
  const [promptResult, setPromptResult] = useState<McpPromptResult | null>(null);
  const [promptArgsJson, setPromptArgsJson] = useState("{}");
  const [promptName, setPromptName] = useState("");
  const [completionArgument, setCompletionArgument] = useState("style");
  const [completionValue, setCompletionValue] = useState("br");
  const [completionValues, setCompletionValues] = useState<string[]>([]);
  const [promptLoading, setPromptLoading] = useState(false);

  const refresh = useCallback(async () => {
    const seq = ++refreshSeqRef.current;
    setLoading(true);
    try {
      if (readOnly) {
        const capabilities = await catalogApi.listCapabilities();
        if (seq !== refreshSeqRef.current) return;
        const nextSkills = Array.isArray(capabilities?.skills)
          ? capabilities.skills.map((skill) => ({
            name: skill.name,
            description: skill.description,
            source: skill.sourceSummary || undefined,
          }))
          : [];
        const nextMcps = Array.isArray(capabilities?.mcps)
          ? capabilities.mcps.map((mcp) => ({
            mcpId: mcp.mcpId,
            mcpName: mcp.mcpName,
            transportType: mcp.transportType,
            status: mcp.status,
          }))
          : [];
        setSkills(nextSkills);
        setMcps(nextMcps);
        capabilityCache = { readOnly, skills: nextSkills, mcps: nextMcps };
        setLoadError(null);
        return;
      }

      // 两路独立结算：一路失败不拖垮另一路，失败的那路保留旧数据；
      // 只有双双成功才写缓存，空结果不许冒充成功进缓存。
      const [skillResult, mcpResult] = await Promise.allSettled([
        skillAdminApi.list(),
        mcpAdminApi.list(),
      ]);
      if (seq !== refreshSeqRef.current) return;
      const failures: string[] = [];
      let nextSkills: SkillRow[] | null = null;
      let nextMcps: McpRecord[] | null = null;
      if (skillResult.status === "fulfilled") {
        nextSkills = Array.isArray(skillResult.value) ? skillResult.value : [];
        setSkills(nextSkills);
      } else {
        failures.push(
          skillResult.reason instanceof Error
            ? skillResult.reason.message
            : "技能列表加载失败"
        );
      }
      if (mcpResult.status === "fulfilled") {
        nextMcps = Array.isArray(mcpResult.value) ? mcpResult.value : [];
        setMcps(nextMcps);
      } else {
        failures.push(
          mcpResult.reason instanceof Error
            ? mcpResult.reason.message
            : "MCP 列表加载失败"
        );
      }
      if (nextSkills && nextMcps) {
        capabilityCache = { readOnly, skills: nextSkills, mcps: nextMcps };
      }
      setLoadError(failures.length ? failures.join("；") : null);
    } catch (error) {
      if (seq !== refreshSeqRef.current) return;
      // 只读路径失败同样落错误态，保留已有列表，不清空伪装成空。
      setLoadError(
        error instanceof Error ? error.message : "能力库加载失败"
      );
    } finally {
      if (seq === refreshSeqRef.current) setLoading(false);
    }
  }, [readOnly]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const onParseZip = async (file: File) => {
    if (!file.name.toLowerCase().endsWith(".zip")) {
      toast.error("请上传 .zip 技能包");
      return;
    }
    setZipFile(file);
    setZipPreview(null);
    setParsing(true);
    try {
      setZipPreview(
        await (readOnly
          ? catalogApi.parseSkillPackage(file)
          : skillAdminApi.parsePackage(file)),
      );
    } catch (e) {
      toast.error(e instanceof Error ? e.message : "解析失败");
      setZipFile(null);
    } finally {
      setParsing(false);
    }
  };

  const onUploadZip = async () => {
    if (!zipFile || !zipPreview) return;
    if (readOnly && zipPreview.nameTaken) {
      toast.error("同名技能已存在，普通用户不能覆盖已有技能");
      return;
    }
    setSaving(true);
    try {
      if (readOnly) {
        await catalogApi.uploadSkill(zipFile);
      } else {
        await skillAdminApi.upload(zipFile, !!zipPreview.nameTaken);
      }
      toast.success(
        zipPreview.nameTaken ? "已替换同名技能" : "技能包已安装",
      );
      setUploadOpen(false);
      setZipFile(null);
      setZipPreview(null);
      await refresh();
    } catch (e) {
      toastErrorWithRetry(
        e instanceof Error ? e.message : "上传失败",
        () => void onUploadZip()
      );
    } finally {
      setSaving(false);
    }
  };

  const onPasteCreate = async () => {
    if (!pasteContent.trim()) {
      setFieldErrors((prev) => ({
        ...prev,
        pasteContent: "SKILL.md 正文必填",
      }));
      focusFirstInvalidField();
      return;
    }
    setSaving(true);
    try {
      if (readOnly) {
        await catalogApi.createSkill({
          name: pasteName || undefined,
          description: pasteDesc || undefined,
          content: pasteContent,
        });
      } else {
        await skillAdminApi.create({
          name: pasteName || undefined,
          description: pasteDesc || undefined,
          content: pasteContent,
          replace: false,
        });
      }
      toast.success("技能已创建");
      setPasteOpen(false);
      setPasteName("");
      setPasteDesc("");
      setPasteContent("");
      await refresh();
    } catch (e) {
      toastErrorWithRetry(
        e instanceof Error ? e.message : "创建失败",
        () => void onPasteCreate()
      );
    } finally {
      setSaving(false);
    }
  };

  const onImportUrl = async () => {
    if (!importUrl.trim()) {
      setFieldErrors((prev) => ({ ...prev, importUrl: "URL 必填" }));
      focusFirstInvalidField();
      return;
    }
    setSaving(true);
    try {
      if (readOnly) {
        await catalogApi.importSkill(importUrl.trim());
      } else {
        await skillAdminApi.importUrl(importUrl.trim(), false);
      }
      toast.success("已从 URL 导入");
      setUrlOpen(false);
      setImportUrl("");
      await refresh();
    } catch (e) {
      toastErrorWithRetry(
        e instanceof Error ? e.message : "导入失败",
        () => void onImportUrl()
      );
    } finally {
      setSaving(false);
    }
  };

  const onDeleteSkill = (name: string) => {
    if (readOnly) {
      return;
    }
    // 删除去 confirm 只留撤销：本地先移除，5s 内可撤销，窗口结束才真删。
    const prevSkills = skills;
    const nextSkills = skills.filter((skill) => skill.name !== name);
    setSkills(nextSkills);
    if (capabilityCache?.readOnly === readOnly) {
      capabilityCache = { ...capabilityCache, skills: nextSkills };
    }
    const restore = () => {
      setSkills(prevSkills);
      if (capabilityCache?.readOnly === readOnly) {
        capabilityCache = { ...capabilityCache, skills: prevSkills };
      }
    };
    let undone = false;
    const timer = window.setTimeout(() => {
      if (undone) return;
      void (async () => {
        try {
          await skillAdminApi.remove(name);
          await refresh();
        } catch (error) {
          restore();
          toastErrorWithRetry(
            error instanceof Error ? error.message : "删除失败，已恢复该技能",
            () => onDeleteSkill(name)
          );
        }
      })();
    }, 5000);
    toastDeletedWithUndo("技能已删除", () => {
      undone = true;
      window.clearTimeout(timer);
      restore();
    });
  };

  const onSaveMcp = async () => {
    const mcpErrors: typeof fieldErrors = {};
    if (!mcpForm.mcpId.trim()) mcpErrors.mcpId = "mcpId 必填";
    if (!mcpForm.mcpName.trim()) mcpErrors.mcpName = "名称必填";
    setFieldErrors((prev) => ({ ...prev, ...mcpErrors }));
    if (Object.keys(mcpErrors).length > 0) {
      focusFirstInvalidField();
      return;
    }
    setSaving(true);
    try {
      const exists = mcps.some((m) => m.mcpId === mcpForm.mcpId);
      if (readOnly && exists) {
        return;
      }
      if (readOnly) {
        await catalogApi.createMcp(mcpForm);
      } else if (exists) {
        await mcpAdminApi.update(mcpForm);
      } else {
        await mcpAdminApi.create(mcpForm);
      }
      toast.success("MCP 已保存并热加载");
      setMcpOpen(false);
      await refresh();
    } catch (e) {
      toastErrorWithRetry(
        e instanceof Error ? e.message : "保存失败",
        () => void onSaveMcp()
      );
    } finally {
      setSaving(false);
    }
  };

  // 卡片右上启用开关走与编辑表单相同的真实 update 接口（status 1/0），
  // 乐观更新、失败回滚；技能包无启用字段，不造假开关。
  const onToggleMcpStatus = async (mcp: McpRecord, enabled: boolean) => {
    if (readOnly || togglingMcpId) return;
    const prevMcps = mcps;
    const nextMcps = mcps.map((item) =>
      item.mcpId === mcp.mcpId ? { ...item, status: enabled ? 1 : 0 } : item
    );
    setMcps(nextMcps);
    setTogglingMcpId(mcp.mcpId);
    try {
      await mcpAdminApi.update({ ...mcp, status: enabled ? 1 : 0 });
      toast.success(enabled ? "MCP 已启用" : "MCP 已停用");
    } catch (error) {
      setMcps(prevMcps);
      toastErrorWithRetry(
        error instanceof Error ? error.message : "切换启用状态失败，已恢复",
        () => void onToggleMcpStatus(mcp, enabled)
      );
    } finally {
      setTogglingMcpId(null);
    }
  };

  const onDeleteMcp = (mcpId: string) => {
    if (readOnly) {
      return;
    }
    // 删除去 confirm 只留撤销：本地先移除，5s 内可撤销，窗口结束才真删。
    const prevMcps = mcps;
    const nextMcps = mcps.filter((mcp) => mcp.mcpId !== mcpId);
    setMcps(nextMcps);
    if (capabilityCache?.readOnly === readOnly) {
      capabilityCache = { ...capabilityCache, mcps: nextMcps };
    }
    const restore = () => {
      setMcps(prevMcps);
      if (capabilityCache?.readOnly === readOnly) {
        capabilityCache = { ...capabilityCache, mcps: prevMcps };
      }
    };
    let undone = false;
    const timer = window.setTimeout(() => {
      if (undone) return;
      void (async () => {
        try {
          await mcpAdminApi.remove(mcpId);
          await refresh();
        } catch (error) {
          restore();
          toastErrorWithRetry(
            error instanceof Error ? error.message : "删除失败，已恢复该 MCP",
            () => onDeleteMcp(mcpId)
          );
        }
      })();
    }, 5000);
    toastDeletedWithUndo("MCP 已删除", () => {
      undone = true;
      window.clearTimeout(timer);
      restore();
    });
  };

  const openPromptCatalog = async (mcpId: string) => {
    const seq = ++promptSeqRef.current;
    setPromptMcpId(mcpId);
    setPromptOpen(true);
    setPromptLoading(true);
    setPromptResult(null);
    setCompletionValues([]);
    try {
      const [items, status] = await Promise.all([
        mcpAdminApi.listPrompts(mcpId),
        mcpAdminApi.runtimeStatus(mcpId).catch(() => null),
      ]);
      if (seq !== promptSeqRef.current) return;
      setPrompts(Array.isArray(items) ? items : []);
      setPromptRuntime(status);
      setPromptName(items?.[0]?.name || "");
      setPromptArgsJson("{}");
    } catch (error) {
      if (seq !== promptSeqRef.current) return;
      toastErrorWithRetry(error instanceof Error ? error.message : "加载 Prompt 失败", () => void openPromptCatalog(mcpId));
      setPrompts([]);
      setPromptRuntime(null);
    } finally {
      if (seq === promptSeqRef.current) setPromptLoading(false);
    }
  };

  const onPreviewPrompt = async () => {
    if (!promptName.trim()) {
      toast.error("请选择 Prompt");
      return;
    }
    let args: Record<string, unknown>;
    try {
      const parsed = JSON.parse(promptArgsJson || "{}");
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new Error("参数必须是 JSON 对象");
      }
      args = parsed as Record<string, unknown>;
    } catch (error) {
      toast.error(error instanceof Error ? error.message : "参数 JSON 无效");
      return;
    }
    setPromptLoading(true);
    try {
      setPromptResult(
        await mcpAdminApi.getPrompt(promptMcpId, promptName.trim(), args),
      );
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "Prompt 预览失败", () => void onPreviewPrompt());
    } finally {
      setPromptLoading(false);
    }
  };

  const onCompletePromptArgument = async () => {
    if (!promptName.trim() || !completionArgument.trim()) return;
    setPromptLoading(true);
    try {
      const result = await mcpAdminApi.completePromptArgument(
        promptMcpId,
        promptName.trim(),
        completionArgument.trim(),
        completionValue,
      );
      setCompletionValues(Array.isArray(result.values) ? result.values : []);
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "Completion 失败", () => void onCompletePromptArgument());
      setCompletionValues([]);
    } finally {
      setPromptLoading(false);
    }
  };

  return (
    <div className="workspace-admin-shell">
      <WorkspaceAdminHeader
        title="能力库"
        description={
          readOnly
            ? "查看当前可用的技能包与 MCP 连接器。"
            : "管理可被会话启用的技能包与 MCP 连接器，资源安装后即可加入能力选择。"
        }
        icon={Blocks}
        embedded={embedded}
        actions={
          <Button
            type="button"
            variant="action-outline"
            onClick={() => void refresh()}
            disabled={loading}
            aria-label="刷新能力库"
          >
            <span
              key={loading && (skills.length > 0 || mcps.length > 0) ? "loading" : "idle"}
              className="cute-icon-swap"
            >
              {loading && (skills.length > 0 || mcps.length > 0) ? (
                <Spinner className="h-4 w-4" />
              ) : (
                <RefreshCcw className="h-4 w-4" />
              )}
            </span>
            <span className="hidden sm:inline">刷新</span>
          </Button>
        }
      />

      <div className="workspace-admin-body">
        <div className="workspace-admin-body-inner">
          {readOnly ? (
            <div
              role="note"
              className="mb-4 rounded-lg bg-fill-2 px-3 py-2 text-ui-caption text-chat-text-soft"
            >
              只读模式：可查看技能与 MCP，编辑和删除需要管理员权限。
            </div>
          ) : null}
          {loadError ? (
            <div
              role="alert"
              className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg bg-fill-2 px-3 py-2 text-ui-caption text-chat-text-soft"
            >
              <span>加载失败：{loadError}（已保留上次数据）</span>
              <Button
                type="button"
                variant="action-outline"
                size="sm"
                onClick={() => void refresh()}
                disabled={loading}
              >
                重试
              </Button>
            </div>
          ) : null}
          <div className="mb-4 flex flex-wrap items-center gap-3">
            <div
              className="workspace-admin-tabs min-w-0 flex-1 sm:w-80 sm:flex-none"
              role="tablist"
              aria-label="能力类型"
            >
              <button
                type="button"
                role="tab"
                aria-selected={tab === "skills"}
                data-active={tab === "skills"}
                className="workspace-admin-tab workspace-admin-tab-slider min-w-0 flex-1 justify-center whitespace-nowrap"
                tabIndex={tab === "skills" ? 0 : -1}
                onClick={() => setTab("skills")}
                onKeyDown={(event) =>
                  handleTablistKeyDown(event, {
                    currentIndex: 0,
                    tabCount: 2,
                    onSelect: (index) =>
                      setTab(index === 0 ? "skills" : "mcp"),
                  })
                }
              >
                {tab === "skills" ? (
                  <motion.span
                    layoutId={reduce ? undefined : "capability-tab-indicator"}
                    className="workspace-admin-tab-indicator"
                    transition={reduce ? { duration: 0 } : SPRING_SOFT}
                    aria-hidden="true"
                  />
                ) : null}
                <span className="workspace-admin-tab-content">
                  <Puzzle className="h-3.5 w-3.5" />
                  技能{" "}
                  <span className="font-mono text-ui-sm">
                    {loading && skills.length === 0 ? "…" : skills.length}
                  </span>
                </span>
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={tab === "mcp"}
                data-active={tab === "mcp"}
                className="workspace-admin-tab workspace-admin-tab-slider min-w-0 flex-1 justify-center whitespace-nowrap"
                tabIndex={tab === "mcp" ? 0 : -1}
                onClick={() => setTab("mcp")}
                onKeyDown={(event) =>
                  handleTablistKeyDown(event, {
                    currentIndex: 1,
                    tabCount: 2,
                    onSelect: (index) =>
                      setTab(index === 0 ? "skills" : "mcp"),
                  })
                }
              >
                {tab === "mcp" ? (
                  <motion.span
                    layoutId={reduce ? undefined : "capability-tab-indicator"}
                    className="workspace-admin-tab-indicator"
                    transition={reduce ? { duration: 0 } : SPRING_SOFT}
                    aria-hidden="true"
                  />
                ) : null}
                <span className="workspace-admin-tab-content">
                  <Blocks className="h-3.5 w-3.5" />
                  MCP{" "}
                  <span className="font-mono text-ui-sm">
                    {loading && mcps.length === 0 ? "…" : mcps.length}
                  </span>
                </span>
              </button>
            </div>
            <div className="flex min-w-0 flex-wrap items-center gap-2 sm:ml-auto">
            {tab === "mcp" ? (
              <div
                className="workspace-admin-tabs"
                role="group"
                aria-label="按启用状态筛选"
              >
                {(
                  [
                    ["all", "全部"],
                    ["enabled", "已启用"],
                    ["disabled", "已停用"],
                  ] as const
                ).map(([value, label]) => (
                  <button
                    key={value}
                    type="button"
                    data-active={mcpStatusFilter === value}
                    aria-pressed={mcpStatusFilter === value}
                    className="workspace-admin-tab whitespace-nowrap"
                    onClick={() => setMcpStatusFilter(value)}
                  >
                    {label}
                  </button>
                ))}
              </div>
            ) : null}
            <div ref={searchWrapRef}>
            <SearchField
              value={query}
              onValueChange={setQuery}
              placeholder={tab === "skills" ? "搜索技能" : "搜索 MCP"}
              aria-label={tab === "skills" ? "搜索技能" : "搜索 MCP"}
              resultCount={
                tab === "skills" ? filteredSkills.length : filteredMcps.length
              }
              wrapperClassName="w-[280px] max-w-full"
            />
            </div>
            </div>
          </div>

          {tab === "skills" ? (
            <section className="workspace-admin-section">
              <div className="workspace-admin-section-head flex-wrap">
                <div>
                  <div className="workspace-admin-section-title">技能包</div>
                  <div className="workspace-admin-section-meta">
                    {readOnly
                      ? "查看已注册技能的名称、说明和来源。"
                      : "支持 zip、SKILL.md 粘贴和远程 URL 三种安装方式。"}
                  </div>
                </div>
                <div className="workspace-admin-toolbar">
                  <Button
                    type="button"
                    variant="action"
                    onClick={() => setUploadOpen(true)}
                  >
                    <Upload className="h-4 w-4" />
                    上传 zip
                  </Button>
                  <Button
                    type="button"
                    variant="action-outline"
                    onClick={() => setPasteOpen(true)}
                  >
                    <Plus className="h-4 w-4" />
                    粘贴新建
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    onClick={() => setUrlOpen(true)}
                  >
                    <Link2 className="h-4 w-4" />
                    在线导入
                  </Button>
                </div>
              </div>
              <ContentSwap
                stateKey={
                  loading && skills.length === 0
                    ? "skeleton"
                    : !loading && filteredSkills.length === 0
                      ? "empty"
                      : "content"
                }
              >
              <div className="workspace-admin-resource-grid p-3" aria-busy={loading || undefined}>
                {loading && skills.length === 0 ? (
                  <CapabilitySkeletonRows />
                ) : null}
                <AnimatePresence initial={false} mode="popLayout">
                {filteredSkills.map((s) => (
                  <motion.div key={s.name} {...listItem()} className="workspace-admin-resource-row">
                    <div className="workspace-admin-resource-main">
                      <span
                        className="workspace-admin-resource-icon"
                        aria-hidden="true"
                      >
                        <Puzzle />
                      </span>
                      <div className="min-w-0">
                        <div className="workspace-admin-resource-title">
                          <HighlightText text={s.name} query={query} />
                        </div>
                        <div className="workspace-admin-resource-description">
                          <HighlightText
                            text={s.description || "无说明"}
                            query={query}
                          />
                        </div>
                        <div className="mt-2 flex flex-wrap gap-2">
                          <span className="rounded-full bg-chat-surface-muted px-2 py-1 text-ui-xs text-chat-text-soft">
                            技能包
                          </span>
                          {s.source ? (
                            <span className="max-w-full truncate rounded-full bg-chat-surface-muted px-2 py-1 text-ui-xs text-chat-text-soft">
                              来源：{s.source}
                            </span>
                          ) : null}
                        </div>
                      </div>
                    </div>
                    <DropdownMenu>
                      <DropdownMenuTrigger asChild>
                        <Button
                          type="button"
                          variant="ghost"
                          size="icon-sm"
                          className="shrink-0 text-chat-text-muted"
                          aria-label={`技能 ${s.name} 的更多操作`}
                        >
                          <MoreHorizontal className="h-4 w-4" />
                        </Button>
                      </DropdownMenuTrigger>
                      <DropdownMenuContent align="end" className="w-44">
                        <DropdownMenuItem
                          variant="destructive"
                          disabled={readOnly}
                          onSelect={() => onDeleteSkill(s.name)}
                        >
                          <Trash2 className="h-4 w-4" />
                          {readOnly ? "管理员可删除技能" : "删除技能"}
                        </DropdownMenuItem>
                      </DropdownMenuContent>
                    </DropdownMenu>
                  </motion.div>
                ))}
                </AnimatePresence>
                {!loading && query.trim() && filteredSkills.length === 0 && skills.length > 0 ? (
                  <div className="workspace-admin-dashed-empty cute-empty-enter">
                    <p>没有匹配「{query.trim()}」的技能。</p>
                    <Button
                      type="button"
                      variant="action-outline"
                      size="sm"
                      className="mt-2"
                      onClick={clearSearchAndFocus}
                    >
                      清除搜索
                    </Button>
                  </div>
                ) : null}
                {!loading && !loadError && skills.length === 0 ? (
                  <div className="workspace-admin-dashed-empty cute-empty-enter">
                    <p>
                      {readOnly
                        ? "暂无可查看的技能。"
                        : "暂无技能。上传 zip（含 SKILL.md）或粘贴正文创建。"}
                    </p>
                    {!readOnly ? (
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        className="mt-2"
                        onClick={() => setPasteOpen(true)}
                      >
                        <Plus className="h-4 w-4" />
                        粘贴新建技能
                      </Button>
                    ) : null}
                  </div>
                ) : null}
              </div>
              </ContentSwap>
            </section>
          ) : (
            <section className="workspace-admin-section">
              <div className="workspace-admin-section-head flex-wrap">
                <div>
                  <div className="workspace-admin-section-title">
                    MCP 连接器
                  </div>
                  <div className="workspace-admin-section-meta">
                    {readOnly
                      ? "查看已注册 MCP 连接器的基本信息。"
                      : "连接外部工具服务，保存后热加载到运行时注册表。"}
                  </div>
                </div>
                <Button
                  type="button"
                  variant="action"
                  onClick={() => {
                    const emptyMcp = createDefaultMcpForm();
                    setMcpForm(emptyMcp);
                    setMcpSnapshot(emptyMcp);
                    setFieldErrors({});
                    setMcpOpen(true);
                  }}
                >
                  <Plus className="h-4 w-4" />
                  添加 MCP
                </Button>
              </div>
              <ContentSwap
                stateKey={
                  loading && mcps.length === 0
                    ? "skeleton"
                    : !loading && filteredMcps.length === 0
                      ? "empty"
                      : "content"
                }
              >
              <div className="workspace-admin-resource-grid p-3" aria-busy={loading || undefined}>
                {loading && mcps.length === 0 ? (
                  <CapabilitySkeletonRows />
                ) : null}
                <AnimatePresence initial={false} mode="popLayout">
                {filteredMcps.map((m) => (
                  <motion.div key={m.mcpId} {...listItem()} className="workspace-admin-resource-row">
                    <div className="workspace-admin-resource-main">
                      <span
                        className="workspace-admin-resource-icon"
                        aria-hidden="true"
                      >
                        <Blocks />
                      </span>
                      <div className="min-w-0">
                        <div className="workspace-admin-resource-title">
                          <HighlightText text={m.mcpName} query={query} />
                        </div>
                        <div className="workspace-admin-resource-description">
                          <span className="workspace-admin-code">
                            <HighlightText text={m.mcpId} query={query} />
                          </span>
                          <span className="mx-1">·</span>
                          {m.transportType}
                        </div>
                        {!readOnly && m.transportConfig ? (
                          <div className="workspace-admin-resource-detail">
                            {m.transportConfig}
                          </div>
                        ) : null}
                        <div className="mt-2 flex flex-wrap gap-2">
                          <span className="rounded-full bg-chat-surface-muted px-2 py-1 text-ui-xs text-chat-text-soft">
                            MCP 连接器
                          </span>
                          <span className="rounded-full bg-chat-surface-muted px-2 py-1 text-ui-xs text-chat-text-soft">
                            {m.transportType}
                          </span>
                          <span
                            className={
                              (m.status ?? 1) === 1
                                ? "rounded-full bg-success/10 px-2 py-1 text-ui-xs text-success-text"
                                : "rounded-full bg-chat-surface-muted px-2 py-1 text-ui-xs text-chat-text-soft"
                            }
                          >
                            {(m.status ?? 1) === 1 ? "已启用" : "已停用"}
                          </span>
                        </div>
                      </div>
                    </div>
                    <div className="workspace-admin-resource-actions items-center">
                      <SimpleTooltip
                        label={
                          readOnly
                            ? "管理员可切换启用状态"
                            : (m.status ?? 1) === 1
                              ? "停用 MCP"
                              : "启用 MCP"
                        }
                      >
                        <span className="inline-flex items-center">
                          <Switch
                            checked={(m.status ?? 1) === 1}
                            disabled={readOnly || togglingMcpId === m.mcpId}
                            onCheckedChange={(checked) =>
                              void onToggleMcpStatus(m, checked)
                            }
                            aria-label={`${(m.status ?? 1) === 1 ? "停用" : "启用"} MCP ${m.mcpId}`}
                          />
                        </span>
                      </SimpleTooltip>
                      <SimpleTooltip label="Prompts 与 Completion">
                        <Button
                          type="button"
                          variant="ghost"
                          size="icon-sm"
                          onClick={() => void openPromptCatalog(m.mcpId)}
                          aria-label={`查看 MCP ${m.mcpId} 的 Prompts`}
                        >
                          <FileText className="h-4 w-4" />
                        </Button>
                      </SimpleTooltip>
                      <SimpleTooltip
                        label={readOnly ? "管理员可编辑 MCP" : "编辑 MCP"}
                      >
                        <span className="inline-flex">
                          <Button
                            type="button"
                            variant="ghost"
                            size="icon-sm"
                            onClick={() => {
                              setMcpForm({ ...m });
                              setMcpSnapshot({ ...m });
                              setFieldErrors({});
                              setMcpOpen(true);
                            }}
                            disabled={readOnly}
                            aria-label={`编辑 MCP ${m.mcpId}`}
                          >
                            <Pencil className="h-4 w-4" />
                          </Button>
                        </span>
                      </SimpleTooltip>
                      <DropdownMenu>
                        <DropdownMenuTrigger asChild>
                          <Button
                            type="button"
                            variant="ghost"
                            size="icon-sm"
                            className="text-chat-text-muted"
                            aria-label={`MCP ${m.mcpId} 的更多操作`}
                          >
                            <MoreHorizontal className="h-4 w-4" />
                          </Button>
                        </DropdownMenuTrigger>
                        <DropdownMenuContent align="end" className="w-44">
                          <DropdownMenuItem
                            variant="destructive"
                            disabled={readOnly}
                            onSelect={() => onDeleteMcp(m.mcpId)}
                          >
                            <Trash2 className="h-4 w-4" />
                            {readOnly ? "管理员可删除 MCP" : "删除 MCP"}
                          </DropdownMenuItem>
                        </DropdownMenuContent>
                      </DropdownMenu>
                    </div>
                  </motion.div>
                ))}
                </AnimatePresence>
                {!loading && query.trim() && filteredMcps.length === 0 && mcps.length > 0 ? (
                  <div className="workspace-admin-dashed-empty cute-empty-enter">
                    <p>没有匹配「{query.trim()}」的 MCP。</p>
                    <Button
                      type="button"
                      variant="action-outline"
                      size="sm"
                      className="mt-2"
                      onClick={clearSearchAndFocus}
                    >
                      清除搜索
                    </Button>
                  </div>
                ) : null}
                {!loading && !loadError && mcps.length === 0 ? (
                  <div className="workspace-admin-dashed-empty cute-empty-enter">
                    <p>
                      {readOnly
                        ? "暂无可查看的 MCP。"
                        : "暂无 MCP。添加 streamable_http、sse 或 stdio 连接器。"}
                    </p>
                    {!readOnly ? (
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        className="mt-2"
                        onClick={() => {
                          const emptyMcp = createDefaultMcpForm();
                          setMcpForm(emptyMcp);
                          setMcpSnapshot(emptyMcp);
                          setFieldErrors({});
                          setMcpOpen(true);
                        }}
                      >
                        <Plus className="h-4 w-4" />
                        添加 MCP
                      </Button>
                    ) : null}
                  </div>
                ) : null}
              </div>
              </ContentSwap>
            </section>
          )}
        </div>
      </div>

      {/* zip upload */}
      <Dialog
        open={uploadOpen}
        onOpenChange={(o) => {
          setUploadOpen(o);
          if (!o) {
            setZipFile(null);
            setZipPreview(null);
          }
        }}
      >
        <DialogContent className="max-w-lg">
          <DialogHeader>
            <DialogTitle>上传技能包</DialogTitle>
          </DialogHeader>
          <div className="space-y-3 py-2">
            <p className="text-ui-caption text-chat-text-soft">
              zip 内含 <code>SKILL.md</code>（可包在一层目录里），可带
              references/、scripts/。
            </p>
            <label className="flex cursor-pointer flex-col items-center gap-2 rounded-xl border border-dashed border-chat-border-strong bg-chat-surface-soft px-4 py-8 hover:border-chat-accent">
              <FileArchive className="h-8 w-8 text-chat-text-muted" />
              <span className="text-sm text-chat-text-soft">
                {zipFile ? zipFile.name : "选择或拖入 .zip"}
              </span>
              <input
                type="file"
                accept=".zip"
                className="hidden"
                onChange={(e) => {
                  const f = e.target.files?.[0];
                  if (f) void onParseZip(f);
                }}
              />
            </label>
            {parsing ? (
              <div className="flex items-center gap-2 text-sm text-chat-text-soft">
                <Spinner className="h-4 w-4" />
                解析中…
              </div>
            ) : null}
            {zipPreview ? (
              <div className="rounded-lg border border-chat-border bg-chat-surface p-3 text-ui-caption">
                <div>
                  <b>名称：</b>
                  {zipPreview.name}
                  {zipPreview.nameTaken ? (
                    <span className="ml-2 text-warning">（将覆盖同名）</span>
                  ) : null}
                </div>
                <div className="mt-1">
                  <b>说明：</b>
                  {zipPreview.description || "—"}
                </div>
                {zipPreview.extraFiles?.length ? (
                  <div className="mt-1 text-chat-text-soft">
                    附带文件：{zipPreview.extraFiles.slice(0, 8).join(", ")}
                    {zipPreview.extraFiles.length > 8 ? "…" : ""}
                  </div>
                ) : null}
              </div>
            ) : null}
          </div>
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() => setUploadOpen(false)}
            >
              取消
            </Button>
            <Button
              type="button"
              variant="action"
              disabled={!zipPreview || saving}
              onClick={() => void onUploadZip()}
            >
              {saving ? "安装中…" : "确认安装"}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* paste */}
      <Dialog
        open={pasteOpen}
        onOpenChange={(open) => {
          if (open) setPasteOpen(true);
          else
            confirmDiscard(pasteDirty, () => {
              setPasteOpen(false);
              setPasteName("");
              setPasteDesc("");
              setPasteContent("");
              setFieldErrors({});
            });
        }}
      >
        <DialogContent className="max-w-lg">
          <DialogHeader>
            <DialogTitle>粘贴新建技能</DialogTitle>
          </DialogHeader>
          <div className="grid gap-3 py-2">
            <label className="text-ui-caption">
              名称（可空，从 frontmatter 解析）
              <Input
                className="mt-1"
                value={pasteName}
                onChange={(e) => setPasteName(e.target.value)}
                placeholder="my-skill"
              />
            </label>
            <label className="text-ui-caption">
              说明
              <Input
                className="mt-1"
                value={pasteDesc}
                onChange={(e) => setPasteDesc(e.target.value)}
              />
            </label>
            <label className="text-ui-caption">
              SKILL.md 正文
              <Textarea
                id="capability-paste-content"
                aria-invalid={Boolean(fieldErrors.pasteContent) || undefined}
                aria-describedby={
                  fieldErrors.pasteContent
                    ? "capability-paste-content-error"
                    : undefined
                }
                className="mt-1 min-h-[200px] font-mono text-ui-sm"
                value={pasteContent}
                onChange={(e) => {
                  setPasteContent(e.target.value);
                  setFieldErrors((prev) => ({ ...prev, pasteContent: undefined }));
                }}
                placeholder={
                  "---\nname: demo\ndescription: …\n---\n\n# 手册正文"
                }
              />
              {fieldErrors.pasteContent ? (
                <InlineError
                  id="capability-paste-content-error"
                  className="mt-1.5 block text-ui-sm text-danger"
                >
                  {fieldErrors.pasteContent}
                </InlineError>
              ) : null}
            </label>
          </div>
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() =>
                confirmDiscard(pasteDirty, () => {
                  setPasteOpen(false);
                  setPasteName("");
                  setPasteDesc("");
                  setPasteContent("");
                  setFieldErrors({});
                })
              }
            >
              取消
            </Button>
            <Button
              type="button"
              variant="action"
              disabled={saving}
              aria-busy={saving || undefined}
              onClick={() => void onPasteCreate()}
            >
              创建
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* url import */}
      <Dialog
        open={urlOpen}
        onOpenChange={(open) => {
          if (open) setUrlOpen(true);
          else
            confirmDiscard(Boolean(importUrl.trim()), () => {
              setUrlOpen(false);
              setImportUrl("");
              setFieldErrors({});
            });
        }}
      >
        <DialogContent>
          <DialogHeader>
            <DialogTitle>在线导入</DialogTitle>
          </DialogHeader>
          <p className="text-ui-caption text-chat-text-soft">
            支持 zip 直链，或 raw SKILL.md 文本 URL。
          </p>
          <Input
            id="capability-import-url"
            aria-invalid={Boolean(fieldErrors.importUrl) || undefined}
            aria-describedby={
              fieldErrors.importUrl ? "capability-import-url-error" : undefined
            }
            value={importUrl}
            onChange={(e) => {
              setImportUrl(e.target.value);
              setFieldErrors((prev) => ({ ...prev, importUrl: undefined }));
            }}
            placeholder="https://…/skill.zip 或 …/SKILL.md"
          />
          {fieldErrors.importUrl ? (
            <InlineError
              id="capability-import-url-error"
              className="mt-1.5 block text-ui-sm text-danger"
            >
              {fieldErrors.importUrl}
            </InlineError>
          ) : null}
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() =>
                confirmDiscard(Boolean(importUrl.trim()), () => {
                  setUrlOpen(false);
                  setImportUrl("");
                  setFieldErrors({});
                })
              }
            >
              取消
            </Button>
            <Button
              type="button"
              variant="action"
              disabled={saving}
              aria-busy={saving || undefined}
              onClick={() => void onImportUrl()}
            >
              导入
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* mcp form */}
      <Dialog open={promptOpen} onOpenChange={setPromptOpen}>
        <DialogContent className="max-h-[88vh] max-w-2xl overflow-y-auto">
          <DialogHeader>
            <DialogTitle>MCP Prompts</DialogTitle>
          </DialogHeader>
          <div className="space-y-4 py-2">
            <div className="rounded-lg border border-chat-border bg-chat-surface-soft p-3 text-ui-caption">
              <div className="font-normal">{promptMcpId}</div>
              <div className="mt-1 text-chat-text-soft">
                状态：{promptRuntime?.state || "UNKNOWN"}
                {promptRuntime?.negotiatedProtocol
                  ? ` · ${promptRuntime.negotiatedProtocol}`
                  : ""}
                {promptRuntime?.capabilities?.length
                  ? ` · 能力 ${promptRuntime.capabilities.join(", ")}`
                  : ""}
              </div>
              {promptRuntime?.cooldownRetryAt ? (
                <div className="mt-1 text-warning">
                  冷却至 {promptRuntime.cooldownRetryAt}
                </div>
              ) : null}
            </div>

            <div className="grid gap-3 sm:grid-cols-2">
              <label className="text-ui-caption">
                Prompt
                <select
                  className="workspace-admin-select mt-1 w-full"
                  value={promptName}
                  onChange={(event) => {
                    setPromptName(event.target.value);
                    setPromptResult(null);
                    setCompletionValues([]);
                  }}
                >
                  {prompts.map((prompt) => (
                    <option key={prompt.name} value={prompt.name}>
                      {prompt.title || prompt.name}
                    </option>
                  ))}
                </select>
              </label>
              <label className="text-ui-caption">
                参数 JSON
                <Textarea
                  className="mt-1 min-h-20 font-mono text-ui-caption"
                  value={promptArgsJson}
                  onChange={(event) => setPromptArgsJson(event.target.value)}
                />
              </label>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <Button
                type="button"
                variant="action"
                disabled={promptLoading || !promptName}
                onClick={() => void onPreviewPrompt()}
              >
                {promptLoading ? (
                  <Spinner className="h-4 w-4" />
                ) : (
                  <FileText className="h-4 w-4" />
                )}
                使用参数预览
              </Button>
              <span className="text-ui-caption text-chat-text-soft">
                只做显式预览，不会自动拼入系统提示词
              </span>
            </div>

            {promptResult ? (
              <div className="rounded-lg border border-chat-border bg-chat-surface p-3">
                <div className="text-ui-caption font-semibold">
                  {promptResult.promptName}
                </div>
                {promptResult.description ? (
                  <div className="mt-1 text-ui-caption text-chat-text-soft">
                    {promptResult.description}
                  </div>
                ) : null}
                <pre className="mt-2 max-h-64 overflow-auto whitespace-pre-wrap break-words font-mono text-ui-caption">
                  {promptResult.messagesJson}
                </pre>
              </div>
            ) : null}

            <div className="rounded-lg border border-dashed border-chat-border p-3">
              <div className="mb-2 text-ui-caption font-semibold">
                Completion 参数建议
              </div>
              <div className="grid gap-2 sm:grid-cols-[1fr_1fr_auto]">
                <Input
                  value={completionArgument}
                  onChange={(event) =>
                    setCompletionArgument(event.target.value)
                  }
                  placeholder="argumentName"
                />
                <Input
                  value={completionValue}
                  onChange={(event) => setCompletionValue(event.target.value)}
                  placeholder="value prefix"
                />
                <Button
                  type="button"
                  variant="action-outline"
                  disabled={promptLoading || !promptName}
                  onClick={() => void onCompletePromptArgument()}
                >
                  获取建议
                </Button>
              </div>
              {completionValues.length ? (
                <div className="mt-2 flex flex-wrap gap-2">
                  {completionValues.map((value) => (
                    <Button variant="outline" size="xs"
                      key={value}
                      type="button"
                      className="rounded-full border border-chat-border px-2 py-1 font-mono text-ui-xs"
                      onClick={() => setCompletionValue(value)}
                    >
                      {value}
                    </Button>
                  ))}
                </div>
              ) : null}
            </div>
          </div>
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() => setPromptOpen(false)}
            >
              关闭
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog
        open={mcpOpen}
        onOpenChange={(open) => {
          if (open) setMcpOpen(true);
          else
            confirmDiscard(mcpDirty, () => {
              setMcpOpen(false);
              setMcpSnapshot(null);
              setFieldErrors({});
            });
        }}
      >
        <DialogContent className="max-w-lg overflow-hidden">
          <DialogHeader>
            <DialogTitle>
              {mcps.some((m) => m.mcpId === mcpForm.mcpId)
                ? "编辑 MCP"
                : "添加 MCP"}
            </DialogTitle>
          </DialogHeader>
          <div className="grid min-w-0 gap-3 py-2">
            <label className="text-ui-caption">
              mcpId
              <Input
                id="capability-mcp-id"
                aria-invalid={Boolean(fieldErrors.mcpId) || undefined}
                aria-describedby={
                  fieldErrors.mcpId ? "capability-mcp-id-error" : undefined
                }
                className="mt-1 font-mono"
                value={mcpForm.mcpId}
                disabled={mcpFormLocked || mcps.some((m) => m.mcpId === mcpForm.mcpId && !!m.id)}
                onChange={(e) => {
                  setMcpForm((f) => ({ ...f, mcpId: e.target.value }));
                  setFieldErrors((prev) => ({ ...prev, mcpId: undefined }));
                }}
              />
              {fieldErrors.mcpId ? (
                <InlineError
                  id="capability-mcp-id-error"
                  className="mt-1.5 block text-ui-sm text-danger"
                >
                  {fieldErrors.mcpId}
                </InlineError>
              ) : null}
            </label>
            <label className="text-ui-caption">
              名称
              <Input
                id="capability-mcp-name"
                aria-invalid={Boolean(fieldErrors.mcpName) || undefined}
                aria-describedby={
                  fieldErrors.mcpName ? "capability-mcp-name-error" : undefined
                }
                className="mt-1"
                value={mcpForm.mcpName}
                disabled={mcpFormLocked}
                onChange={(e) => {
                  setMcpForm((f) => ({ ...f, mcpName: e.target.value }));
                  setFieldErrors((prev) => ({ ...prev, mcpName: undefined }));
                }}
              />
              {fieldErrors.mcpName ? (
                <InlineError
                  id="capability-mcp-name-error"
                  className="mt-1.5 block text-ui-sm text-danger"
                >
                  {fieldErrors.mcpName}
                </InlineError>
              ) : null}
            </label>
            <label className="text-ui-caption">
              传输类型
              <select
                className="mt-1 flex h-9 w-full rounded-md border border-chat-border px-3 text-ui-caption"
                value={mcpForm.transportType}
                disabled={mcpFormLocked}
                onChange={(e) =>
                  setMcpForm((f) => ({
                    ...f,
                    transportType: e.target.value
                  }))
                }
              >
                <option value="streamable_http">streamable_http</option>
                <option value="sse">sse</option>
                <option value="stdio">stdio</option>
              </select>
            </label>
            <label className="min-w-0 text-ui-caption">
              transportConfig（JSON）
              <Textarea
                className="mt-1 min-h-[100px] min-w-0 w-full field-sizing-fixed break-all font-mono text-ui-sm"
                value={mcpForm.transportConfig || ""}
                disabled={mcpFormLocked}
                onChange={(e) =>
                  setMcpForm((f) => ({
                    ...f,
                    transportConfig: e.target.value,
                  }))
                }
              />
            </label>
            <div className="grid gap-3 sm:grid-cols-2">
              <label className="text-ui-caption">
                客户端作用域
                <select
                  className="mt-1 flex h-9 w-full rounded-md border border-chat-border px-3 text-ui-caption"
                  value={mcpForm.clientScope || "SHARED"}
                  disabled={mcpFormLocked}
                  onChange={(e) =>
                    setMcpForm((f) => ({
                      ...f,
                      clientScope: e.target.value as McpRecord["clientScope"],
                    }))
                  }
                >
                  <option value="SHARED">SHARED</option>
                  <option value="PER_REQUEST">PER_REQUEST</option>
                  <option value="CUSTOM">CUSTOM</option>
                </select>
              </label>
              <label className="text-ui-caption">
                失败冷却（秒）
                <Input
                  className="mt-1"
                  type="number"
                  min={0}
                  value={mcpForm.cooldownSeconds ?? 60}
                  disabled={mcpFormLocked}
                  onChange={(e) =>
                    setMcpForm((f) => ({
                      ...f,
                      cooldownSeconds: Math.max(0, Number(e.target.value) || 0),
                    }))
                  }
                />
              </label>
            </div>
            <div className="text-ui-caption">
              必需能力
              <div className="mt-2 flex flex-wrap gap-x-5 gap-y-2">
                {(["TOOLS", "RESOURCES", "PROMPTS", "COMPLETIONS"] as const).map(
                  (capability) => {
                    const checked = (
                      mcpForm.requiredCapabilities || []
                    ).includes(capability);
                    return (
                      <label
                        key={capability}
                        className="flex items-center gap-2 text-ui-caption"
                      >
                        <Checkbox
                          checked={checked}
                          disabled={mcpFormLocked}
                          onCheckedChange={(next) =>
                            setMcpForm((f) => {
                              const current = f.requiredCapabilities || [];
                              return {
                                ...f,
                                requiredCapabilities: next
                                  ? [...current, capability]
                                  : current.filter((item) => item !== capability),
                              };
                            })
                          }
                        />
                        {capability}
                      </label>
                    );
                  },
                )}
              </div>
            </div>
            <div className="flex items-center gap-2">
              <span className="text-ui-caption">启用</span>
              <Switch
                checked={(mcpForm.status ?? 1) === 1}
                disabled={mcpFormLocked}
                onChange={(c) =>
                  setMcpForm((f) => ({
                    ...f,
                    status: c ? 1 : 0
                  }))
                }
              />
            </div>
          </div>
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() =>
                confirmDiscard(mcpDirty, () => {
                  setMcpOpen(false);
                  setMcpSnapshot(null);
                  setFieldErrors({});
                })
              }
            >
              取消
            </Button>
            <Button
              type="button"
              variant={mcpDirty ? "action" : "action-outline"}
              disabled={saving || mcpFormLocked}
              aria-busy={saving || undefined}
              onClick={() => void onSaveMcp()}
            >
              保存
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
};

export default CapabilityLibrary;
