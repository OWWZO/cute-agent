/* eslint-disable react-refresh/only-export-components */
import { useRef } from 'react';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { z } from 'zod/v4';
import { Glyph } from '@/lib/openui/components/glyph';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

const Buttons = defineComponent({
  name: 'Buttons',
  description: '按钮组容器；direction 为 row 或 column',
  props: z.object({
    direction: z.enum(['row', 'column']).optional(),
    gap: z.number().optional(),
  }),
  component: ({ props, children }) => (
    <div
      className={props.direction === 'column' ? 'iui-col' : 'iui-row'}
      style={{ gap: props.gap ?? 8, flexWrap: 'wrap' }}
    >
      {children}
    </div>
  ),
});

const IconButton = defineComponent({
  name: 'IconButton',
  description: '图标按钮；icon 为 lucide 图标名，点击触发 onClick',
  props: z.object({
    icon: z.string(),
    label: z.string().optional(),
    variant: z.enum(['outline', 'ghost', 'solid']).optional(),
    disabled: z.boolean().optional(),
  }),
  events: ['onClick'],
  component: ({ props, on }) => (
    <button
      type="button"
      className={`iui-icon-button iui-icon-button-${props.variant ?? 'outline'}`}
      aria-label={props.label ?? props.icon}
      title={props.label}
      disabled={props.disabled}
      onClick={() => on('onClick', {})}
    >
      <Glyph name={props.icon} size={16} />
    </button>
  ),
});

const Pressable = defineComponent({
  name: 'Pressable',
  description: '可点击容器；点击或键盘 Enter/Space 触发 onClick',
  props: z.object({
    selected: z.boolean().optional(),
    padding: z.number().optional(),
    radius: z.number().optional(),
    disabled: z.boolean().optional(),
  }),
  events: ['onClick'],
  component: ({ props, children, on }) => {
    const fire = () => {
      if (!props.disabled) on('onClick', {});
    };
    return (
      <div
        role="button"
        tabIndex={props.disabled ? -1 : 0}
        aria-disabled={props.disabled || undefined}
        aria-pressed={props.selected === undefined ? undefined : props.selected}
        className={`iui-pressable${props.selected ? ' is-selected' : ''}`}
        style={{
          padding: props.padding,
          borderRadius: props.radius,
        }}
        onClick={(event) => {
          const target = (event.target as Element).closest(
            'button,a,input,select,textarea,label,[role=button]',
          );
          if (target === event.currentTarget) fire();
        }}
        onKeyDown={(event) => {
          if (
            event.target === event.currentTarget &&
            (event.key === 'Enter' || event.key === ' ')
          ) {
            event.preventDefault();
            fire();
          }
        }}
      >
        {children}
      </div>
    );
  },
});

const carouselProps = z.object({
  itemWidth: z.number().optional(),
  gap: z.number().optional(),
});

function CarouselView({
  props,
  children,
}: ComponentView<z.infer<typeof carouselProps>>) {
  const track = useRef<HTMLDivElement>(null);
  const width = Math.min(640, Math.max(120, props.itemWidth ?? 240));
  const page = (direction: number) => {
    track.current?.scrollBy({
      left: direction * (track.current?.clientWidth ?? width) * 0.85,
      behavior: 'smooth',
    });
  };
  return (
    <div className="iui-carousel">
      <div
        ref={track}
        className="iui-carousel-track"
        style={{ gap: props.gap }}
      >
        {children}
      </div>
      <button
        type="button"
        className="iui-carousel-nav is-prev"
        aria-label="上一项"
        onClick={() => page(-1)}
      >
        <ChevronLeft size={18} />
      </button>
      <button
        type="button"
        className="iui-carousel-nav is-next"
        aria-label="下一项"
        onClick={() => page(1)}
      >
        <ChevronRight size={18} />
      </button>
    </div>
  );
}

const Carousel = defineComponent({
  name: 'Carousel',
  description: '横向滚动容器；children 每一项是一张卡片，itemWidth 为单项宽度（px）',
  props: carouselProps,
  component: (view) => <CarouselView {...view} />,
});

