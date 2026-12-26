import { Children, useEffect, useRef, useState, type ReactNode } from 'react';
import {
  DndContext,
  DragOverlay,
  KeyboardSensor,
  PointerSensor,
  closestCenter,
  useDraggable,
  useDroppable,
  useSensor,
  useSensors,
  type DragEndEvent,
  type DragStartEvent,
} from '@dnd-kit/core';
import {
  SortableContext,
  arrayMove,
  sortableKeyboardCoordinates,
  useSortable,
  verticalListSortingStrategy,
} from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { EditorContent, useEditor } from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import { basicSetup } from 'codemirror';
import { json } from '@codemirror/lang-json';
import { javascript } from '@codemirror/lang-javascript';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import {
  ChevronLeft,
  ChevronRight,
  GripVertical,
  Star,
  Upload,
} from 'lucide-react';
import { z } from 'zod/v4';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

function Field({
  label,
  hint,
  children,
}: {
  label?: string;
  hint?: string;
  children: ReactNode;
}) {
  return (
    <div className="iui-field">
      {label ? <span className="iui-label">{label}</span> : null}
      {children}
      {hint ? <span className="iui-caption">{hint}</span> : null}
    </div>
  );
}

function ColorPickerView({
  props,
  on,
}: ComponentView<{ value?: string; label?: string }>) {
  const [fallback, setFallback] = useState('');
  useEffect(() => {
    const value = getComputedStyle(document.documentElement)
      .getPropertyValue('--iui-info')
      .trim();
    if (value) setFallback(value);
  }, []);
  const value = /^#[0-9a-f]{6}$/i.test(props.value ?? '') ? props.value! : fallback;
  return (
    <Field label={props.label}>
      <div className="cute-color-picker">
        <input
          type="color"
          value={value || undefined}
          onChange={(event) => on('onChange', { value: event.target.value })}
          aria-label={props.label ?? '选择颜色'}
        />
        <input
          className="iui-input"
          value={props.value ?? fallback}
          onChange={(event) => on('onChange', { value: event.target.value })}
        />
      </div>
    </Field>
  );
}

const ColorPicker = defineComponent({
  name: 'ColorPicker',
  description: '颜色选择器；value 为颜色字符串，变化触发 onChange({ value })',
  props: z.object({ value: z.string().optional(), label: z.string().optional() }),
  events: ['onChange'],
  component: (view) => <ColorPickerView {...view} />,
});

const DATE = /^\d{4}-\d{2}-\d{2}$/;

