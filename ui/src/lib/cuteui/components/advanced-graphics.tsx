import {
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import { z } from 'zod/v4';
import {
  defineComponent,
  type ComponentView,
  type RegisteredComponent,
} from '../registry';

const pointSchema = z.object({ x: z.number(), y: z.number() });

const shapeSchema = z.object({
  type: z.enum(['rect', 'circle', 'line', 'text', 'polygon']),
  x: z.number().optional(),
  y: z.number().optional(),
  width: z.number().optional(),
  height: z.number().optional(),
  radius: z.number().optional(),
  cx: z.number().optional(),
  cy: z.number().optional(),
  r: z.number().optional(),
  x1: z.number().optional(),
  y1: z.number().optional(),
  x2: z.number().optional(),
  y2: z.number().optional(),
  points: z.array(pointSchema).optional(),
  text: z.string().optional(),
  fontSize: z.number().optional(),
  fill: z.string().optional(),
  stroke: z.string().optional(),
  strokeWidth: z.number().optional(),
  opacity: z.number().optional(),
});

type Shape = z.infer<typeof shapeSchema>;
type ShapeProps = {
  shapes?: Shape[];
  width?: number;
  height?: number;
  background?: string;
  animation?: 'none' | 'pulse' | 'float' | 'rotate';
};

const COLOR_TOKENS: Record<string, string> = {
  ink: '--iui-ink',
  muted: '--iui-muted',
  faint: '--iui-faint',
  surface: '--iui-surface',
  canvas: '--iui-canvas',
  info: '--iui-info',
  success: '--iui-success',
  warning: '--iui-warning',
  danger: '--iui-danger',
  purple: '--iui-purple',
  pink: '--iui-pink',
  chart1: '--iui-chart-1',
  chart2: '--iui-chart-2',
  chart3: '--iui-chart-3',
  chart4: '--iui-chart-4',
  chart5: '--iui-chart-5',
  chart6: '--iui-chart-6',
};

function resolveColor(value: string | undefined, element: HTMLElement | null, fallback: string) {
  const token = value ? COLOR_TOKENS[value] : undefined;
  if (token) {
    const local =
      element && typeof getComputedStyle === 'function'
        ? getComputedStyle(element).getPropertyValue(token).trim()
        : '';
    const root =
      !local && typeof document !== 'undefined'
        ? getComputedStyle(document.documentElement).getPropertyValue(token).trim()
        : '';
    return local || root || fallback;
  }
  return value ?? fallback;
}

function drawShape(
  ctx: CanvasRenderingContext2D,
  shape: Shape,
  element: HTMLElement | null,
) {
  const fill = resolveColor(shape.fill, element, 'transparent');
  const stroke = resolveColor(shape.stroke, element, 'transparent');
  ctx.save();
  ctx.globalAlpha = Math.min(1, Math.max(0, shape.opacity ?? 1));
  ctx.fillStyle = fill;
  ctx.strokeStyle = stroke;
  ctx.lineWidth = Math.max(0, shape.strokeWidth ?? 2);
  ctx.beginPath();
  switch (shape.type) {
    case 'rect': {
      const x = shape.x ?? 0;
      const y = shape.y ?? 0;
      const width = Math.max(0, shape.width ?? 0);
      const height = Math.max(0, shape.height ?? 0);
      const radius = Math.max(0, Math.min(shape.radius ?? 0, width / 2, height / 2));
      if (radius > 0 && typeof ctx.roundRect === 'function') {
        ctx.roundRect(x, y, width, height, radius);
      } else {
        ctx.rect(x, y, width, height);
      }
      break;
    }
    case 'circle':
      ctx.arc(shape.cx ?? 0, shape.cy ?? 0, Math.max(0, shape.r ?? 0), 0, Math.PI * 2);
      break;
    case 'line':
      ctx.moveTo(shape.x1 ?? 0, shape.y1 ?? 0);
      ctx.lineTo(shape.x2 ?? 0, shape.y2 ?? 0);
      break;
    case 'polygon':
      (shape.points ?? []).forEach((point, index) => {
        if (index === 0) ctx.moveTo(point.x, point.y);
        else ctx.lineTo(point.x, point.y);
      });
      ctx.closePath();
      break;
    case 'text':
      ctx.font = `${Math.max(8, shape.fontSize ?? 16)}px ui-sans-serif, system-ui, sans-serif`;
      ctx.textBaseline = 'top';
      ctx.fillText(shape.text ?? '', shape.x ?? 0, shape.y ?? 0);
      ctx.restore();
      return;
  }
  if (shape.fill && shape.type !== 'line') ctx.fill();
  if (shape.stroke) ctx.stroke();
  ctx.restore();
}

function CanvasSurface(props: ShapeProps) {
  const host = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const shapes = useMemo(() => (props.shapes ?? []).slice(0, 500), [props.shapes]);
  const width = Math.min(1600, Math.max(120, props.width ?? 640));
  const height = Math.min(1200, Math.max(80, props.height ?? 320));

  useEffect(() => {
    const element = canvas.current;
    if (!element) return undefined;
    const context = element.getContext('2d');
    if (!context) return undefined;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    element.width = Math.round(width * dpr);
    element.height = Math.round(height * dpr);
    const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    const animated = props.animation && props.animation !== 'none' && !reduced;
    let frame = 0;
    const paint = (now = 0) => {
      const t = now / 1000;
      context.setTransform(dpr, 0, 0, dpr, 0, 0);
      context.clearRect(0, 0, width, height);
      const background = resolveColor(props.background, host.current, 'transparent');
      if (background !== 'transparent') {
        context.fillStyle = background;
        context.fillRect(0, 0, width, height);
      }
      context.save();
      if (animated && props.animation === 'pulse') {
        const scale = 1 + Math.sin(t * 2.2) * 0.025;
        context.translate(width / 2, height / 2);
        context.scale(scale, scale);
        context.translate(-width / 2, -height / 2);
      } else if (animated && props.animation === 'float') {
        context.translate(0, Math.sin(t * 1.8) * 4);
      } else if (animated && props.animation === 'rotate') {
        context.translate(width / 2, height / 2);
        context.rotate(t * 0.25);
        context.translate(-width / 2, -height / 2);
      }
      shapes.forEach((shape) => drawShape(context, shape, host.current));
      context.restore();
    };
    const loop = (now: number) => {
      paint(now);
      frame = requestAnimationFrame(loop);
    };
    const sync = () => {
      cancelAnimationFrame(frame);
      paint(performance.now());
      if (animated && !document.hidden) frame = requestAnimationFrame(loop);
    };
    sync();
    document.addEventListener('visibilitychange', sync);
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener('visibilitychange', sync);
    };
  }, [shapes, width, height, props.background, props.animation]);

  return (
    <div ref={host} className="cute-canvas">
      <canvas
        ref={canvas}
        style={{ aspectRatio: `${width} / ${height}` }}
        role="img"
        aria-label="Canvas 画布"
      />
    </div>
  );
}

