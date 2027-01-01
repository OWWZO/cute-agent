import { useEffect, useState } from 'react';
import { Check, Copy, X } from 'lucide-react';
import { z } from 'zod/v4';
import { defineComponent, type RegisteredComponent } from '../registry';
import { Glyph } from '@/lib/cuteui/legacy/glyph';
import { MarkdownBlocks } from '@/lib/cuteui/legacy/markdown';
import { chartClickRenderers, CHART_EVENT_HINT } from './chart-events';

/**
 * 原 OpenUI 官方视觉组件的自研实现（契约与官方一致，渲染不再依赖 @openuidev/*）。
 * ImageGallery / CodeBlock / RadarChart + Markdown / ImageText（含旧 IconText 图标形态）。
 */

const ImageGallery = defineComponent({
  name: 'ImageGallery',
  description: 'Gallery grid of images with modal preview',
  props: z.object({
    images: z.array(
      z.object({
        src: z.string(),
        alt: z.string().optional(),
        details: z.string().optional(),
      }),
    ),
  }),
  component: function ImageGalleryView({ props }) {
    const [preview, setPreview] = useState<number | null>(null);
    const current = preview === null ? null : props.images[preview];
    useEffect(() => {
      if (preview === null) return undefined;
      const onKey = (event: KeyboardEvent) => {
        if (event.key === 'Escape') setPreview(null);
      };
      window.addEventListener('keydown', onKey);
      return () => window.removeEventListener('keydown', onKey);
    }, [preview]);
    return (
      <div>
        <div
          style={{
            display: 'grid',
            gridTemplateColumns: 'repeat(auto-fill, minmax(140px, 1fr))',
            gap: 8,
          }}
        >
          {props.images.map((image, index) => (
            <button
              key={index}
              type="button"
              onClick={() => setPreview(index)}
              style={{ padding: 0, border: 'none', background: 'none', cursor: 'zoom-in' }}
              aria-label={image.alt ?? `图片 ${index + 1}`}
            >
              <img
                src={image.src}
                alt={image.alt ?? ''}
                loading="lazy"
                style={{
                  width: '100%',
                  aspectRatio: '4 / 3',
                  objectFit: 'cover',
                  borderRadius: "var(--iui-radius-sm)",
                  display: 'block',
                }}
              />
            </button>
          ))}
        </div>
        {current ? (
          <div
            role="dialog"
            aria-modal="true"
            aria-label={current.alt ?? '图片预览'}
            onClick={() => setPreview(null)}
            style={{
              position: 'fixed',
              inset: 0,
              zIndex: 60,
              background: 'rgba(0,0,0,0.72)',
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 12,
              padding: 24,
            }}
          >
            <button
              type="button"
              aria-label="关闭预览"
              onClick={() => setPreview(null)}
              style={{
                position: 'absolute',
                top: 16,
                right: 16,
                border: 'none',
                background: 'rgba(255,255,255,0.16)',
                color: 'var(--apple-on-accent)',
                borderRadius: 999,
                width: 36,
                height: 36,
                display: 'grid',
                placeItems: 'center',
                cursor: 'pointer',
              }}
            >
              <X size={18} />
            </button>
            <img
              src={current.src}
              alt={current.alt ?? ''}
              style={{ maxWidth: '92vw', maxHeight: '80vh', borderRadius: "var(--iui-radius-md)" }}
            />
            {current.details ? (
              <div style={{ color: 'var(--apple-on-accent)', fontSize: 13 }}>{current.details}</div>
            ) : null}
          </div>
        ) : null}
      </div>
    );
  },
});

