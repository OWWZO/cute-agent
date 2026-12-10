import { createParser, type LibraryJSONSchema } from '@openuidev/lang-core';
import { describe, expect, it } from 'vitest';

import spec from '@/generated/openui/spec.json';
import {
  exampleDashboard,
  exampleShoppingList,
  exampleSteps,
  exampleTrip,
} from './prompt-options';

const parser = createParser(spec.schema as LibraryJSONSchema, spec.root);

const examples: Array<[string, string]> = [
  ['shopping list', exampleShoppingList],
  ['trip', exampleTrip],
  ['steps', exampleSteps],
];

/**
 * 示例就是模型的“标准答案”。示例里的组件名或参数一旦和库对不上，
 * 模型会稳定地照抄错误语法，所以这里用真实 spec 解析，而不是靠肉眼检查。
 */
describe('prompt examples', () => {
  it.each(examples)('%s example is a valid program', (_name, text) => {
    const result = parser.parse(text);
    expect(result.meta.errors).toEqual([]);
    expect(result.meta.unresolved).toEqual([]);
    expect(result.meta.incomplete).toBeFalsy();
    expect(result.root).not.toBeNull();
  });

  it('dashboard example parses against the same spec', () => {
    const result = parser.parse(exampleDashboard);
    expect(result.meta.errors).toEqual([]);
    expect(result.root).not.toBeNull();
  });
});