const Popover = defineComponent({
  name: 'Popover',
  description: '点击触发文字后展开一个小面板；children 是面板内容',
  props: z.object({
    trigger: z.string(),
  }),
  component: ({ props, children }) => (
    <details className="cute-popover">
      <summary>{props.trigger}</summary>
      <div className="cute-popover-panel">{children}</div>
    </details>
  ),
});

const listItemSchema = z.union([
  z.string(),
  z.object({
    title: z.string(),
    description: z.string().optional(),
    marker: z.string().optional(),
  }),
]);

const List = defineComponent({
  name: 'List',
  description: '列表；items 支持字符串或 {title,description,marker}，marker 控制项目符号',
  props: z.object({
    items: z.array(listItemSchema),
    marker: z.enum(['bullet', 'number', 'none']).optional(),
    timeline: z.boolean().optional(),
  }),
  component: ({ props }) => {
    const marker = props.marker ?? 'bullet';
    const Element = marker === 'number' ? 'ol' : 'ul';
    return (
      <Element
        className={[
          'iui-list',
          `iui-list-${marker}`,
          props.timeline ? 'iui-timeline' : '',
        ]
          .filter(Boolean)
          .join(' ')}
      >
        {props.items.map((item, index) => {
          const entry =
            typeof item === 'string'
              ? { title: item }
              : item;
          return (
            <li key={`${index}-${entry.title}`}>
              <span
                className={`iui-list-marker${entry.marker ? ' iui-list-marker-text' : ''}`}
                aria-hidden={!entry.marker}
              >
                {entry.marker ?? (marker === 'number' ? index + 1 : null)}
              </span>
              <div className="iui-list-body">
                <div className="iui-list-title">{entry.title}</div>
                {entry.description ? (
                  <div className="iui-list-description">{entry.description}</div>
                ) : null}
              </div>
            </li>
          );
        })}
      </Element>
    );
  },
});

const ListItem = defineComponent({
  name: 'ListItem',
  description: '列表项；title 为标题，description 为说明',
  props: z.object({
    title: z.string(),
    description: z.string().optional(),
    marker: z.string().optional(),
  }),
  component: ({ props, children }) => (
    <div className="iui-list-body">
      <div className="iui-list-title">
        {props.marker ? `${props.marker} ` : ''}
        {props.title}
      </div>
      {props.description ? (
        <div className="iui-list-description">{props.description}</div>
      ) : null}
      {children ? <div className="iui-list-children">{children}</div> : null}
    </div>
  ),
});

const ListBlock = defineComponent({
  name: 'ListBlock',
  description: '带操作按钮的列表；items 为 {id,title,subtitle,actionLabel}，点击触发 onAction({ id, index })',
  props: z.object({
    items: z.array(
      z.object({
        id: z.string().optional(),
        title: z.string(),
        subtitle: z.string().optional(),
        actionLabel: z.string().optional(),
      }),
    ),
  }),
  events: ['onAction'],
  component: ({ props, on }) => (
    <div className="cute-list-block">
      {props.items.map((item, index) => (
        <div key={item.id ?? index} className="cute-list-block-row">
          <div className="cute-list-block-text">
            <strong>{item.title}</strong>
            {item.subtitle ? <span>{item.subtitle}</span> : null}
          </div>
          {item.actionLabel ? (
            <button
              type="button"
              className="iui-button iui-button-outline iui-button-sm"
              onClick={() =>
                on('onAction', { id: item.id ?? String(index), index })
              }
            >
              {item.actionLabel}
            </button>
          ) : null}
        </div>
      ))}
    </div>
  ),
});

const cardItemSchema = z.object({
  id: z.string().optional(),
  title: z.string(),
  subtitle: z.string().optional(),
  value: z.string().optional(),
  body: z.string().optional(),
  tag: z.string().optional(),
  price: z.string().optional(),
  imageSrc: z.string().optional(),
  actionLabel: z.string().optional(),
});

