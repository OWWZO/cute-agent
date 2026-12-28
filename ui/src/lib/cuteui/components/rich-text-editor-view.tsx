import { useEffect, useRef } from 'react';
import { EditorContent, useEditor } from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import type { ComponentView } from '../registry';

/** TipTap 引擎实现，由 advanced-input 以 React.lazy 动态导入，不进对话首屏。 */

export function RichTextEditorView({
  props,
  on,
}: ComponentView<{
  value?: string;
  readOnly?: boolean;
  height?: number;
}>) {
  const onRef = useRef(on);
  onRef.current = on;
  const editor = useEditor({
    extensions: [StarterKit],
    content: props.value ?? '',
    editable: props.readOnly !== true,
    immediatelyRender: false,
    onUpdate: ({ editor: current }) => onRef.current('onChange', { html: current.getHTML() }),
  });
  useEffect(() => {
    if (!editor) return;
    editor.setEditable(props.readOnly !== true);
    const next = props.value ?? '';
    if (editor.getHTML() !== next) {
      editor.commands.setContent(next, { emitUpdate: false });
    }
  }, [editor, props.readOnly, props.value]);
  const height = Math.min(720, Math.max(140, props.height ?? 220));
  return (
    <div className="cute-rich-editor" style={{ minHeight: height }}>
      <EditorContent editor={editor} />
    </div>
  );
}

