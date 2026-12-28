import { describe, expect, it } from 'vitest';
import { CompileCache, compileSource } from './compile';

const FULL = `function Block() {
  const [range, setRange] = useState('7d');
  const [picked, setPicked] = useState(null);
  const rows = [
    { day: '周一', views: 4200, likes: 310 },
    { day: '周二', views: 5100, likes: 420 },
    { day: '周三', views: 3900, likes: 280 },
  ];
  const total = rows.reduce((sum, row) => sum + row.views, 0);
  return (
    <Stack gap={12}>
      <Heading>本周数据</Heading>
      <Row gap={12}>
        <MetricCard title="总浏览" value={total} delta={12} />
        <MetricCard title="点赞" value={1020} delta={7} />
      </Row>
      <Slider min={0} max={100} value={50} onChange={(value) => setRange(value)} />
      <Table columns={['日期', '浏览', '点赞']} rows={rows} />
      {picked && <Text>已选择：{picked}</Text>}
    </Stack>
  );
}
`;

describe('compileSource', () => {
  it('compiles a complete component to h() calls', () => {
    const outcome = compileSource(FULL);
    expect(outcome.status).toBe('complete');
    expect(outcome.code).toContain('h(Stack');
    expect(outcome.code).not.toContain('<Stack');
    expect(outcome.diagnostics).toHaveLength(0);
  });

  it('compiles a large block without a source-size cap', () => {
    const outcome = compileSource(
      `function Block() { return <Text>${'x'.repeat(150_000)}</Text>; }`,
    );
    expect(outcome.status).toBe('complete');
    expect(outcome.diagnostics).toEqual([]);
  });

  it('streams the element being typed, including its half-written text', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card>x</Card><Button>正在输入',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Stack');
    expect(outcome.code).toContain('h(Card');
    expect(outcome.code).toContain('h(Button');
    expect(outcome.code).toContain('正在输入');
  });

  it('closes parent tags when the last child just finished', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card>x</Card>',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Stack');
    expect(outcome.code).toContain('h(Card');
  });

  it('treats truncation inside an attribute string as not finished', () => {
    const outcome = compileSource('function Block() { return (<Stack><Card title="abc');
    expect(['incomplete', 'partial']).toContain(outcome.status);
    expect(outcome.status).not.toBe('error');
    expect(outcome.diagnostics).toHaveLength(0);
  });

  it('treats truncation inside a JSX expression as not finished', () => {
    const outcome = compileSource('function Block() { return (<Stack><Card>{foo.');
    expect(['incomplete', 'partial']).toContain(outcome.status);
    expect(outcome.status).not.toBe('error');
  });

  it('treats truncation inside a string literal as not finished', () => {
    const outcome = compileSource('function Block() { const x = "abc');
    expect(['incomplete', 'partial']).toContain(outcome.status);
    expect(outcome.status).not.toBe('error');
  });

  it('reports mismatched closing tags as syntax errors, not incomplete', () => {
    const outcome = compileSource('function Block() { return <Stack><Card>hi</Stack> }');
    expect(outcome.status).toBe('error');
    expect(outcome.diagnostics.some((d) => d.errorType === 'syntax')).toBe(true);
  });

  it('reports real syntax errors in the middle of the code', () => {
    const outcome = compileSource(
      'function Block() { const x = ; return <Stack/> }',
    );
    expect(outcome.status).toBe('error');
    const diagnostic = outcome.diagnostics.find((d) => d.errorType === 'syntax');
    expect(diagnostic).toBeDefined();
    expect(diagnostic!.line).toBeGreaterThan(0);
  });

  it('turns a still-incomplete block into a diagnostic once generation ends', () => {
    const outcome = compileSource('function Block() { return (<Stack><Card', { final: true });
    expect(outcome.status).toBe('error');
    expect(outcome.diagnostics.some((d) => d.errorType === 'incomplete')).toBe(true);
  });

  it('reports an unterminated string on an interior line as a syntax error', () => {
    const source = [
      'function Block() {',
      '  return (',
      '    <Stack>',
      '      <Heading level={2">整机自查清单</Heading>',
      '      <Text>正文</Text>',
      '    </Stack>',
      '  );',
      '}',
    ].join('\n');
    const outcome = compileSource(source, { final: true });

    expect(outcome.status).toBe('error');
    const diagnostic = outcome.diagnostics.find((d) => d.errorType === 'syntax');
    expect(diagnostic).toBeDefined();
    expect(diagnostic!.line).toBe(4);
    expect(diagnostic!.message).toContain('花括号里多写了引号或漏了 }');
  });

  it('does not flag valid string literals inside JSX attribute expressions', () => {
    const source = [
      'function Block() {',
      '  const boxFill = (name) => (name === "input" ? "#fff" : "#000");',
      '  const step = { parts: ["cpu"] };',
      '  const id = "cpu";',
      '  return (',
      '    <Stack>',
      '      <Rect fill={boxFill("input")} />',
      '      <Text weight={step.parts.includes(id) ? "semibold" : "normal"}>CPU</Text>',
      '    </Stack>',
      '  );',
      '}',
    ].join('\n');
    const outcome = compileSource(source, { final: true });

    expect(outcome.status).toBe('complete');
    expect(outcome.diagnostics).toEqual([]);
  });

  it('reports an empty final block as an explicit failure, not forever-incomplete', () => {
    const streaming = compileSource('   \n', { final: false });
    expect(streaming.status).toBe('incomplete');
    expect(streaming.diagnostics).toHaveLength(0);

    const outcome = compileSource('   \n', { final: true });
    expect(outcome.status).toBe('error');
    expect(outcome.code).toBeNull();
    expect(outcome.diagnostics).toHaveLength(1);
    expect(outcome.diagnostics[0].message).toContain('界面代码为空');
  });

  it('emits banned-api diagnostics for forbidden identifiers', () => {
    const outcome = compileSource(
      'function Block() { const data = fetch("/api"); return <Stack />; }',
    );
    expect(outcome.status).toBe('error');
    expect(outcome.code).toBeNull();
    const banned = outcome.diagnostics.filter((d) => d.errorType === 'banned-api');
    expect(banned.some((d) => d.message.includes('fetch'))).toBe(true);
  });

  it('silently drops className instead of failing compilation', () => {
    const outcome = compileSource(
      'function Block() { return <Text className="p-4">x</Text>; }',
    );
    expect(outcome.status).toBe('complete');
    expect(outcome.diagnostics).toEqual([]);
  });

  it('does not flag banned words that only appear inside strings', () => {
    const outcome = compileSource(
      'function Block() { return <Text>{"fetch 和 window 只是文字"}</Text>; }',
    );
    expect(outcome.status).toBe('complete');
    expect(outcome.diagnostics).toHaveLength(0);
  });

  it('never fabricates a zero-arg hook call from a truncated useState(', () => {
    const prefix = 'function Block() { const [view, setView] = useState(';
    const outcome = compileSource(prefix);
    expect(outcome.status).not.toBe('error');
    expect(outcome.code ?? '').not.toContain('useState()');

    const withView = compileSource(
      'function Block() { return <Stack><Card /></Stack>; }\nfunction Panel() { const [open, setOpen] = useState(',
    );
    expect(withView.status).toBe('partial');
    expect(withView.code ?? '').not.toContain('useState()');
  });

  it('does not close a hook call before its argument list is written', () => {
    const outcome = compileSource(
      'function Block() { const [view, setView] = useState(initial',
    );
    expect(outcome.code ?? '').not.toContain('useState(initial)');
  });

  it('still compiles a complete hook call normally', () => {
    const outcome = compileSource(
      'function Block() { const [view, setView] = useState("拆解视图"); return <Text>{view}</Text>; }',
    );
    expect(outcome.status).toBe('complete');
    expect(outcome.code).toContain('useState("拆解视图")');
  });

  it('completes an open ternary consequent with : null so its subtree can render early', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack>{view === "x" ? (<Grid><Card><CardHeader title="A" /></Card></Grid>',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Grid');
    expect(outcome.code).toContain(': null');
  });

  it('closes nested ternary consequents from inner to outer', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack>{a ? (b ? <Text>x</Text>',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code?.match(/: null/g)).toHaveLength(2);
  });

  it('does not treat optional chaining, nullish coalescing, strings, comments or regex as ternaries', () => {
    const samples = [
      'function Block() { const x = a?.b ?? c; return (<Stack><Text>{x}</Text>',
      'function Block() { const q = "a ? b"; return (<Stack><Text>{q}</Text>',
      'function Block() { // why ?\n return (<Stack><Text>ok</Text>',
      'function Block() { const re = /a?b/; return (<Stack><Text>{"x"}</Text>',
    ];
    for (const prefix of samples) {
      const outcome = compileSource(prefix);
      expect(outcome.code ?? '', prefix).not.toContain(': null');
    }
  });

  it('does not fabricate call arguments from a dangling expression', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card>{format(a +',
    );
    expect(outcome.status).not.toBe('error');
    expect(outcome.code ?? '').not.toContain('format(a)');
  });

  it('explains how to fix string concatenation inside a JSX attribute', () => {
    const outcome = compileSource(
      'function Block() { return <CardHeader title="第 " + step + " 步" />; }',
    );
    expect(outcome.status).toBe('error');
    const diagnostic = outcome.diagnostics.find((d) => d.errorType === 'syntax');
    expect(diagnostic?.message).toContain('JSX 属性');
    expect(diagnostic?.message).toContain('{}');
  });

  it('suggests renaming browser globals used as variable names', () => {
    const outcome = compileSource(
      'function Block() { const [history, setHistory] = useState([]); return <Text>{history.length}</Text>; }',
    );
    expect(outcome.status).toBe('error');
    const diagnostic = outcome.diagnostics.find((d) => d.errorType === 'banned-api');
    expect(diagnostic?.message).toContain('history');
    expect(diagnostic?.message).toContain('recent');
  });
});

