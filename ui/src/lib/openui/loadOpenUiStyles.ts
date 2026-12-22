let stylesPromise: Promise<void> | undefined;
let stylesLoaded = false;

export function isOpenUiStylesLoaded(): boolean {
  return stylesLoaded;
}

/**
 * OpenUI 样式懒加载：react-ui 全量样式约 363KB + 自研组件样式约 46KB，
 * 此前静态进首屏入口 CSS（入口约 640KB 的大头）。只有真正渲染
 * OpenUI 程序块时才拉取，普通对话 / 欢迎页首屏不再背这份样式。
 */
export function loadOpenUiStyles(): Promise<void> {
  stylesPromise ??= import("./openUiStyles").then(
    () => {
      stylesLoaded = true;
    },
    (error: unknown) => {
      // 失败的 chunk 不缓存，否则重试永远拿到同一个 rejection。
      stylesPromise = undefined;
      throw error;
    }
  );
  return stylesPromise;
}
