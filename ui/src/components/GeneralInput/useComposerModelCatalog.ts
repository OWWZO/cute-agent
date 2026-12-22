import { useCallback, useEffect, useState } from "react";

import {
  catalogApi,
  type CatalogModelRecord,
} from "@/services/catalog";

export function getEnabledCatalogModels(
  list: CatalogModelRecord[] | null | undefined
): CatalogModelRecord[] {
  const enabledByModelId = new Map<string, CatalogModelRecord>();
  if (!Array.isArray(list)) return [];
  for (const model of list) {
    if ((model.status ?? 1) !== 1 || enabledByModelId.has(model.modelId)) {
      continue;
    }
    enabledByModelId.set(model.modelId, model);
  }
  return Array.from(enabledByModelId.values());
}

export function resolveInitialCatalogModel(
  enabled: CatalogModelRecord[],
  sessionModel: string | null,
  storedModel: string
): { model: string; usedFallback: boolean } {
  for (const candidate of [sessionModel, storedModel]) {
    if (
      candidate &&
      enabled.some(
        (model) => model.modelId === candidate || model.modelName === candidate
      )
    ) {
      return { model: candidate, usedFallback: false };
    }
  }
  return { model: enabled[0]?.modelId || "", usedFallback: true };
}

/**
 * 对话输入框的模型目录与当前选择。
 *
 * 库值优先（用户上次在这个会话用的模型），其次 sessionStorage，最后目录第一个。
 * 库值也必须通过 enabled 校验——模型可能已被下架。
 */
/** 模型目录三态：loading / ready（含空目录）/ error，失败不再永久冒充「加载中」。 */
export type ModelCatalogStatus = "loading" | "ready" | "error";

export function useComposerModelCatalog(
  sessionId: string,
  sessionModel: string | null
) {
  const [models, setModels] = useState<CatalogModelRecord[]>([]);
  const [selectedModel, setSelectedModel] = useState("");
  const [catalogStatus, setCatalogStatus] =
    useState<ModelCatalogStatus>("loading");
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const retryCatalog = useCallback(
    () => setReloadToken((token) => token + 1),
    []
  );

  const modelStorageKey = `cute:selected-model:${sessionId}`;

  useEffect(() => {
    let cancelled = false;
    setCatalogStatus("loading");
    // 目录失败不阻断对话（仍可用后端默认模型），但状态必须如实暴露给
    // 选择器渲染失败+重试，不能让空列表永久停在「加载中」禁用态。
    void catalogApi
      .listModels()
      .then((list) => {
        if (cancelled) return;
        const enabled = getEnabledCatalogModels(list);
        const stored = window.sessionStorage.getItem(modelStorageKey) || "";
        const initial = resolveInitialCatalogModel(
          enabled,
          sessionModel,
          stored
        );

        setModels(enabled);
        setCatalogStatus("ready");
        setCatalogError(null);
        setSelectedModel(initial.model);
        if (initial.usedFallback && initial.model) {
          window.sessionStorage.setItem(modelStorageKey, initial.model);
        }
      })
      .catch((error: unknown) => {
        if (cancelled) return;
        setModels([]);
        setCatalogStatus("error");
        setCatalogError(
          error instanceof Error ? error.message : "模型列表加载失败"
        );
      });
    return () => {
      cancelled = true;
    };
  }, [modelStorageKey, reloadToken, sessionModel]);

  const handleModelChange = (modelId: string) => {
    setSelectedModel(modelId);
    window.sessionStorage.setItem(modelStorageKey, modelId);
  };

  const currentModelMeta = models.find(
    (model) =>
      model.modelId === selectedModel || model.modelName === selectedModel
  );
  const supportsThinking =
    (currentModelMeta?.supportsThinking ?? 0) === 1 ||
    /grok|o1|o3|reason|r1/i.test(
      currentModelMeta?.modelName || selectedModel
    );

  return {
    models,
    catalogStatus,
    catalogError,
    retryCatalog,
    selectedModel,
    handleModelChange,
    currentModelMeta,
    supportsThinking,
  };
}