const Canvas = defineComponent({
  name: 'Canvas',
  description:
    'Canvas 2D 声明式画布；shapes 支持 rect/circle/line/text/polygon，animation 可为 none/pulse/float/rotate；宿主 rAF 绘制，不逐帧回调沙箱',
  props: z.object({
    shapes: z.array(shapeSchema),
    width: z.number().optional(),
    height: z.number().optional(),
    background: z.string().optional(),
    animation: z.enum(['none', 'pulse', 'float', 'rotate']).optional(),
  }),
  component: ({ props }) => <CanvasSurface {...props} />,
});

const strokeSchema = z.object({
  color: z.string().optional(),
  width: z.number().optional(),
  points: z.array(pointSchema),
});

function DrawingBoardView({
  props,
  on,
}: ComponentView<{
  strokes?: z.infer<typeof strokeSchema>[];
  color?: string;
  lineWidth?: number;
  background?: string;
  height?: number;
}>) {
  const host = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const draft = useRef<z.infer<typeof strokeSchema> | null>(null);
  const frame = useRef<number | null>(null);
  const [version, setVersion] = useState(0);
  const height = Math.min(640, Math.max(180, props.height ?? 280));
  const strokes = useMemo(() => (props.strokes ?? []).slice(-200), [props.strokes]);
  const schedulePaint = () => {
    if (frame.current !== null) return;
    frame.current = requestAnimationFrame(() => {
      frame.current = null;
      setVersion((value) => value + 1);
    });
  };

  const pointFromEvent = (event: ReactPointerEvent<HTMLCanvasElement>) => {
    const rect = event.currentTarget.getBoundingClientRect();
    return {
      x: Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width)),
      y: Math.min(1, Math.max(0, (event.clientY - rect.top) / rect.height)),
    };
  };

  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    const context = element.getContext('2d');
    if (!context) return;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const width = element.clientWidth || 640;
    element.width = Math.round(width * dpr);
    element.height = Math.round(height * dpr);
    context.setTransform(dpr, 0, 0, dpr, 0, 0);
    context.clearRect(0, 0, width, height);
    context.fillStyle = resolveColor(props.background, host.current, 'Canvas');
    context.fillRect(0, 0, width, height);
    const all = draft.current ? [...strokes, draft.current] : strokes;
    for (const stroke of all) {
      if (stroke.points.length === 0) continue;
      context.beginPath();
      context.lineCap = 'round';
      context.lineJoin = 'round';
      context.lineWidth = Math.max(1, stroke.width ?? props.lineWidth ?? 4);
      context.strokeStyle = resolveColor(stroke.color ?? props.color, host.current, 'CanvasText');
      stroke.points.forEach((point, index) => {
        const x = point.x * width;
        const y = point.y * height;
        if (index === 0) context.moveTo(x, y);
        else context.lineTo(x, y);
      });
      context.stroke();
    }
  }, [strokes, version, height, props.background, props.color, props.lineWidth]);

  useEffect(
    () => () => {
      if (frame.current !== null) cancelAnimationFrame(frame.current);
    },
    [],
  );

  const finish = (event: ReactPointerEvent<HTMLCanvasElement>) => {
    if (!draft.current) return;
    event.currentTarget.releasePointerCapture?.(event.pointerId);
    const next = [...strokes, draft.current].slice(-200);
    draft.current = null;
    on('onChange', { strokes: next });
    schedulePaint();
  };

  return (
    <div ref={host} className="cute-drawing-board">
      <canvas
        ref={canvas}
        style={{ aspectRatio: `4 / 3` }}
        role="img"
        aria-label="可手绘画板"
        onPointerDown={(event) => {
          event.currentTarget.setPointerCapture?.(event.pointerId);
          draft.current = {
            color: props.color,
            width: props.lineWidth,
            points: [pointFromEvent(event)],
          };
          schedulePaint();
        }}
        onPointerMove={(event) => {
          if (!draft.current) return;
          const points = draft.current.points;
          if (points.length >= 2000) return;
          const point = pointFromEvent(event);
          const last = points[points.length - 1];
          if (last && Math.hypot(point.x - last.x, point.y - last.y) < 0.002) return;
          draft.current = { ...draft.current, points: [...points, point] };
          schedulePaint();
        }}
        onPointerUp={finish}
        onPointerCancel={finish}
      />
      <span className="cute-caption">拖动鼠标或手指绘制</span>
    </div>
  );
}