function usePrismHtml(code: string, language: string): string | null {
  const [html, setHtml] = useState<string | null>(null);
  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const Prism = (await import('prismjs')).default;
        const lang = language.toLowerCase();
        const loaders: Record<string, () => Promise<unknown>> = {
          typescript: () => import('prismjs/components/prism-typescript'),
          ts: () => import('prismjs/components/prism-typescript'),
          tsx: () => import('prismjs/components/prism-tsx'),
          jsx: () => import('prismjs/components/prism-jsx'),
          java: () => import('prismjs/components/prism-java'),
          python: () => import('prismjs/components/prism-python'),
          py: () => import('prismjs/components/prism-python'),
          bash: () => import('prismjs/components/prism-bash'),
          sh: () => import('prismjs/components/prism-bash'),
          json: () => import('prismjs/components/prism-json'),
          css: () => import('prismjs/components/prism-css'),
          sql: () => import('prismjs/components/prism-sql'),
          go: () => import('prismjs/components/prism-go'),
          rust: () => import('prismjs/components/prism-rust'),
          yaml: () => import('prismjs/components/prism-yaml'),
          markdown: () => import('prismjs/components/prism-markdown'),
        };
        if (!Prism.languages[lang] && loaders[lang]) await loaders[lang]();
        const grammar = Prism.languages[lang] ?? Prism.languages.javascript;
        if (!cancelled && grammar) {
          setHtml(Prism.highlight(code, grammar, lang));
        }
      } catch {
        if (!cancelled) setHtml(null);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [code, language]);
  return html;
}

const CodeBlock = defineComponent({
  name: 'CodeBlock',
  description: 'Syntax-highlighted code block',
  props: z.object({
    language: z.string(),
    codeString: z.string(),
  }),
  component: function CodeBlockView({ props }) {
    const html = usePrismHtml(props.codeString, props.language);
    const [copied, setCopied] = useState(false);
    return (
      <div className="cute-code-block">
        <div className="cute-code-head">
          <span>{props.language}</span>
          <button
            type="button"
            aria-label="复制代码"
            onClick={() => {
              void navigator.clipboard?.writeText(props.codeString).then(() => {
                setCopied(true);
                window.setTimeout(() => setCopied(false), 1600);
              });
            }}
          >
            {copied ? <Check size={14} /> : <Copy size={14} />}
            {copied ? '已复制' : '复制'}
          </button>
        </div>
        <pre>
          {html ? (
            <code dangerouslySetInnerHTML={{ __html: html }} />
          ) : (
            <code>{props.codeString}</code>
          )}
        </pre>
      </div>
    );
  },
});

const RadarChart = defineComponent({
  name: 'RadarChart',
  description: `Spider/web chart; use for comparing multiple variables across one or more entities；${CHART_EVENT_HINT}`,
  props: z.object({
    labels: z.array(z.string()),
    series: z.array(
      z.object({
        category: z.string(),
        values: z.array(z.union([z.number(), z.null()])),
      }),
    ),
  }),
  events: ['onItemClick'],
  component: (view) => <>{chartClickRenderers.RadarChart(view as never)}</>,
});

const ICON_VARIANT_COLORS: Record<string, { bg: string; fg: string }> = {
  neutral: { bg: 'var(--apple-bg-grouped)', fg: 'var(--iui-ink)' },
  info: { bg: 'var(--iui-info-soft)', fg: 'var(--iui-info)' },
  success: { bg: 'var(--iui-success-soft)', fg: 'var(--apple-success-text)' },
  warning: { bg: 'var(--iui-warning-soft)', fg: 'var(--iui-warning)' },
  danger: { bg: 'var(--iui-danger-soft)', fg: 'var(--iui-danger)' },
  inverted: { bg: 'var(--iui-ink)', fg: 'var(--iui-on-ink)' },
  filled: { bg: 'var(--iui-info)', fg: 'var(--apple-on-accent)' },
  soft: { bg: 'var(--iui-info-soft)', fg: 'var(--iui-info)' },
};

const ICON_SIZES: Record<string, number> = {
  xs: 22, s: 28, sm: 28, m: 34, md: 34, l: 42, lg: 42, xl: 52,
};

