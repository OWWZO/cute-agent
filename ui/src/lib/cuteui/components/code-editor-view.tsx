import { useEffect, useRef } from 'react';
import { basicSetup } from 'codemirror';
import { json } from '@codemirror/lang-json';
import { javascript } from '@codemirror/lang-javascript';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import type { ComponentView } from '../registry';

/** CodeMirror 引擎实现，由 advanced-input 以 React.lazy 动态导入，不进对话首屏。 */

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

