/* eslint-disable react-refresh/only-export-components */
import { useState } from 'react';
import { z } from 'zod/v4';
import { Glyph } from '@/lib/cuteui/legacy/glyph';
import { defineComponent, type RegisteredComponent } from '../registry';

/**
 * 高频基础组件：Progress / EmptyState / Alert / Avatar。
 * 契约保持简洁，视觉走 iui token，暗色随宿主变量自动切换。
 */

const Progress = defineComponent({
  name: 'Progress',
  description: '进度条；value 为 0~100 百分比，label 为左侧标签，右侧自动显示百分比',
  props: z.object({
    value: z.number(),
    label: z.string().optional(),
  }),
  component: ({ props }) => {
    const percent = Math.min(100, Math.max(0, Math.round(props.value)));
    return (
      <div className="cute-progress">
        <div className="cute-progress-head">
          <span>{props.label ?? ''}</span>
          <span className="cute-progress-value">{percent}%</span>
        </div>
        <div
          className="cute-progress-track"
          role="progressbar"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={percent}
          aria-label={props.label ?? '进度'}
        >
          <div className="cute-progress-fill" style={{ width: `${percent}%` }} />
        </div>
      </div>
    );
  },
});

const EmptyState = defineComponent({
  name: 'EmptyState',
  description:
    '空状态；icon 为 lucide 图标名，title 为标题，description 为说明，actionLabel 为可选按钮文字，点击触发 onAction',
  props: z.object({
    icon: z.string().optional(),
    title: z.string(),
    description: z.string().optional(),
    actionLabel: z.string().optional(),
  }),
  events: ['onAction'],
  component: ({ props, on }) => (
    <div className="cute-empty-state">
      <span className="cute-empty-state-icon" aria-hidden>
        <Glyph name={props.icon ?? 'inbox'} size={26} />
      </span>
      <strong>{props.title}</strong>
      {props.description ? <span>{props.description}</span> : null}
      {props.actionLabel ? (
        <button
          type="button"
          className="iui-button iui-button-outline iui-button-sm"
          onClick={() => on('onAction', {})}
        >
          {props.actionLabel}
        </button>
      ) : null}
    </div>
  ),
});

const ALERT_ICONS: Record<string, string> = {
  info: 'info',
  success: 'circle-check',
  warning: 'triangle-alert',
  danger: 'circle-x',
};

const Alert = defineComponent({
  name: 'Alert',
  description:
    '提示横幅；tone 为 info/success/warning/danger 四种语气，title 为标题，description 为说明',
  props: z.object({
    tone: z.enum(['info', 'success', 'warning', 'danger']).optional(),
    title: z.string().optional(),
    description: z.string().optional(),
  }),
  component: ({ props, children }) => {
    const tone = props.tone ?? 'info';
    return (
      <div className={`cute-alert is-${tone}`} role="alert">
        <span className="cute-alert-icon" aria-hidden>
          <Glyph name={ALERT_ICONS[tone]} size={18} />
        </span>
        <div className="cute-alert-body">
          {props.title ? <strong>{props.title}</strong> : null}
          {props.description ? <span>{props.description}</span> : null}
          {children}
        </div>
      </div>
    );
  },
});

const AVATAR_SIZES: Record<string, number> = { sm: 28, md: 40, lg: 56 };

function avatarInitials(name?: string): string {
  const trimmed = (name ?? '').trim();
  if (!trimmed) return '?';
  const words = trimmed.split(/\s+/).filter(Boolean);
  if (words.length >= 2 && /^[A-Za-z]/.test(words[0])) {
    return (words[0][0] + words[1][0]).toUpperCase();
  }
  return trimmed.slice(0, 1).toUpperCase();
}

const Avatar = defineComponent({
  name: 'Avatar',
  description:
    '头像；src 为真实图片 URL，加载失败或未给 src 时用 name 首字母回退，size 为 sm/md/lg',
  props: z.object({
    src: z.string().optional(),
    name: z.string().optional(),
    size: z.enum(['sm', 'md', 'lg']).optional(),
  }),
  component: function AvatarView({ props }) {
    const [failedSrc, setFailedSrc] = useState<string | null>(null);
    const size = AVATAR_SIZES[props.size ?? 'md'] ?? 40;
    const showImage = Boolean(props.src) && failedSrc !== props.src;
    return (
      <span
        className="cute-avatar"
        style={{ width: size, height: size, fontSize: Math.round(size * 0.42) }}
        role="img"
        aria-label={props.name ?? '头像'}
      >
        {showImage ? (
          <img
            src={props.src}
            alt={props.name ?? ''}
            loading="lazy"
            onError={() => setFailedSrc(props.src ?? null)}
          />
        ) : (
          avatarInitials(props.name)
        )}
      </span>
    );
  },
});

export const basicComponents: RegisteredComponent[] = [
  Progress,
  EmptyState,
  Alert,
  Avatar,
];
