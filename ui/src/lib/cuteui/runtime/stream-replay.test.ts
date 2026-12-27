import { describe, expect, it } from 'vitest';
import { compileSource } from '../compile';
import { closedSignature } from '../compile-client';
import type { ViewNode } from '../protocol';
import { TransformCache } from '../transform';
import { SandboxSession } from './sandbox';

const TAGS = [
  'Stack',
  'Row',
  'Grid',
  'Card',
  'CardHeader',
  'Heading',
  'Text',
  'Button',
];

const SOURCE = `function Block() {
  const [view, setView] = useState("拆解视图");
  const items = [
    { id: "cpu", name: "CPU 中央处理器", role: "执行指令、做算术和逻辑判断", tip: "核心数与主频决定速度" },
    { id: "ram", name: "内存 RAM", role: "临时存放正在运行的程序和数据", tip: "断电后内容清空" },
    { id: "ssd", name: "固态硬盘 SSD", role: "长期保存系统、软件和文件", tip: "读写速度影响开机" },
    { id: "gpu", name: "GPU 显卡", role: "并行计算与画面渲染", tip: "显存容量决定上限" },
    { id: "psu", name: "电源 PSU", role: "把交流电转成各部件需要的直流电", tip: "功率不足会重启" },
    { id: "os", name: "操作系统 OS", role: "管理硬件并给应用提供统一接口", tip: "没有它硬件无法协作" },
  ];
  return (
    <Stack gap={12}>
      <Heading level={3}>一台电脑由什么组成</Heading>
      <Row gap={8}>
        <Button onClick={() => setView("拆解视图")}>拆解视图</Button>
        <Button onClick={() => setView("数据流")}>数据流</Button>
      </Row>
      {view === "拆解视图" ? (
        <Grid columns={2} gap={12}>
          {items.map((item) => (
            <Card key={item.id} padding={16} gap={8}>
              <CardHeader title={item.name} subtitle="硬件部件" />
              <Text>{item.role}</Text>
              <Text size="sm">{item.tip}</Text>
            </Card>
          ))}
        </Grid>
      ) : null}
      {view === "数据流" ? (
        <Card padding={16} gap={8}>
          <CardHeader title="一次完整的流转" subtitle="从点击到屏幕" />
          <Text>硬盘 → 内存 → CPU → 显卡 → 屏幕。</Text>
        </Card>
      ) : null}
    </Stack>
  );
}`;

function countNodes(node: ViewNode | string | null): number {
  if (node === null || typeof node === 'string') return 0;
  let count = 1;
  for (const child of node.children) count += countNodes(child);
  return count;
}

function topTags(node: ViewNode | null): string[] {
  if (!node) return [];
  return node.children
    .filter((child): child is ViewNode => typeof child !== 'string')
    .map((child) => child.tag);
}

