/* eslint-disable react-refresh/only-export-components */
import { useEffect, useMemo, useRef, useState } from 'react';
import type { Map as MapLibreMap, Marker } from 'maplibre-gl';
import { z } from 'zod/v4';
import { staggerDelay } from '@/lib/motion';
import { useColorScheme } from '@/lib/openui/components/scheme';
import {
  loadMapLibre,
  rasterStyle,
  vectorStyle,
  type MapLibre,
} from '@/lib/openui/components/map/basemap';
import {
  boundsOf,
  createPinElement,
  lngLat,
  markerOffsets,
  pinEmoji,
} from '@/lib/openui/components/map/map-utils';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

const markerSchema = z.object({
  label: z.string(),
  lat: z.number(),
  lng: z.number(),
  category: z.string().optional(),
  icon: z.string().optional(),
});

const MapMarker = defineComponent({
  name: 'MapMarker',
  description: '地图点的数据声明；实际渲染由 Map 的 markers 参数负责',
  props: markerSchema,
  component: () => null,
});

const mapProps = z.object({
  markers: z.array(markerSchema),
  height: z.number().optional(),
});

function MapView({
  props,
  on,
}: {
  props: z.infer<typeof mapProps>;
  on: (eventName: string, payload?: unknown) => void;
}) {
  const container = useRef<HTMLDivElement>(null);
  const surface = useRef<HTMLDivElement>(null);
  const map = useRef<MapLibreMap | null>(null);
  const markers = useRef(new Map<string, Marker>());
  const [lib, setLib] = useState<MapLibre | null>(null);
  const [ready, setReady] = useState(false);
  const [failed, setFailed] = useState(false);
  const dark = useColorScheme(container) === 'dark';
  const height = Math.min(720, Math.max(200, props.height ?? 360));
  const places = props.markers.filter(
    (marker) =>
      Number.isFinite(marker.lat) &&
      Number.isFinite(marker.lng) &&
      Math.abs(marker.lat) <= 90 &&
      Math.abs(marker.lng) <= 180,
  );
  const signature = JSON.stringify(places.map((p) => [p.label, p.lat, p.lng, p.icon]));
  const darkRef = useRef(dark);

  useEffect(() => {
    let active = true;
    // 地图样式只在真出现地图时拉取；静态 import 会把它拽进对话入口 CSS。
    void import('maplibre-gl/dist/maplibre-gl.css').catch(() => undefined);
    loadMapLibre()
      .then((module) => {
        if (active) setLib(module);
      })
      .catch(() => {
        if (active) setFailed(true);
      });
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (!lib || !surface.current) return undefined;
    const instance = new lib.Map({
      container: surface.current,
      style: vectorStyle(darkRef.current),
      center: [0, 20],
      zoom: 1,
      minZoom: 0,
      scrollZoom: false,
      dragRotate: false,
      attributionControl: false,
      cooperativeGestures: window.matchMedia('(pointer: coarse)').matches,
    });
    instance.touchZoomRotate.disableRotation();
    instance.addControl(new lib.NavigationControl({ showCompass: false }), 'bottom-right');
    let fellBack = false;
    instance.on('style.load', () => setReady(true));
    instance.on('error', (event) => {
      if (fellBack) {
        setFailed(true);
        return;
      }
      const source = (event as { sourceId?: string }).sourceId;
      if (source && source !== 'places') return;
      fellBack = true;
      instance.setStyle(rasterStyle(darkRef.current));
    });
    const observer = new ResizeObserver(() => instance.resize());
    observer.observe(surface.current);
    map.current = instance;
    const pins = markers.current;
    return () => {
      observer.disconnect();
      pins.forEach((marker) => marker.remove());
      pins.clear();
      instance.remove();
      map.current = null;
      setReady(false);
    };
  }, [lib]);

  useEffect(() => {
    if (!map.current || darkRef.current === dark) return;
    darkRef.current = dark;
    map.current.setStyle(vectorStyle(dark), { diff: false });
  }, [dark]);

  useEffect(() => {
    if (!lib || !ready || !map.current) return;
    const keys = new Set(places.map((place) => place.label));
    for (const [key, marker] of markers.current) {
      if (!keys.has(key)) {
        marker.remove();
        markers.current.delete(key);
      }
    }
    const offsets = markerOffsets(
      places.map((place) => [place.lat, place.lng] as [number, number]),
    );
    places.forEach((place, order) => {
      const [offsetX, offsetY] = offsets[order];
      let marker = markers.current.get(place.label);
      if (!marker) {
        const pin = createPinElement(() => on('onSelect', { label: place.label }));
        const icon = pinEmoji(place.icon);
        pin.pin.textContent = icon ?? String(order + 1);
        pin.pin.classList.toggle('is-numbered', !icon);
        pin.label.textContent = place.label;
        marker = new lib.Marker({ element: pin.element, anchor: 'top', offset: [offsetX, -17 + offsetY] })
          .setLngLat(lngLat([place.lat, place.lng]))
          .addTo(map.current!);
        markers.current.set(place.label, marker);
      } else {
        marker.setLngLat(lngLat([place.lat, place.lng]));
        marker.setOffset([offsetX, -17 + offsetY]);
      }
    });
    if (places.length > 0) {
      map.current.fitBounds(
        boundsOf(places.map((place) => [place.lat, place.lng] as [number, number])),
        { padding: { top: 60, left: 60, bottom: 40, right: 60 }, maxZoom: 13, animate: false },
      );
    }
    // 坐标只在原始数值变化时重排，避免每帧重建
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [lib, ready, signature]);

  return (
    <div ref={container} className="iui-map" style={{ height }} role="region" aria-label="地图">
      <div ref={surface} className="iui-map-surface" />
      {failed ? <div className="iui-map-error">地图服务暂时不可用，地点数据仍可用。</div> : null}
    </div>
  );
}

/** 变量名不用 Map：会遮蔽全局 Map 构造器，让下方的 new Map<string, Marker>() 失效。 */
const MapComponent = defineComponent({
  name: 'Map',
  description: '街景地图；markers 为 {label,lat,lng,category?,icon?} 数组，点击地点触发 onSelect({ label })',
  props: mapProps,
  events: ['onSelect'],
  component: ({ props, on }) => <MapView props={props} on={on} />,
});

const htmlViewProps = z.object({
  html: z.string(),
  height: z.number().optional(),
  title: z.string().optional(),
});

function HtmlViewView({
  props,
}: ComponentView<z.infer<typeof htmlViewProps>>) {
  const height = Math.min(2400, Math.max(80, props.height ?? 360));
  const srcDoc = useMemo(
    () =>
      `<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; img-src data: blob: https:; script-src 'unsafe-inline' https://cdn.jsdelivr.net https://unpkg.com https://cdnjs.cloudflare.com"><style>html,body{margin:0;font:14px/1.5 -apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;color-scheme:light dark}</style>${props.html}`,
    [props.html],
  );
  return (
    <div className="iui-html-view" style={{ height }}>
      <iframe
        title={props.title ?? '内嵌页面'}
        sandbox="allow-scripts"
        srcDoc={srcDoc}
        referrerPolicy="no-referrer"
        loading="lazy"
      />
    </div>
  );
}

const HtmlView = defineComponent({
  name: 'HtmlView',
  description: '沙箱内运行的内嵌 HTML 页面（游戏、画布），不能访问宿主页面与网络接口',
  props: htmlViewProps,
  component: (view) => <HtmlViewView {...view} />,
});

const timerProps = z.object({
  seconds: z.number(),
  label: z.string().optional(),
});

function clock(total: number) {
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  return `${hours ? `${hours}:` : ''}${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
}

function TimerView({
  props,
  on,
}: {
  props: z.infer<typeof timerProps>;
  on: (
    eventName: string,
    payload?: unknown,
    source?: 'user' | 'synthetic',
  ) => void;
}) {
  const initial = Math.max(0, Math.floor(props.seconds));
  const [left, setLeft] = useState(initial);
  const [running, setRunning] = useState(false);

  useEffect(() => {
    setLeft(initial);
  }, [initial]);

  useEffect(() => {
    if (!running || left === 0) return undefined;
    const timer = window.setTimeout(() => {
      const next = Math.max(0, left - 1);
      setLeft(next);
      on('onChange', { seconds: next }, 'synthetic');
      if (next === 0) setRunning(false);
    }, 1000);
    return () => window.clearTimeout(timer);
  }, [running, left, on]);

  return (
    <div className={`iui-timer${running ? ' is-running' : ''}${left === 0 ? ' is-done' : ''}`} role="timer">
      <div className="iui-timer-read">
        {props.label ? <span className="iui-label">{props.label}</span> : null}
        <span className="iui-timer-time">{clock(left)}</span>
      </div>
      <div className="iui-timer-actions">
        <button
          type="button"
          className="iui-button iui-button-solid iui-button-sm"
          disabled={left === 0}
          onClick={() => setRunning((value) => !value)}
        >
          {running ? '暂停' : '开始'}
        </button>
        <button
          type="button"
          className="iui-button iui-button-ghost iui-button-sm"
          onClick={() => {
            setRunning(false);
            setLeft(initial);
            on('onChange', { seconds: initial });
          }}
        >
          重置
        </button>
      </div>
    </div>
  );
}

const Timer = defineComponent({
  name: 'Timer',
  description: '倒计时；seconds 为初始秒数，倒计时变化触发 onChange({ seconds })',
  props: timerProps,
  events: ['onChange'],
  component: ({ props, on }) => <TimerView props={props} on={on} />,
});

const CONFETTI = ['var(--iui-chart-1)', 'var(--iui-chart-2)', 'var(--iui-chart-3)', 'var(--iui-chart-4)', 'var(--iui-chart-5)', 'var(--iui-chart-6)'];

function CelebrationView({ when }: { when: boolean }) {
  const previous = useRef(false);
  const [burst, setBurst] = useState(0);

  useEffect(() => {
    if (previous.current === false && when) setBurst((value) => value + 1);
    previous.current = when;
  }, [when]);

  useEffect(() => {
    if (!burst) return undefined;
    const timer = window.setTimeout(() => setBurst(0), 2200);
    return () => window.clearTimeout(timer);
  }, [burst]);

  if (!burst) return null;
  return (
    <div className="iui-confetti" aria-hidden key={burst}>
      {Array.from({ length: 60 }, (_, index) => (
        <i
          key={index}
          style={{
            left: `${(index * 37) % 100}%`,
            background: CONFETTI[index % CONFETTI.length],
            animationDelay: `${staggerDelay(index % 10)}s`,
            animationDuration: `${1200 + ((index * 53) % 900)}ms`,
            ['--x' as string]: `${((index * 71) % 200) - 100}px`,
            ['--r' as string]: `${(index * 97) % 720}deg`,
          }}
        />
      ))}
    </div>
  );
}

const Celebration = defineComponent({
  name: 'Celebration',
  description: '条件从 false 变为 true 时撒彩带，如节点完成时',
  props: z.object({ when: z.boolean() }),
  component: ({ props }) => <CelebrationView when={props.when} />,
});

export const hostComponents: RegisteredComponent[] = [
  MapComponent,
  MapMarker,
  HtmlView,
  Timer,
  Celebration,
];
