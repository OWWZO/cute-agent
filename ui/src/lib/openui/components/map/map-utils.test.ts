import { describe, expect, it } from "vitest";
import { markerOffsets, type LatLng } from "./map-utils";

describe("markerOffsets", () => {
  it("孤立标记不偏移", () => {
    expect(markerOffsets([[31.2, 121.5]])).toEqual([[0, 0]]);
    const far: LatLng[] = [
      [31.2, 121.5],
      [39.9, 116.4],
      [22.5, 114.1],
    ];
    expect(markerOffsets(far)).toEqual([
      [0, 0],
      [0, 0],
      [0, 0],
    ]);
  });

  it("相邻标记扇形散开，互不重叠", () => {
    // 两个地点坐标几乎重合（验收时 1/2 号标记叠在一起的情形），
    // 第三个地点拉开整体跨度。
    const points: LatLng[] = [
      [31.2304, 121.4737],
      [31.231, 121.4745],
      [31.4, 121.7],
    ];
    const offsets = markerOffsets(points);
    expect(offsets[2]).toEqual([0, 0]);
    expect(offsets[0]).not.toEqual([0, 0]);
    expect(offsets[1]).not.toEqual([0, 0]);
    const distance = Math.hypot(
      offsets[0][0] - offsets[1][0],
      offsets[0][1] - offsets[1][1]
    );
    // pin 宽 34px，散开后中心距须大于 pin 宽才不互相盖住。
    expect(distance).toBeGreaterThan(34);
  });

  it("同坐标多标记全部散开", () => {
    const points: LatLng[] = [
      [31.23, 121.47],
      [31.23, 121.47],
      [31.23, 121.47],
    ];
    const offsets = markerOffsets(points);
    const unique = new Set(offsets.map(([x, y]) => `${x},${y}`));
    expect(unique.size).toBe(3);
    expect(offsets.every(([x, y]) => x !== 0 || y !== 0)).toBe(true);
  });
});
