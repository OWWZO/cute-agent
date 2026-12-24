import { useCallback, useEffect, useState } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Cloud, RotateCcw } from "lucide-react";
import { cn } from "@/lib/utils";
import { toast } from "sonner";
import { agentBrowserApi, type AgentBrowserStatus } from "@/services/agentBrowser";
import { resolveAgentBrowserLiveViewUrl } from "./agentBrowserUrl";

type Props = {
  disabled?: boolean;
};

export default function AgentBrowserChip({ disabled }: Props) {
  const [status, setStatus] = useState<AgentBrowserStatus | null>(null);
  const [busy, setBusy] = useState(false);

  const refresh = useCallback(async () => {
    try {
      setStatus(await agentBrowserApi.status());
    } catch {
      setStatus(null);
    }
  }, []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const openLiveView = async () => {
    if (busy || disabled) return;
    const popup = window.open("about:blank", "_blank");
    if (!popup) {
      toast.error("请允许弹出窗口后再打开 Agent 浏览器");
      return;
    }
    popup.opener = null;
    setBusy(true);
    try {
      const liveView = await agentBrowserApi.ensure();
      if (!liveView?.browserLiveViewUrl) {
        popup.close();
        toast.error("Agent 浏览器地址不可用");
        return;
      }
      const liveViewUrl = resolveAgentBrowserLiveViewUrl(liveView.browserLiveViewUrl);
      if (!liveViewUrl) {
        popup.close();
        console.warn("[AgentBrowserChip] 已拒绝非 http(s) 的 Agent 浏览器地址");
        toast.error("Agent 浏览器地址不安全，已拒绝打开");
        return;
      }
      popup.location.replace(liveViewUrl);
      await refresh();
    } catch (error) {
      popup.close();
      toast.error(error instanceof Error ? error.message : "打开 Agent 浏览器失败");
    } finally {
      setBusy(false);
    }
  };

  const reset = async () => {
    if (busy || disabled) return;
    setBusy(true);
    try {
      await agentBrowserApi.reset();
      await refresh();
    } catch (error) {
      toast.error(error instanceof Error ? error.message : "重置 Agent 浏览器失败");
    } finally {
      setBusy(false);
    }
  };

  const lastUsedAt = status?.lastUsedAt
    ? new Date(status.lastUsedAt).toLocaleString("zh-CN")
    : null;
  const title = status?.exists
    ? `Agent 专用浏览器已启动（独立环境，不用你的登录态）${lastUsedAt ? `，最近使用：${lastUsedAt}` : ""}`
    : "打开 Agent 专用浏览器（独立环境，不用你的登录态）";

  return (
    <div className="flex shrink-0 items-center gap-0.5">
      <SimpleTooltip label={title}>
      <span className="inline-flex min-w-0">
      <button
        type="button"
        disabled={disabled || busy}
        className={cn(
          "inline-flex h-8 max-w-[170px] min-w-0 items-center gap-1 rounded-md px-2 text-ui-sm text-foreground hover:bg-hover",
          status?.exists && "text-success-text hover:text-success-text-text"
        )}
        onClick={() => void openLiveView()}
      >
        <Cloud className="size-3.5 shrink-0" />
        <span className="truncate">{status?.exists ? "Agent 浏览器" : "启动 Agent 浏览器"}</span>
      </button>
      </span>
      </SimpleTooltip>
      {status?.exists ? (
        <SimpleTooltip label="重置 Agent 浏览器并清除页面状态">
          <span className="inline-flex">
            <button
              type="button"
              aria-label="重置 Agent 浏览器"
              disabled={disabled || busy}
              className="inline-flex size-7 shrink-0 items-center justify-center rounded-md text-foreground hover:bg-hover disabled:opacity-45"
              onClick={() => void reset()}
            >
              <RotateCcw className="size-3.5" />
            </button>
          </span>
        </SimpleTooltip>
      ) : null}
    </div>
  );
}