const DrawingBoard = defineComponent({
  name: 'DrawingBoard',
  description:
    '手绘画板；用户 pointer 拖动后触发 onChange({ strokes })，坐标归一化到 0~1，宿主本地采样，不逐点穿过沙箱',
  props: z.object({
    strokes: z.array(strokeSchema).optional(),
    color: z.string().optional(),
    lineWidth: z.number().optional(),
    background: z.string().optional(),
    height: z.number().optional(),
  }),
  events: ['onChange'],
  component: (view) => <DrawingBoardView {...view} />,
});

function DotsView({
  values,
  rows,
  cols,
}: {
  values?: number[];
  rows?: number;
  cols?: number;
}) {
  const rowCount = Math.min(18, Math.max(1, rows ?? 6));
  const colCount = Math.min(24, Math.max(1, cols ?? 12));
  const list = values ?? [];
  const cells = rowCount * colCount;
  return (
    <div className="cute-dots" style={{ gridTemplateColumns: `repeat(${colCount}, minmax(0, 28px))` }} aria-hidden>
      {Array.from({ length: cells }, (_, index) => {
        const value = Math.max(0, Math.min(1, list[index] ?? ((index * 37) % 100) / 100));
        return (
          <span
            key={index}
            className="cute-dot"
            style={{
              opacity: 0.25 + value * 0.75,
              transform: `scale(${0.55 + value * 0.45})`,
              '--cute-index': index % 12,
            } as CSSProperties}
          />
        );
      })}
    </div>
  );
}