describe('truncation sample set', () => {
  it('classifies 50+ truncated prefixes as unfinished, never as syntax errors', () => {
    const step = Math.max(1, Math.floor(FULL.length / 80));
    let count = 0;
    for (let end = 1; end <= FULL.length; end += step) {
      const prefix = FULL.slice(0, end);
      const outcome = compileSource(prefix);
      expect(
        ['complete', 'partial', 'incomplete'],
        `end=${end} tail=${JSON.stringify(prefix.slice(-30))}`,
      ).toContain(outcome.status);
      count++;
    }
    expect(count).toBeGreaterThanOrEqual(50);
  });
});

describe('CompileCache', () => {
  it('re-transforms while the streamed text tail keeps growing', () => {
    const cache = new CompileCache();
    const first = cache.compile('b0', 'function Block() { return (<Stack><Card>x</Card><Button>Cl');
    const transformsAfterFirst = cache.transformCache.transforms;
    const second = cache.compile('b0', 'function Block() { return (<Stack><Card>x</Card><Button>Cli');
    expect(first.status).toBe('partial');
    expect(second.status).toBe('partial');
    expect(cache.transformCache.transforms).toBeGreaterThan(transformsAfterFirst);
  });

  it('returns the same outcome for identical source without touching the cache', () => {
    const cache = new CompileCache();
    const first = cache.compile('b0', FULL);
    const second = cache.compile('b0', FULL);
    expect(second).toBe(first);
  });

  it('releases per-block state on drop', () => {
    const cache = new CompileCache();
    cache.compile('b0', FULL);
    expect(cache.size).toBe(1);
    cache.drop('b0');
    expect(cache.size).toBe(0);
  });
});