export const Markdown = defineComponent({
  name: 'Markdown',
  description:
    'Markdown 正文；variant 控制背景：clear 无背景、card 卡片、sunk 下沉背景',
  props: z.object({
    text: z.string(),
    variant: z.enum(['clear', 'card', 'sunk']).optional(),
  }),
  component: ({ props }) => (
    <div
      className={
        props.variant === 'card'
          ? 'cute-markdown-card'
          : props.variant === 'sunk'
            ? 'cute-markdown-sunk'
            : undefined
      }
    >
      <MarkdownBlocks text={props.text} />
    </div>
  ),
});

export const ImageText = defineComponent({
  name: 'ImageText',
  description:
    '图片或图标 + 标题 + 副标题；给 src 显示图片，给 icon 显示图标徽标；size 为 default 小方图，large 为全宽大图；default 支持 layout 和 imageSize',
  props: z.object({
    src: z.string().optional(),
    icon: z.object({ name: z.string(), category: z.string().optional() }).optional(),
    iconVariant: z
      .enum(['neutral', 'info', 'success', 'warning', 'danger', 'inverted', 'filled', 'soft'])
      .optional(),
    iconSize: z.enum(['xs', 's', 'm', 'l', 'xl', 'sm', 'md', 'lg']).optional(),
    alt: z.string().optional(),
    title: z.string(),
    subtitle: z.string().optional(),
    bold: z.boolean().optional(),
    layout: z.enum(['horizontal', 'vertical']).optional(),
    imageSize: z.number().optional(),
    size: z.enum(['default', 'large']).optional(),
  }),
  component: ({ props }) => {
    if (props.size === 'large') {
      return (
        <figure style={{ margin: 0 }}>
          <img
            src={props.src ?? ''}
            alt={props.alt ?? ''}
            loading="lazy"
            style={{ width: '100%', aspectRatio: '16 / 10', borderRadius: "var(--iui-radius-md)", display: 'block', objectFit: 'cover' }}
          />
          <figcaption style={{ marginTop: 8 }}>
            <div style={{ fontWeight: props.bold ? 700 : 600, fontSize: 15 }}>{props.title}</div>
            {props.subtitle ? (
              <div style={{ color: 'var(--apple-label-2)', fontSize: 12.5 }}>
                {props.subtitle}
              </div>
            ) : null}
          </figcaption>
        </figure>
      );
    }
    const size = props.imageSize ?? 56;
    const vertical = props.layout === 'vertical';
    const iconColors = ICON_VARIANT_COLORS[props.iconVariant ?? 'neutral'];
    const iconBox = ICON_SIZES[props.iconSize ?? 'm'] ?? 34;
    return (
      <div
        style={{
          display: 'flex',
          flexDirection: vertical ? 'column' : 'row',
          alignItems: vertical ? 'flex-start' : 'center',
          gap: vertical && props.icon ? 10 : 12,
        }}
      >
        {props.icon ? (
          <span
            style={{
              width: iconBox,
              height: iconBox,
              borderRadius: Math.round(iconBox * 0.3),
              background: iconColors.bg,
              color: iconColors.fg,
              display: 'grid',
              placeItems: 'center',
              flex: 'none',
            }}
          >
            <Glyph name={props.icon.name} size={Math.round(iconBox * 0.55)} />
          </span>
        ) : props.src ? (
        <img
          src={props.src}
          alt={props.alt ?? ''}
          loading="lazy"
          style={{
            width: size,
            height: size,
            borderRadius: "var(--iui-radius-sm)",
            objectFit: 'cover',
            flex: 'none',
            display: 'block',
          }}
        />
        ) : null}
        <span style={{ display: 'flex', flexDirection: 'column', gap: 1, minWidth: 0 }}>
          <span style={{ fontWeight: props.bold ? 700 : 600, fontSize: 14 }}>{props.title}</span>
          {props.subtitle ? (
            <span style={{ color: 'var(--apple-label-2)', fontSize: 12.5 }}>
              {props.subtitle}
            </span>
          ) : null}
        </span>
      </div>
    );
  },
});

export const officialVisualComponents: RegisteredComponent[] = [
  ImageGallery,
  CodeBlock,
  RadarChart,
];
