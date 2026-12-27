import { useState, type CSSProperties } from 'react';
import { z } from 'zod/v4';
import {
  bg,
  color,
  cx,
  length,
  onColor,
  radius,
  radiusSchema,
  size,
  space,
} from '@/lib/openui/components/style';
import { defineComponent } from '../registry';

const alignSchema = z.enum(['start', 'center', 'end', 'stretch']);
const justifySchema = z.enum(['start', 'center', 'end', 'between']);

const alignMap: Record<string, CSSProperties['alignItems']> = {
  start: 'flex-start',
  center: 'center',
  end: 'flex-end',
  stretch: 'stretch',
};
const justifyMap: Record<string, CSSProperties['justifyContent']> = {
  start: 'flex-start',
  center: 'center',
  end: 'flex-end',
  between: 'space-between',
};

function flexStyle(
  props: {
    gap?: number;
    align?: string;
    justify?: string;
    wrap?: boolean;
  },
  column = false,
): CSSProperties {
  return {
    gap: space(props.gap),
    alignItems: props.align ? alignMap[props.align] : undefined,
    justifyContent: props.justify ? justifyMap[props.justify] : undefined,
    flexWrap: props.wrap ? 'wrap' : undefined,
    textAlign:
      column && (props.align === 'center' || props.align === 'end')
        ? props.align
        : undefined,
  };
}

export const Box = defineComponent({
  name: 'Box',
  description: 'Flex 容器，默认纵向；radius 会同时裁剪内容',
  props: z.object({
    direction: z.enum(['row', 'col']).optional(),
    gap: z.number().optional(),
    padding: z.number().optional(),
    background: color.optional(),
    radius: radiusSchema.optional(),
    border: z.boolean().optional(),
    width: length.optional(),
    height: length.optional(),
    flex: z.number().optional(),
    align: alignSchema.optional(),
    justify: justifySchema.optional(),
    wrap: z.boolean().optional(),
  }),
  component: ({ props, children }) => {
    const row = props.direction === 'row';
    return (
      <div
        className={cx(
          'iui-box',
          row ? 'iui-row' : 'iui-col',
          !row && props.gap === undefined && 'iui-flow',
        )}
        style={{
          ...flexStyle(props, !row),
          padding: space(props.padding),
          background: bg(props.background),
          ...onColor(props.background),
          borderRadius: radius(props.radius),
          overflow: props.radius !== undefined ? 'clip' : undefined,
          border: props.border ? '1px solid var(--iui-border)' : undefined,
          width: size(props.width),
          height: size(props.height),
          flex:
            props.flex !== undefined
              ? `${Math.max(0, props.flex)} 1 0%`
              : typeof props.width === 'number'
                ? '0 0 auto'
                : undefined,
        }}
      >
        {children}
      </div>
    );
  },
});

export const Col = defineComponent({
  name: 'Col',
  description: '纵向布局；不设置 gap 时按文章块间距排布',
  props: z.object({
    gap: z.number().optional(),
    align: alignSchema.optional(),
  }),
  component: ({ props, children }) => (
    <div
      className={cx('iui-col', props.gap === undefined && 'iui-flow')}
      style={flexStyle(props, true)}
    >
      {children}
    </div>
  ),
});

const VIEW_BOX = /^\s*[-\d.]+(\s*[\s,]\s*[-\d.]+){3}\s*$/;

export const Svg = defineComponent({
  name: 'Svg',
  description:
    'SVG 画布；viewBox 必填，内部放 Circle、Rect、Path、G 等图形；图形几何、strokeWidth、opacity 必须是数字',
  props: z.object({
    viewBox: z.string(),
    width: length.optional(),
    height: length.optional(),
  }),
  component: ({ props, children }) => {
    const viewBox =
      props.viewBox.length < 20000 && VIEW_BOX.test(props.viewBox)
        ? props.viewBox
        : '0 0 100 100';
    const naturalWidth = Number(viewBox.trim().split(/[\s,]+/)[2]);
    const maxWidth =
      props.width === undefined && naturalWidth > 0
        ? `${Math.max(280, naturalWidth * 1.5)}px`
        : undefined;
    return (
      <svg
        className="iui-svg"
        viewBox={viewBox}
        style={{
          width: size(props.width) ?? '100%',
          maxWidth,
          height: size(props.height),
        }}
        role="img"
        preserveAspectRatio="xMidYMid meet"
      >
        {children}
      </svg>
    );
  },
});

const TRANSFORM_ARG_COUNTS: Record<string, number[]> = {
  translate: [1, 2],
  rotate: [1, 3],
  scale: [1, 2],
  skewX: [1],
  skewY: [1],
  matrix: [6],
};

function safeTransform(value: string | undefined): string | undefined {
  if (!value || value.length > 500) return undefined;
  const matches = [...value.matchAll(/\s*([a-zA-Z]+)\(([^()]*)\)\s*/g)];
  if (
    matches.length === 0 ||
    matches.map((match) => match[0]).join('') !== value
  ) {
    return undefined;
  }
  const valid = matches.every((match) => {
    const [, name, args] = match;
    const numbers = args.trim().split(/\s*,\s*|\s+/).filter(Boolean);
    return (
      (TRANSFORM_ARG_COUNTS[name]?.includes(numbers.length) ?? false) &&
      numbers.every((item) => Number.isFinite(Number(item)))
    );
  });
  return valid ? value.trim() : undefined;
}

export const G = defineComponent({
  name: 'G',
  description: 'SVG 分组（必须大写 G，不能写小写 <g>）；transform 支持 rotate、translate、scale 等变换',
  props: z.object({
    transform: z.string().optional(),
    opacity: z.number().optional(),
  }),
  component: ({ props, children }) => (
    <g
      transform={safeTransform(props.transform)}
      opacity={
        props.opacity === undefined
          ? undefined
          : Math.min(1, Math.max(0, props.opacity))
      }
    >
      {children}
    </g>
  ),
});

export const Flashcard = defineComponent({
  name: 'Flashcard',
  description: '点击翻面的记忆卡；front 与 back 都是纯文本',
  props: z.object({
    front: z.string(),
    back: z.string(),
    hint: z.string().optional(),
  }),
  component: ({ props }) => {
    const [flipped, setFlipped] = useState(false);
    return (
      <button
        type="button"
        className={cx('iui-flashcard', flipped && 'is-flipped')}
        aria-pressed={flipped}
        onClick={() => setFlipped((current) => !current)}
      >
        <span className="iui-flashcard-inner">
          <span className="iui-flashcard-face is-front" aria-hidden={flipped}>
            <span className="iui-flashcard-word">{props.front}</span>
            <span className="iui-flashcard-hint">
              {props.hint || '点击翻面'}
            </span>
          </span>
          <span className="iui-flashcard-face is-back" aria-hidden={!flipped}>
            <span className="iui-flashcard-word">{props.back}</span>
          </span>
        </span>
      </button>
    );
  },
});
