/** 从来源 URL 取展示域名：去掉 www 前缀，解析失败时退化为截取 host 段。 */
export function hostnameFromUrl(url: string): string {
  if (!url) return "";
  try {
    const u = new URL(url.startsWith("http") ? url : `https://${url}`);
    return u.hostname.replace(/^www\./, "");
  } catch {
    return url.replace(/^https?:\/\//, "").split("/")[0] || url;
  }
}
