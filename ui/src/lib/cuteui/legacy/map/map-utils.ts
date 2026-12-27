import type { LngLatBoundsLike } from "maplibre-gl";

/** [lat, lng]. MapLibre itself takes [lng, lat]; convert with `lngLat`. */
export type LatLng = [number, number];

export const coordinate = (input: unknown): LatLng | null => {
  if (!input || typeof input !== "object") return null;
  const { lat, lng } = input as { lat?: unknown; lng?: unknown };
  return typeof lat === "number" && typeof lng === "number" && Number.isFinite(lat) && Number.isFinite(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180
    ? [lat, lng] : null;
};

export const lngLat = ([lat, lng]: LatLng): [number, number] => [lng, lat];

export const boundsOf = (points: LatLng[]): LngLatBoundsLike => {
  const lats = points.map((p) => p[0]); const lngs = points.map((p) => p[1]);
  return [[Math.min(...lngs), Math.min(...lats)], [Math.max(...lngs), Math.max(...lats)]];
};

export const reducedMotion = () => window.matchMedia("(prefers-reduced-motion: reduce)").matches;

/** The first points of a line, cut at `progress` (0–1) of its length. */
export function partialLine(points: LatLng[], progress: number): LatLng[] {
  const lengths = points.slice(1).map((p, i) => Math.hypot(p[0] - points[i][0], p[1] - points[i][1]));
  let remaining = lengths.reduce((a, b) => a + b, 0) * progress;
  const out: LatLng[] = [points[0]];
  for (let i = 0; i < lengths.length; i++) {
    if (remaining >= lengths[i]) { out.push(points[i + 1]); remaining -= lengths[i]; continue; }
    const t = lengths[i] ? remaining / lengths[i] : 0;
    out.push([points[i][0] + (points[i + 1][0] - points[i][0]) * t, points[i][1] + (points[i + 1][1] - points[i][1]) * t]);
    break;
  }
  return out;
}

// Pins are round and sized for one emoji. Use the first character only if it
// is an emoji, so a word or letter from the model can't overflow the pin.
const graphemes = new Intl.Segmenter(undefined, { granularity: "grapheme" });
export function pinEmoji(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const first = graphemes.segment(value.trim())[Symbol.iterator]().next().value?.segment;
  return first && /\p{Extended_Pictographic}/u.test(first) ? first : null;
}

/** A focusable pin with a label underneath; Enter/Space and click both select it. */
export function createPinElement(onSelect: () => void) {
  const element = document.createElement("div");
  element.className = "iui-map-marker";
  element.tabIndex = 0;
  element.setAttribute("role", "button");
  const content = document.createElement("div");
  content.className = "iui-map-marker-content";
  const pin = document.createElement("span");
  pin.className = "iui-map-pin";
  const label = document.createElement("span");
  label.className = "iui-map-label";
  content.append(pin, label);
  element.append(content);
  element.addEventListener("click", onSelect);
  element.addEventListener("keydown", (event) => { if (event.key === "Enter" || event.key === " ") { event.preventDefault(); onSelect(); } });
  return { element, pin, label };
}

/**
 * 标记防重叠偏移（像素，叠加到基础 offset 上）：
 * 按 fitBounds 后的归一化坐标把靠得太近的点聚成一簇，簇内沿圆周扇形散开，
 * 避免相邻地点的编号 pin 与标签互相盖住。孤立点偏移为 [0, 0]。
 */
export function markerOffsets(points: LatLng[]): Array<[number, number]> {
  const offsets: Array<[number, number]> = points.map(() => [0, 0]);
  if (points.length < 2) return offsets;
  const lats = points.map((p) => p[0]);
  const lngs = points.map((p) => p[1]);
  const spanLat = Math.max(...lats) - Math.min(...lats);
  const spanLng = Math.max(...lngs) - Math.min(...lngs);
  const normalized = points.map(([lat, lng]) => ({
    x: spanLng > 0 ? (lng - Math.min(...lngs)) / spanLng : 0,
    y: spanLat > 0 ? (lat - Math.min(...lats)) / spanLat : 0,
  }));
  // pin 宽 34px、标签在下方：归一化距离小于约一个 pin 占位即视为重叠。
  const parent = points.map((_, index) => index);
  const find = (index: number): number => {
    let rootIndex = index;
    while (parent[rootIndex] !== rootIndex) rootIndex = parent[rootIndex];
    parent[index] = rootIndex;
    return rootIndex;
  };
  for (let i = 0; i < points.length; i += 1) {
    for (let j = i + 1; j < points.length; j += 1) {
      const dx = Math.abs(normalized[i].x - normalized[j].x);
      const dy = Math.abs(normalized[i].y - normalized[j].y);
      if (dx < 0.09 && dy < 0.14) {
        parent[find(j)] = find(i);
      }
    }
  }
  const clusters = new Map<number, number[]>();
  points.forEach((_, index) => {
    const key = find(index);
    clusters.set(key, [...(clusters.get(key) ?? []), index]);
  });
  for (const cluster of clusters.values()) {
    if (cluster.length < 2) continue;
    const radius = Math.min(48, 30 + (cluster.length - 2) * 7);
    cluster.forEach((pointIndex, order) => {
      const angle = -Math.PI / 2 + (order * 2 * Math.PI) / cluster.length;
      offsets[pointIndex] = [
        Math.round(Math.cos(angle) * radius),
        Math.round(Math.sin(angle) * radius),
      ];
    });
  }
  return offsets;
}