const Dots = defineComponent({
  name: 'Dots',
  description: '点阵/热力点；values 为 0~1 数组，rows/cols 控制网格，宿主本地动画',
  props: z.object({
    values: z.array(z.number()).optional(),
    rows: z.number().optional(),
    cols: z.number().optional(),
  }),
  component: ({ props }) => <DotsView {...props} />,
});

function MotionView({
  items,
  animation,
}: {
  items: { label: string; value?: string }[];
  animation?: 'float' | 'pulse' | 'orbit';
}) {
  return (
    <div className={`cute-motion is-${animation ?? 'float'}`}>
      {items.map((item, index) => (
        <span
          key={`${item.label}-${index}`}
          className="cute-motion-item"
          style={{ '--cute-index': index % 8 } as CSSProperties}
        >
          <strong>{item.label}</strong>
          {item.value ? <span>{item.value}</span> : null}
        </span>
      ))}
    </div>
  );
}

const Motion = defineComponent({
  name: 'Motion',
  description: '轻量运动演示；items 为 {label,value?}，animation 为 float/pulse/orbit，宿主 CSS 动画',
  props: z.object({
    items: z.array(z.object({ label: z.string(), value: z.string().optional() })),
    animation: z.enum(['float', 'pulse', 'orbit']).optional(),
  }),
  component: ({ props }) => <MotionView {...props} />,
});

function PointCloudView({
  points,
  height,
}: {
  points: { x: number; y: number; z?: number }[];
  height?: number;
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const host = useRef<HTMLDivElement>(null);
  const heightPx = Math.min(560, Math.max(180, height ?? 280));
  useEffect(() => {
    const element = canvas.current;
    if (!element) return undefined;
    const context = element.getContext('2d');
    if (!context) return undefined;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const width = element.clientWidth || 560;
    element.width = Math.round(width * dpr);
    element.height = Math.round(heightPx * dpr);
    const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    let frame = 0;
    const paint = (now = 0) => {
      const t = reduced ? 0 : now / 1000;
      context.setTransform(dpr, 0, 0, dpr, 0, 0);
      context.clearRect(0, 0, width, heightPx);
      const cx = width / 2;
      const cy = heightPx / 2;
      const scale = Math.min(width, heightPx) * 0.36;
      points.slice(0, 600).forEach((point, index) => {
        const x = point.x;
        const y = point.y;
        const z = point.z ?? 0;
        const rx = x * Math.cos(t * 0.4) - z * Math.sin(t * 0.4);
        const rz = x * Math.sin(t * 0.4) + z * Math.cos(t * 0.4);
        const depth = 1 + rz * 0.35;
        const px = cx + (rx / Math.max(0.35, depth)) * scale;
        const py = cy + (y / Math.max(0.35, depth)) * scale;
        context.beginPath();
        context.arc(px, py, Math.max(1, 2.5 * (1 - z * 0.2)), 0, Math.PI * 2);
        context.fillStyle = resolveColor(
          index % 3 === 0 ? 'info' : index % 3 === 1 ? 'chart2' : 'chart3',
          host.current,
          'CanvasText',
        );
        context.fill();
      });
    };
    const loop = (now: number) => {
      paint(now);
      frame = requestAnimationFrame(loop);
    };
    const sync = () => {
      cancelAnimationFrame(frame);
      paint(performance.now());
      if (!reduced && !document.hidden) frame = requestAnimationFrame(loop);
    };
    sync();
    document.addEventListener('visibilitychange', sync);
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener('visibilitychange', sync);
    };
  }, [points, heightPx]);
  return (
    <div ref={host} className="cute-point-cloud">
      <canvas ref={canvas} style={{ height: heightPx }} role="img" aria-label="三维点云" />
    </div>
  );
}

