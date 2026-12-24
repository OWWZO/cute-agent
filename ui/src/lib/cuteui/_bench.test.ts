import { it } from 'vitest';
import { compileSource } from './compile';
import { TransformCache } from './transform';

function dashboard(sourceLength: number): string {
  const head = `function Block() {
  const [range, setRange] = useState('7d');
  const [picked, setPicked] = useState(null);
  const rows = [
`;
  const tail = `  ];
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
  let rows = '';
  for (let i = 0; head.length + rows.length + tail.length < sourceLength; i++) {
    rows += `    { day: '第${i}天', views: ${1000 + i * 7}, likes: ${100 + i} },\n`;
  }
  return head + rows + tail;
}

it('stage0 bench', () => {
  const sample = dashboard(5319);
  console.log('sample length', sample.length);

  const single: number[] = [];
  for (let i = 0; i < 21; i++) {
    const cache = new TransformCache();
    const start = performance.now();
    const outcome = compileSource(sample, { cache });
    single.push(performance.now() - start);
    if (i === 0) console.log('status', outcome.status);
  }
  single.sort((a, b) => a - b);
  console.log('single median ms', single[Math.floor(single.length / 2)].toFixed(3));

  const steps = 13;
  const chunk = Math.ceil(sample.length / steps);
  const totals: number[] = [];
  for (let run = 0; run < 7; run++) {
    const cache = new TransformCache();
    let elapsed = 0;
    for (let s = 1; s <= steps; s++) {
      const partial = sample.slice(0, Math.min(sample.length, s * chunk));
      const start = performance.now();
      compileSource(partial, { cache });
      elapsed += performance.now() - start;
    }
    totals.push(elapsed);
  }
  totals.sort((a, b) => a - b);
  console.log('13-step total median ms', totals[Math.floor(totals.length / 2)].toFixed(3));
});
