import { useCallback, useEffect, useRef, useState } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Globe } from "lucide-react";
import { cn } from "@/lib/utils";
import { toast } from "sonner";
import { browserRelayApi, type BrowserPairing, type BrowserRelayStatus } from "@/services/browserRelay";
import { resolveBrowserExtensionReady } from "./browserExtensionReady";

type Props = {
  disabled?: boolean;
};

/** relay 的 ws(s) 地址 → 可展示的服务 origin（去掉 path/query）。 */
function resolveRelayOrigin(relayUrl: string): string {
  try {
    return new URL(relayUrl.replace(/^ws/, "http")).origin;
  } catch {
    return "";
  }
}

export default function BrowserRelayChip({ disabled }: Props) {
  const [status, setStatus] = useState<BrowserRelayStatus>({ connected: false });
  const [pairing, setPairing] = useState<BrowserPairing | null>(null);
  const [busy, setBusy] = useState(false);
  const statusRef = useRef<BrowserRelayStatus>({ connected: false });
  const pairingRef = useRef<BrowserPairing | null>(null);
  const busyRef = useRef(false);
  const autoConnectStartedRef = useRef(false);

  const sendPairingToExtension = useCallback((data: BrowserPairing) => {
    // 老 Cute 扩展：content-pair.js 监听 cute/browser-pair，带 ?token= 连 relay。
    window.postMessage(
      { source: "cute", type: "browser-pair", token: data.token, relayUrl: data.relayUrl },
      window.location.origin
    );
    // bsk 扩展（021）：bsk-pair bridge 监听 cute/bsk-browser-pair，
    // 收 url#token 形式的配对链接，转存扩展存储后自动连 bsk 网关。
    if (data.bskPairingUrl) {
      window.postMessage(
        { source: "cute", type: "bsk-browser-pair", pairingUrl: data.bskPairingUrl },
        window.location.origin
      );
    }
  }, []);

  const refresh = useCallback(async () => {
    try {
      const data = await browserRelayApi.status();
      const next = data ?? { connected: false };
      statusRef.current = next;
      setStatus(next);
      if (next.connected) {
        pairingRef.current = null;
        setPairing(null);
      }
    } catch {
      statusRef.current = { connected: false };
      setStatus({ connected: false });
    }
  }, []);

  useEffect(() => {
    const onMessage = (event: MessageEvent) => {
      if (event.source !== window) return;
      const msg = event.data as { source?: string; type?: string; ok?: boolean; error?: string } | null;
      if (!msg) return;
      const legacyPair =
        msg.source === "cute-extension" && msg.type === "browser-pair-result";
      const bskPair =
        msg.source === "cute-bsk-extension" && msg.type === "bsk-browser-pair-result";
      if (resolveBrowserExtensionReady(msg)) {
        // 扩展刚注入时可能错过首次配对消息；把当前 pairing 补发一次。
        if (pairingRef.current && !statusRef.current.connected) {
          sendPairingToExtension(pairingRef.current);
        }
        return;
      }
      if (!legacyPair && !bskPair) return;
      if (msg.ok) {
        void refresh();
        return;
      }
      if (msg.error) toast.error(msg.error);
    };
    window.addEventListener("message", onMessage);
    return () => window.removeEventListener("message", onMessage);
  }, [refresh, sendPairingToExtension]);

  const requestPairing = useCallback(async (silent: boolean) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    try {
      const data = await browserRelayApi.pairing();
      if (!data?.token || !data?.relayUrl) {
        if (!silent) toast.error("发起配对失败");
        return;
      }
      pairingRef.current = data;
      setPairing(data);
      sendPairingToExtension(data);
    } catch (error) {
      if (!silent) toast.error(error instanceof Error ? error.message : "发起配对失败");
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }, [sendPairingToExtension]);

  const onConnect = () => void requestPairing(false);

  useEffect(() => {
    void (async () => {
      await refresh();
      if (autoConnectStartedRef.current) return;
      autoConnectStartedRef.current = true;
      // 默认连接浏览器：页面打开时只要还没连上，就自动发起一次配对。
      if (!statusRef.current.connected) {
        await requestPairing(true);
      }
    })();
    const interval = pairing && !status.connected ? 1000 : 5000;
    const timer = window.setInterval(() => void refresh(), interval);
    return () => window.clearInterval(timer);
  }, [refresh, requestPairing, pairing, status.connected]);

  const onDisconnect = async () => {
    if (busyRef.current) return;
    busyRef.current = true;
    autoConnectStartedRef.current = true;
    setBusy(true);
    try {
      await browserRelayApi.disconnect();
      pairingRef.current = null;
      setPairing(null);
      statusRef.current = { connected: false };
      setStatus({ connected: false });
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  };

  const connected = Boolean(status.connected);
  const origin = pairing?.relayUrl ? resolveRelayOrigin(pairing.relayUrl) : "";
  let buttonTitle = "我的浏览器：连接本机 Chrome/Edge（复用你的登录态）";
  if (connected) {
    buttonTitle = `我的浏览器已连接：${status.tabTitle || status.tabUrl || "当前标签页"}`;
  } else if (pairing) {
    buttonTitle = `等待扩展连接；配对码 ${pairing.code}，服务地址 ${origin}`;
  }

  return (
    <div className="flex shrink-0 items-center gap-1">
      <SimpleTooltip label={buttonTitle}>
      <span className="inline-flex min-w-0">
      <button
        type="button"
        disabled={disabled || busy}
        className={cn(
          "inline-flex h-8 max-w-[140px] items-center gap-1 rounded-md px-2 text-ui-sm text-foreground hover:bg-hover",
          connected &&
            "bg-[var(--apple-accent-soft)] text-[var(--apple-accent)] hover:bg-[var(--apple-accent-soft)]"
        )}
        aria-label={connected ? "浏览器已连接，点击断开" : "连接浏览器"}
        onClick={connected ? onDisconnect : onConnect}
      >
        <Globe className="size-3.5 shrink-0" />
        <span className="truncate">{connected ? "浏览器" : "连接浏览器"}</span>
        {connected ? (
          <span
            aria-hidden="true"
            className="size-1.5 shrink-0 rounded-full bg-[var(--apple-switch-on)]"
          />
        ) : null}
      </button>
      </span>
      </SimpleTooltip>
      {pairing && !connected ? (
        <SimpleTooltip label={`扩展弹窗输入配对码；服务地址 ${origin}`}>
          <span className="truncate text-ui-sm text-foreground-subtle">
            码 {pairing.code}
          </span>
        </SimpleTooltip>
      ) : null}
    </div>
  );
}