const PointCloud = defineComponent({
  name: 'PointCloud',
  description: '三维点云；points 为 {x,y,z?} 数组（-1~1），宿主 Canvas rAF 旋转投影',
  props: z.object({
    points: z.array(z.object({ x: z.number(), y: z.number(), z: z.number().optional() })),
    height: z.number().optional(),
  }),
  component: ({ props }) => <PointCloudView {...props} />,
});

function Model3DView({
  model,
  color,
  autoRotate,
  height,
}: {
  model: 'cube' | 'sphere' | 'torus' | 'cone';
  color?: string;
  autoRotate?: boolean;
  height?: number;
}) {
  const host = useRef<HTMLDivElement>(null);
  const heightPx = Math.min(560, Math.max(180, height ?? 280));
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const element = host.current;
    if (!element) return undefined;
    let disposed = false;
    let cleanup: () => void = () => undefined;
    void import('three')
      .then((THREE) => {
        if (disposed) return;
        const width = element.clientWidth || 560;
        const renderer = new THREE.WebGLRenderer({ antialias: true, alpha: true });
        renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1));
        renderer.setSize(width, heightPx);
        element.appendChild(renderer.domElement);
        const scene = new THREE.Scene();
        const camera = new THREE.PerspectiveCamera(42, width / heightPx, 0.1, 100);
        camera.position.set(2.4, 1.6, 3.2);
        camera.lookAt(0, 0, 0);
        const geometry =
          model === 'sphere'
            ? new THREE.SphereGeometry(1, 32, 20)
            : model === 'torus'
              ? new THREE.TorusGeometry(0.9, 0.3, 20, 48)
              : model === 'cone'
                ? new THREE.ConeGeometry(1, 1.8, 32)
                : new THREE.BoxGeometry(1.4, 1.4, 1.4);
        const material = new THREE.MeshStandardMaterial({
          color: resolveColor(color, host.current, 'CanvasText'),
          roughness: 0.38,
          metalness: 0.18,
        });
        const mesh = new THREE.Mesh(geometry, material);
        scene.add(mesh);
        scene.add(
          new THREE.HemisphereLight(
            'white',
            resolveColor('muted', host.current, 'gray'),
            2,
          ),
        );
        const light = new THREE.DirectionalLight('white', 2.2);
        light.position.set(3, 4, 5);
        scene.add(light);
        let dragging = false;
        let lastX = 0;
        let lastY = 0;
        const down = (event: PointerEvent) => {
          dragging = true;
          lastX = event.clientX;
          lastY = event.clientY;
          renderer.domElement.setPointerCapture?.(event.pointerId);
        };
        const move = (event: PointerEvent) => {
          if (!dragging) return;
          mesh.rotation.y += (event.clientX - lastX) * 0.01;
          mesh.rotation.x += (event.clientY - lastY) * 0.01;
          lastX = event.clientX;
          lastY = event.clientY;
          renderer.render(scene, camera);
        };
        const up = () => {
          dragging = false;
        };
        renderer.domElement.addEventListener('pointerdown', down);
        renderer.domElement.addEventListener('pointermove', move);
        renderer.domElement.addEventListener('pointerup', up);
        renderer.domElement.addEventListener('pointercancel', up);
        const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
        let frame = 0;
        const render = () => {
          if (autoRotate !== false && !reduced) {
            mesh.rotation.y += 0.008;
            mesh.rotation.x += 0.003;
          }
          renderer.render(scene, camera);
        };
        const loop = () => {
          render();
          frame = requestAnimationFrame(loop);
        };
        const sync = () => {
          cancelAnimationFrame(frame);
          render();
          if (autoRotate !== false && !reduced && !document.hidden) {
            frame = requestAnimationFrame(loop);
          }
        };
        sync();
        document.addEventListener('visibilitychange', sync);
        cleanup = () => {
          cancelAnimationFrame(frame);
          document.removeEventListener('visibilitychange', sync);
          renderer.domElement.removeEventListener('pointerdown', down);
          renderer.domElement.removeEventListener('pointermove', move);
          renderer.domElement.removeEventListener('pointerup', up);
          renderer.domElement.removeEventListener('pointercancel', up);
          geometry.dispose();
          material.dispose();
          renderer.dispose();
          renderer.domElement.remove();
        };
      })
      .catch(() => {
        if (!disposed) setFailed(true);
      });
    return () => {
      disposed = true;
      cleanup();
    };
  }, [model, color, autoRotate, heightPx]);
  return (
    <div ref={host} className="cute-model3d" style={{ height: heightPx }}>
      {failed ? <div className="cute-empty">3D 视图暂时不可用</div> : null}
    </div>
  );
}

