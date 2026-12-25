import { describe, expect, it } from 'vitest';
import { compileSource } from '../compile';
import type { ViewNode } from '../protocol';
import { SandboxSession } from './sandbox';

function compiled(source: string): string {
  const outcome = compileSource(source);
  expect(outcome.status, JSON.stringify(outcome.diagnostics)).toBe('complete');
  return outcome.code!;
}

function childNode(node: ViewNode, index: number): ViewNode {
  return node.children[index] as ViewNode;
}

describe('SandboxSession', () => {
  it('declares registry tags supplied by the host', async () => {
    const session = await SandboxSession.create({ tags: ['BarChart'] });
    const render = session.load(`function Block() { return h(BarChart, null); }`);
    expect(render.view?.tag).toBe('BarChart');
    session.dispose();
  });

  it('refreshes registry tags when the host adds a component later', async () => {
    const session = await SandboxSession.create({ tags: ['Stack'] });
    expect(session.load(`function Block() { return h(FormControl, null); }`).view).toBeNull();

    session.declareTags(['Stack', 'FormControl']);
    const render = session.load(`function Block() { return h(FormControl, null); }`);

    expect(render.diagnostics).toEqual([]);
    expect(render.view?.tag).toBe('FormControl');
    session.dispose();
  });

  it('keeps JS builtins when a component shares their name', async () => {
    const session = await SandboxSession.create({ tags: ['Math', 'Map', 'Stack', 'Text'] });
    const render = session.load(compiled(`function Block() {
  return <Stack><Text>{Math.round(2.6)}</Text><Math tex="E=mc^2" /></Stack>;
}`));
    expect(render.diagnostics).toEqual([]);
    expect(render.view?.tag).toBe('Stack');
    expect(childNode(render.view!, 0).children).toEqual(['3']);
    expect(childNode(render.view!, 1).tag).toBe('Math');
    session.dispose();
  });

  it('renders a counter and updates on click', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}`),
    );
    expect(render.diagnostics).toEqual([]);
    const view = render.view!;
    expect(view.tag).toBe('Stack');
    expect(childNode(view, 0).children).toEqual(['0']);
    const handlerId = childNode(view, 1).handlers!.onClick;
    expect(typeof handlerId).toBe('string');

    const next = session.dispatch(handlerId, {});
    expect(childNode(next.view!, 0).children).toEqual(['1']);
    session.dispose();
  });

  it('rolls back a failed candidate so the last valid version stays interactive', async () => {
    const session = await SandboxSession.create();
    const good = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}`),
    );
    const handlerId = childNode(good.view!, 1).handlers!.onClick;

    const failed = session.load(
      `function Block() {
  throw new Error('candidate failed');
}`,
    );
    expect(failed.view).toBeNull();
    expect(failed.diagnostics[0].message).toContain('candidate failed');

    const next = session.dispatch(handlerId, {});
    expect(childNode(next.view!, 0).children).toEqual(['1']);
    session.dispose();
  });

  it('keeps state through useValue and shares it between components', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Show() {
  const [value] = useValue('years', 20);
  return <Text>{value}</Text>;
}
function Control() {
  const [value, setValue] = useValue('years', 20);
  return <Slider value={value} onChange={(e) => setValue(e.value)} />;
}
function Block() {
  return (
    <Stack>
      <Show />
      <Control />
    </Stack>
  );
}`),
    );
    expect(render.diagnostics).toEqual([]);
    const view = render.view!;
    expect(childNode(view, 0).children).toEqual(['20']);
    const sliderHandler = childNode(view, 1).handlers!.onChange;

    const next = session.dispatch(sliderHandler, { value: 30 });
    expect(childNode(next.view!, 0).children).toEqual(['30']);
    expect(childNode(next.view!, 1).props.value).toBe(30);
    session.dispose();
  });

  it('keeps child state attached to list keys after reordering', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function ItemRow(props) {
  const [value, setValue] = useState(props.id);
  return <Input value={value} onChange={(e) => setValue(e.value)} />;
}
function Block() {
  const [ids, setIds] = useState(['a', 'b']);
  return (
    <Stack>
      {ids.map((id) => <ItemRow key={id} id={id} />)}
      <Button onClick={() => setIds(['b', 'a'])}>换序</Button>
    </Stack>
  );
}`),
    );
    expect(render.diagnostics).toEqual([]);
    const first = render.view!;
    expect(childNode(first, 0).props.value).toBe('a');
    expect(childNode(first, 1).props.value).toBe('b');

    const edited = session.dispatch(childNode(first, 1).handlers!.onChange, {
      value: 'B!',
    });
    expect(childNode(edited.view!, 0).props.value).toBe('a');
    expect(childNode(edited.view!, 1).props.value).toBe('B!');

    const reordered = session.dispatch(childNode(edited.view!, 2).handlers!.onClick, {});
    expect(childNode(reordered.view!, 0).props.value).toBe('B!');
    expect(childNode(reordered.view!, 1).props.value).toBe('a');
    session.dispose();
  });

  it('warns when two components declare the same useValue key with initial values', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function A() {
  const [v] = useValue('k', 10);
  return <Text>{v}</Text>;
}
function B() {
  const [v] = useValue('k', 20);
  return <Text>{v}</Text>;
}
function Block() {
  return <Stack><A /><B /></Stack>;
}`),
    );
    const view = render.view!;
    expect(childNode(view, 0).children).toEqual(['10']);
    expect(childNode(view, 1).children).toEqual(['10']);
    expect(render.diagnostics.some((d) => d.errorType === 'collision')).toBe(true);
    session.dispose();
  });

  it('reports a banned-api diagnostic when the code calls a missing API', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      `function Block() {
  useEffect(() => {}, []);
  return h('Stack', null);
}`,
    );
    expect(render.view).toBeNull();
    expect(render.diagnostics.some((d) => d.errorType === 'banned-api')).toBe(true);
    session.dispose();
  });

  it('stops an infinite loop with a budget diagnostic', async () => {
    const session = await SandboxSession.create({ deadlineMs: 150 });
    const started = Date.now();
    const render = session.load(
      compiled(`function Block() {
  while (true) {}
  return <Stack />;
}`),
    );
    const elapsed = Date.now() - started;
    expect(render.view).toBeNull();
    expect(render.diagnostics.some((d) => d.errorType === 'budget')).toBe(true);
    expect(elapsed).toBeLessThan(2000);
    session.dispose();
  });

  it('snapshots and restores state in a fresh session', async () => {
    const source = compiled(`function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}`);
    const first = await SandboxSession.create();
    const render = first.load(source);
    const handlerId = childNode(render.view!, 1).handlers!.onClick;
    first.dispatch(handlerId, {});
    first.dispatch(handlerId, {});
    const snapshot = first.snapshot();
    first.dispose();

    const second = await SandboxSession.create();
    second.restore(snapshot);
    const restored = second.load(source);
    expect(childNode(restored.view!, 0).children).toEqual(['2']);
    second.dispose();
  });

  it('records host actions raised by handlers', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Block() {
  return <Button onClick={() => toAssistant('展开讲讲')}>展开</Button>;
}`),
    );
    const handlerId = render.view!.handlers!.onClick;
    const next = session.dispatch(handlerId, {});
    expect(next.actions).toEqual([{ action: 'toAssistant', payload: '展开讲讲' }]);
    session.dispose();
  });

  it('restores useValue without a false collision warning', async () => {
    const source = compiled(`function Block() {
  const [v, setV] = useValue('years', 20);
  return (
    <Stack>
      <Text>{v}</Text>
      <Slider value={v} onChange={(e) => setV(e.value)} />
    </Stack>
  );
}`);
    const first = await SandboxSession.create();
    const render = first.load(source);
    first.dispatch(childNode(render.view!, 1).handlers!.onChange, { value: 30 });
    const snapshot = first.snapshot();
    first.dispose();

    const second = await SandboxSession.create();
    second.restore(snapshot);
    const restored = second.load(source);
    expect(childNode(restored.view!, 0).children).toEqual(['30']);
    expect(restored.diagnostics).toEqual([]);
    second.dispose();
  });

  it('keeps handler ids stable across re-renders', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}`),
    );
    const before = childNode(render.view!, 1).handlers!.onClick;
    const after = childNode(session.dispatch(before, {}).view!, 1).handlers!.onClick;
    expect(after).toBe(before);
    session.dispose();
  });
});
