/**
 * 从 JS 链路组件注册表生成三份静态目录产物，并同步到后端 resources：
 *
 *   ui/src/generated/cuteui/prompt-resident.txt    常驻提示词（核心 15 个组件）
 *   ui/src/generated/cuteui/components-index.txt   扩展组件索引（无描述，一行一个）
 *   ui/src/generated/cuteui/components-extended.txt 扩展组件完整契约
 *
 * 运行期不依赖 Node：产物提交进仓库，Java 读 classpath。
 * 改了组件注册表 / 提示词模板后重跑 `pnpm cuteui:build`。
 */
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const here = dirname(fileURLToPath(import.meta.url));
const uiRoot = resolve(here, '..');
const repoRoot = resolve(uiRoot, '..');
const sourceDir = join(uiRoot, 'src/lib/cuteui');
const outDir = join(uiRoot, 'src/generated/cuteui');
const resourceDir = join(repoRoot, 'Cute-agent-domain/src/main/resources/cuteui');

const ARTIFACTS = [
  ['prompt-resident.txt', 'resident'],
  ['components-index.txt', 'index'],
  ['components-extended.txt', 'extended'],
];

function sourceFiles(dir = sourceDir) {
  const out = [];
  for (const entry of readdirSync(dir).sort()) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      out.push(...sourceFiles(full));
      continue;
    }
    if (!/\.(ts|tsx)$/.test(entry) || /\.test\.tsx?$/.test(entry)) continue;
    out.push(full);
  }
  return out;
}

const hash = createHash('sha256')
  .update(sourceFiles().map((file) => readFileSync(file)).join('\0'))
  .digest('hex')
  .slice(0, 12);

const HEADER = `# generated from cuteui@${hash} — regenerate with pnpm cuteui:build`;

function recordedHash(text) {
  return /cuteui@([0-9a-f]{12})/.exec(text.split('\n', 1)[0] ?? '')?.[1];
}

async function buildArtifacts() {
  const server = await createServer({
    root: uiRoot,
    server: { middlewareMode: true },
    appType: 'custom',
    optimizeDeps: { noDiscovery: true },
    logLevel: 'silent',
  });
  try {
    const mod = await server.ssrLoadModule('/src/lib/cuteui/catalog.ts');
    return mod.buildCatalogArtifacts();
  } finally {
    await server.close().catch(() => undefined);
  }
}

function check() {
  let failed = false;
  for (const [name] of ARTIFACTS) {
    for (const dir of [outDir, resourceDir]) {
      const file = join(dir, name);
      let text;
      try {
        text = readFileSync(file, 'utf8');
      } catch {
        console.error(`[cuteui] 缺少产物 ${file}，先跑 pnpm cuteui:build`);
        failed = true;
        continue;
      }
      const recorded = recordedHash(text);
      if (recorded !== hash) {
        console.error(
          `[cuteui] 产物已过期：${file} 是 @${recorded ?? 'unknown'}，注册表现在是 @${hash}`,
        );
        failed = true;
      }
    }
  }
  if (failed) process.exit(1);
  console.log(`[cuteui] 产物与注册表@${hash} 一致`);
}

async function main() {
  if (process.argv.includes('--check')) {
    check();
    return;
  }
  const artifacts = await buildArtifacts();
  mkdirSync(outDir, { recursive: true });
  mkdirSync(resourceDir, { recursive: true });
  console.log(`[cuteui] 产物（cuteui@${hash}）：`);
  for (const [name, key] of ARTIFACTS) {
    const content = `${HEADER}\n${artifacts[key]}`;
    writeFileSync(join(outDir, name), content, 'utf8');
    writeFileSync(join(resourceDir, name), content, 'utf8');
    const bytes = Buffer.byteLength(content, 'utf8');
    console.log(`  ${name.padEnd(24)} ${String(bytes).padStart(7)} B  ~${Math.round(bytes / 4)} tokens`);
  }
}

main().catch((error) => {
  console.error('[cuteui] 生成失败：', error?.stack ?? error);
  process.exit(1);
});
