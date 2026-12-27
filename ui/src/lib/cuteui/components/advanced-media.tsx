import { ImageIcon } from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import { z } from 'zod/v4';
import { webUrl } from '@/lib/cuteui/legacy/style';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

function WaveformCanvas({
  samples,
  progress,
  bars,
  height,
}: {
  samples?: number[];
  progress: number;
  bars: number;
  height: number;
}) {
  const host = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const values = useMemo(() => {
    if (samples?.length) return samples.slice(0, 256).map((value) => Math.max(0, Math.min(1, value)));
    return Array.from({ length: bars }, (_, index) => 0.2 + ((index * 37) % 70) / 100);
  }, [samples, bars]);
  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    const context = element.getContext('2d');
    if (!context) return;
    const width = element.clientWidth || 560;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    element.width = Math.round(width * dpr);
    element.height = Math.round(height * dpr);
    context.setTransform(dpr, 0, 0, dpr, 0, 0);
    context.clearRect(0, 0, width, height);
    const styles = host.current ? getComputedStyle(host.current) : null;
    const active = styles?.getPropertyValue('--iui-info').trim() || 'CanvasText';
    // 未播放段用 muted 色半透明，不能用 --iui-border：进度为 0 时整排
    // 近白色粗胶囊，看起来像灰色占位块而不是波形。
    const idle = styles?.getPropertyValue('--iui-muted').trim() || 'GrayText';
    const slot = width / values.length;
    const barWidth = Math.min(3, Math.max(1.5, slot - 2));
    values.forEach((value, index) => {
      const x = index * slot + (slot - barWidth) / 2;
      const barHeight = Math.max(3, value * (height - 16));
      const played = index / values.length <= progress && progress > 0;
      context.globalAlpha = played ? 1 : 0.55;
      context.fillStyle = played ? active : idle;
      context.beginPath();
      context.roundRect(x, (height - barHeight) / 2, barWidth, barHeight, barWidth / 2);
      context.fill();
    });
    context.globalAlpha = 1;
  }, [values, progress, height]);
  return (
    <div ref={host} className="cute-waveform">
      <canvas ref={canvas} style={{ height }} role="img" aria-label="音频波形" />
    </div>
  );
}

function AudioWaveformView({
  props,
}: ComponentView<{
  src?: string;
  samples?: number[];
  bars?: number;
  height?: number;
  title?: string;
}>) {
  const audio = useRef<HTMLAudioElement>(null);
  const [progress, setProgress] = useState(0);
  const src = webUrl(props.src);
  const bars = Math.min(160, Math.max(12, Math.floor(props.bars ?? 64)));
  const height = Math.min(280, Math.max(64, props.height ?? 120));
  return (
    <div className="cute-audio-waveform">
      {props.title ? <strong>{props.title}</strong> : null}
      <WaveformCanvas samples={props.samples} progress={progress} bars={bars} height={height} />
      {src ? (
        <audio
          ref={audio}
          controls
          preload="metadata"
          src={src}
          onTimeUpdate={(event) => {
            const target = event.currentTarget;
            setProgress(target.duration > 0 ? target.currentTime / target.duration : 0);
          }}
          onEnded={() => setProgress(1)}
        />
      ) : (
        <span className="cute-caption">没有可播放的音频 URL</span>
      )}
    </div>
  );
}

const AudioWaveform = defineComponent({
  name: 'AudioWaveform',
  description:
    '音频波形播放器；src 为 http(s) 音频 URL，samples 可选 0~1 波形数据；宿主 Canvas 绘制并显示原生播放器',
  props: z.object({
    src: z.string().optional(),
    samples: z.array(z.number()).optional(),
    bars: z.number().optional(),
    height: z.number().optional(),
    title: z.string().optional(),
  }),
  component: (view) => <AudioWaveformView {...view} />,
});

