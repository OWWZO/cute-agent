import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Spinner } from "@/components/ui/spinner";
import { AnimatePresence, motion } from "motion/react";
import { useListItemMotion } from "@/components/ui/content-swap";
import { Bot, Plus, RefreshCcw, Trash2 } from "lucide-react";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { MultiSelect } from "@/components/ui/multi-select";
import { Switch } from "@/components/ui/switch";
import { confirm } from "@/components/ui/confirm-dialog";
import { InlineError } from "@/components/ui/alert";
import { focusFirstInvalidField, isFormDirty } from "@/lib/formGovernance";
import { toastDeletedWithUndo, toastErrorWithRetry } from "@/lib/toastActions";

import WorkspaceAdminHeader from "@/components/WorkspaceAdminHeader";
import { Button } from "@/components/ui/button";
import { EmptyState } from "@/components/ui/empty-state";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { catalogApi } from "@/services/catalog";
import { isAdminUser, useAuth } from "@/stores/auth";
import {
  subAgentDefinitionAdminApi,
  type SubAgentDefinitionRecord,
  type SubAgentDefinitionUpsertPayload,
} from "@/services/subAgentDefinitionAdmin";
import { toast } from "sonner";
import { useSelectedDraftSync } from "./draftSyncEffect";

type Draft = SubAgentDefinitionUpsertPayload & { isNew: boolean };

const EMPTY_DRAFT = (): Draft => ({
  isNew: true,
  agentKey: "",
  displayName: "",
  whenToUse: "",
  systemPrompt: "",
  allowedTools: ["*"],
  disallowedTools: [],
  toolPolicyMode: "inherit",
  deferredTools: [],
  maxSteps: 10,
  status: 1,
});

function recordToDraft(record: SubAgentDefinitionRecord): Draft {
  // 编辑时复制数组字段，避免表单修改直接污染列表缓存中的服务端快照。
  return {
    isNew: false,
    agentKey: record.agentKey,
    displayName: record.displayName || "",
    whenToUse: record.whenToUse || "",
    systemPrompt: record.systemPrompt || "",
    allowedTools: record.allowedTools?.length
      ? [...record.allowedTools]
      : ["*"],
    disallowedTools: record.disallowedTools ? [...record.disallowedTools] : [],
    toolPolicyMode: record.toolPolicyMode || "inherit",
    deferredTools: record.deferredTools ? [...record.deferredTools] : [],
    maxSteps: record.maxSteps ?? null,
    status: record.status ?? 1,
  };
}

type SubAgentAdminProps = {
  embedded?: boolean;
};

const selectedDraftKey = (record: SubAgentDefinitionRecord) => record.agentKey;