describe('streaming replay', () => {
  it('renders progressively without hook pollution and ends with the same tree as a fresh session', async () => {
    const session = await SandboxSession.create({ tags: TAGS });
    const cache = new TransformCache();
    const chunks = 220;
    const duration = 12;
    const step = Math.ceil(SOURCE.length / chunks);

    let lastClosed = -1;
    let lastCompileAt = -Infinity;
    let lastViewKey = '';
    let lastVisibleAt = 0;
    let firstVisibleAt: number | null = null;
    let firstVisibleChunk: number | null = null;
    let visibleUpdates = 0;
    let maxGap = 0;
    let maxJump = 0;
    let lastNodes = 0;
    let sawFabricatedHookCall = false;

    for (let i = 0; i < chunks; i++) {
      const t = ((i + 1) * duration) / chunks;
      const end = Math.min(SOURCE.length, (i + 1) * step);
      const prefix = SOURCE.slice(0, end);
      const signature = closedSignature(prefix);
      const shouldCompile =
        signature > lastClosed || t - lastCompileAt >= 0.1 || i === chunks - 1;
      if (!shouldCompile) continue;
      lastClosed = signature;
      lastCompileAt = t;

      const outcome = compileSource(prefix, { cache });
      if (outcome.code && /useState\(\s*\)/.test(outcome.code)) {
        sawFabricatedHookCall = true;
      }
      if (!outcome.code) continue;
      const render = session.load(outcome.code, outcome.sourceHash);
      if (!render.view) continue;
      const key = JSON.stringify(render.view);
      if (key === lastViewKey) continue;
      lastViewKey = key;
      if (firstVisibleAt === null) {
        firstVisibleAt = t;
        firstVisibleChunk = i + 1;
      }
      visibleUpdates += 1;
      if (visibleUpdates > 1) {
        maxGap = Math.max(maxGap, t - lastVisibleAt);
        maxJump = Math.max(maxJump, countNodes(render.view) - lastNodes);
      }
      lastVisibleAt = t;
      lastNodes = countNodes(render.view);
    }

    const finalOutcome = compileSource(SOURCE, { final: true, cache });
    expect(finalOutcome.status).toBe('complete');
    const finalRender = session.load(finalOutcome.code!, finalOutcome.sourceHash);
    const fresh = await SandboxSession.create({ tags: TAGS });
    const freshRender = fresh.load(finalOutcome.code!, finalOutcome.sourceHash);

    expect(sawFabricatedHookCall).toBe(false);
    expect(firstVisibleAt).not.toBeNull();
    expect(firstVisibleChunk!).toBeLessThan(
      Math.floor(SOURCE.indexOf(') : null}') / step),
    );
    expect(visibleUpdates).toBeGreaterThanOrEqual(10);
    expect(maxGap).toBeLessThanOrEqual(1.5);
    expect(maxJump).toBeLessThanOrEqual(30);
    expect(topTags(finalRender.view)).toContain('Grid');
    expect(topTags(finalRender.view)).toEqual(topTags(freshRender.view));
    expect(countNodes(finalRender.view)).toBe(countNodes(freshRender.view));

    session.dispose();
    fresh.dispose();
  }, 60000);

  it('shows a skeleton before trailing data arrives and grows without redeclaration', async () => {
    const source = `function Block() {
  const items = Object.values(PARTS);
  return (
    <Stack gap={12}>
      <Heading level={3}>电脑组成</Heading>
      <Text>共 {items.length} 项</Text>
      <Grid columns={2} gap={12}>
        {items.map((item) => (
          <Card key={item.id} padding={16} gap={8}>
            <CardHeader title={item.name} subtitle="硬件部件" />
            <Text>{item.role}</Text>
            <Text size="sm">{item.tip}</Text>
          </Card>
        ))}
      </Grid>
    </Stack>
  );
}
const PARTS = {
  cpu: { id: "cpu", name: "CPU 中央处理器", role: "执行指令、做算术和逻辑判断", tip: "核心数与主频决定速度" },
  ram: { id: "ram", name: "内存 RAM", role: "临时存放正在运行的程序和数据", tip: "断电后内容清空" },
  ssd: { id: "ssd", name: "固态硬盘 SSD", role: "长期保存系统、软件和文件", tip: "读写速度影响开机" },
  gpu: { id: "gpu", name: "GPU 显卡", role: "并行计算与画面渲染", tip: "显存容量决定上限" },
  psu: { id: "psu", name: "电源 PSU", role: "把交流电转成直流电", tip: "功率不足会重启" },
  os: { id: "os", name: "操作系统 OS", role: "管理硬件并提供统一接口", tip: "没有它硬件无法协作" },
  cool: { id: "cool", name: "散热系统", role: "带走芯片产生的热量", tip: "风冷或水冷" },
  board: { id: "board", name: "主板", role: "连接所有硬件部件", tip: "接口和供电决定扩展能力" },
};`;
    const session = await SandboxSession.create({ tags: TAGS });
    const cache = new TransformCache();
    const chunks = 400;
    const step = Math.ceil(source.length / chunks);
    const dataStart = source.indexOf('const PARTS');
    let firstVisibleAt: number | null = null;
    let firstVisibleChunk: number | null = null;
    let visibleUpdates = 0;
    let maxJump = 0;
    let lastNodes = 0;
    let lastViewKey = '';
    let redeclarations = 0;

    for (let i = 0; i < chunks; i += 1) {
      const end = Math.min(source.length, (i + 1) * step);
      const prefix = source.slice(0, end);
      const outcome = compileSource(prefix, { cache });
      if (!outcome.code) continue;
      const render = session.load(outcome.code, outcome.sourceHash, { preview: true });
      if (render.diagnostics.some((item) => /redeclaration/i.test(item.message))) {
        redeclarations += 1;
      }
      if (!render.view) continue;
      const key = JSON.stringify(render.view);
      if (key === lastViewKey) continue;
      lastViewKey = key;
      if (firstVisibleAt === null) {
        firstVisibleAt = end / source.length;
        firstVisibleChunk = i + 1;
      }
      const nodes = countNodes(render.view);
      if (visibleUpdates > 0) maxJump = Math.max(maxJump, nodes - lastNodes);
      visibleUpdates += 1;
      lastNodes = nodes;
    }

    const finalOutcome = compileSource(source, { final: true, cache });
    expect(finalOutcome.status).toBe('complete');
    const finalRender = session.load(finalOutcome.code!, finalOutcome.sourceHash);
    const fresh = await SandboxSession.create({ tags: TAGS });
    const freshRender = fresh.load(finalOutcome.code!, finalOutcome.sourceHash);

    expect(firstVisibleAt).not.toBeNull();
    expect(firstVisibleAt!).toBeLessThan(0.2);
    expect(firstVisibleChunk! * step).toBeLessThan(dataStart);
    expect(visibleUpdates).toBeGreaterThanOrEqual(40);
    expect(maxJump).toBeLessThanOrEqual(8);
    expect(redeclarations).toBe(0);
    expect(finalRender.diagnostics).toEqual([]);
    expect(countNodes(finalRender.view!)).toBe(countNodes(freshRender.view!));

    session.dispose();
    fresh.dispose();
  }, 60000);
});
