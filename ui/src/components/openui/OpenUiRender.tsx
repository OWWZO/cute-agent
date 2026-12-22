import { useCallback, useEffect, useState, type ReactNode } from 'react';
import {
  Renderer,
  type ActionEvent,
  type OpenUIError,
  type ParseResult,
} from '@openuidev/react-lang';

import { runLibraryAction } from '@/lib/openui/actions';
import { library } from '@/lib/openui/library';
import { legacyLibrary } from '@/lib/openui/library-legacy';
import {
  isOpenUiStylesLoaded,
  loadOpenUiStyles,
} from '@/lib/openui/loadOpenUiStyles';

export type OpenUiActionHandler = (event: ActionEvent) => void;

export interface OpenUiRenderProps {
  /** openui-lang program text, without the marker lines. */
  text: string;
  /** 官方库或历史兜底库；由 `resolveOpenUiLibrary` 决定。 */
  libraryKind?: 'official' | 'legacy';
  /** True while the program is still arriving: form controls stay disabled. */
  streaming?: boolean;
  /** Built-in actions the host should carry out (@ToAssistant, @OpenUrl, ...). */
  onAction?: OpenUiActionHandler;
  /** Raw form state, so a caller can persist it for later hydration. */
  onStateUpdate?: (state: Record<string, unknown>) => void;
  /** 刷新后把上次的表单/变量状态灌回渲染器（{form:{field:{value,componentType}}, $var: value}）。 */
  initialState?: Record<string, unknown>;
  /** Lets the host remember the last program that actually produced a renderable tree. */
  onParseResult?: (result: ParseResult | null) => void;
  /** 结构化的生成/工具错误；与本地诊断重叠，只做上报，不重复触发修复。 */
  onError?: (errors: OpenUIError[]) => void;
  /** 自定义加载态；没有 Query 时这是唯一会被用到的插槽。 */
  queryLoader?: ReactNode;
}

/**
 * Renders an openui-lang program with the shared component library.
 *
 * Library-level custom actions (e.g. @CopyToClipboard) are executed here; anything
 * else — ContinueConversation, OpenUrl — is forwarded to `onAction` so the host
 * decides what a click means in its own chat model.
 */
export function OpenUiRender({
  text,
  libraryKind = 'official',
  streaming,
  onAction,
  onStateUpdate,
  initialState,
  onParseResult,
  onError,
  queryLoader
}: OpenUiRenderProps) {
  // 样式懒加载：首个 OpenUI 块等样式到位再渲染，避免无样式闪烁；
  // 之后 stylesLoaded 常驻，后续块零等待。加载失败也放行渲染（降级无样式，
  // 好过整块空白），失败不缓存、下个块会重试。
  const [stylesReady, setStylesReady] = useState(isOpenUiStylesLoaded);
  useEffect(() => {
    if (stylesReady) {
      return;
    }
    let cancelled = false;
    loadOpenUiStyles()
      .catch(() => undefined)
      .then(() => {
        if (!cancelled) {
          setStylesReady(true);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [stylesReady]);

  const handleAction = useCallback(
    (event: ActionEvent) => {
      const libraryAction = runLibraryAction(event);
      if (libraryAction) {
        return;
      }
      onAction?.(event);
    },
    [onAction]
  );

  if (!stylesReady) {
    return (
      <div
        className="flex min-h-30 items-center justify-center text-xs text-chat-text-soft"
        aria-busy="true"
        aria-live="polite"
      >
        正在准备界面…
      </div>
    );
  }

  return (
    <Renderer.Root
      response={text}
      library={libraryKind === 'legacy' ? legacyLibrary : library}
      isStreaming={!!streaming}
      onAction={handleAction}
      onStateUpdate={onStateUpdate}
      initialState={initialState}
      onParseResult={onParseResult}
      onError={onError}
      // 关掉向 globalThis[Symbol.for("openui.observability")] 发事件：
      // 那是给 OpenUI Inspect 浏览器扩展读的，我们不需要，还省掉每次 settle 的 JSON.stringify。
      publishObservability={false}
    >
      {/* Query 只在页面自己取数据时才会有加载/失败态；现在不触发，但插槽先接好。 */}
      <Renderer.QueryLoading>{queryLoader ?? null}</Renderer.QueryLoading>
      <Renderer.QueryError>
        <div className="iui-openui-error" role="alert">
          <span>界面数据加载失败</span>
          <Renderer.Retry>重试</Renderer.Retry>
        </div>
      </Renderer.QueryError>
      <Renderer.Content />
    </Renderer.Root>
  );
}