function VideoChaptersView({
  props,
  on,
}: ComponentView<{
  src: string;
  poster?: string;
  chapters: { time: number; title: string }[];
  height?: number;
  title?: string;
}>) {
  const video = useRef<HTMLVideoElement>(null);
  const [active, setActive] = useState(0);
  const [failed, setFailed] = useState(false);
  const src = webUrl(props.src);
  const poster = webUrl(props.poster);
  const height = Math.min(640, Math.max(200, props.height ?? 360));
  const chapters = props.chapters
    .map((chapter) => ({ ...chapter, time: Math.max(0, chapter.time) }))
    .sort((a, b) => a.time - b.time);
  const update = (time: number) => {
    const index = Math.max(0, chapters.findIndex((chapter, i) => {
      const next = chapters[i + 1]?.time ?? Number.POSITIVE_INFINITY;
      return time >= chapter.time && time < next;
    }));
    if (index !== active) {
      setActive(index);
      on('onChapterChange', { index, time: chapters[index]?.time ?? 0 });
    }
  };
  return (
    <div className="cute-video-chapters">
      {props.title ? <strong>{props.title}</strong> : null}
      {src && !failed ? (
        <video
          ref={video}
          controls
          preload="metadata"
          poster={poster ?? undefined}
          src={src}
          style={{ height }}
          onError={() => setFailed(true)}
          onTimeUpdate={(event) => update(event.currentTarget.currentTime)}
        />
      ) : (
        <div className="cute-empty" style={{ minHeight: Math.min(height, 180) }}>
          {failed ? '视频加载失败，可点下方章节重试或检查链接' : '视频地址不可用'}
        </div>
      )}
      <ol>
        {chapters.map((chapter, index) => (
          <li key={`${chapter.time}-${chapter.title}`}>
            <button
              type="button"
              className={index === active ? 'is-active' : undefined}
              onClick={() => {
                if (video.current) video.current.currentTime = chapter.time;
                setActive(index);
                on('onChapterChange', { index, time: chapter.time });
              }}
            >
              <span>{formatTime(chapter.time)}</span>
              {chapter.title}
            </button>
          </li>
        ))}
      </ol>
    </div>
  );
}

function formatTime(seconds: number) {
  const total = Math.max(0, Math.floor(seconds));
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

const VideoChapters = defineComponent({
  name: 'VideoChapters',
  description:
    '视频章节播放器；src 为视频 URL，chapters 为 {time,title}，点击章节跳转，切换触发 onChapterChange({ index, time })',
  props: z.object({
    src: z.string(),
    poster: z.string().optional(),
    chapters: z.array(z.object({ time: z.number(), title: z.string() })),
    height: z.number().optional(),
    title: z.string().optional(),
  }),
  events: ['onChapterChange'],
  component: (view) => <VideoChaptersView {...view} />,
});

const annotationSchema = z.union([
  z.object({
    type: z.literal('point'),
    x: z.number(),
    y: z.number(),
    label: z.string().optional(),
  }),
  z.object({
    type: z.literal('rect'),
    x: z.number(),
    y: z.number(),
    width: z.number(),
    height: z.number(),
    label: z.string().optional(),
  }),
]);

type Annotation = z.infer<typeof annotationSchema>;

function ImageAnnotationView({
  props,
  on,
}: ComponentView<{
  src: string;
  alt?: string;
  mode?: 'point' | 'rect';
  annotations?: Annotation[];
  height?: number;
}>) {
  const surface = useRef<HTMLDivElement>(null);
  const [items, setItems] = useState<Annotation[]>(props.annotations ?? []);
  const [draft, setDraft] = useState<Annotation | null>(null);
  const draftRef = useRef<Annotation | null>(null);
  const start = useRef<{ x: number; y: number } | null>(null);
  const onRef = useRef(on);
  onRef.current = on;
  useEffect(() => setItems(props.annotations ?? []), [props.annotations]);
  const src = webUrl(props.src);
  const height = Math.min(720, Math.max(200, props.height ?? 360));
  const point = (event: ReactPointerEvent<HTMLDivElement>) => {
    const rect = event.currentTarget.getBoundingClientRect();
    return {
      x: Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width)),
      y: Math.min(1, Math.max(0, (event.clientY - rect.top) / rect.height)),
    };
  };
  const commit = (next: Annotation[]) => {
    setItems(next);
    onRef.current('onChange', { annotations: next });
  };
  const updateDraft = (next: Annotation | null) => {
    draftRef.current = next;
    setDraft(next);
  };
  return (
    <div className="cute-image-annotation" style={{ height }}>
      {src ? (
        <img src={src} alt={props.alt ?? ''} referrerPolicy="no-referrer" />
      ) : (
        <div className="cute-empty"><ImageIcon aria-hidden /> 图片地址不可用</div>
      )}
      {src ? (
        <div
          ref={surface}
          className="cute-annotation-surface"
          onPointerDown={(event) => {
          event.currentTarget.setPointerCapture?.(event.pointerId);
          const p = point(event);
          if ((props.mode ?? 'point') === 'point') {
            commit([...items, { type: 'point' as const, x: p.x, y: p.y }].slice(-200));
            return;
          }
          start.current = p;
          updateDraft({ type: 'rect', x: p.x, y: p.y, width: 0, height: 0 });
        }}
        onPointerMove={(event) => {
          if (!start.current) return;
          const p = point(event);
          updateDraft({
            type: 'rect',
            x: Math.min(start.current.x, p.x),
            y: Math.min(start.current.y, p.y),
            width: Math.abs(p.x - start.current.x),
            height: Math.abs(p.y - start.current.y),
          });
        }}
        onPointerUp={(event) => {
          if (!start.current) return;
          event.currentTarget.releasePointerCapture?.(event.pointerId);
          start.current = null;
          const current = draftRef.current;
          if (
            current &&
            current.type === 'rect' &&
            current.width > 0.01 &&
            current.height > 0.01
          ) {
            commit([...items, current].slice(-100));
          }
          updateDraft(null);
        }}
          onPointerCancel={() => {
            start.current = null;
            updateDraft(null);
          }}
        >
          <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden>
            {[...items, ...(draft ? [draft] : [])].map((item, index) =>
              item.type === 'point' ? (
                <circle key={index} cx={item.x * 100} cy={item.y * 100} r="1.5" className="cute-annotation-mark" />
              ) : (
                <rect
                  key={index}
                  x={item.x * 100}
                  y={item.y * 100}
                  width={item.width * 100}
                  height={item.height * 100}
                  className="cute-annotation-rect"
                />
              ),
            )}
          </svg>
        </div>
      ) : null}
    </div>
  );
}

