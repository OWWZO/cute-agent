/**
 * Home 相对路径的预览 URL 前缀（唯一定义处）。
 *
 * 王的设计：Agent 只看得到 Home 相对路径，回复里输出相对路径，
 * 前端截取后补上这个前缀拼成预览 URL 直接请求展示。
 *
 * 现阶段指向 Java 现有内容接口
 * `GET /api/agent/workspace/{sessionId}/content?path={homePath}`；
 * 阶段 3/5 签名 URL 直连 Python 时只改这一处（换前缀/加票据），
 * 截取与渲染层不用动。
 */
export const HOME_PREVIEW_URL_PREFIX = "/api/agent/workspace";

/** Home 内逻辑路径的顶层目录形态（与计划 Home 布局一致）。 */
const HOME_RELATIVE_PATH_PATTERN =
  /^(?:workspace|memory|skills|\.cute)\/[^\s<>"'`()[\]{}]+$/;

/**
 * 是否为 Home 相对逻辑路径：`workspace/...`、`memory/...`、
 * `skills/...`、`.cute/...`，或根文件 `MEMORY.md`。
 * 拒绝 `../` 越界、绝对路径、盘符与无目录裸文件名（裸名不是身份，
 * 只走产物清单精确命中，不截取补前缀）。
 */
export function isHomeRelativePath(path?: string | null): boolean {
  const text = (path ?? "").trim().replace(/\\/g, "/");
  if (!text || text.startsWith("/") || text.startsWith("../")) {
    return false;
  }
  if (text === "MEMORY.md") {
    return true;
  }
  if (!HOME_RELATIVE_PATH_PATTERN.test(text)) {
    return false;
  }
  return !text.split("/").some((segment) => segment === ".." || segment === "");
}

/** 相对路径补预览前缀：`workspace/a.png` → 内容接口预览 URL。 */
export function buildHomePreviewUrl(
  sessionId: string,
  homePath: string
): string {
  // Same-origin relative on purpose: an absolute API-origin URL makes
  // preview fetch cross-origin and the content 302 to Python taints
  // Origin, so Python returns no ACAO and the fetch is CORS-blocked.
  const prefix = `${HOME_PREVIEW_URL_PREFIX}/${encodeURIComponent(sessionId)}/content?path=`;
  return `${prefix}${encodeURIComponent(homePath.replace(/\\/g, "/"))}`;
}
