import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { cn } from "@/lib/utils";
import { Check, Cpu, Info, Plus, Trash2, Zap } from "lucide-react";
import { Switch } from "@/components/ui/switch";
import { Checkbox } from "@/components/ui/checkbox";
import { confirm } from "@/components/ui/confirm-dialog";
import { InlineError } from "@/components/ui/alert";
import { focusFirstInvalidField, isFormDirty } from "@/lib/formGovernance";
import { toastDeletedWithUndo, toastErrorWithRetry } from "@/lib/toastActions";

import WorkspaceAdminHeader from "@/components/WorkspaceAdminHeader";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { EmptyState } from "@/components/ui/empty-state";
import {
  Dialog,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { catalogApi } from "@/services/catalog";
import { isAdminUser, useAuth } from "@/stores/auth";
import {
  isFallbackModelUsage,
  llmModelAdminApi,
  type LlmApiRecord,
  type LlmModelRecord,
  type LlmModelUpsertPayload,
} from "@/services/llmModelAdmin";
import { toast } from "sonner";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { SearchField } from "@/components/ui/search-field";
import { HighlightText } from "@/components/ui/highlight-text";
import { AnimatePresence, motion } from "motion/react";
import { Skeleton } from "@/components/ui/skeleton";
import { ContentSwap, useListItemMotion } from "@/components/ui/content-swap";
import { SPRING_SOFT, useMotionConfig } from "@/lib/motion";

import {
  collapseTestModelDuplicates,
  matchProviderId,
  modelUsageBadgeLabel,
  PROVIDER_PRESETS,
  type ProviderPreset,
} from "./meta";

type EditorState = {
  isNew: boolean;
  id?: number;
  modelId: string;
  modelName: string;
  baseUrl: string;
  apiKey: string;
  apiMode: "chat_completions" | "responses";
  completionsPath: string;
  responsesPath: string;
  embeddingsPath: string;
  modelType: string;
  modelUsage: string;
  isFallback: boolean;
  supportsThinking: number;
  supportsImage: number;
  contextWindow: number | null;
  status: number;
  apiId?: string;
  existingApiKey?: string;
  providerId: string;
};

type TestResult = {
  ok: boolean;
  ms: number;
  message?: string;
  status?: string;
  probedAt?: string;
  error?: string | null;
};

const EMPTY_EDITOR = (preset?: ProviderPreset): EditorState => ({
  isNew: true,
  modelId: "",
  modelName: "",
  baseUrl: preset?.baseUrl ?? "",
  apiKey: "",
  apiMode: "responses",
  completionsPath: preset?.completionsPath ?? "/chat/completions",
  responsesPath: "/responses",
  embeddingsPath: "/embeddings",
  modelType: "openai",
  modelUsage: "default",
  isFallback: false,
  supportsThinking: 0,
  supportsImage: 0,
  contextWindow: null,
  status: 1,
  providerId: preset?.id ?? "custom",
});

function maskKey(key?: string) {
  if (!key) return "";
  if (key.length <= 10) return "••••";
  return `${key.slice(0, 6)}••••${key.slice(-4)}`;
}

function modelKey(model: LlmModelRecord) {
  return model.id == null ? model.modelId : String(model.id);
}

function toEditor(model: LlmModelRecord, api?: LlmApiRecord): EditorState {
  const modelUsage = model.modelUsage || "default";
  return {
    isNew: false,
    id: model.id,
    modelId: model.modelId,
    modelName: model.modelName,
    baseUrl: api?.baseUrl || "",
    apiKey: maskKey(api?.apiKey),
    existingApiKey: api?.apiKey,
    apiMode: api?.apiMode === "chat_completions" ? "chat_completions" : "responses",
    completionsPath: api?.completionsPath || "/chat/completions",
    responsesPath: api?.responsesPath || "/responses",
    embeddingsPath: api?.embeddingsPath || "/embeddings",
    modelType: model.modelType || "openai",
    modelUsage,
    isFallback: isFallbackModelUsage(modelUsage),
    supportsThinking: model.supportsThinking ?? 0,
    supportsImage: model.supportsImage ?? 0,
    contextWindow: model.contextWindow ?? null,
    status: model.status ?? 1,
    apiId: model.apiId,
    providerId: matchProviderId(api?.baseUrl),
  };
}

type ModelFieldErrors = Partial<
  Record<"modelId" | "modelName" | "baseUrl" | "apiKey" | "responsesPath", string>
>;

/** 校验文案用界面标签名，不用内部字段名；错误贴字段渲染并聚焦首错。 */
function validateModelForm(
  state: EditorState,
  requireApiKey: boolean
): ModelFieldErrors {
  const errors: ModelFieldErrors = {};
  if (!state.modelName.trim()) errors.modelName = "模型标识（上游 model）必填";
  if (!state.modelId.trim()) errors.modelId = "模型 ID 必填";
  if (!state.baseUrl.trim()) errors.baseUrl = "Base URL 必填";
  if (requireApiKey && !state.apiKey.trim()) errors.apiKey = "API Key 必填";
  if (state.apiMode === "responses" && !state.responsesPath.trim()) {
    errors.responsesPath = "Responses 路径必填";
  }
  return errors;
}

function Field({
  label,
  hint,
  children,
  className,
  required,
  error,
  errorId,
}: {
  label: string;
  hint?: string;
  children: React.ReactNode;
  className?: string;
  required?: boolean;
  error?: string;
  errorId?: string;
}) {
  return (
    <label className={cn("block min-w-0", className)}>
      <span className="workspace-admin-field-label mb-1.5 block truncate" title={label}>
        {label}
        {required ? (
          <span className="text-danger"> *</span>
        ) : null}
      </span>
      {children}
      {error ? (
        <InlineError id={errorId} className="mt-1.5 block text-ui-sm text-danger">
          {error}
        </InlineError>
      ) : hint ? (
        <span className="workspace-admin-field-hint mt-1.5">{hint}</span>
      ) : null}
    </label>
  );
}

type ModelAdminProps = {
  /** 嵌在 Home 主布局内时隐藏返回/工作台切换，只保留标题与新增 */
  embedded?: boolean;
};


/** 模型列表骨架行：与列表项同构（状态点 + 标题 + 次级行），shimmer 走 Skeleton 原语。 */
function ModelSkeletonRows() {
  return (
    <div role="status" aria-label="模型列表加载中" className="space-y-1 p-1">
      {[72, 56, 64, 48].map((width, index) => (
        <div key={index} aria-hidden="true" className="px-2 py-2">
          <Skeleton className="h-3.5" style={{ width: `${width}%` }} />
          <Skeleton className="mt-2 h-3 w-2/3" />
        </div>
      ))}
    </div>
  );
}

const ModelAdmin: CuteType.FC<ModelAdminProps> = ({ embedded }) => {
  const auth = useAuth();
  const readOnly = !isAdminUser(auth.user);
  const [models, setModels] = useState<LlmModelRecord[]>([]);
  const [apis, setApis] = useState<LlmApiRecord[]>([]);
  const [loading, setLoading] = useState(false);
  // 加载失败与真空分开：失败保留已有列表并给重试，不误导去新建。
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [probing, setProbing] = useState(false);
  const [testResult, setTestResult] = useState<TestResult | null>(null);
  const [selectedId, setSelectedId] = useState<string>("");
  const [query, setQuery] = useState("");
  // 搜索筛选：按模型名/标识/用途/API id 过滤左栏，编辑器选中态不受影响。
  // test_model 脏数据展示层折叠（不删库）：只留第一条可编辑/删除。
  const { visible: displayModels, hiddenCount: hiddenTestModelCount } =
    useMemo(() => collapseTestModelDuplicates(models), [models]);
  const filteredModels = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return displayModels;
    return displayModels.filter((m) =>
      [m.modelName, m.modelId, m.modelUsage, m.apiId].some((field) =>
        field?.toLowerCase().includes(q)
      )
    );
  }, [displayModels, query]);
  const [editor, setEditor] = useState<EditorState | null>(null);
  const [addOpen, setAddOpen] = useState(false);
  const [addForm, setAddForm] = useState<EditorState>(() => EMPTY_EDITOR());
  // dirty 防护：与已保存/打开时快照比对，切换/关闭前确认，保存钮高亮。
  const [editorSnapshot, setEditorSnapshot] = useState<EditorState | null>(null);
  const [addSnapshot, setAddSnapshot] = useState<EditorState | null>(null);
  const [editorErrors, setEditorErrors] = useState<ModelFieldErrors>({});
  const [addErrors, setAddErrors] = useState<ModelFieldErrors>({});
  const editorFormRef = useRef<HTMLDivElement>(null);
  // refresh 只读当前选中 id 的 ref：切换模型不因 selectedId 变化整表重拉覆盖编辑器。
  const selectedIdRef = useRef("");
  const editorIdRef = useRef<string | null>(null);
  const addFormRef = useRef<HTMLDivElement>(null);
  const editorDirty = isFormDirty(editor, editorSnapshot);
  selectedIdRef.current = selectedId;
  editorIdRef.current = editor?.id == null ? null : String(editor.id);
  const addDirty = addOpen && isFormDirty(addForm, addSnapshot);

  const confirmDiscard = useCallback(
    (dirty: boolean, onDiscard: () => void) => {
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
    },
    []
  );
  const { reduce } = useMotionConfig();
  const listItem = useListItemMotion();

  const apiMap = useMemo(() => {
    const map = new Map<string, LlmApiRecord>();
    apis.forEach((a) => map.set(a.apiId, a));
    return map;
  }, [apis]);

  const selected = useMemo(
    () => models.find((m) => modelKey(m) === selectedId) ?? null,
    [models, selectedId],
  );

  const refresh = useCallback(
    async (
      keepId?: string,
      preferredModelId?: string,
      preserveEditor = false
    ) => {
      setLoading(true);
      try {
        let nextModels: LlmModelRecord[];
        let nextApis: LlmApiRecord[] = [];
        if (readOnly) {
          const catalogList = await catalogApi.listModels();
          nextModels = Array.isArray(catalogList)
            ? catalogList.map((model) => ({
              id: undefined,
              modelId: model.modelId,
              apiId: "",
              modelName: model.modelName,
              modelType: model.modelType,
              supportsThinking: model.supportsThinking,
              supportsImage: model.supportsImage,
              contextWindow: model.contextWindow,
              status: model.status,
              modelUsage: model.modelUsage,
            }))
            : [];
        } else {
          const [modelList, apiList] = await Promise.all([
            llmModelAdminApi.listModels(),
            llmModelAdminApi.listApis(),
          ]);
          nextModels = Array.isArray(modelList) ? modelList : [];
          nextApis = Array.isArray(apiList) ? apiList : [];
        }
        setModels(nextModels);
        setApis(nextApis);
        // 选中态只落在展示层可见行上，不选中被折叠的 test_model 重复行。
        const visibleModels = collapseTestModelDuplicates(nextModels).visible;

        const preferred = preferredModelId
          ? visibleModels.find((m) => m.modelId === preferredModelId)
          : undefined;
        let prefer = "";
        if (keepId && visibleModels.some((m) => modelKey(m) === keepId)) {
          prefer = keepId;
        } else if (preferred) {
          prefer = modelKey(preferred);
        } else if (
          selectedIdRef.current &&
          visibleModels.some((m) => modelKey(m) === selectedIdRef.current)
        ) {
          prefer = selectedIdRef.current;
        } else if (visibleModels[0]) {
          prefer = modelKey(visibleModels[0]);
        }
        if (!preserveEditor) {
          setSelectedId(prefer);
          if (prefer) {
            const hit = visibleModels.find((m) => modelKey(m) === prefer);
            const api = hit && !readOnly
              ? nextApis.find((a) => a.apiId === hit.apiId)
              : undefined;
            const nextEditor = hit ? toEditor(hit, api) : null;
            setEditor(nextEditor);
            setEditorSnapshot(nextEditor);
            setEditorErrors({});
          } else {
            setEditor(null);
            setEditorSnapshot(null);
          }
          setTestResult(null);
        }
        setLoadError(null);
      } catch (error) {
        setLoadError(
          error instanceof Error ? error.message : "加载模型列表失败",
        );
      } finally {
        setLoading(false);
      }
    },
    [readOnly],
  );

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const select = (modelId: string) => {
    if (modelId === selectedId) return;
    confirmDiscard(editorDirty, () => {
      setSelectedId(modelId);
      setTestResult(null);
      const hit = models.find((m) => modelKey(m) === modelId);
      const nextEditor = hit ? toEditor(hit, apiMap.get(hit.apiId)) : null;
      setEditor(nextEditor);
      setEditorSnapshot(nextEditor);
      setEditorErrors({});
    });
  };

  const patchEditor = (patch: Partial<EditorState>) => {
    setEditor((prev) =>
      prev
        ? {
          ...prev,
          ...patch,
        }
        : prev,
    );
    setEditorErrors((prev) => {
      const next = { ...prev };
      (Object.keys(patch) as Array<keyof ModelFieldErrors>).forEach((key) => {
        delete next[key];
      });
      return next;
    });
  };

  const patchAdd = (patch: Partial<EditorState>) => {
    setAddForm((prev) => ({ ...prev, ...patch }));
    setAddErrors((prev) => {
      const next = { ...prev };
      (Object.keys(patch) as Array<keyof ModelFieldErrors>).forEach((key) => {
        delete next[key];
      });
      return next;
    });
  };

  const applyProvider = (target: "editor" | "add", providerId: string) => {
    const preset =
      PROVIDER_PRESETS.find((p) => p.id === providerId) ??
      PROVIDER_PRESETS[PROVIDER_PRESETS.length - 1];
    const patch: Partial<EditorState> = {
      providerId: preset.id,
      baseUrl:
        preset.baseUrl ||
        (target === "editor" ? editor?.baseUrl : addForm.baseUrl) ||
        "",
      completionsPath: preset.completionsPath,
    };
    if (target === "editor") patchEditor(patch);
    else patchAdd(patch);
  };

  const toPayload = (state: EditorState): LlmModelUpsertPayload => ({
    id: state.id,
    modelId: state.modelId.trim(),
    modelName: state.modelName.trim(),
    baseUrl: state.baseUrl.trim(),
    apiKey: state.apiKey,
    apiMode: state.apiMode,
    completionsPath: state.completionsPath.trim() || "/chat/completions",
    responsesPath: state.responsesPath.trim() || "/responses",
    embeddingsPath: state.embeddingsPath.trim() || "/embeddings",
    modelType: state.modelType.trim() || "openai",
    modelUsage: state.isFallback
      ? "fallback"
      : isFallbackModelUsage(state.modelUsage)
        ? "default"
        : state.modelUsage.trim() || "default",
    supportsThinking: state.supportsThinking ?? 0,
    supportsImage: state.supportsImage ?? 0,
    contextWindow: state.contextWindow,
    status: state.status,
    apiId: state.apiId,
  });

  const onSave = async () => {
    if (saving) return;
    if (!editor || readOnly) return;
    const errors = validateModelForm(editor, false);
    setEditorErrors(errors);
    if (Object.keys(errors).length > 0) {
      focusFirstInvalidField(editorFormRef.current);
      return;
    }
    setSaving(true);
    try {
      await llmModelAdminApi.upsertBinding(toPayload(editor), {
        isNew: false,
        existingApiKey: editor.existingApiKey,
      });
      toast.success("模型已保存，下一轮对话生效");
      await refresh(editor.id == null ? undefined : String(editor.id));
    } catch (error) {
      toastErrorWithRetry(
        error instanceof Error ? error.message : "保存失败",
        () => void onSave()
      );
    } finally {
      setSaving(false);
    }
  };

  const onAdd = async () => {
    if (saving) return;
    const errors = validateModelForm(addForm, true);
    setAddErrors(errors);
    if (Object.keys(errors).length > 0) {
      focusFirstInvalidField(addFormRef.current);
      return;
    }
    setSaving(true);
    try {
      const payload = toPayload(addForm);
      if (readOnly) {
        await catalogApi.createModel({
          ...payload,
          modelUsage: "default",
        });
      } else {
        await llmModelAdminApi.upsertBinding(payload, { isNew: true });
      }
      toast.success("已新增模型，可直接在对话中选用");
      setAddOpen(false);
      setAddForm(EMPTY_EDITOR());
      setAddSnapshot(null);
      setAddErrors({});
      await refresh(undefined, payload.modelId);
    } catch (error) {
      toastErrorWithRetry(
        error instanceof Error ? error.message : "新增失败",
        () => void onAdd()
      );
    } finally {
      setSaving(false);
    }
  };

  const onDelete = (model: LlmModelRecord) => {
    if (readOnly || model.id == null) {
      return;
    }
    const modelId = model.id;
    // 删除去 confirm 只留撤销：本地先移除，5s 内可撤销，窗口结束才真删（含凭据清理）。
    // 撤销窗口内不发删除请求：先本地移除，点撤销原样恢复，
    // 窗口结束才真删，失败整体恢复并给重试。
    const prevModels = models;
    const prevSelectedId = selectedId;
    const prevEditor = editor;
    const prevSnapshot = editorSnapshot;
    const remaining = models.filter((m) => m.id !== modelId);
    setModels(remaining);
    if (selectedId === modelKey(model)) {
      const next = remaining[0];
      setSelectedId(next ? modelKey(next) : "");
      const nextEditor = next
        ? toEditor(next, apiMap.get(next.apiId))
        : null;
      setEditor(nextEditor);
      setEditorSnapshot(nextEditor);
      setEditorErrors({});
    }
    const restore = () => {
      setModels(prevModels);
      setSelectedId(prevSelectedId);
      setEditor(prevEditor);
      setEditorSnapshot(prevSnapshot);
    };
    let undone = false;
    const timer = window.setTimeout(() => {
      if (undone) return;
      void (async () => {
        try {
          const apiId = model.apiId;
          await llmModelAdminApi.deleteModel(modelId);
          if (apiId) {
            const stillUsed = prevModels.some(
              (m) => m.apiId === apiId && m.id !== model.id,
            );
            if (!stillUsed) {
              await llmModelAdminApi.deleteApi(apiId).catch(() => undefined);
            }
          }
          await refresh(undefined, undefined, editorDirty);
        } catch (error) {
          restore();
          toastErrorWithRetry(
            error instanceof Error
              ? error.message
              : "删除失败，已恢复该模型",
            () => onDelete(model)
          );
        }
      })();
    }, 5000);
    toastDeletedWithUndo("模型已删除", () => {
      undone = true;
      window.clearTimeout(timer);
      restore();
    });
  };

  const onTest = async () => {
    if (testing || readOnly || editor?.id == null) return;
    const testedId = String(editor.id);
    setTesting(true);
    setTestResult(null);
    try {
      const result = await llmModelAdminApi.testConnectionById(editor.id);
      // 试连期间切了模型：结果不落到新编辑器上。
      if (editorIdRef.current !== testedId) return;
      setTestResult(result);
      if (!result.ok) {
        toast.warning(result.message || "连接失败");
      }
    } catch (error) {
      if (editorIdRef.current !== testedId) return;
      setTestResult({
        ok: false,
        ms: 0,
        message: error instanceof Error ? error.message : "测试失败",
      });
    } finally {
      setTesting(false);
    }
  };

  const onProbeResponses = async () => {
    if (probing || readOnly || editor?.id == null || editor.apiMode !== "responses") return;
    setProbing(true);
    setTestResult(null);
    try {
      const result = await llmModelAdminApi.probeResponsesById(editor.id);
      setTestResult({
        ok: result.ok,
        ms: result.ms,
        message: result.error || result.message || undefined,
        status: result.status,
        probedAt: result.probedAt,
        error: result.error,
      });
      if (!result.ok) {
        toast.warning(result.error || "Responses 探测失败");
      }
      await refresh(String(editor.id), undefined, editorDirty);
    } catch (error) {
      setTestResult({
        ok: false,
        ms: 0,
        message: error instanceof Error ? error.message : "Responses 探测失败",
      });
    } finally {
      setProbing(false);
    }
  };

  const currentPreset = PROVIDER_PRESETS.find(
    (p) => p.id === (editor?.providerId || "custom"),
  );
  const editorLocked = Boolean(readOnly && editor && !editor.isNew);

  return (
    <div className="workspace-admin-shell">
      <WorkspaceAdminHeader
        title="模型配置"
        description="接入用于 Agent 推理的大语言模型，按 API 连接选择 Chat Completions 或 Responses。保存后热生效。"
        icon={Cpu}
        embedded={embedded}
        actions={
          <Button
            type="button"
            variant="action"
            onClick={() => {
              const empty = EMPTY_EDITOR();
              setAddForm(empty);
              setAddSnapshot(empty);
              setAddErrors({});
              setAddOpen(true);
            }}
          >
            <Plus className="size-[15px]" />
            新增模型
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
              只读模式：可查看模型配置，编辑和删除需要管理员权限。
            </div>
          ) : null}
          {loadError ? (
            <div
              role="alert"
              className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg bg-fill-2 px-3 py-2 text-ui-caption text-chat-text-soft"
            >
              <span>
                模型列表加载失败：{loadError}
                {models.length ? "（已保留上次数据）" : ""}
              </span>
              <Button
                type="button"
                variant="action-outline"
                size="sm"
                onClick={() =>
                  confirmDiscard(editorDirty, () => void refresh())
                }
                disabled={loading}
                aria-busy={loading || undefined}
              >
                重试
              </Button>
            </div>
          ) : null}
          <div className="workspace-admin-workbench items-start">
            <aside className="workspace-admin-rail">
              <div className="workspace-admin-section-head">
                <div>
                  <div className="workspace-admin-section-title">
                    已接入模型
                  </div>
                  <div className="workspace-admin-section-meta">
                    {query.trim()
                      ? `${filteredModels.length} / ${displayModels.length} 个配置`
                      : `${displayModels.length} 个配置`}
                  </div>
                </div>
              </div>
              {hiddenTestModelCount > 0 ? (
                <div
                  role="note"
                  className="mb-2 rounded-lg bg-fill-2 px-3 py-2 text-ui-sm leading-5 text-chat-text-soft"
                >
                  已折叠 {hiddenTestModelCount} 条重复的 test_model
                  测试配置（未删除数据库记录，保留一条可编辑或删除）。
                </div>
              ) : null}
              <SearchField
                value={query}
                onValueChange={setQuery}
                placeholder="搜索模型"
                aria-label="搜索模型"
                resultCount={filteredModels.length}
                wrapperClassName="mb-2"
              />
              <div className="workspace-admin-list" aria-busy={loading || undefined}>
              <ContentSwap
                stateKey={
                  loading && displayModels.length === 0
                    ? "skeleton"
                    : !loading && filteredModels.length === 0
                      ? "empty"
                      : "content"
                }
              >
                {loading && displayModels.length === 0 ? (
                  <ModelSkeletonRows />
                ) : null}
                <AnimatePresence initial={false} mode="popLayout">
                {filteredModels.map((m) => {
                  const active = modelKey(m) === selectedId;
                  const enabled = (m.status ?? 1) === 1;
                  const usageLabel = modelUsageBadgeLabel(m.modelUsage);
                  return (
                    <motion.div
                      key={modelKey(m)}
                      {...listItem()}
                      data-active={active}
                      className="workspace-admin-model-item"
                    >
                      {active ? (
                        <motion.div
                          layoutId={reduce ? undefined : "model-admin-active"}
                          className="pointer-events-none absolute inset-0 rounded-sm bg-[var(--apple-accent-soft)] shadow-[inset_2px_0_0_var(--apple-accent)]"
                          transition={reduce ? { duration: 0 } : SPRING_SOFT}
                          aria-hidden="true"
                        />
                      ) : null}
                      <button
                        type="button"
                        data-active={active}
                        className={cn(
                          "workspace-admin-list-item relative z-[1]",
                          active && "font-normal",
                        )}
                        onClick={() => select(modelKey(m))}
                      >
                        <div className="flex min-w-0 items-center gap-2">
                          <span
                            className={cn(
                              "workspace-admin-status-dot",
                              enabled
                                ? "bg-success"
                                : "bg-text-faint",
                            )}
                          />
                          <span
                            className="workspace-admin-list-item-title min-w-0 flex-1 truncate"
                            title={m.modelName || m.modelId}
                          >
                            <HighlightText
                              text={m.modelName || "未设置模型标识"}
                              query={query}
                            />
                          </span>
                          {usageLabel ? (
                            <Badge
                              variant="secondary"
                              className="ml-auto max-w-[40%] shrink-0 text-ui-sm"
                              title={usageLabel}
                            >
                              <span className="min-w-0 truncate">{usageLabel}</span>
                            </Badge>
                          ) : null}
                        </div>
                        <div className="workspace-admin-list-item-meta min-w-0 pl-3.5">
                          <span className="workspace-admin-list-item-code block min-w-0 flex-1 truncate" title={m.modelId}>
                            {PROVIDER_PRESETS.find(
                              (preset) =>
                                preset.id ===
                                matchProviderId(apiMap.get(m.apiId)?.baseUrl)
                            )?.label ?? "自定义"}
                            {" · "}
                            <HighlightText text={m.modelId} query={query} />
                            {apiMap.get(m.apiId)?.apiMode
                              ? ` · ${apiMap.get(m.apiId)?.apiMode === "responses" ? "Responses" : "Chat"}`
                              : ""}
                          </span>
                        </div>
                      </button>
                      <SimpleTooltip
                        label={
                          readOnly
                            ? "管理员可删除模型"
                            : m.id == null
                              ? "该配置无记录 ID，不能删除"
                              : "删除模型"
                        }
                      >
                        <span className="inline-flex">
                          <Button
                            type="button"
                            variant="ghost" size="icon-sm" className="workspace-admin-model-delete text-chat-text-muted hover:text-danger"
                            onClick={() => onDelete(m)}
                            disabled={readOnly || m.id == null}
                            aria-label={`删除模型 ${m.modelId} 配置 ${m.id}`}
                          >
                            <Trash2 className="size-3.5" strokeWidth={2} />
                          </Button>
                        </span>
                      </SimpleTooltip>
                    </motion.div>
                  );
                })}
                </AnimatePresence>
                {!loading && query.trim() && filteredModels.length === 0 && displayModels.length > 0 ? (
                  <EmptyState
                    variant="compact"
                    title={`没有匹配「${query.trim()}」的模型`}
                    action={
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        onClick={() => setQuery("")}
                      >
                        清除搜索
                      </Button>
                    }
                  />
                ) : null}
                {!loading && !loadError && displayModels.length === 0 ? (
                  <EmptyState
                    variant="compact"
                    title="暂无模型"
                    action={
                      <Button
                        type="button"
                        variant="action-outline"
                        size="sm"
                        onClick={() => {
                          const empty = EMPTY_EDITOR();
                          setAddForm(empty);
                          setAddSnapshot(empty);
                          setAddErrors({});
                          setAddOpen(true);
                        }}
                      >
                        <Plus className="size-[15px]" />
                        新增模型
                      </Button>
                    }
                  />
                ) : null}
              </ContentSwap>
              </div>
            </aside>

            {editor && selected ? (
              <div className="min-w-0 flex-1" ref={editorFormRef}>
                <section aria-label="连接配置">
                  <div className="flex flex-row items-center justify-between gap-2.5 border-b border-line px-1 py-3.5">
                    <div>
                      <div className="workspace-admin-panel-title tracking-[-0.01em]">
                        连接配置
                      </div>
                      <div className="workspace-admin-panel-subtitle">
                        {editor.modelId} · 修改后下一轮对话生效
                        {editorDirty ? (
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
                    <div className="flex items-center gap-2.5">
                      <span
                        className="workspace-admin-status"
                        data-disabled={editor.status !== 1}
                      >
                        <span
                          className="workspace-admin-status-dot"
                          aria-hidden="true"
                        />
                        {editor.status === 1 ? "已启用" : "已停用"}
                      </span>
                      <Switch
                        checked={editor.status === 1}
                        disabled={editorLocked}
                        onChange={(checked) =>
                          patchEditor({ status: checked ? 1 : 0 })
                        }
                      />
                    </div>
                  </div>

                  <div className="space-y-4 px-1 py-5">
                    <section className="workspace-admin-form-card" aria-label="连接">
                      <div className="workspace-admin-form-section-title">连接</div>
                    <div className="grid grid-cols-1 gap-4 gap-x-4 @min-[1120px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                      <Field
                        label="接口协议"
                        hint="按 API 连接选择；Responses 模型需先通过真实探测"
                      >
                        <select
                          className="workspace-admin-select h-10 w-full min-w-0"
                          value={editor.apiMode}
                          disabled={editorLocked}
                          onChange={(e) =>
                            patchEditor({
                              apiMode: e.target.value as EditorState["apiMode"],
                            })
                          }
                        >
                          <option value="responses">Responses</option>
                          <option value="chat_completions">Chat Completions</option>
                        </select>
                      </Field>
                      {editor.apiMode === "responses" ? (
                        <Field
                          label="Responses 路径"
                          error={editorErrors.responsesPath}
                          errorId="model-editor-responses-path-error"
                        >
                          <Input
                            id="model-editor-responses-path"
                            aria-invalid={Boolean(editorErrors.responsesPath) || undefined}
                            aria-describedby={
                              editorErrors.responsesPath
                                ? "model-editor-responses-path-error"
                                : undefined
                            }
                            value={editor.responsesPath}
                            disabled={editorLocked}
                            className="font-mono text-ui-caption"
                            placeholder="/responses"
                            onChange={(e) =>
                              patchEditor({ responsesPath: e.target.value })
                            }
                          />
                        </Field>
                      ) : null}
                    </div>
                    <div className="grid grid-cols-1 gap-4 gap-x-4 @min-[1120px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                      <Field label="服务商">
                        <select
                          className="workspace-admin-select h-10 w-full min-w-0"
                          value={editor.providerId}
                          disabled={editorLocked}
                          onChange={(e) =>
                            applyProvider("editor", e.target.value)
                          }
                        >
                          {PROVIDER_PRESETS.map((p) => (
                            <option key={p.id} value={p.id}>
                              {p.label}
                            </option>
                          ))}
                        </select>
                      </Field>
                    </div>

                    {currentPreset?.keyHint ? (
                      <div className="workspace-admin-callout mt-3">
                        <Info
                          className="mt-px size-[14px] shrink-0"
                          strokeWidth={2}
                        />
                        <span>{currentPreset.keyHint}</span>
                      </div>
                    ) : null}

                    <div className="mt-4">
                      <Field
                        label="Base URL"
                        error={editorErrors.baseUrl}
                        errorId="model-editor-base-url-error"
                        hint={
                          editor.providerId !== "custom"
                            ? "由所选服务商预设；改成「自定义」可手填代理地址"
                            : undefined
                        }
                      >
                        <Input
                          id="model-editor-base-url"
                          aria-invalid={Boolean(editorErrors.baseUrl) || undefined}
                          aria-describedby={
                            editorErrors.baseUrl
                              ? "model-editor-base-url-error"
                              : undefined
                          }
                          value={editor.baseUrl}
                          readOnly={editorLocked || editor.providerId !== "custom"}
                          className={cn(
                            "h-10 font-mono text-ui-caption",
                            editor.providerId !== "custom" &&
                              "bg-surface-sunken text-text-muted",
                          )}
                          onChange={(e) =>
                            patchEditor({ baseUrl: e.target.value })
                          }
                        />
                      </Field>
                    </div>

                    <div className="mt-4 grid grid-cols-1 gap-4 @min-[1120px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                      <Field
                        label="API Key"
                        hint="脱敏显示；要轮换 key 请重新输入明文后保存"
                      >
                        <Input
                          type="password"
                          value={editor.apiKey}
                          disabled={editorLocked}
                          className="font-mono text-ui-caption"
                          placeholder="sk-…"
                          onChange={(e) =>
                            patchEditor({ apiKey: e.target.value })
                          }
                        />
                      </Field>
                      <Field label="Completions 路径">
                        <Input
                          value={editor.completionsPath}
                          disabled={editorLocked}
                          className="font-mono text-ui-caption"
                          onChange={(e) =>
                            patchEditor({ completionsPath: e.target.value })
                          }
                        />
                      </Field>
                    </div>
                    </section>
                    <section className="workspace-admin-form-card" aria-label="能力">
                      <div className="workspace-admin-form-section-title">能力</div>
                    <div className="grid grid-cols-1 gap-4 @min-[1120px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                      <div className="flex items-center gap-2 pt-5">
                        <Switch
                          checked={editor.supportsThinking === 1}
                          disabled={editorLocked}
                          onChange={(checked) =>
                            patchEditor({ supportsThinking: checked ? 1 : 0 })
                          }
                        />
                        <span className="text-ui-caption text-text">
                          支持深度思考
                        </span>
                      </div>
                      <div className="flex items-center gap-2 pt-5">
                        <Switch
                          checked={editor.supportsImage === 1}
                          disabled={editorLocked}
                          onChange={(checked) =>
                            patchEditor({ supportsImage: checked ? 1 : 0 })
                          }
                        />
                        <span className="text-ui-caption text-text">
                          支持图片输入
                        </span>
                      </div>
                      <Field label="上下文窗口（token）">
                        <Input
                          type="number"
                          value={editor.contextWindow ?? ""}
                          disabled={editorLocked}
                          className="text-ui-caption"
                          placeholder="如 128000"
                          onChange={(e) => {
                            const raw = e.target.value.trim();
                            patchEditor({
                              contextWindow:
                                raw === "" ? null : Number(raw) || null,
                            });
                          }}
                        />
                      </Field>
                    </div>
                    </section>
                    <section className="workspace-admin-form-card" aria-label="参数">
                      <div className="workspace-admin-form-section-title">参数</div>
                    <div className="grid grid-cols-1 gap-4 @min-[1120px]:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
                      <Field
                        label="模型标识（上游 model）"
                        className="@min-[1120px]:col-span-2"
                        hint="与厂商文档逐字一致，如 grok-4.5 / gpt-4o"
                        error={editorErrors.modelName}
                        errorId="model-editor-model-name-error"
                      >
                        <Input
                          id="model-editor-model-name"
                          aria-invalid={Boolean(editorErrors.modelName) || undefined}
                          aria-describedby={
                            editorErrors.modelName
                              ? "model-editor-model-name-error"
                              : undefined
                          }
                          value={editor.modelName}
                          disabled={editorLocked}
                          className="font-mono text-ui-caption"
                          placeholder="gpt-4o / claude-3-5-sonnet"
                          onChange={(e) =>
                            patchEditor({
                              modelName: e.target.value,
                              modelId: editor.modelId || e.target.value,
                            })
                          }
                        />
                      </Field>
                      <Field
                        label="模型 ID（业务主键，对话引用）"
                        error={editorErrors.modelId}
                        errorId="model-editor-model-id-error"
                      >
                        <Input
                          id="model-editor-model-id"
                          aria-invalid={Boolean(editorErrors.modelId) || undefined}
                          aria-describedby={
                            editorErrors.modelId
                              ? "model-editor-model-id-error"
                              : undefined
                          }
                          value={editor.modelId}
                          disabled
                          className="bg-surface-sunken font-mono text-ui-caption text-text-muted"
                        />
                      </Field>
                      <Field label="模型类型">
                        <Input
                          value={editor.modelType}
                          disabled={editorLocked}
                          className="text-ui-caption"
                          placeholder="openai / deepseek / claude"
                          onChange={(e) =>
                            patchEditor({ modelType: e.target.value })
                          }
                        />
                      </Field>
                      <div className="flex items-center gap-2 pt-5">
                        <Checkbox
                          checked={editor.isFallback}
                          disabled={editorLocked}
                          onCheckedChange={(checked) =>
                            patchEditor({ isFallback: checked === true })
                          }
                        />
<span className="text-ui-caption text-text">备用模型</span>
                      </div>
                    </div>
                    </section>
                  </div>

                  <div className="workspace-admin-sticky-save flex flex-wrap items-center gap-3 px-1 py-3">
                    {editor.apiMode === "responses" ? (
                      <Button
                        type="button"
                        variant="action-outline"
                        disabled={probing || editorLocked}
                        aria-busy={probing || undefined}
                        onClick={() => void onProbeResponses()}
                      >
                        {probing ? (
                          <Spinner className="mr-1 size-[15px]" />
                        ) : (
                          <Zap className="mr-1 size-[15px]" />
                        )}
                        {probing ? "探测中…" : "Responses 探测"}
                      </Button>
                    ) : null}
                    <Button
                      type="button"
                      variant="action-outline"
                      disabled={testing || editorLocked}
                      aria-busy={testing || undefined}
                      onClick={() => void onTest()}
                    >
                      {testing ? (
                        <Spinner className="mr-1 size-[15px]" />
                      ) : (
                        <Zap className="mr-1 size-[15px]" />
                      )}
                      {testing ? "测试中…" : "测试连接"}
                    </Button>
                    {testing || probing ? (
                      <span role="status" aria-live="polite" className="text-ui-caption text-text-muted">
                        {testing ? "正在测试连接…" : "正在探测 Responses…"}
                      </span>
                    ) : null}
                    {testResult?.ok ? (
                      <span className="workspace-admin-status">
                        <Check className="size-[15px]" strokeWidth={2.2} />
                        连接成功 · 延迟 <span className="tabular-nums">{testResult.ms}</span>ms
                      </span>
                    ) : null}
                    {testResult && !testResult.ok ? (
                      <span className="max-w-md truncate text-ui-caption font-normal text-danger">
                        {testResult.message ?? "连接失败"}
                      </span>
                    ) : null}
                    <Button
                      type="button"
                      variant={editorDirty ? "action" : "action-outline"}
                      className="ml-auto"
                      disabled={saving || editorLocked || !editorDirty}
                      aria-busy={saving || undefined}
                      aria-label={
                        editorDirty ? "保存模型（有未保存修改）" : "保存模型（无修改）"
                      }
                      onClick={() => void onSave()}
                    >
                      {editorDirty && !saving ? (
                        <span
                          aria-hidden="true"
                          className="size-1.5 rounded-full bg-current"
                        />
                      ) : null}
                      {saving ? "保存中…" : "保存模型"}
                    </Button>
                  </div>
                </section>
              </div>
            ) : (
              <div className="workspace-admin-panel flex min-h-[280px] flex-col items-center justify-center gap-3 border-dashed bg-surface p-12 text-center">
                <p>选择左侧模型，或新增一个模型</p>
                <Button
                  type="button"
                  variant="action-outline"
                  size="sm"
                  onClick={() => {
                    const empty = EMPTY_EDITOR();
                    setAddForm(empty);
                    setAddSnapshot(empty);
                    setAddErrors({});
                    setAddOpen(true);
                  }}
                >
                  <Plus className="size-[15px]" />
                  新增模型
                </Button>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* 新增模型 Dialog（对齐参考 openFormModal） */}
      <Dialog
        open={addOpen}
        onOpenChange={(open) => {
          if (open) {
            setAddOpen(true);
            return;
          }
          confirmDiscard(addDirty, () => {
            setAddOpen(false);
            setAddForm(EMPTY_EDITOR());
            setAddSnapshot(null);
            setAddErrors({});
          });
        }}
      >
        <DialogContent className="max-h-[90vh] max-w-lg overflow-y-auto">
          <DialogHeader>
            <DialogTitle>新增模型</DialogTitle>
          </DialogHeader>
          <div className="grid gap-4 py-2" ref={addFormRef}>
            <Field
              label="接口协议"
              hint="Responses 需填写真实路径，创建后到详情执行探测"
            >
              <select
                className="workspace-admin-select w-full min-w-0"
                value={addForm.apiMode}
                onChange={(e) =>
                  patchAdd({
                    apiMode: e.target.value as EditorState["apiMode"],
                  })
                }
              >
                <option value="responses">Responses</option>
                <option value="chat_completions">Chat Completions</option>
              </select>
            </Field>
            <Field label="服务商">
              <select
                className="workspace-admin-select w-full min-w-0"
                value={addForm.providerId}
                onChange={(e) => applyProvider("add", e.target.value)}
              >
                {PROVIDER_PRESETS.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.label}
                  </option>
                ))}
              </select>
            </Field>
            <Field
              label="Base URL"
              required
              error={addErrors.baseUrl}
              errorId="model-add-base-url-error"
            >
              <Input
                id="model-add-base-url"
                aria-invalid={Boolean(addErrors.baseUrl) || undefined}
                aria-describedby={
                  addErrors.baseUrl ? "model-add-base-url-error" : undefined
                }
                value={addForm.baseUrl}
                readOnly={addForm.providerId !== "custom"}
                className={cn(
                  "font-mono text-ui-caption",
                  addForm.providerId !== "custom" &&
                    "bg-surface-sunken",
                )}
                onChange={(e) => patchAdd({ baseUrl: e.target.value })}
              />
            </Field>
            <Field
              label="模型标识（上游 model）"
              required
              error={addErrors.modelName}
              errorId="model-add-model-name-error"
            >
              <Input
                id="model-add-model-name"
                aria-invalid={Boolean(addErrors.modelName) || undefined}
                aria-describedby={
                  addErrors.modelName ? "model-add-model-name-error" : undefined
                }
                value={addForm.modelName}
                className="font-mono text-ui-caption"
                placeholder="与厂商文档逐字一致"
                onChange={(e) => {
                  const modelName = e.target.value;
                  patchAdd({
                    modelName,
                    modelId: addForm.modelId || modelName,
                  });
                }}
              />
            </Field>
            <Field
              label="模型 ID"
              required
              error={addErrors.modelId}
              errorId="model-add-model-id-error"
            >
              <Input
                id="model-add-model-id"
                aria-invalid={Boolean(addErrors.modelId) || undefined}
                aria-describedby={
                  addErrors.modelId ? "model-add-model-id-error" : undefined
                }
                value={addForm.modelId}
                className="font-mono text-ui-caption"
                placeholder="业务主键，对话可引用"
                onChange={(e) => patchAdd({ modelId: e.target.value })}
              />
            </Field>
            <Field
              label="API Key"
              required
              error={addErrors.apiKey}
              errorId="model-add-api-key-error"
            >
              <Input
                id="model-add-api-key"
                aria-invalid={Boolean(addErrors.apiKey) || undefined}
                aria-describedby={
                  addErrors.apiKey ? "model-add-api-key-error" : undefined
                }
                type="password"
                value={addForm.apiKey}
                className="font-mono text-ui-caption"
                placeholder="sk-…"
                onChange={(e) =>
                  patchAdd({ apiKey: e.target.value })
                }
              />
            </Field>
            {addForm.apiMode === "responses" ? (
              <Field
                label="Responses 路径"
                required
                error={addErrors.responsesPath}
                errorId="model-add-responses-path-error"
              >
                <Input
                  id="model-add-responses-path"
                  aria-invalid={Boolean(addErrors.responsesPath) || undefined}
                  aria-describedby={
                    addErrors.responsesPath
                      ? "model-add-responses-path-error"
                      : undefined
                  }
                  value={addForm.responsesPath}
                  className="font-mono text-ui-caption"
                  placeholder="/responses"
                  onChange={(e) =>
                    patchAdd({ responsesPath: e.target.value })
                  }
                />
              </Field>
            ) : null}
            <div className="pt-1">
              <Checkbox
                checked={addForm.isFallback}
                disabled={readOnly}
                onCheckedChange={(checked) => patchAdd({ isFallback: checked === true })}
              />
