import { describe, expect, it } from 'vitest';
import { compileSource } from '../compile';
import type { ViewNode } from '../protocol';
import { BlockRuntimePool, createInProcessTransport } from './block-runtime';
import { MessageRuntime } from './message-runtime';

function compiled(source: string): string {
  const outcome = compileSource(source);
  expect(outcome.status).toBe('complete');
  return outcome.code!;
}

describe('MessageRuntime', () => {
  it('broadcasts useValue changes to other blocks in the same message', async () => {
    const pool = new BlockRuntimePool(() => createInProcessTransport(), 6);
    const runtime = new MessageRuntime(pool);
    const a = compiled(`function Block() {
  const [v, setV] = useValue('years', 10);
  return (
    <Stack>
      <Text>{v}</Text>
      <Button onClick={() => setV(v + 1)}>+</Button>
    </Stack>
  );
}`);
    const b = compiled(`function Block() {
  const [v] = useValue('years', 10);
  return <Text>{v}</Text>;
}`);

    await runtime.publish('a', a, 'ha');
    await runtime.publish('b', b, 'hb');
    expect((runtime.controller('b').view as ViewNode).children).toEqual(['10']);
    let notified = 0;
    const unsubscribe = runtime.subscribe('b', () => {
      notified += 1;
    });

    const viewA = runtime.controller('a').view as ViewNode;
    const handlerId = (viewA.children[1] as ViewNode).handlers!.onClick;
    const updates = await runtime.dispatch('a', handlerId, {}, 'ha');

    expect(updates.map((u) => u.blockId).sort()).toEqual(['a', 'b']);
    expect(((runtime.controller('a').view as ViewNode).children[0] as ViewNode).children).toEqual(['11']);
    expect((runtime.controller('b').view as ViewNode).children).toEqual(['11']);
    expect(runtime.getShared('years')).toBe(11);
    expect(notified).toBe(1);
    unsubscribe();
  });

  it('aligns a newly loaded block with an existing shared value', async () => {
    const pool = new BlockRuntimePool(() => createInProcessTransport(), 6);
    const runtime = new MessageRuntime(pool);
    const first = compiled(`function Block() {
  const [v] = useValue('choice', 'first');
  return <Text>{v}</Text>;
}`);
    const second = compiled(`function Block() {
  const [v] = useValue('choice', 'second');
  return <Text>{v}</Text>;
}`);

    await runtime.publish('a', first, 'ha');
    await runtime.publish('b', second, 'hb');

    expect((runtime.controller('a').view as ViewNode).children).toEqual(['first']);
    expect((runtime.controller('b').view as ViewNode).children).toEqual(['first']);
  });

  it('disposes workers and clears shared state with the message runtime', async () => {
    const pool = new BlockRuntimePool(() => createInProcessTransport(), 6);
    const runtime = new MessageRuntime(pool);
    const code = compiled(`function Block() {
  const [v] = useValue('disposable', 1);
  return <Text>{v}</Text>;
}`);

    await runtime.publish('a', code, 'ha');
    expect(pool.has('a')).toBe(true);
    expect(runtime.getShared('disposable')).toBe(1);

    await runtime.dispose();

    expect(pool.has('a')).toBe(false);
    expect(runtime.getShared('disposable')).toBeUndefined();
    expect(await runtime.publish('a', code, 'ha')).toEqual([]);
  });

  it('does not rebroadcast useValue when the next value is unchanged', async () => {
    const pool = new BlockRuntimePool(() => createInProcessTransport(), 6);
    const runtime = new MessageRuntime(pool);
    const a = compiled(`function Block() {
  const [v, setV] = useValue('same', 1);
  return <Button onClick={() => setV(1)}>{v}</Button>;
}`);
    const b = compiled(`function Block() {
  const [v] = useValue('same', 1);
  return <Text>{v}</Text>;
}`);
    await runtime.publish('a', a, 'ha');
    await runtime.publish('b', b, 'hb');
    let notified = 0;
    runtime.subscribe('b', () => {
      notified += 1;
    });

    const view = runtime.controller('a').view as ViewNode;
    const updates = await runtime.dispatch('a', view.handlers!.onClick, {}, 'ha');

    expect(updates.map((update) => update.blockId)).toEqual(['a']);
    expect(notified).toBe(0);
  });
});
