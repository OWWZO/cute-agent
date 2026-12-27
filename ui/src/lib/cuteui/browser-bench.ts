import { compileSource } from './compile';
import { createWorkerTransport } from './compile-client';
import { CUTE_UI_RENDER_TAGS } from './component-registry';
import { fnv1a } from './hash';
import type { ViewNode } from './protocol';
import { createWorkerBlockTransport } from './runtime/worker-transport';

const SOURCE = `function Block() {
  const [n, setN] = useState(0);
  return (
    <Stack gap={8}>
      <Text>{n}</Text>
      <Button onClick={() => setN(n + 1)}>加一</Button>
    </Stack>
  );
}`;

function median(values: number[]): number {
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.floor(sorted.length / 2)] ?? 0;
}

function findHandler(node: ViewNode, eventName: string): string {
  if (node.handlers?.[eventName]) return node.handlers[eventName];
  for (const child of node.children) {
    if (typeof child === 'string') continue;
    const found = findHandler(child, eventName);
    if (found) return found;
  }
  return '';
}

function round(value: number): number {
  return Math.round(value * 100) / 100;
}

async function run(): Promise<void> {
  const mainCompileMs: number[] = [];
  for (let i = 0; i < 7; i++) {
    const start = performance.now();
    compileSource(SOURCE, { final: true });
    mainCompileMs.push(performance.now() - start);
  }
  const compiled = compileSource(SOURCE, { final: true });
  if (!compiled.code) throw new Error('基准源码编译失败');

  const compileWorker = createWorkerTransport();
  const compileColdStart = performance.now();
  await compileWorker.transport('bench', SOURCE, true);
  const compileColdMs = performance.now() - compileColdStart;
  const compileWarmStart = performance.now();
  await compileWorker.transport('bench', SOURCE, true);
  const compileWarmMs = performance.now() - compileWarmStart;
  compileWorker.dispose();

  const runtime = createWorkerBlockTransport(CUTE_UI_RENDER_TAGS);
  const runtimeColdStart = performance.now();
  const loaded = await runtime.load(compiled.code, fnv1a(SOURCE));
  const runtimeColdMs = performance.now() - runtimeColdStart;
  if (!loaded.view) throw new Error('浏览器沙箱未渲染视图树');
  const handlerId = findHandler(loaded.view, 'onClick');
  if (!handlerId) throw new Error('基准视图缺少 onClick handler');

  const interactions: number[] = [];
  for (let i = 0; i < 30; i++) {
    const start = performance.now();
    const next = await runtime.dispatch(handlerId, {}, fnv1a(SOURCE));
    interactions.push(performance.now() - start);
    if (!next.view) throw new Error(`第 ${i + 1} 次交互未渲染`);
  }
  await runtime.dispose();

  const result = {
    mainCompileMedianMs: round(median(mainCompileMs)),
    compileWorkerColdMs: round(compileColdMs),
    compileWorkerWarmMs: round(compileWarmMs),
    runtimeWorkerColdMs: round(runtimeColdMs),
    interactionMedianMs: round(median(interactions)),
    interactionP95Ms: round(interactions.sort((a, b) => a - b)[Math.floor(interactions.length * 0.95)]),
  };
  const output = document.getElementById('result');
  if (output) output.textContent = JSON.stringify(result);
  document.title = 'done';
}

void run().catch((error) => {
  const output = document.getElementById('result');
  if (output) output.textContent = JSON.stringify({ error: String(error) });
  document.title = 'error';
});