const SubAgentAdmin: CuteType.FC<SubAgentAdminProps> = ({ embedded }) => {
  const listItem = useListItemMotion();
  const auth = useAuth();
  const readOnly = !isAdminUser(auth.user);
  const [items, setItems] = useState<SubAgentDefinitionRecord[]>([]);
  const [catalog, setCatalog] = useState<string[]>([]);
  const [loading, setLoading] = useState(false);
  // 列表拉取失败：空列表时必须显示失败+重试，不能伪装成「暂无自定义子 Agent」。
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [draft, setDraft] = useState<Draft>(EMPTY_DRAFT());
  const [fieldErrors, setFieldErrors] = useState<
    Partial<Record<"agentKey" | "whenToUse" | "systemPrompt", string>>
  >({});
  const formRef = useRef<HTMLElement>(null);
  const refreshSeqRef = useRef(0);
  // dirty 快照：新建比空草稿，编辑比服务端记录派生草稿（刷新后自动对齐）。
  const draftSnapshot = draft.isNew
    ? EMPTY_DRAFT()
    : (() => {
        const hit = items.find((item) => item.agentKey === selectedKey);
        return hit ? recordToDraft(hit) : null;
      })();
  const draftDirty = isFormDirty(draft, draftSnapshot);

  const confirmDiscard = useCallback(
    (onDiscard: () => void) => {
      if (!draftDirty) {
        onDiscard();
        return;
      }
      confirm({
        title: "放弃未保存修改？",
        content: "当前子 Agent 定义有未保存的修改，继续将丢弃这些修改。",
        okText: "放弃修改",
        danger: true,
        onOk: onDiscard,
      });
    },
    [draftDirty]
  );

  const patchDraft = useCallback((patch: Partial<Draft>) => {
    setDraft((d) => ({ ...d, ...patch }));
    setFieldErrors((prev) => {
      const next = { ...prev };
      (Object.keys(patch) as Array<keyof typeof prev>).forEach((key) => {
        delete next[key];
      });
      return next;
    });
  }, []);
  const refresh = useCallback(async () => {
    const seq = ++refreshSeqRef.current;
    // 列表和工具目录并行加载；目录失败可降级为通配符，不阻断定义列表展示。
    setLoading(true);
    setLoadError(null);
    try {
      if (readOnly) {
        const catalogItems = await catalogApi.listSubAgents();
        if (seq !== refreshSeqRef.current) return;
        const list: SubAgentDefinitionRecord[] = Array.isArray(catalogItems)
          ? catalogItems.map((item) => ({
            agentKey: item.agentKey,
            displayName: item.displayName,
            whenToUse: item.whenToUse,
            allowedTools: item.toolSummary,
            toolPolicyMode: item.toolPolicyMode === "custom" ? "custom" : "inherit",
            maxSteps: item.maxSteps,
            status: item.status,
          }))
          : [];
        setItems(list);
        const nextCatalog = new Set<string>(["*"]);
        list.forEach((item) => {
          (item.allowedTools || []).forEach((tool) => {
            if (tool && !tool.startsWith("!")) {
              nextCatalog.add(tool);
            }
          });
        });
        setCatalog([...nextCatalog]);
        setSelectedKey((prev) =>
          prev && list.some((item) => item.agentKey === prev) ? prev : list[0]?.agentKey ?? null,
        );
        return;
      }

      const [list, tools] = await Promise.all([
        subAgentDefinitionAdminApi.queryList(),
        subAgentDefinitionAdminApi.toolCatalog().catch(() => [] as string[]),
      ]);
      if (seq !== refreshSeqRef.current) return;
      setItems(Array.isArray(list) ? list : []);
      setCatalog(Array.isArray(tools) && tools.length ? tools : ["*"]);
      // 默认选中第一个已有定义，进页面就能看/改，不停在空白新建表单。
      setSelectedKey((prev) => {
        if (prev && list?.some((item) => item.agentKey === prev)) {
          return prev;
        }
        return list?.[0]?.agentKey ?? null;
      });
    } catch (error) {
      if (seq !== refreshSeqRef.current) return;
      const message =
        error instanceof Error ? error.message : "加载子 Agent 列表失败";
      setLoadError(message);
      toastErrorWithRetry(message, () => void refresh());
    } finally {
      if (seq === refreshSeqRef.current) setLoading(false);
    }
  }, [readOnly]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  useSelectedDraftSync(
    selectedKey,
    items,
    selectedDraftKey,
    recordToDraft,
    draft,
    setDraft,
  );

  const onNew = () => {
    confirmDiscard(() => {
      setSelectedKey(null);
      setDraft(EMPTY_DRAFT());
      setFieldErrors({});
    });
  };

  const onSelect = (key: string) => {
    if (key === selectedKey) return;
    confirmDiscard(() => {
      setSelectedKey(key);
      const hit = items.find((item) => item.agentKey === key);
      if (hit) {
        setDraft(recordToDraft(hit));
      }
      setFieldErrors({});
    });
  };

  const onSave = async () => {
    if (saving) return;
    if (readOnly && !draft.isNew) {
      return;
    }
    // 先校验最小可运行契约：错误贴字段 + 聚焦首错，不再只弹 toast。
    const errors: typeof fieldErrors = {};
    if (!draft.agentKey.trim()) errors.agentKey = "agentKey 必填";
    if (!draft.whenToUse.trim()) errors.whenToUse = "何时调用必填";
    if (!draft.systemPrompt.trim()) errors.systemPrompt = "系统提示词必填";
    setFieldErrors(errors);
    if (Object.keys(errors).length > 0) {
      focusFirstInvalidField(formRef.current);
      return;
    }
    setSaving(true);
    try {
      const payload: SubAgentDefinitionUpsertPayload = {
        agentKey: draft.agentKey.trim(),
        displayName: draft.displayName?.trim() || undefined,
        whenToUse: draft.whenToUse.trim(),
        systemPrompt: draft.systemPrompt,
        allowedTools: draft.allowedTools?.length
          ? draft.allowedTools
          : undefined,
        disallowedTools: draft.disallowedTools?.length
          ? draft.disallowedTools
          : undefined,
        toolPolicyMode: draft.toolPolicyMode || "inherit",
        deferredTools:
          draft.toolPolicyMode === "custom" && draft.deferredTools?.length
            ? draft.deferredTools
            : undefined,
        maxSteps: draft.maxSteps ?? null,
        status: draft.status ?? 1,
      };
      if (draft.isNew) {
        // 新建和更新共用 payload，但分别调用后端生命周期操作。
        if (readOnly) {
          await catalogApi.createSubAgent(payload);
        } else {
          await subAgentDefinitionAdminApi.create(payload);
        }
        toast.success("已创建并热加载");
      } else {
        await subAgentDefinitionAdminApi.update(payload);
        toast.success("已更新并热加载");
      }
      await refresh();
      setSelectedKey(payload.agentKey);
    } catch (error) {
      toastErrorWithRetry(
        error instanceof Error ? error.message : "保存失败",
        () => void onSave()
      );
    } finally {
      setSaving(false);
    }
  };

  const onDelete = () => {
    // 删除是软删除且会影响运行时 Registry，必须绑定当前已保存定义；防护靠 5s 撤销窗口，不再二次确认。
    if (readOnly || !selectedKey || draft.isNew) {
      return;
    }
    const deletingKey = selectedKey;
    // 删除去 confirm 只留撤销：本地先移除，5s 内可撤销，窗口结束才真删。
    // 撤销窗口内不发删除请求：先本地移除，撤销原样恢复。
    const prevItems = items;
    const prevDraft = draft;
    setItems(items.filter((item) => item.agentKey !== deletingKey));
    setSelectedKey(null);
    setDraft(EMPTY_DRAFT());
    setFieldErrors({});
    const restore = () => {
      setItems(prevItems);
      setSelectedKey(deletingKey);
      setDraft(prevDraft);
    };
    let undone = false;
    const timer = window.setTimeout(() => {
      if (undone) return;
      void (async () => {
        try {
          await subAgentDefinitionAdminApi.remove(deletingKey);
          await refresh();
        } catch (error) {
          restore();
          toastErrorWithRetry(
            error instanceof Error
              ? error.message
              : "删除失败，已恢复该定义",
            () => onDelete()
          );
        }
      })();
    }, 5000);
    toastDeletedWithUndo("子 Agent 已删除", () => {
      undone = true;
      window.clearTimeout(timer);
      restore();
    });
  };

  const onReload = async () => {
    // Registry 重载完成后重新拉取列表，让管理页显示运行时实际生效的定义数量。
    if (readOnly) {
      return;
    }
    try {
      const count = await subAgentDefinitionAdminApi.reload();
      toast.success(`Registry 已重载，配置条数 ${count}`);
      await refresh();
    } catch (error) {
      toastErrorWithRetry(
        error instanceof Error ? error.message : "重载失败",
        () => void onReload()
      );
    }
  };

  const toolOptions = useMemo(
    () => catalog.map((name) => ({
      label: name,
      value: name
    })),
    [catalog],
  );

  const deferredToolOptions = useMemo(
    () => {
      const allowed = draft.allowedTools || [];
      const allowAll = allowed.length === 0 || allowed.includes("*");
      return catalog
        .filter((name) => name !== "*" && (allowAll || allowed.includes(name)))
        .map((name) => ({
          label: name,
          value: name,
        }));
    },
    [catalog, draft.allowedTools],
  );
  const draftLocked = readOnly && !draft.isNew;

  return (
    <div className="workspace-admin-shell">
      <WorkspaceAdminHeader
        title="子 Agent 装配"
        description="定义可被主 Agent 调度的角色、指令与工具边界。保存后立即热加载。"
        icon={Bot}
        embedded={embedded}
      />

      <div className="workspace-admin-body">
        <div className="workspace-admin-body-inner">
          <div className="workspace-admin-workbench">
            <aside className="workspace-admin-rail">
              <div className="workspace-admin-section-head">
                <div>
                  <div className="workspace-admin-section-title">定义列表</div>
                  <div className="workspace-admin-section-meta">
                    {items.length} 个可调度角色
                  </div>
                </div>
                <div className="flex gap-1">
                  <SimpleTooltip label="刷新列表">
                  <span className="inline-flex">
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon-sm"
                    onClick={() => void refresh()}
                    disabled={loading}
                    aria-label="刷新子 Agent 列表"
                  >
                    <span key={loading ? "loading" : "idle"} className="cute-icon-swap">
                      {loading ? (
                        <Spinner className="h-4 w-4" />
                      ) : (
                        <RefreshCcw className="h-4 w-4" />
                      )}
                    </span>
                  </Button>
                  </span>
                  </SimpleTooltip>
                  <SimpleTooltip label="新建子 Agent">
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon-sm"
                    onClick={onNew}
                    aria-label="新建子 Agent"
                  >
                    <Plus className="h-4 w-4" />
                  </Button>
                  </SimpleTooltip>
                </div>
              </div>

              <div className="workspace-admin-list" aria-busy={loading || undefined}>
                {items.length === 0 && !loading && loadError ? (
                  <EmptyState
                    variant="unavailable"
                    unavailableKind={
                      typeof navigator !== "undefined" && !navigator.onLine
                        ? "offline"
                        : "error"
                    }
                    role="alert"
                    title="子 Agent 列表加载失败"
                    description={loadError}
                    action={
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        onClick={() => void refresh()}
                      >
                        <RefreshCcw className="h-4 w-4" />
                        重新加载
                      </Button>
                    }
                  />
                ) : items.length === 0 && !loading ? (
                  <EmptyState
                    variant="compact"
                    title="暂无自定义子 Agent"
                    action={
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        onClick={onNew}
                      >
                        <Plus className="h-4 w-4" />
                        新建子 Agent
                      </Button>
                    }
                  />
                ) : loading && items.length === 0 ? (
                  <div className="workspace-admin-empty cute-empty-enter" role="status">
                    加载中…
                  </div>
                ) : null}
                <AnimatePresence initial={false} mode="popLayout">
                {items.map((item) => (
                  <motion.button
                    key={item.agentKey}
                    {...listItem()}
                    type="button"
                    onClick={() => onSelect(item.agentKey)}
                    data-active={selectedKey === item.agentKey}
                    className="workspace-admin-list-item"
                  >
                    <span className="flex min-w-0 items-center gap-2">
                      <span
                        aria-hidden="true"
                        className={
                          selectedKey === item.agentKey
                            ? "flex size-7 shrink-0 scale-105 items-center justify-center rounded-full bg-[var(--apple-accent-soft)] text-ui-sm font-semibold text-action shadow-[0_0_0_2px_var(--apple-accent)] transition-transform"
                            : "flex size-7 shrink-0 items-center justify-center rounded-full bg-fill-2 text-ui-sm font-semibold text-chat-text-soft transition-transform"
                        }
                      >
                        {(item.displayName || item.agentKey).slice(0, 1).toUpperCase()}
                      </span>
                      <span className="workspace-admin-list-item-title min-w-0 truncate">
                        {item.displayName || item.agentKey}
                      </span>
                    </span>
                    <span className="workspace-admin-list-item-meta">
                      <span className="workspace-admin-list-item-code">
                        {item.agentKey}
                      </span>
                      <span
                        className="workspace-admin-status"
                        data-disabled={item.status === 0}
                      >
                        <span
                          className="workspace-admin-status-dot"
                          aria-hidden="true"
                        />
                        {item.status === 0 ? "禁用" : "启用"}
                      </span>
                    </span>
                  </motion.button>
                ))}
                </AnimatePresence>
              </div>

              <div className="workspace-admin-footer">
                <Button
                  type="button"
                  variant="action" className="w-full"
                  onClick={onNew}
                >
                  <Plus className="h-4 w-4" />
                  新建子 Agent
                </Button>
                <Button
                  type="button"
                  variant="action-outline" className="w-full"
                  onClick={() => void onReload()}
                  disabled={readOnly}
                >
                  重载 Registry
                </Button>
              </div>
            </aside>

            <section className="workspace-admin-panel" ref={formRef}>
              <div className="workspace-admin-panel-head">
                <div>
                  <div className="workspace-admin-panel-title">
                    {draft.isNew ? "新建子 Agent" : `编辑 · ${draft.agentKey}`}
                  </div>
                  <div className="workspace-admin-panel-subtitle">
                    角色定义会影响主 Agent 的调度描述与工具权限。
                    {draftDirty ? (
                      <span className="ml-2 inline-flex items-center gap-1 text-danger">
                        <span
                          aria-hidden="true"
                          className="size-1.5 rounded-full bg-danger"
                        />
                        未保存
                      </span>
                    ) : null}
                  </div>
                </div>
                <div className="flex flex-wrap gap-2">
                  {!draft.isNew ? (
                    <Button
                      type="button"
                      variant="danger-ghost"
                      onClick={onDelete}
                      disabled={saving || readOnly}
                    >
                      <Trash2 className="h-4 w-4" />
                      删除
                    </Button>
                  ) : null}

                </div>
              </div>

              <div className="workspace-admin-panel-body">
                <div className="workspace-admin-form-section">
                  <div className="workspace-admin-form-section-title">
                    角色身份
                  </div>
                  <div className="grid gap-4 sm:grid-cols-2">
                    <label>
                      <span className="workspace-admin-field-label">
                        agentKey（subagent_type）
                      </span>
                      <Input
                        id="sub-agent-agent-key"
                        aria-invalid={Boolean(fieldErrors.agentKey) || undefined}
                        aria-describedby={
                          fieldErrors.agentKey
                            ? "sub-agent-agent-key-error"
                            : undefined
                        }
                        value={draft.agentKey}
                        disabled={!draft.isNew || saving}
                        onChange={(e) =>
                          patchDraft({ agentKey: e.target.value })
                        }
                        placeholder="例：code-reviewer"
                        className="font-mono placeholder:text-foreground-subtlest"
                      />
                      {fieldErrors.agentKey ? (
                        <InlineError
                          id="sub-agent-agent-key-error"
                          className="mt-1.5 block text-ui-sm text-danger"
                        >
                          {fieldErrors.agentKey}
                        </InlineError>
                      ) : null}
                    </label>
                    <label>
                      <span className="workspace-admin-field-label">
                        展示名
                      </span>
                      <Input
                        value={draft.displayName || ""}
                        disabled={draftLocked || saving}
                        onChange={(e) =>
                          patchDraft({ displayName: e.target.value })
                        }
                        placeholder="例：代码审查"
                        className="placeholder:text-foreground-subtlest"
                      />
                    </label>
                  </div>
                  <div className="mt-4 grid gap-4 sm:grid-cols-2">
                    <label>
                      <span className="workspace-admin-field-label">
                        工具装配方式
                      </span>
                      <Select
                        disabled={draftLocked || saving}
                        value={draft.toolPolicyMode || "inherit"}
                        onValueChange={(value) =>
                          patchDraft({
                            toolPolicyMode: value as "inherit" | "custom",
                            deferredTools:
                              value === "custom" ? draft.deferredTools : [],
                          })
                        }
                      >
                        <SelectTrigger className="w-full">
                          <SelectValue />
                        </SelectTrigger>
                        <SelectContent>
                          <SelectItem value="inherit">继承主 Agent 工具策略</SelectItem>
                          <SelectItem value="custom">自定义工具装配</SelectItem>
                        </SelectContent>
                      </Select>
                    </label>
                    <label>
                      <span className="workspace-admin-field-label">
                        延迟加载工具
                      </span>
                      <MultiSelect
                        options={deferredToolOptions}
                        value={draft.deferredTools || []}
                        disabled={draftLocked || saving || draft.toolPolicyMode !== "custom"}
                        onChange={(value) =>
                          patchDraft({ deferredTools: value })
                        }
                        placeholder={
                          draft.toolPolicyMode === "custom"
                            ? "选择进入 tool_search 的工具"
                            : "切换为自定义后可配置"
                        }
                      />
                    </label>
                  </div>
                </div>

                <div className="workspace-admin-form-section">
                  <div className="workspace-admin-form-section-title">
                    调度指令
                  </div>
                  <div className="grid gap-4">
                    <label>
                      <span className="workspace-admin-field-label">
                        何时调用（主 Agent 何时调用它）
                      </span>
                      <Input
                        id="sub-agent-when-to-use"
                        aria-invalid={Boolean(fieldErrors.whenToUse) || undefined}
                        aria-describedby={
                          fieldErrors.whenToUse
                            ? "sub-agent-when-to-use-error"
                            : undefined
                        }
                        value={draft.whenToUse}
                        disabled={draftLocked || saving}
                        onChange={(e) =>
                          patchDraft({ whenToUse: e.target.value })
                        }
                        placeholder="例：只读代码审查、安全与可维护性建议"
                        className="placeholder:text-foreground-subtlest"
                      />
                      {fieldErrors.whenToUse ? (
                        <InlineError
                          id="sub-agent-when-to-use-error"
                          className="mt-1.5 block text-ui-sm text-danger"
                        >
                          {fieldErrors.whenToUse}
                        </InlineError>
                      ) : null}
                    </label>
                    <label>
                      <span className="workspace-admin-field-label">
                        系统提示词（systemPrompt）
                      </span>
                      <Textarea
                        id="sub-agent-system-prompt"
                        aria-invalid={
                          Boolean(fieldErrors.systemPrompt) || undefined
                        }
                        aria-describedby={
                          fieldErrors.systemPrompt
                            ? "sub-agent-system-prompt-error"
                            : undefined
                        }
                        value={draft.systemPrompt}
                        disabled={draftLocked || saving}
                        rows={10}
                        onChange={(e) =>
                          patchDraft({ systemPrompt: e.target.value })
                        }
                        placeholder="例：你是代码审查子 Agent，只读分析并给出建议"
                        className="font-mono text-ui-sm placeholder:text-foreground-subtlest"
                      />
                      {fieldErrors.systemPrompt ? (
                        <InlineError
                          id="sub-agent-system-prompt-error"
                          className="mt-1.5 block text-ui-sm text-danger"
                        >
                          {fieldErrors.systemPrompt}
                        </InlineError>
                      ) : null}
                    </label>
                  </div>
                </div>

                <div className="workspace-admin-form-section">
                  <div className="workspace-admin-form-section-title">
                    工具边界
                  </div>
                  <div className="grid gap-4 sm:grid-cols-2">
                    <label>
                      <span className="workspace-admin-field-label">
                        允许工具（* 表示全部）
                      </span>
                      <MultiSelect
                        options={toolOptions}
                        value={draft.allowedTools || []}
                        disabled={draftLocked || saving}
                        onChange={(value) =>
                          patchDraft({ allowedTools: value })
                        }
                        placeholder="选择工具"
                      />
                    </label>
                    <label>
                      <span className="workspace-admin-field-label">
                        禁止工具
                      </span>
                      <MultiSelect
                        options={toolOptions.filter((o) => o.value !== "*")}
                        value={draft.disallowedTools || []}
                        disabled={draftLocked || saving}
                        onChange={(value) =>
                          patchDraft({ disallowedTools: value })
                        }
                        placeholder="可选"
                      />
                    </label>
                  </div>
                </div>

                <div className="workspace-admin-form-section">
                  <div className="workspace-admin-form-section-title">
                    执行边界
                  </div>
                  <div className="grid gap-4 sm:grid-cols-2">
                    <label>
                      <span className="workspace-admin-field-label">
                        maxSteps
                      </span>
                      <Input
                        type="number"
                        value={draft.maxSteps ?? ""}
                        disabled={draftLocked || saving}
                        onChange={(e) => {
                          const raw = e.target.value;
                          patchDraft({
                            maxSteps: raw === "" ? null : Number(raw),
                          });
                        }}
                        placeholder="例：10，留空默认沿用 React 配置"
                        className="placeholder:text-foreground-subtlest"
                      />
                    </label>
                    <label className="flex items-center gap-3 self-end pb-2">
                      <Switch
                        checked={(draft.status ?? 1) === 1}
                        disabled={draftLocked || saving}
                        onChange={(checked) =>
                          patchDraft({ status: checked ? 1 : 0 })
                        }
                      />
                      <span>
                        <span className="workspace-admin-field-label mb-0">
                          启用此定义
                        </span>
                        <span className="workspace-admin-field-hint mt-1">
                          禁用后主 Agent 不会再调度它。
                        </span>
                      </span>
                    </label>
                  </div>
                </div>
              </div>
              <div className="workspace-admin-sticky-save flex flex-wrap items-center gap-3 px-1 py-3">
                <span className="text-ui-sm text-chat-text-soft" role="status">
                  {draftDirty ? "有未保存修改" : "已保存"}
                </span>
                <Button
                  type="button"
                  variant={draftDirty ? "action" : "action-outline"}
                  className="ml-auto"
                  onClick={() => void onSave()}
                  disabled={saving || draftLocked || !draftDirty}
                  aria-busy={saving || undefined}
                  aria-label={
                    draftDirty ? "保存定义（有未保存修改）" : "保存定义（无修改）"
                  }
                >
                  {saving ? (
                    <Spinner className="h-4 w-4" />
                  ) : draftDirty ? (
                    <span
                      aria-hidden="true"
                      className="size-1.5 rounded-full bg-current"
                    />
                  ) : null}
                  保存定义
                </Button>
              </div>
            </section>
          </div>
        </div>
      </div>
    </div>
  );
};

export default SubAgentAdmin;
