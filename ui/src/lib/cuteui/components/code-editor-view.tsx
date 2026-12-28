import { useEffect, useRef } from 'react';
import { basicSetup } from 'codemirror';
import { json } from '@codemirror/lang-json';
import { javascript } from '@codemirror/lang-javascript';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import type { ComponentView } from '../registry';

/** CodeMirror 引擎实现，由 advanced-input 以 React.lazy 动态导入，不进对话首屏。 */

// basicSetup 默认主题是浅蓝活动行/选区，统一改中性墨色
const neutralEditorTheme = EditorView.theme({
  '.cm-activeLine': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 4%, transparent)',
  },
  '.cm-activeLineGutter': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 7%, transparent)',
    color: 'var(--iui-muted)',
  },
  '.cm-selectionBackground, &.cm-focused .cm-selectionBackground': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 16%, transparent)',
  },
  '.cm-cursor, .cm-dropCursor': { borderLeftColor: 'var(--iui-ink)' },
  '.cm-matchingBracket, &.cm-focused .cm-matchingBracket': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 10%, transparent)',
    outline: '1px solid color-mix(in srgb, var(--iui-ink) 35%, transparent)',
  },
  '.cm-selectionMatch': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 8%, transparent)',
  },
  '.cm-foldPlaceholder': {
    backgroundColor: 'color-mix(in srgb, var(--iui-ink) 8%, transparent)',
    borderColor: 'var(--iui-border)',
    color: 'var(--iui-muted)',
  },
});
export function CodeEditorView({
  props,
  on,
}: ComponentView<{
  value?: string;
  language?: 'javascript' | 'typescript' | 'json' | 'text';
  readOnly?: boolean;
  height?: number;
}>) {
  const host = useRef<HTMLDivElement>(null);
  const view = useRef<EditorView | null>(null);
  const syncing = useRef(false);
  const onRef = useRef(on);
  onRef.current = on;
  const height = Math.min(720, Math.max(160, props.height ?? 260));
  const language = props.language ?? 'text';

  useEffect(() => {
    if (!host.current) return undefined;
    const extension =
      language === 'json'
        ? json()
        : language === 'javascript' || language === 'typescript'
          ? javascript({ typescript: language === 'typescript', jsx: true })
          : [];
    const editor = new EditorView({
      state: EditorState.create({
        doc: props.value ?? '',
        extensions: [
          basicSetup,
          neutralEditorTheme,
          extension,
          EditorView.editable.of(props.readOnly !== true),
          EditorView.updateListener.of((update) => {
            if (update.docChanged && !syncing.current) {
              onRef.current('onChange', { value: update.state.doc.toString() });
            }
          }),
        ],
      }),
      parent: host.current,
    });
    view.current = editor;
    return () => {
      editor.destroy();
      view.current = null;
    };
  }, [language, props.readOnly]);

  useEffect(() => {
    const editor = view.current;
    const value = props.value ?? '';
    if (!editor || editor.state.doc.toString() === value) return;
    syncing.current = true;
    try {
      editor.dispatch({
        changes: { from: 0, to: editor.state.doc.length, insert: value },
      });
    } finally {
      syncing.current = false;
    }
  }, [props.value]);

  return <div ref={host} className="cute-code-editor" style={{ height }} />;
}

