/**
 * 扩展配对桥就绪消息。
 *
 * 老 Cute 扩展与 bsk 扩展在 content script 注入完成时各发一条 ready 消息；
 * 页面可能在同一时刻已经发出配对消息，若扩展监听器尚未挂上就会丢，
 * 因此收到 ready 后需要把当前 pairing 再补发一次。
 */
export type BrowserExtensionReadyKind = "legacy" | "bsk";

export function resolveBrowserExtensionReady(data: unknown): BrowserExtensionReadyKind | null {
  if (!data || typeof data !== "object") return null;
  const msg = data as { source?: unknown; type?: unknown };
  if (msg.source === "cute-extension" && msg.type === "browser-extension-ready") {
    return "legacy";
  }
  if (msg.source === "cute-bsk-extension" && msg.type === "bsk-extension-ready") {
    return "bsk";
  }
  return null;
}