function cardItems(value: unknown) {
  return Array.isArray(value) ? (value as z.infer<typeof cardItemSchema>[]) : [];
}

const CARD_GRID_VARIANTS = ['snippet', 'overview', 'context', 'composite', 'visual'] as const;

const CardGrid = defineComponent({
  name: 'CardGrid',
  description:
    '卡片网格；variant 决定样式：snippet 摘要、overview 指标、context 上下文、composite 商品/方案、visual 图片。点击卡片触发 onAction({ id, index })',
  props: z.object({
    items: z.array(cardItemSchema),
    columns: z.number().optional(),
    variant: z.enum(CARD_GRID_VARIANTS).optional(),
  }),
  events: ['onAction'],
  component: ({ props, on }) => {
    const variant = props.variant ?? 'snippet';
    const columns = props.columns ?? (variant === 'overview' ? 3 : 2);
    const action = (item: z.infer<typeof cardItemSchema>, index: number) =>
      on('onAction', { id: item.id ?? String(index), index });
    return (
      <div
        className="iui-grid"
        style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
      >
        {cardItems(props.items).map((item, index) => {
          const key = item.id ?? index;
          if (variant === 'overview') {
            return (
              <button
                key={key}
                type="button"
                className="iui-card cute-card-button"
                onClick={() => action(item, index)}
              >
                <span className="iui-text iui-text-sm">{item.title}</span>
                {item.value ? (
                  <strong className="iui-title iui-title-xl">{item.value}</strong>
                ) : null}
                {item.subtitle ? (
                  <span className="iui-caption">{item.subtitle}</span>
                ) : null}
              </button>
            );
          }
          if (variant === 'context') {
            return (
              <button
                key={key}
                type="button"
                className="iui-card cute-card-button"
                onClick={() => action(item, index)}
              >
                {item.tag ? <span className="iui-badge">{item.tag}</span> : null}
                <strong>{item.title}</strong>
                {item.body ? (
                  <span className="iui-text iui-text-sm">{item.body}</span>
                ) : null}
              </button>
            );
          }
          if (variant === 'composite') {
            return (
              <section key={key} className="iui-card">
                <strong>{item.title}</strong>
                {item.subtitle ? (
                  <span className="iui-caption">{item.subtitle}</span>
                ) : null}
                {item.body ? (
                  <span className="iui-text iui-text-sm">{item.body}</span>
                ) : null}
                <div className="cute-card-footer">
                  {item.price ? <strong>{item.price}</strong> : <span />}
                  <button
                    type="button"
                    className="iui-button iui-button-solid iui-button-sm"
                    onClick={() => action(item, index)}
                  >
                    {item.actionLabel ?? '查看'}
                  </button>
                </div>
              </section>
            );
          }
          if (variant === 'visual') {
            return (
              <button
                key={key}
                type="button"
                className="iui-card cute-card-button cute-visual-card"
                onClick={() => action(item, index)}
              >
                {item.imageSrc ? (
                  <img src={item.imageSrc} alt={item.title} loading="lazy" />
                ) : null}
                {item.tag ? <span className="iui-badge">{item.tag}</span> : null}
                <strong>{item.title}</strong>
                {item.subtitle ? (
                  <span className="iui-caption">{item.subtitle}</span>
                ) : null}
              </button>
            );
          }
          return (
            <button
              key={key}
              type="button"
              className="iui-card cute-card-button"
              onClick={() => action(item, index)}
            >
              <strong>{item.title}</strong>
              {item.subtitle ? (
                <span className="iui-caption">{item.subtitle}</span>
              ) : null}
              {item.value ? (
                <span className="iui-title iui-title-lg">{item.value}</span>
              ) : null}
            </button>
          );
        })}
      </div>
    );
  },
});

export const collectionComponents: RegisteredComponent[] = [
  Buttons,
  IconButton,
  Pressable,
  Carousel,
  Popover,
  List,
  ListItem,
  ListBlock,
  CardGrid,
];
