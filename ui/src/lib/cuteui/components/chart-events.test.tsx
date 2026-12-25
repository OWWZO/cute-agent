import type { ReactElement } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { chartClickRenderers, MAX_BAR_WIDTH } from './chart-events';

type ClickProps = { onClick: (...args: never[]) => void };

function view(props: Record<string, unknown>, on = vi.fn()) {
  return { props, children: null, on };
}

describe('chart item click events', () => {
  it('maps a bar click to index, category and row payload', () => {
    const on = vi.fn();
    const element = chartClickRenderers.BarChart(
      view(
        {
          labels: ['一月', '二月'],
          series: [{ category: '销量', values: [10, 20] }],
        },
        on,
      ),
    ) as ReactElement;
    // 顶部留白 frame 包裹 + 柱宽上限放宽（底层默认 16px 太窄）
    expect((element.props as { className?: string }).className).toBe('iui-chart-frame');
    const chart = (element.props as { children: ReactElement }).children;
    expect((chart.props as { maxBarWidth?: number }).maxBarWidth).toBe(MAX_BAR_WIDTH);
    expect(MAX_BAR_WIDTH).toBeGreaterThan(16);
    (chart.props as ClickProps).onClick(
      { category: '二月', 销量: 20 } as never,
      1 as never,
    );
    expect(on).toHaveBeenCalledWith('onItemClick', {
      index: 1,
      category: '二月',
      row: { category: '二月', 销量: 20 },
    });
  });

  it('maps a scatter point click to series and point identity', () => {
    const on = vi.fn();
    const element = chartClickRenderers.ScatterChart(
      view(
        {
          datasets: [
            { name: '甲', points: [{ x: 1, y: 2 }, { x: 3, y: 4, z: 5 }] },
          ],
        },
        on,
      ),
    ) as ReactElement;
    (element.props as ClickProps).onClick(
      { x: 3, y: 4, z: 5 } as never,
      '甲' as never,
      0 as never,
      1 as never,
    );
    expect(on).toHaveBeenCalledWith('onItemClick', {
      seriesIndex: 0,
      pointIndex: 1,
      seriesName: '甲',
      x: 3,
      y: 4,
      z: 5,
    });
  });

  it('maps a radial slice click to index, category and value', () => {
    const on = vi.fn();
    const element = chartClickRenderers.RadialChart(
      view({ labels: ['A', 'B'], values: [1, 2] }, on),
    ) as ReactElement;
    (element.props as ClickProps).onClick(
      { category: 'B', value: 2 } as never,
      1 as never,
    );
    expect(on).toHaveBeenCalledWith('onItemClick', {
      index: 1,
      category: 'B',
      value: 2,
    });
  });
});
