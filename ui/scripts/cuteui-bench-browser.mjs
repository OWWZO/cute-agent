/**
 * 真实浏览器 Worker 基准：启动 Vite + 本机 Chrome/Edge 无头模式，
 * 跑 bench-cuteui.html，结果写入 .eval-runs/cuteui/browser-bench.json。
 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const here = dirname(fileURLToPath(import.meta.url));
const uiRoot = resolve(here, '..');
const repoRoot = resolve(uiRoot, '..');
const reportDir = join(repoRoot, '.eval-runs/cuteui');
const reportPath = join(reportDir, 'browser-bench.json');

function browserPath() {
  const candidates = [
    process.env.CHROME_PATH,
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
    'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
  ].filter(Boolean);
  const found = candidates.find((candidate) => existsSync(candidate));
  if (!found) throw new Error('找不到 Chrome/Edge；请设置 CHROME_PATH');
  return found;
}

function sleep(ms) {
  return new Promise((resolveSleep) => setTimeout(resolveSleep, ms));
}

async function waitForDevToolsPort(profileDir) {
  const file = join(profileDir, 'DevToolsActivePort');
  for (let i = 0; i < 100; i++) {
    if (existsSync(file)) {
      const [port] = readFileSync(file, 'utf8').trim().split('\n');
      if (port) return Number(port);
    }
    await sleep(100);
  }
  throw new Error('Chrome DevTools 端口未就绪');
}

async function evaluate(ws, expression) {
  return new Promise((resolveValue, reject) => {
    const id = Math.floor(Math.random() * 1000000);
    const handler = (event) => {
      const message = JSON.parse(String(event.data));
      if (message.id !== id) return;
      ws.removeEventListener('message', handler);
      if (message.error) reject(new Error(message.error.message));
      else resolveValue(message.result?.result?.value);
    };
    ws.addEventListener('message', handler);
    ws.send(
      JSON.stringify({
        id,
        method: 'Runtime.evaluate',
        params: { expression, returnByValue: true, awaitPromise: true },
      }),
    );
  });
}

async function main() {
  const server = await createServer({
    root: uiRoot,
    server: { host: '127.0.0.1', port: 0, strictPort: false },
    optimizeDeps: { exclude: ['quickjs-emscripten'] },
    logLevel: 'silent',
  });
  await server.listen();
  const address = server.httpServer?.address();
  if (!address || typeof address === 'string') throw new Error('Vite 端口不可用');
  const url = `http://127.0.0.1:${address.port}/bench-cuteui.html`;
  console.log(`[cuteui-bench] Vite：${url}`);
  const profileDir = mkdtempSync(join(tmpdir(), 'cuteui-bench-'));
  const browser = spawn(
    browserPath(),
    [
      '--headless=new',
      '--disable-features=AutofillAiWalletPrivatePasses,AutofillAmbientAutofill',
      '--disable-gpu',
      '--no-sandbox',
      '--remote-debugging-port=0',
      '--remote-allow-origins=*',
      `--user-data-dir=${profileDir}`,
      'about:blank',
    ],
    { stdio: 'ignore' },
  );
  try {
    const port = await waitForDevToolsPort(profileDir);
    const target = await fetch(
      `http://127.0.0.1:${port}/json/new?${encodeURIComponent(url)}`,
      { method: 'PUT' },
    ).then((response) => response.json());
    console.log('[cuteui-bench] 浏览器页面已创建');
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolveOpen, reject) => {
      ws.addEventListener('open', resolveOpen, { once: true });
      ws.addEventListener('error', reject, { once: true });
    });
    await evaluate(ws, '1 + 1');
    console.log('[cuteui-bench] DevTools 已连接，等待页面结果');
    let result = null;
    for (let i = 0; i < 600; i++) {
      const text = await evaluate(ws, "document.getElementById('result')?.textContent || ''");
      if (typeof text === 'string' && text.startsWith('{')) {
        result = JSON.parse(text);
        break;
      }
      await sleep(100);
    }
    if (!result) throw new Error('浏览器基准超时');
    if (result.error) throw new Error(result.error);
    mkdirSync(reportDir, { recursive: true });
    writeFileSync(reportPath, `${JSON.stringify({ ...result, url }, null, 2)}\n`, 'utf8');
    console.log(`[cuteui-bench] ${JSON.stringify(result)}`);
    console.log(`[cuteui-bench] 报告：${reportPath}`);
    ws.close();
  } finally {
    browser.kill();
    await server.close().catch(() => undefined);
    await sleep(300);
    try {
      rmSync(profileDir, { recursive: true, force: true });
    } catch {
      // Windows 上 Chrome 子进程退出可能晚于父进程，临时目录留给系统清理。
    }
  }
}

main().catch((error) => {
  console.error('[cuteui-bench] 执行失败：', error?.stack ?? error);
  process.exit(1);
});