describe('compileSource 流式放宽补全', () => {
  it('未闭合标签按已写 props 先渲染，写一半字符串截断显示', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card title="销售概',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Card');
    expect(outcome.code).toContain('销售概');
    expect(outcome.diagnostics).toHaveLength(0);
  });

  it('表达式 prop 写一半也先渲染', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><MetricCard title="收入" value={128',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(MetricCard');
    expect(outcome.code).toContain('128');
  });

  it('写一半的属性名丢弃，已写完的 props 保留', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card title="概览" subt',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('概览');
    expect(outcome.code).not.toContain('subt');
  });

  it('空表达式属性整条丢弃', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card title="概览" subtitle={',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('概览');
    expect(outcome.code).not.toContain('subtitle');
  });

  it('半截标签名不渲染未知组件', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card>x</Card><Ca',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Card');
    expect(outcome.code).not.toMatch(/h\(Ca(?![a-z])/);
  });

  it('写一半的闭合标签保留元素与文本', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Text>你好世界</Te',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('你好世界');
  });

  it('对象 prop 写一半条目不补出未定义变量', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Chart data={[{ label: "一", value: 3 }, { label: "二", value:',
    );
    expect(outcome.status).toBe('partial');
    expect(outcome.code).toContain('h(Chart');
  });

  it('终态不放宽：截断在属性字符串里仍报错', () => {
    const outcome = compileSource(
      'function Block() { return (<Stack><Card title="销售概',
      { final: true },
    );
    expect(outcome.status).toBe('error');
    expect(outcome.diagnostics.length).toBeGreaterThan(0);
  });

  it('hook 调用写一半不凭空补实参', () => {
    const outcome = compileSource(
      'function Block() { const [n, setN] = useState(',
    );
    expect(outcome.status).not.toBe('partial');
    expect(outcome.code ?? '').not.toContain('useState()');
  });
});
