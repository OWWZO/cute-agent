import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { z } from 'zod/v4';
import { ViewTree } from '@/components/cuteui/ViewTree';
import type { JsonValue, ViewNode } from './protocol';
import { componentRegistry } from './component-registry';
import type { RegisteredComponent } from './registry';

type JsonSchema = Record<string, unknown>;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** 从 JSON Schema 造一个最小合法值；造不出来就返回 undefined（该 prop 省略）。 */
function sampleValue(schema: unknown, key: string): unknown {
  if (!isRecord(schema)) return undefined;
  if (Array.isArray(schema.enum)) return schema.enum[0];
  const variants = (schema.anyOf ?? schema.oneOf) as unknown[] | undefined;
  if (Array.isArray(variants) && variants.length > 0) {
    for (const variant of variants) {
      const value = sampleValue(variant, key);
      if (value !== undefined) return value;
    }
    return undefined;
  }
  switch (schema.type) {
    case 'string':
      if (key === 'html') return '<p>hello</p>';
      if (key === 'd') return 'M0 0 L10 10';
      if (key === 'points') return '0,0 10,10';
      if (key === 'viewBox') return '0 0 100 100';
      if (key === 'src' || key === 'bgImageSrc' || key === 'imageSrc') return 'https://example.com/a.png';
      if (key === 'url') return 'https://example.com';
      if (key === 'icon') return 'map-pin';
      return '文本';
    case 'number':
    case 'integer':
      return 1;
    case 'boolean':
      return false;
    case 'array':
      return [sampleValue(schema.items, key)];
    case 'object': {
      const properties = isRecord(schema.properties) ? schema.properties : {};
      const required = Array.isArray(schema.required) ? (schema.required as string[]) : [];
      const out: Record<string, unknown> = {};
      for (const name of required) {
        const value = sampleValue(properties[name], name);
        if (value !== undefined) out[name] = value;
      }
      return out;
    }
    default:
      return undefined;
  }
}

function sampleProps(component: RegisteredComponent): Record<string, unknown> {
  const jsonSchema = z.toJSONSchema(component.props, { io: 'input' }) as JsonSchema;
  const properties = isRecord(jsonSchema.properties) ? jsonSchema.properties : {};
  const required = Array.isArray(jsonSchema.required) ? (jsonSchema.required as string[]) : [];
  const props: Record<string, unknown> = {};
  for (const name of required) {
    if (name === 'children') continue;
    const value = sampleValue(properties[name], name);
    if (value !== undefined) props[name] = value as JsonValue;
  }
  return props;
}

describe('cute-ui 组件冒烟渲染', () => {
  it('每个已注册组件都能脱离 OpenUI 上下文渲染', () => {
    const failures: string[] = [];
    for (const component of componentRegistry.list()) {
      const node: ViewNode = {
        tag: component.name,
        props: sampleProps(component) as Record<string, JsonValue>,
        children: ['子'],
      };
      try {
        renderToStaticMarkup(<ViewTree node={node} />);
      } catch (error) {
        failures.push(`${component.name}: ${(error as Error).message}`);
      }
    }
    expect(failures).toEqual([]);
  });
});
