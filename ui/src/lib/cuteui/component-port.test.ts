import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { componentRegistry } from './component-registry';
import { RENAMED_COMPONENTS, SUBCOMPONENT_SHAPES } from './port-manifest';

/** 旧库的组件清单以生成产物为准，避免手抄一份会和实现漂移的名单。 */
const spec = JSON.parse(
  readFileSync(join(process.cwd(), 'src/generated/openui/spec.json'), 'utf8'),
) as { components: Record<string, unknown> };
const oldNames = Object.keys(spec.components);

describe('旧组件库移植覆盖', () => {
  it('旧库每个组件名都归属到已注册组件、子组件形状或改名映射', () => {
    const unresolved = oldNames.filter(
      (name) =>
        !componentRegistry.has(name) &&
        !(name in SUBCOMPONENT_SHAPES) &&
        !(name in RENAMED_COMPONENTS),
    );
    expect(unresolved).toEqual([]);
  });

  it('改名映射都指向真实注册的组件', () => {
    for (const [from, to] of Object.entries(RENAMED_COMPONENTS)) {
      expect(oldNames, `${from} 已不在旧库里，映射可删`).toContain(from);
      expect(componentRegistry.has(to), `${from} → ${to} 未注册`).toBe(true);
      expect(componentRegistry.has(from)).toBe(false);
    }
  });

  it('子组件清单没有过期条目', () => {
    const stale = Object.keys(SUBCOMPONENT_SHAPES).filter(
      (name) => !oldNames.includes(name),
    );
    expect(stale).toEqual([]);
  });
});