const DateRangePicker = defineComponent({
  name: 'DateRangePicker',
  description: '日期范围选择；start/end 为 YYYY-MM-DD，变化触发 onChange({ start, end })',
  props: z.object({
    start: z.string().optional(),
    end: z.string().optional(),
    label: z.string().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => (
    <Field label={props.label}>
      <div className="cute-date-range">
        <input
          className="iui-input iui-date"
          type="date"
          value={props.start && DATE.test(props.start) ? props.start : ''}
          onChange={(event) => on('onChange', { start: event.target.value, end: props.end ?? '' })}
          aria-label="开始日期"
        />
        <span>至</span>
        <input
          className="iui-input iui-date"
          type="date"
          value={props.end && DATE.test(props.end) ? props.end : ''}
          onChange={(event) => on('onChange', { start: props.start ?? '', end: event.target.value })}
          aria-label="结束日期"
        />
      </div>
    </Field>
  ),
});

const Wizard = defineComponent({
  name: 'Wizard',
  description:
    '多步向导；items 为步骤标题，children 按顺序对应每步内容，current 从 0 开始；切换触发 onChange({ step })',
  props: z.object({
    items: z.array(z.string()),
    current: z.number().optional(),
  }),
  events: ['onChange'],
  checkChildren: (count, props) =>
    count === props.items.length ? [] : [`children 数量(${count})与 items 数量(${props.items.length})不一致`],
  component: ({ props, children, on }) => {
    const step = Math.min(props.items.length - 1, Math.max(0, Math.floor(props.current ?? 0)));
    const panels = Children.toArray(children);
    return (
      <div className="cute-wizard">
        <ol className="cute-wizard-steps">
          {props.items.map((item, index) => (
            <li key={`${item}-${index}`} className={index === step ? 'is-current' : index < step ? 'is-done' : undefined}>
              <span>{index + 1}</span>
              {item}
            </li>
          ))}
        </ol>
        <div className="cute-wizard-panel">{panels[step] ?? null}</div>
        <div className="cute-wizard-actions">
          <button
            type="button"
            className="iui-button iui-button-ghost iui-button-sm"
            disabled={step <= 0}
            onClick={() => on('onChange', { step: step - 1 })}
          >
            <ChevronLeft size={15} aria-hidden />
            上一步
          </button>
          <button
            type="button"
            className="iui-button iui-button-solid iui-button-sm"
            disabled={step >= props.items.length - 1}
            onClick={() => on('onChange', { step: step + 1 })}
          >
            <ChevronRight size={15} aria-hidden />
            下一步
          </button>
        </div>
      </div>
    );
  },
});

const Rating = defineComponent({
  name: 'Rating',
  description: '评分控件；value 为当前分数，max 为满分，点击触发 onChange({ value })',
  props: z.object({
    value: z.number().optional(),
    max: z.number().optional(),
    label: z.string().optional(),
  }),
  events: ['onChange'],
  component: ({ props, on }) => {
    const max = Math.min(10, Math.max(1, Math.floor(props.max ?? 5)));
    const value = Math.max(0, Math.min(max, Math.round(props.value ?? 0)));
    return (
      <Field label={props.label}>
        <div className="cute-rating" role="radiogroup" aria-label={props.label ?? '评分'}>
          {Array.from({ length: max }, (_, index) => {
            const score = index + 1;
            return (
              <button
                key={score}
                type="button"
                role="radio"
                aria-checked={score === value}
                className={score <= value ? 'is-active' : undefined}
                onClick={() => on('onChange', { value: score })}
              >
                <Star
                  size={20}
                  fill={score <= value ? 'currentColor' : 'none'}
                  aria-hidden
                />
              </button>
            );
          })}
          <span>{value} / {max}</span>
        </div>
      </Field>
    );
  },
});

type UploadedFile = { name: string; size: number; type: string };

function FileUploadView({
  props,
  on,
}: ComponentView<{
  label?: string;
  accept?: string;
  multiple?: boolean;
  maxFiles?: number;
  maxSizeMb?: number;
}>) {
  const [files, setFiles] = useState<UploadedFile[]>([]);
  const [previews, setPreviews] = useState<string[]>([]);
  const [error, setError] = useState('');
  const urls = useRef<string[]>([]);
  useEffect(() => () => urls.current.forEach((url) => URL.revokeObjectURL(url)), []);

  const maxFiles =
    props.multiple === false
      ? 1
      : Math.min(12, Math.max(1, Math.floor(props.maxFiles ?? 6)));
  const maxBytes = Math.min(50, Math.max(1, props.maxSizeMb ?? 10)) * 1024 * 1024;
  return (
    <Field label={props.label} hint={`最多 ${maxFiles} 个文件，单个不超过 ${Math.round(maxBytes / 1024 / 1024)} MB`}>
      <label className="cute-file-upload">
        <input
          type="file"
          accept={props.accept}
          multiple={props.multiple !== false}
          onChange={(event) => {
            const selected = Array.from(event.target.files ?? []);
            const accepted = selected.filter((file) => file.size <= maxBytes).slice(0, maxFiles);
            if (accepted.length !== selected.length) {
              setError('部分文件超过大小或数量限制，已忽略');
            } else {
              setError('');
            }
            urls.current.forEach((url) => URL.revokeObjectURL(url));
            urls.current = accepted
              .filter((file) => file.type.startsWith('image/'))
              .map((file) => URL.createObjectURL(file));
            setPreviews(urls.current);
            const meta = accepted.map((file) => ({ name: file.name, size: file.size, type: file.type }));
            setFiles(meta);
            on('onChange', { files: meta });
          }}
        />
        <span>
          <Upload size={17} aria-hidden />
          选择文件
        </span>
      </label>
      {error ? <span className="cute-error">{error}</span> : null}
      {previews.length > 0 ? (
        <div className="cute-upload-previews">
          {previews.map((src) => <img key={src} src={src} alt="" />)}
        </div>
      ) : null}
      {files.length > 0 ? (
        <ul className="cute-upload-list">
          {files.map((file) => (
            <li key={`${file.name}-${file.size}`}>
              {file.name} · {Math.ceil(file.size / 1024)} KB
            </li>
          ))}
        </ul>
      ) : null}
    </Field>
  );
}

const FileUpload = defineComponent({
  name: 'FileUpload',
  description:
    '文件上传区；只在宿主本地选择、图片预览并回传 { files: [{name,size,type}] }，不自动上传到服务器',
  props: z.object({
    label: z.string().optional(),
    accept: z.string().optional(),
    multiple: z.boolean().optional(),
    maxFiles: z.number().optional(),
    maxSizeMb: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <FileUploadView {...view} />,
});

function CodeEditorView({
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

const CodeEditor = defineComponent({
  name: 'CodeEditor',
  description:
    '代码编辑器（CodeMirror 6）；支持 javascript/typescript/json/text，编辑触发 onChange({ value })，不自动执行代码',
  props: z.object({
    value: z.string().optional(),
    language: z.enum(['javascript', 'typescript', 'json', 'text']).optional(),
    readOnly: z.boolean().optional(),
    height: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <CodeEditorView {...view} />,
});

function RichTextEditorView({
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

const RichTextEditor = defineComponent({
  name: 'RichTextEditor',
  description: '富文本编辑器（TipTap）；value 为 HTML，编辑触发 onChange({ html })',
  props: z.object({
    value: z.string().optional(),
    readOnly: z.boolean().optional(),
    height: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <RichTextEditorView {...view} />,
});

type SortItem = { id: string; label: string; description?: string };

function SortableRow({
  item,
}: {
  item: SortItem;
}) {
  const { attributes, listeners, setNodeRef, transform, transition, isDragging } = useSortable({ id: item.id });
  return (
    <li
      ref={setNodeRef}
      className={`cute-sort-row${isDragging ? ' is-dragging' : ''}`}
      style={{ transform: CSS.Transform.toString(transform), transition }}
      {...attributes}
      {...listeners}
    >
      <GripVertical size={16} aria-hidden />
      <span>
        <strong>{item.label}</strong>
        {item.description ? <small>{item.description}</small> : null}
      </span>
    </li>
  );
}

function DragSortListView({
  props,
  on,
}: ComponentView<{
  items: SortItem[];
}>) {
  const [items, setItems] = useState(props.items);
  const onRef = useRef(on);
  onRef.current = on;
  useEffect(() => setItems(props.items), [props.items]);
  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 6 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );
  return (
    <DndContext
      sensors={sensors}
      collisionDetection={closestCenter}
      onDragEnd={(event: DragEndEvent) => {
        const { active, over } = event;
        if (!over || active.id === over.id) return;
        const oldIndex = items.findIndex((item) => item.id === active.id);
        const newIndex = items.findIndex((item) => item.id === over.id);
        if (oldIndex < 0 || newIndex < 0) return;
        const next = arrayMove(items, oldIndex, newIndex);
        setItems(next);
        onRef.current('onChange', { items: next });
      }}
    >
      <SortableContext items={items.map((item) => item.id)} strategy={verticalListSortingStrategy}>
        <ul className="cute-sort-list">
          {items.map((item) => <SortableRow key={item.id} item={item} />)}
        </ul>
      </SortableContext>
    </DndContext>
  );
}

const DragSortList = defineComponent({
  name: 'DragSortList',
  description: '拖拽排序列表（dnd-kit）；items 为 {id,label,description?}，drop 后触发 onChange({ items })',
  props: z.object({
    items: z.array(
      z.object({ id: z.string(), label: z.string(), description: z.string().optional() }),
    ),
  }),
  events: ['onChange'],
  component: (view) => <DragSortListView {...view} />,
});

type KanbanCard = { id: string; title: string; description?: string };
type KanbanColumn = { id: string; title: string; cards: KanbanCard[] };

function KanbanDraggable({
  card,
  columnId,
}: {
  card: KanbanCard;
  columnId: string;
}) {
  const { attributes, listeners, setNodeRef, transform, isDragging } = useDraggable({
    id: card.id,
    data: { columnId },
  });
  return (
    <article
      ref={setNodeRef}
      className={`cute-kanban-card${isDragging ? ' is-dragging' : ''}`}
      style={{ transform: CSS.Translate.toString(transform) }}
      {...attributes}
      {...listeners}
    >
      <strong>{card.title}</strong>
      {card.description ? <span>{card.description}</span> : null}
    </article>
  );
}

function KanbanColumnView({
  column,
}: {
  column: KanbanColumn;
}) {
  const { setNodeRef, isOver } = useDroppable({ id: column.id });
  return (
    <section ref={setNodeRef} className={`cute-kanban-column${isOver ? ' is-over' : ''}`}>
      <header>
        <strong>{column.title}</strong>
        <span>{column.cards.length}</span>
      </header>
      <div className="cute-kanban-cards">
        {column.cards.map((card) => (
          <KanbanDraggable key={card.id} card={card} columnId={column.id} />
        ))}
      </div>
    </section>
  );
}

function KanbanBoardView({
  props,
  on,
}: ComponentView<{ columns: KanbanColumn[] }>) {
  const [columns, setColumns] = useState(props.columns);
  const [activeId, setActiveId] = useState<string | null>(null);
  const onRef = useRef(on);
  onRef.current = on;
  useEffect(() => setColumns(props.columns), [props.columns]);
  const sensors = useSensors(useSensor(PointerSensor, { activationConstraint: { distance: 6 } }));
  const activeCard = columns.flatMap((column) => column.cards).find((card) => card.id === activeId);
  return (
    <DndContext
      sensors={sensors}
      onDragStart={(event: DragStartEvent) => setActiveId(String(event.active.id))}
      onDragCancel={() => setActiveId(null)}
      onDragEnd={(event: DragEndEvent) => {
        setActiveId(null);
        const { active, over } = event;
        if (!over) return;
        const fromColumn = columns.find((column) => column.cards.some((card) => card.id === active.id));
        const toColumn = columns.find(
          (column) =>
            column.id === over.id || column.cards.some((card) => card.id === over.id),
        );
        if (!fromColumn || !toColumn || fromColumn.id === toColumn.id) return;
        const card = fromColumn.cards.find((item) => item.id === active.id);
        if (!card) return;
        const next = columns.map((column) =>
          column.id === fromColumn.id
            ? { ...column, cards: column.cards.filter((item) => item.id !== card.id) }
            : column.id === toColumn.id
              ? { ...column, cards: [...column.cards, card] }
              : column,
        );
        setColumns(next);
        onRef.current('onChange', { columns: next });
      }}
    >
      <div className="cute-kanban">
        {columns.map((column) => <KanbanColumnView key={column.id} column={column} />)}
      </div>
      <DragOverlay>
        {activeCard ? <div className="cute-kanban-card is-overlay"><strong>{activeCard.title}</strong></div> : null}
      </DragOverlay>
    </DndContext>
  );
}

const KanbanBoard = defineComponent({
  name: 'KanbanBoard',
  description:
    '拖拽看板（dnd-kit）；columns 为 {id,title,cards:[{id,title,description?}]}，跨列 drop 触发 onChange({ columns })',
  props: z.object({
    columns: z.array(
      z.object({
        id: z.string(),
        title: z.string(),
        cards: z.array(z.object({ id: z.string(), title: z.string(), description: z.string().optional() })),
      }),
    ),
  }),
  events: ['onChange'],
  component: (view) => <KanbanBoardView {...view} />,
});

export const advancedInputComponents: RegisteredComponent[] = [
  ColorPicker,
  DateRangePicker,
  Wizard,
  Rating,
  FileUpload,
  CodeEditor,
  RichTextEditor,
  DragSortList,
  KanbanBoard,
];
