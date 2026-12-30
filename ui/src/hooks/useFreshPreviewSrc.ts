import { useEffect, useRef, useState } from "react";

import { resolveFreshPreviewUrl } from "@/services/agentWorkspace";
import { isTicketlessContentUrl } from "@/utils/homePreviewUrl";

/**
 * 图片预览地址换新票：无票 content URL 直连必 401、加载失败、
 * 或根本没有预览地址时（预览票本身不过期），按 homePath 身份
 * stat 换当前 previewUrl 重试一次；stat 也失败才由调用方降级。
 *
 * 已试标记必须用 ref 不能用 state：标记进 state 会触发 effect
 * cleanup 把自己刚发起的 stat 取消掉（cancelled=true），新票
 * 永远回不来——嵌图降级签名 URL 链接、缩略图停通用图标的根因。
 */
export function useFreshPreviewSrc(options: {
  src: string;
  sessionId?: string;
  homePath: string;
  /** stat 回来的 previewUrl 再过一遍的转换（如 toFilePreviewUrl）。 */
  transform?: (url: string) => string;
}): {
  effectiveSrc: string;
  /** effectiveSrc 已加载失败且无新票可换，调用方降级展示。 */
  failed: boolean;
  /** stat 换票中：调用方渲染定尺寸占位，不留空白塌陷。 */
  pending: boolean;
  onError: () => void;
} {
  const { src, sessionId, homePath, transform } = options;
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [fresh, setFresh] = useState<{ forSrc: string; url: string } | null>(
    null
  );
  const triedRef = useRef<Set<string>>(new Set());

  const ticketless = isTicketlessContentUrl(src);
  const needsFresh =
    Boolean(sessionId && homePath) &&
    (ticketless || !src || failedSrc === src);

  useEffect(() => {
    if (!needsFresh || !sessionId) {
      return;
    }
    const key = `${sessionId}\0${homePath}\0${src}`;
    if (triedRef.current.has(key)) {
      return;
    }
    triedRef.current.add(key);
    let cancelled = false;
    void resolveFreshPreviewUrl(sessionId, homePath).then((url) => {
      if (cancelled) {
        return;
      }
      if (url) {
        setFresh({ forSrc: src, url: transform ? transform(url) : url });
        setFailedSrc(null);
      } else {
        setFailedSrc(src);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [needsFresh, src, sessionId, homePath, transform]);

  const freshSrc = fresh && fresh.forSrc === src ? fresh.url : "";
  const effectiveSrc =
    freshSrc || (ticketless && sessionId ? "" : src);
  return {
    effectiveSrc,
    failed: failedSrc !== null && failedSrc === effectiveSrc,
    pending: needsFresh && !freshSrc && failedSrc !== src,
    onError: () => setFailedSrc(effectiveSrc),
  };
}
