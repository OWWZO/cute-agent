import { toastSuccessOnce } from "@/lib/toastActions";

/**
 * 检查字符串是否为有效的 JSON
 */
export const isValidJSON = (str?: string): boolean => {
  if (!str) return false;
  try {
    JSON.parse(str);
    return true;
  } catch {
    return false;
  }
};

/**
 * 检查文本是否包含 HTML 元素
 */
export const isHTML = (text: string): boolean => {
  try {
    const parser = new DOMParser();
    const doc = parser.parseFromString(text, "text/html");
    return Array.from(doc.body.childNodes).some(
      (node) => node.nodeType === Node.ELEMENT_NODE
    );
  } catch {
    return false;
  }
};

/**
 * 生成唯一 ID
 */
export const getUniqId = (): string => {
  return `${Date.now()}-${Math.floor(Math.random() * 10000)}`;
};

/**
 * 在新窗口打开 URL
 */
export const jumpUrl = (url?: string): void => {
  if (!url) return;
  window.open(url, "_blank", "noopener,noreferrer");
};

const ONE_DAY_MS = 24 * 60 * 60 * 1000;
const TEN_DAYS_MS = 10 * ONE_DAY_MS;

/**
 * 格式化时间戳
 */
export const formatTimestamp = (timestamp: number | string): string => {
  const now = Date.now();
  const inputDate = new Date(Number(timestamp));
  const diffTime = now - inputDate.getTime();

  if (diffTime <= ONE_DAY_MS) {
    return inputDate.toLocaleString();
  } else if (diffTime < TEN_DAYS_MS) {
    return `${Math.ceil(diffTime / ONE_DAY_MS)}天前`;
  }
  return "10天前";
};
/**
 * 复制文本，返回是否成功。
 *
 * `execCommand("copy")` 兜底只在 Clipboard API **整体缺失**时走
 * （非安全上下文、老浏览器）。API 存在但写入被拒时不兜底 —— 有些调用点
 * 靠返回值区分「不可用」和「这次失败」，兜底会把两种原因搅在一起，
 * 也让「复制成功」的 UI 反馈失去意义。
 */
export async function copyToClipboard(text?: string | number): Promise<boolean> {
  const value = (text ?? "") + "";
  if (!navigator.clipboard) {
    return copyViaExecCommand(value);
  }
  try {
    await navigator.clipboard.writeText(value);
    return true;
  } catch {
    return false;
  }
}

function copyViaExecCommand(value: string): boolean {
  let input: HTMLTextAreaElement | null = null;
  let appended = false;
  try {
    input = document.createElement("textarea");
    input.value = value;
    // readonly + 移出视口：iOS Safari 等环境下，可编辑且可见的 textarea
    // 获得焦点会弹出系统菜单，盖住页面。
    input.setAttribute("readonly", "");
    input.style.cssText = "position:fixed;top:-9999px;opacity:0;pointer-events:none";
    document.body.appendChild(input);
    appended = true;
    input.focus();
    input.select();
    const ok = document.execCommand("copy");
    return ok;
  } catch (error) {
    console.warn("[utils] execCommand 复制失败", error);
    return false;
  } finally {
    if (appended && input) {
      document.body.removeChild(input);
    }
  }
}

// 注：节流版 copyText 已删——它丢弃复制结果却被拿来报「复制成功」，
 // 连点第二下还会被节流吞掉。有反馈的调用点一律 await copyToClipboard。

/**
 * 阻止冒泡函数
 * @param e 事件对象
 */
export const preventDefault = <
  T extends {
    preventDefault?: () => void;
    stopPropagation?: () => void;
  },
>(
    e: T
  ) => {
  e.stopPropagation?.();
  e.preventDefault?.();
};

/**
 * 文件下载：fetch 成 blob 再 a[download] 点击，真下载不开新标签。
 *
 * 签名直连地址与页面不同源（文件服务独立端口/域名）时，浏览器
 * 会忽略跨源 <a download>，旧实现还带 target=_blank，点下载
 * 直接开新标签预览。blob URL 与页面同源，download 属性必然
 * 生效；fetch 失败（断网/CORS）时退回同页 a[download]，
 * 同源地址仍能下载，跨源至少不另开标签页。
 */
export const downloadFile = async (
  url?: string,
  name?: string
): Promise<void> => {
  if (!url) return;
  // 下载结果在页面内不可见且 fetch 有等待期，点击即给反馈；
  // 退回路径无法确认真落盘，文案只说「已开始」不谎报成功。
  toastSuccessOnce(
    `download:${name ?? url}`,
    name ? `已开始下载 ${name}` : "已开始下载"
  );
  const trigger = (href: string) => {
    const link = document.createElement("a");
    link.href = href;
    link.style.display = "none";
    if (name) {
      link.download = name;
    }
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
  };
  try {
    const response = await fetch(url);
    if (!response.ok) {
      throw new Error(`download failed: ${response.status}`);
    }
    const objectUrl = URL.createObjectURL(await response.blob());
    try {
      trigger(objectUrl);
    } finally {
      URL.revokeObjectURL(objectUrl);
    }
  } catch {
    trigger(url);
  }
};

/**
 * 将秒数转换为分钟:秒数格式
 * @param seconds 总秒数
 * @returns 格式化的时间字符串，如 "2:35"
 */
export function formatSecondsToMinutes(seconds: number): string {
  const minutes = Math.floor(seconds / 60);
  const remainingSeconds = Math.floor(seconds % 60);
  return `${minutes}:${remainingSeconds.toString().padStart(2, '0')}`;
}

/**
 * 当前会话切换后同步写回 sessionStorage，保证刷新后继续恢复最新会话。
 */
export const setSessionId = (sessionId: string) => {
  if (!sessionId) {
    return sessionId;
  }
  try {
    if (typeof window !== "undefined" && window.sessionStorage) {
      window.sessionStorage.setItem("cute.sessionId", sessionId);
    }
  } catch {
    // ignore storage access errors
  }
  return sessionId;
};

/**
 * 仅查看当前 tab 已记录的 sessionId，不主动生成新值。
 */
export const peekSessionId = () => {
  try {
    if (typeof window !== "undefined" && window.sessionStorage) {
      return window.sessionStorage.getItem("cute.sessionId");
    }
  } catch {
    // ignore storage access errors
  }
  return null;
};

/**
 * 创建新的稳定会话 ID。
 */
export const createSessionId = () => `session-${getUniqId()}`;