const Model3D = defineComponent({
  name: 'Model3D',
  description: '简单 3D 模型；model 为 cube/sphere/torus/cone，支持拖动旋转与自动旋转',
  props: z.object({
    model: z.enum(['cube', 'sphere', 'torus', 'cone']),
    color: z.string().optional(),
    autoRotate: z.boolean().optional(),
    height: z.number().optional(),
  }),
  component: ({ props }) => <Model3DView {...props} />,
});

type GraphNode = { id: string; label: string; group?: string; x?: number; y?: number };
type GraphEdge = { from: string; to: string; label?: string };

function layoutGraph(nodes: GraphNode[], edges: GraphEdge[], height: number) {
  const layers = new Map<string, number>();
  const incoming = new Map(nodes.map((node) => [node.id, 0]));
  edges.forEach((edge) => {
    if (incoming.has(edge.to)) incoming.set(edge.to, (incoming.get(edge.to) ?? 0) + 1);
  });
  const queue = nodes.filter((node) => (incoming.get(node.id) ?? 0) === 0).map((node) => node.id);
  queue.forEach((id) => layers.set(id, 0));
  const outgoing = new Map<string, string[]>();
  edges.forEach((edge) => {
    if (!outgoing.has(edge.from)) outgoing.set(edge.from, []);
    outgoing.get(edge.from)!.push(edge.to);
  });
  while (queue.length > 0) {
    const id = queue.shift()!;
    const layer = layers.get(id) ?? 0;
    for (const next of outgoing.get(id) ?? []) {
      layers.set(next, Math.max(layers.get(next) ?? 0, layer + 1));
      const count = (incoming.get(next) ?? 1) - 1;
      incoming.set(next, count);
      if (count === 0) queue.push(next);
    }
  }
  nodes.forEach((node, index) => {
    if (!layers.has(node.id)) layers.set(node.id, index % 4);
  });
  const byLayer = new Map<number, GraphNode[]>();
  nodes.forEach((node) => {
    const layer = layers.get(node.id) ?? 0;
    if (!byLayer.has(layer)) byLayer.set(layer, []);
    byLayer.get(layer)!.push(node);
  });
  const maxLayer = Math.max(0, ...[...byLayer.keys()]);
  const maxRows = Math.max(1, ...[...byLayer.values()].map((list) => list.length));
  const positions = new Map<string, { x: number; y: number }>();
  for (const [layer, list] of byLayer) {
    list.forEach((node, row) => {
      positions.set(node.id, {
        x: node.x ?? 48 + (maxLayer === 0 ? 0 : (layer / maxLayer) * (maxLayer * 200)),
        y: node.y ?? 24 + ((row + 1) / (list.length + 1)) * Math.max(80, height - 88),
      });
    });
  }
  return { positions, maxLayer, maxRows };
}

