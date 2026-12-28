import { describe, expect, it } from 'vitest';
import { z } from 'zod/v4';
import { ComponentRegistry, VALIDATE_CACHE_LIMIT, defineComponent } from './registry';

function registryWithCounter() {
  let parses = 0;
  const registry = new ComponentRegistry();
  registry.register(
    defineComponent({
      name: 'Probe',
      description: 'probe',
      props: z.object({ title: z.string(), value: z.number().optional() }),
      normalizeProps: (props) => {
        parses += 1;
        return props;
      },
      component: () => null,
    }),
  );
  return { registry, parses: () => parses };
}

describe('ComponentRegistry.validate 缓存', () => {
  it('相同 props 内容命中缓存，不重复跑 Zod；键序不同也命中', () => {
    const { registry, parses } = registryWithCounter();
    const first = registry.validate('Probe', { title: 'a', value: 1 });
    const second = registry.validate('Probe', { value: 1, title: 'a' });
    expect(first.ok).toBe(true);
    expect(second).toBe(first);
    expect(parses()).toBe(1);
  });

  it('props 变化重新校验，失败结果也缓存', () => {
    const { registry, parses } = registryWithCounter();
    expect(registry.validate('Probe', { title: 'a' }).ok).toBe(true);
    const bad = registry.validate('Probe', { title: 42 });
    expect(bad.ok).toBe(false);
    expect(registry.validate('Probe', { title: 42 })).toBe(bad);
    expect(parses()).toBe(2);
  });

  it('缓存有上限，超出淘汰最旧', () => {
    const { registry } = registryWithCounter();
    for (let i = 0; i < VALIDATE_CACHE_LIMIT + 50; i++) {
      registry.validate('Probe', { title: `t${i}` });
    }
    expect(registry.validateCacheSize).toBeLessThanOrEqual(VALIDATE_CACHE_LIMIT);
  });
});
