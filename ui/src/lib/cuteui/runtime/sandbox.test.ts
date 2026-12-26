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

  it('keeps JSX factories independent of callback and fragment names', async () => {
    const session = await SandboxSession.create();
    const result = session.load(compiled(`function Block() {
  const Fragment = 'local';
  return <Stack>{['CPU'].map(h => <Text>{h} {Fragment}</Text>)}</Stack>;
}`));
    expect(result.diagnostics).toEqual([]);
    expect(childNode(result.view!, 0).children).toEqual(['CPU', ' ', 'local']);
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

  it('rolls back hook state when the first load renders no view', async () => {
    const session = await SandboxSession.create();
    const empty = session.load(
      'function Block() { const [view, setView] = useState(); return null; }',
    );
    expect(empty.view).toBeNull();

    const full = session.load(
      compiled(`function Block() {
  const [view, setView] = useState('拆解视图');
  return <Text>{view}</Text>;
}`),
    );
    expect(full.view?.children).toEqual(['拆解视图']);
    session.dispose();
  });

  it('treats a valid empty render as the current code for later shared updates', async () => {
    const session = await SandboxSession.create();
    const full = session.load(compiled(`function Block() { return <Text>旧界面</Text>; }`), 'h1');
    expect(full.view?.children).toEqual(['旧界面']);

    const empty = session.load(compiled(`function Block() { return null; }`), 'h2');
    expect(empty.view).toBeNull();
    expect(empty.diagnostics).toEqual([]);

    const shared = session.applyShared([{ key: 'picked', value: 'cpu' }], 'h2');
    expect(shared.view).toBeNull();
    expect(shared.diagnostics).toEqual([]);
    session.dispose();
  });

  it('rolls back hook state when the first load throws', async () => {
    const session = await SandboxSession.create();
    const failed = session.load(
      'function Block() { const [view, setView] = useState(); throw new Error("boom"); }',
    );
    expect(failed.view).toBeNull();

    const full = session.load(
      compiled(`function Block() {
  const [view, setView] = useState('数据流');
  return <Text>{view}</Text>;
}`),
    );
    expect(full.view?.children).toEqual(['数据流']);
    session.dispose();
  });

  it('keeps hook state when a partial version still renders a view', async () => {
    const session = await SandboxSession.create();
    const first = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(0);
  return <Button onClick={() => setN(n + 1)}>{n}</Button>;
}`),
    );
    const handlerId = first.view!.handlers!.onClick;
    session.dispatch(handlerId, {});

    const partial = session.load(
      'function Block() { const [n, setN] = useState(0); return h("Stack", null, h("Text", null, n), h("Button", { onClick: () => setN(n + 1) }, "+")); }',
    );
    expect(childNode(partial.view!, 0).children).toEqual(['1']);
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

  it('isolates top-level const declarations across loads while keeping hook state', async () => {
    const session = await SandboxSession.create();
    const first = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(1);
  return (
    <Stack>
      <Text>{DATA.label + ':' + n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}
const DATA = { label: 'first' };`),
    );
    expect(childNode(first.view!, 0).children).toEqual(['first:1']);
    const handlerId = childNode(first.view!, 1).handlers!.onClick;
    session.dispatch(handlerId, {});

    const second = session.load(
      compiled(`function Block() {
  const [n, setN] = useState(1);
  return (
    <Stack>
      <Text>{DATA.label + ':' + n}</Text>
      <Button onClick={() => setN(n + 1)}>+</Button>
    </Stack>
  );
}
const DATA = { label: 'second' };`),
    );

    expect(second.diagnostics).toEqual([]);
    expect(childNode(second.view!, 0).children).toEqual(['second:2']);
    session.dispose();
  });

  it('previews a static skeleton while referenced data has not streamed yet', async () => {
    const session = await SandboxSession.create();
    const partial = compiled(`function Block() {
  const current = PARTS[selected];
  const rows = Object.keys(PARTS).map((key) => (
    <Text key={key}>{PARTS[key].title}</Text>
  ));
  return (
    <Stack>
      <Heading>电脑组成</Heading>
      <Text>{current.title}</Text>
      <Text>{LINKS.length}</Text>
      {rows}
    </Stack>
  );
}`);

    const strict = session.load(partial);
    expect(strict.view).toBeNull();
    expect(strict.diagnostics[0].message).toContain('PARTS');

    const preview = session.load(partial, 'preview-hash', { preview: true });
    expect(preview.diagnostics).toEqual([]);
    expect(preview.view?.tag).toBe('Stack');
    expect(childNode(preview.view!, 0).children).toEqual(['电脑组成']);
    expect(childNode(preview.view!, 2).children).toEqual(['…']);
    expect(countViewNodes(preview.view!)).toBe(4);
    expect(JSON.stringify(preview.view)).not.toContain('__cute');
    session.dispose();
  });

  it('resets untouched preview state but keeps user changes when real data arrives', async () => {
    const session = await SandboxSession.create();
    const partial = compiled(`function Block() {
  const [tab, setTab] = useState(Object.keys(PARTS)[0]);
  const [picked, setPicked] = useState(PARTS[Object.keys(PARTS)[0]]?.id ?? 'cpu');
  return (
    <Stack>
      <Text>{tab ?? 'none'}</Text>
      <Text>{picked}</Text>
      <Button onClick={() => setPicked('manual')}>pick</Button>
      <Button onClick={() => setTab('ram')}>tab</Button>
    </Stack>
  );
}`);
    const preview = session.load(partial, 'preview-hash', { preview: true });
    expect(childNode(preview.view!, 0).children).toEqual(['none']);
    const pickHandler = childNode(preview.view!, 2).handlers!.onClick;
    session.dispatch(pickHandler, {});
    const rejected = session.load('function Block() { throw new Error("bad partial"); }');
    expect(rejected.view).toBeNull();

    const complete = compiled(`function Block() {
  const [tab, setTab] = useState(Object.keys(PARTS)[0]);
  const [picked, setPicked] = useState(PARTS[Object.keys(PARTS)[0]]?.id ?? 'cpu');
  return (
    <Stack>
      <Text>{tab ?? 'none'}</Text>
      <Text>{picked}</Text>
      <Button onClick={() => setPicked('manual')}>pick</Button>
      <Button onClick={() => setTab('ram')}>tab</Button>
    </Stack>
  );
}
const PARTS = { cpu: { id: 'cpu', title: 'CPU' }, ram: { id: 'ram', title: '内存' } };`);

    const real = session.load(complete);
    expect(real.diagnostics).toEqual([]);
    expect(childNode(real.view!, 0).children).toEqual(['cpu']);
    expect(childNode(real.view!, 1).children).toEqual(['manual']);
    session.dispose();
  });

  it('keeps the heading while the embedded document and part count are missing', async () => {
    const session = await SandboxSession.create({ tags: ['Stack', 'Text', 'HtmlView'] });
    const code = compiled(`function Block() {
      const parts = getParts().filter(part => part.enabled);
      const [total] = useValue('count', parts.length);
      return <Stack><Text>电脑组成</Text><Text>{total} 个部件</Text><HtmlView html={diagram()} /></Stack>;
    }`);
    const result = session.load(code, 'partial', { preview: true });
    expect(result.diagnostics).toEqual([]);
    expect(result.view?.children).toHaveLength(2);
    expect(childNode(result.view!, 1).children).toEqual(['…', ' 个部件']);
    expect(result.sharedValues).toEqual({});
    const ready = session.load(code + '\nfunction getParts(){ return [] } function diagram(){return "<div>真实内容</div>"}');
    expect(childNode(ready.view!, 1).children).toEqual(['0', ' 个部件']);
    expect(childNode(ready.view!, 2).props.html).toBe('<div>真实内容</div>');
    session.dispose();
  });

  it('never serializes preview placeholders into props, text, or shared values', async () => {
    const session = await SandboxSession.create();
    const partial = compiled(`function Block() {
  const [choice] = useValue('choice', PARTS.default);
  return (
    <Stack>
      <Heading>{PARTS.title}</Heading>
      <Card title={PARTS.name}>
        <Text>{PARTS.role}</Text>
      </Card>
      <Slider value={choice} />
    </Stack>
  );
}`);

    const render = session.load(partial, 'preview-hash', { preview: true });
    expect(render.diagnostics).toEqual([]);
    expect(childNode(render.view!, 0).children).toEqual([]);
    expect(childNode(render.view!, 1).props).toEqual({});
    expect(childNode(childNode(render.view!, 1), 0).children).toEqual([]);
    expect(childNode(render.view!, 2).props).toEqual({});
    expect(render.sharedValues).toEqual({});
    session.dispose();
  });

  it('exposes useQuery requests and renders host query results', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Block() {
  const query = useQuery('https://api.example.com/status', { responseType: 'json' });
  return (
    <Stack>
      <Text>{query.loading ? 'loading' : String(query.data.value)}</Text>
      <Button onClick={() => query.refetch()}>refresh</Button>
    </Stack>
  );
}`),
    );
    expect(render.diagnostics).toEqual([]);
    expect(render.queries).toEqual([
      {
        key: 'https://api.example.com/status|{"responseType":"json"}',
        url: 'https://api.example.com/status',
        options: { responseType: 'json' },
        force: false,
      },
    ]);
    expect(childNode(render.view!, 0).children).toEqual(['loading']);

    const key = render.queries![0].key;
    const loaded = session.applyShared([
      {
        key: `__query:${key}`,
        value: { status: 'success', data: { value: 42 }, httpStatus: 200 },
      },
    ]);
    expect(childNode(loaded.view!, 0).children).toEqual(['42']);

    const refreshed = session.dispatch(childNode(loaded.view!, 1).handlers!.onClick, {});
    expect(refreshed.queries?.[0].force).toBe(true);
    session.dispose();
  });

  it('exposes useInterval declarations and dispatches synthetic ticks', async () => {
    const session = await SandboxSession.create();
    const render = session.load(
      compiled(`function Block() {
  const [count, setCount] = useState(0);
  useInterval(() => setCount(count + 1), 1000);
  return <Text>{count}</Text>;
}`),
    );
    expect(render.diagnostics).toEqual([]);
    expect(render.intervals?.[0]).toMatchObject({
      delayMs: 1000,
      enabled: true,
    });
    expect(render.intervals?.[0].id).toMatch(/^i:root/);
    const tick = session.dispatch(render.intervals![0].id, { tick: 1 });
    expect(tick.view?.children).toEqual(['1']);
    session.dispose();
  });
});

function countViewNodes(node: ViewNode | string): number {
  if (typeof node === 'string') return 0;
  return 1 + node.children.reduce((total, child) => total + countViewNodes(child), 0);
}