const ImageAnnotation = defineComponent({
  name: 'ImageAnnotation',
  description:
    '图片标注；mode 为 point/rect，点击或拖动图片回传归一化坐标 onChange({ annotations })，坐标不依赖屏幕像素',
  props: z.object({
    src: z.string(),
    alt: z.string().optional(),
    mode: z.enum(['point', 'rect']).optional(),
    annotations: z.array(annotationSchema).optional(),
    height: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <ImageAnnotationView {...view} />,
});

function ImageCompareView({
  props,
  on,
}: ComponentView<{
  before: string;
  after: string;
  altBefore?: string;
  altAfter?: string;
  value?: number;
  height?: number;
}>) {
  const [value, setValue] = useState(Math.min(100, Math.max(0, props.value ?? 50)));
  useEffect(() => {
    setValue(Math.min(100, Math.max(0, props.value ?? 50)));
  }, [props.value]);
  const before = webUrl(props.before);
  const after = webUrl(props.after);
  const height = Math.min(720, Math.max(200, props.height ?? 360));
  return (
    <div className="cute-image-compare" style={{ height }}>
      {before ? <img src={before} alt={props.altBefore ?? '之前'} referrerPolicy="no-referrer" /> : null}
      {after ? (
        <img
          src={after}
          alt={props.altAfter ?? '之后'}
          referrerPolicy="no-referrer"
          style={{ clipPath: `inset(0 0 0 ${value}%)` }}
        />
      ) : null}
      <input
        type="range"
        min={0}
        max={100}
        value={value}
        aria-label="前后对比滑杆"
        onChange={(event) => {
          const next = Number(event.target.value);
          setValue(next);
          on('onChange', { value: next });
        }}
      />
      {!before || !after ? <div className="cute-empty">需要两张有效图片 URL</div> : null}
    </div>
  );
}

const ImageCompare = defineComponent({
  name: 'ImageCompare',
  description: '图片前后对比滑杆；before/after 为两张图片 URL，拖动触发 onChange({ value })',
  props: z.object({
    before: z.string(),
    after: z.string(),
    altBefore: z.string().optional(),
    altAfter: z.string().optional(),
    value: z.number().optional(),
    height: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <ImageCompareView {...view} />,
});

export const advancedMediaComponents: RegisteredComponent[] = [
  AudioWaveform,
  VideoChapters,
  ImageAnnotation,
  ImageCompare,
];
