import { PieChart as PieChartImpl } from '@openuidev/react-ui';
import { z } from 'zod/v4';
import { defineComponent, type RegisteredComponent } from '../registry';

const PALETTE = Array.from({ length: 6 }, (_, index) => `var(--iui-chart-${index + 1})`);

const pieProps = z.object({
  labels: z.array(z.string()),
  values: z.array(z.number()),
  variant: z.enum(['pie', 'donut']).optional(),
  format: z.enum(['number', 'percent']).optional(),
  height: z.number().optional(),
});

/**
 * 官方 genui-lib 版 PieChart 依赖 OpenUI Renderer 上下文，脱离 DSL 会直接抛错；
 * 这里按本地图表契约重写：labels/values 两列，渲染仍交给官方底层图表组件。
 */
const PieChart = defineComponent({
  name: 'PieChart',
  description:
    '饼图/环形图；labels 与 values 等长，逐个对应一个扇区；点击扇区触发 onItemClick({ index, category, value })',
  props: pieProps,
  events: ['onItemClick'],
  component: ({ props, on }) => {
    const rows = props.labels.map((label, index) => ({
      category: label,
      value: Math.max(0, Number(props.values[index] ?? 0) || 0),
    }));
    return (
      <figure className="iui-chart">
        <PieChartImpl
          data={rows}
          categoryKey="category"
          dataKey="value"
          variant={props.variant ?? 'pie'}
          format={props.format === 'percent' ? 'percentage' : 'number'}
          legend
          customPalette={PALETTE}
          height={Math.min(480, Math.max(140, props.height ?? 240))}
          isAnimationActive={false}
          onClick={(row, index) =>
            on('onItemClick', {
              index,
              category: row.category,
              value: row.value,
            })
          }
        />
      </figure>
    );
  },
});

export const chartComponents: RegisteredComponent[] = [PieChart];
