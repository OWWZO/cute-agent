import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Spinner } from "@/components/ui/spinner";
import { InlineError } from "@/components/ui/alert";
import { ArrowUpIcon } from "lucide-react";

import { cn } from "@/lib/utils";
import { getUniqId } from "@/utils";
import ModelPicker from "@/components/GeneralInput/ModelPicker";
import { catalogApi, type CatalogModelRecord } from "@/services/catalog";
import {
  AgentSessionQuerySubmitError,
  conversationHistoryApi,
  type AgentSessionQueryResult,
} from "@/services/agentConversation";
import type { AgentIngressMode } from "@/services/agentIngressProtocol";
import { dispatchSessionRunSubmitted } from "@/events/sessionEvents";

type Props = {
  sessionId: string;
  sessionModel?: string | null;
  disabled?: boolean;
  source?: "session-preview" | "agent-preview";
  onSubmitted?: (submitted: SessionSubmission) => void;
};

export type SessionSubmission =
  | {
      kind: "new_run";
      query: string;
      requestId: string;
    }
  | {
      kind: "guidance";
      query: string;
      requestId: string;
      activeRequestId: string | null;
      mode: "injected" | "queued";
    };

const SessionComposer = ({
  sessionId,
  sessionModel = null,
  disabled = false,
  source = "agent-preview",
  onSubmitted,
}: Props) => {
  const [query, setQuery] = useState("");
  const [models, setModels] = useState<CatalogModelRecord[]>([]);
  const [catalogStatus, setCatalogStatus] = useState<
    "loading" | "ready" | "error"
  >("loading");
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [catalogReloadToken, setCatalogReloadToken] = useState(0);
  const [model, setModel] = useState(sessionModel ?? "");
  const [modelMenuOpen, setModelMenuOpen] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const latestSessionIdRef = useRef(sessionId);
  latestSessionIdRef.current = sessionId;

  useEffect(() => {
    let cancelled = false;
    const loadModels = async () => {
      setCatalogStatus("loading");
      try {
        const list = await catalogApi.listModels();
        if (cancelled) {
          return;
        }
        const enabled = (Array.isArray(list) ? list : []).filter(
          (item) => (item.status ?? 1) === 1
        );
        setModels(enabled);
        setCatalogStatus("ready");
        setCatalogError(null);
        setModel((prev) => {
          if (prev && enabled.some((item) => item.modelId === prev)) {
            return prev;
          }
          return enabled[0]?.modelId ?? "";
        });
      } catch (error) {
        if (cancelled) {
          return;
        }
        console.error("加载模型目录失败，会话输入框退回默认模型", error);
        setModels([]);
        setCatalogStatus("error");
        setCatalogError(
          error instanceof Error ? error.message : "模型列表加载失败"
        );
      }
    };
    void loadModels();
    return () => {
      cancelled = true;
    };
  }, [catalogReloadToken]);

  const canSubmit = useMemo(
    () => !disabled && !submitting && query.trim().length > 0,
    [disabled, submitting, query]
  );

  const submitWithRecovery = useCallback(
    async (text: string, requestId: string): Promise<AgentSessionQueryResult> => {
      const submitOnce = () =>
        conversationHistoryApi.submitSessionQuery(sessionId, {
          query: text,
          requestId,
          ...(model ? { model } : {}),
        });

      let failedRetries = 0;
      let oldFallbackUsed = false;
      let newRunRetried = false;
      while (true) {
        try {
          return await submitOnce();
        } catch (error) {
          if (
            error instanceof AgentSessionQuerySubmitError
            && error.status === 503
            && error.mode === "inject_failed"
            && error.retryable
            && failedRetries < 1
          ) {
            failedRetries += 1;
            continue;
          }
          if (
            error instanceof AgentSessionQuerySubmitError
            && error.concurrent
            && error.activeRequestId
            && (!error.activeSessionId || error.activeSessionId === sessionId)
            && !oldFallbackUsed
          ) {
            oldFallbackUsed = true;
            const { agentRunApi } = await import("@/services/agentRun");
            const injected = await agentRunApi.inject({
              sessionId,
              requestId: error.activeRequestId,
              text,
              clientMessageId: requestId,
            });
            const mode = readInjectMode(injected?.mode);
            if (mode === "new_run") {
              // new_run 表示旧 run 已结束、注入没有落点；允许重新走一次正常提交。
              // 但不能再无限 continue：第二次仍然 new_run 就说明状态没变，
              // 继续重试只会让同一 requestId 空转。
              if (newRunRetried) {
                throw error;
              }
              newRunRetried = true;
              continue;
            }
            if (injected?.accepted === true) {
              const held = mode === "held" || injected?.held === true;
              return {
                accepted: true,
                sessionId,
                requestId,
                activeRequestId: error.activeRequestId,
                mode: held ? "held" : mode ?? "injected",
              };
            }
          }
          throw error;
        }
      }
    },
    [model, sessionId]
  );

  const submit = useCallback(async () => {
    const text = query.trim();
    if (!text || submitting) {
      return;
    }
    setSubmitting(true);
    setError("");
    setNotice("");
    const requestId = getUniqId();
    try {
      const accepted = await submitWithRecovery(text, requestId);
      if (latestSessionIdRef.current !== sessionId) {
        return;
      }
      setQuery("");
      if (accepted.mode === "held") {
        setNotice("消息已保留，需你确认后继续");
        return;
      }
      dispatchSessionRunSubmitted({
        sessionId,
        requestId: accepted.requestId || requestId,
        source,
      });
      if (accepted.mode === "injected" || accepted.mode === "queued") {
        onSubmitted?.({
          kind: "guidance",
          query: text,
          requestId,
          activeRequestId: accepted.activeRequestId ?? null,
          mode: accepted.mode,
        });
        return;
      }
      onSubmitted?.({
        kind: "new_run",
        query: text,
        requestId: accepted.requestId || requestId,
      });
    } catch (err: unknown) {
      if (latestSessionIdRef.current !== sessionId) {
        return;
      }
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      if (latestSessionIdRef.current === sessionId) {
        setSubmitting(false);
      }
    }
  }, [onSubmitted, query, sessionId, source, submitWithRecovery, submitting]);

  return (
    <div className="flex flex-col gap-2">
      <div
        className={cn(
          "flex items-end gap-2 rounded-2xl border border-chat-border bg-chat-surface px-2.5 py-2",
          disabled && "opacity-60"
        )}
      >
        <textarea
          value={query}
          disabled={disabled || submitting}
          onChange={(event) => setQuery(event.target.value)}
          onKeyDown={(event) => {
            if (event.key === "Enter" && !event.shiftKey) {
              event.preventDefault();
              submit();
            }
          }}
          rows={1}
          placeholder="在这个会话里继续对话…"
          className="max-h-32 min-h-8 flex-1 resize-none bg-transparent px-1 py-1 text-ui-base text-chat-text outline-none placeholder:text-chat-text-soft"
        />
        <ModelPicker
          models={models}
          catalogStatus={catalogStatus}
          catalogError={catalogError}
          onRetryCatalog={() =>
            setCatalogReloadToken((token) => token + 1)
          }
          value={model}
          onChange={setModel}
          disabled={disabled}
          open={modelMenuOpen}
          onOpenChange={setModelMenuOpen}
          triggerClassName={(active, isDisabled) =>
            cn(
              "inline-flex h-8 max-w-[150px] items-center gap-1 rounded-md px-2 text-ui-sm transition-colors",
              "text-chat-text-soft hover:bg-chat-surface-muted hover:text-chat-text",
              active && "text-chat-text",
              isDisabled &&
                "cursor-not-allowed opacity-45 hover:bg-transparent hover:text-chat-text-soft"
            )
          }
        />
        <button
          type="button"
          disabled={!canSubmit}
          onClick={submit}
          aria-label="发送"
          className="inline-flex size-8 shrink-0 items-center justify-center rounded-full bg-chat-text text-chat-surface transition-opacity disabled:opacity-30"
        >
          {submitting ? (
            <Spinner className="size-4" />
          ) : (
            <ArrowUpIcon className="size-4" />
          )}
        </button>
      </div>
      {error ? (
        <InlineError className="px-1 text-ui-caption text-danger">
          {error}
        </InlineError>
      ) : null}
      {notice ? (
        <div className="px-1 text-ui-caption text-warning">
          {notice}
        </div>
      ) : null}
    </div>
  );
};

function readInjectMode(mode: unknown): AgentIngressMode | undefined {
  return mode === "new_run" ||
    mode === "injected" ||
    mode === "queued" ||
    mode === "held" ||
    mode === "inject_failed"
    ? mode
    : undefined;
}

export default SessionComposer;