function GraphViewView({
  props,
  on,
}: ComponentView<{
  nodes: GraphNode[];
  edges: GraphEdge[];
  height?: number;
}>) {
  const markerId = `cute-graph-${useId().replace(/:/g, '')}`;
  const height = Math.min(640, Math.max(220, props.height ?? 300));
  const { positions, maxLayer } = useMemo(
    () => layoutGraph(props.nodes, props.edges, height),
    [props.nodes, props.edges, height],
  );
  const width = Math.max(360, maxLayer * 220 + 220);
  // 边标签轻量错位：在光晕基础上，同中点附近的标签逐个下移一档，
  // 避免多条边汇聚时标签叠成一团（不做完整力导向避让）。
  const edgeLabelPos = new Map<number, { x: number; y: number }>();
  const placedLabels: { x: number; y: number }[] = [];
  props.edges.forEach((edge, index) => {
    if (!edge.label) return;
    const from = positions.get(edge.from);
    const to = positions.get(edge.to);
    if (!from || !to) return;
    const x = (from.x + 62 + to.x) / 2;
    let y = (from.y + 20 + to.y + 20) / 2 + (index % 2 === 0 ? -8 : 16);
    for (let guard = 0; guard < 6; guard += 1) {
      const clash = placedLabels.some(
        (placed) => Math.abs(placed.x - x) < 72 && Math.abs(placed.y - y) < 15,
      );
      if (!clash) break;
      y += 16;
    }
    placedLabels.push({ x, y });
    edgeLabelPos.set(index, { x, y });
  });
  return (
    <div className="cute-graph">
      <svg viewBox={`0 0 ${width} ${height}`} style={{ width: '100%', height }} role="img" aria-label="关系图">
        <defs>
          <marker id={markerId} markerWidth="8" markerHeight="8" refX="7" refY="4" orient="auto">
            <path d="M0,0 L8,4 L0,8 Z" className="cute-graph-arrow" />
          </marker>
        </defs>
        {props.edges.map((edge, index) => {
          const from = positions.get(edge.from);
          const to = positions.get(edge.to);
          if (!from || !to) return null;
          const x1 = from.x + 62;
          const y1 = from.y + 20;
          const x2 = to.x;
          const y2 = to.y + 20;
          const mid = (x1 + x2) / 2;
          return (
            <g key={`${edge.from}-${edge.to}-${index}`}>
              <path
                d={`M ${x1} ${y1} C ${mid} ${y1}, ${mid} ${y2}, ${x2} ${y2}`}
                className="cute-graph-edge"
                markerEnd={`url(#${markerId})`}
              />
            </g>
          );
        })}
        {props.nodes.map((node) => {
          const point = positions.get(node.id);
          if (!point) return null;
          return (
            <g
              key={node.id}
              className="cute-graph-node"
              transform={`translate(${point.x}, ${point.y})`}
              role="button"
              tabIndex={0}
              onClick={() => on('onSelect', { id: node.id, label: node.label })}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault();
                  on('onSelect', { id: node.id, label: node.label });
                }
              }}
            >
              <rect width="124" height="40" rx="12" className={node.group ? 'is-grouped' : undefined} />
              <title>{node.label}</title>
              <text x="62" y="25" textAnchor="middle">
                {node.label.length > 8 ? `${node.label.slice(0, 7)}…` : node.label}
              </text>
            </g>
          );
        })}
        {props.edges.map((edge, index) => {
          const pos = edgeLabelPos.get(index);
          if (!edge.label || !pos) return null;
          return (
            <text
              key={`label-${edge.from}-${edge.to}-${index}`}
              x={pos.x}
              y={pos.y}
              textAnchor="middle"
              className="cute-graph-edge-label"
            >
              {edge.label}
            </text>
          );
        })}
      </svg>
    </div>
  );
}

const GraphView = defineComponent({
  name: 'GraphView',
  description:
    '流程图/关系图；nodes 为 {id,label,group?,x?,y?}，edges 为 {from,to,label?}，自动分层布局，点击节点触发 onSelect({id,label})',
  props: z.object({
    nodes: z.array(
      z.object({
        id: z.string(),
        label: z.string(),
        group: z.string().optional(),
        x: z.number().optional(),
        y: z.number().optional(),
      }),
    ),
    edges: z.array(z.object({ from: z.string(), to: z.string(), label: z.string().optional() })),
    height: z.number().optional(),
  }),
  events: ['onSelect'],
  component: (view) => <GraphViewView {...view} />,
});

export const advancedGraphicsComponents: RegisteredComponent[] = [
  Canvas,
  DrawingBoard,
  Dots,
  Motion,
  PointCloud,
  Model3D,
  GraphView,
];