<span className="text-ui-caption text-text">备用模型</span>
              <div className="workspace-admin-field-hint mt-1 pl-6">
                主模型失败后按配置顺序尝试
              </div>
            </div>
            <div className="pt-1">
              <Checkbox
                checked={addForm.supportsImage === 1}
                disabled={readOnly}
                onCheckedChange={(checked) => patchAdd({ supportsImage: checked === true ? 1 : 0 })}
              />
<span className="text-ui-caption text-text">支持图片输入</span>
              <div className="workspace-admin-field-hint mt-1 pl-6">
                开启后 workspace_read 才会把图片作为媒体块发给模型
              </div>
            </div>
            <Field label="Completions 路径">
              <Input
                value={addForm.completionsPath}
                className="font-mono text-ui-caption"
                onChange={(e) => patchAdd({ completionsPath: e.target.value })}
              />
            </Field>
          </div>
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() =>
                confirmDiscard(addDirty, () => {
                  setAddOpen(false);
                  setAddForm(EMPTY_EDITOR());
                  setAddSnapshot(null);
                  setAddErrors({});
                })
              }
            >
              取消
            </Button>
            <Button
              type="button"
              variant={addDirty ? "action" : "action-outline"}
              disabled={saving}
              aria-busy={saving || undefined}
              onClick={() => void onAdd()}
            >
              {saving ? "提交中…" : "创建"}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
};

export default ModelAdmin;
