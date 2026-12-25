/**
 * Cute UI 模型输出真实浏览器验收页。
 *
 * 默认启动 Vite 页面并打开可见 Chrome，供人工操作模型生成的界面；
 * --auto 用无头 Chrome 做 30 题渲染冒烟，输出报告与逐题截图。
 */
import { spawn } from 'node:child_process';
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const here = dirname(fileURLToPath(import.meta.url));
const uiRoot = resolve(here, '..');
const repoRoot = resolve(uiRoot, '..');
const reportDir = join(repoRoot, '.eval-runs/cuteui');
const reportPath = join(reportDir, 'model-gallery-report.json');
const screenshotDir = join(reportDir, 'model-screens');

function argValue(name, fallback = null) {
  const index = process.argv.indexOf(name);
  return index >= 0 ? process.argv[index + 1] : fallback;
}

const auto = process.argv.includes('--auto');
const noOpen = process.argv.includes('--no-open');
const outputsPath = resolve(
  argValue('--outputs', join(reportDir, 'model-outputs-group-hy.json')),
);
const casesPath = join(repoRoot, 'evals/cuteui/cases.json');
const portArg = argValue('--port');
const modelName = argValue('--model', 'group/hy');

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

function buildGalleryData() {
  const cases = JSON.parse(readFileSync(casesPath, 'utf8'));
  const outputs = JSON.parse(readFileSync(outputsPath, 'utf8'));
  return {
    model: modelName,
    generatedAt: new Date().toISOString(),
    cases: cases.flatMap((item) => {
      const output = outputs[item.id];
      let blocks = [];
      if (typeof output === 'string') blocks = [output];
      else if (output && Array.isArray(output.blocks)) blocks = output.blocks;
      else if (output && typeof output.code === 'string') blocks = [output.code];
      blocks = blocks.filter(
        (block) => typeof block === 'string' && block.trim().length > 0,
      );
      if (blocks.length === 0) return [];
      const content = blocks
        .map((block) => `\`\`\`cute-ui\n${block.replace(/\r\n/g, '\n').trimEnd()}\n\`\`\``)
        .join('\n\n');
      return [{
        id: item.id,
        category: item.category,
        prompt: item.prompt,
        acceptance: item.acceptance ?? [],
        blocks,
        content,
      }];
    }),
  };
}

const sleep = (ms) => new Promise((resolveSleep) => setTimeout(resolveSleep, ms));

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

class Cdp {
  constructor(ws) {
    this.ws = ws;
    this.nextId = 1;
    this.pending = new Map();
    ws.addEventListener('message', (event) => {
      const message = JSON.parse(String(event.data));
      if (!message.id) return;
      const pending = this.pending.get(message.id);
      if (!pending) return;
      this.pending.delete(message.id);
      if (message.error) pending.reject(new Error(message.error.message));
      else pending.resolve(message.result);
    });
  }

  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolveCommand, reject) => {
      this.pending.set(id, { resolve: resolveCommand, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  async evaluate(expression) {
    const result = await this.send('Runtime.evaluate', {
      expression,
      returnByValue: true,
      awaitPromise: true,
    });
    return result.result?.value;
  }
}

async function waitForTitle(cdp, expected, timeout = 120000) {
  const started = Date.now();
  while (Date.now() - started < timeout) {
    const title = await cdp.evaluate('document.title');
    if (title === expected) return;
    if (title === 'error') {
      const result = await cdp.evaluate("document.getElementById('result')?.textContent || ''");
      throw new Error(`页面报错：${result.slice(0, 500)}`);
    }
    await sleep(150);
  }
  const title = await cdp.evaluate('document.title');
  const result = await cdp.evaluate("document.getElementById('result')?.textContent || ''");
  throw new Error(`等待页面标题 ${expected} 超时（当前 ${title}：${result.slice(0, 500)}）`);
}

async function captureElement(cdp, caseId, path) {
  const rect = await cdp.evaluate(`(() => {
    const el = document.querySelector('[data-gallery-case="${caseId}"]');
    if (!el) return null;
    const r = el.getBoundingClientRect();
    return { x: r.x, y: r.y + window.scrollY, width: r.width, height: r.height };
  })()`);
  if (!rect) return;
  const shot = await cdp.send('Page.captureScreenshot', {
    format: 'png',
    captureBeyondViewport: true,
    clip: {
      x: Math.max(0, rect.x),
      y: Math.max(0, rect.y),
      width: Math.max(1, rect.width),
      height: Math.max(1, Math.min(2000, rect.height)),
      scale: 1,
    },
  });
  writeFileSync(path, Buffer.from(shot.data, 'base64'));
}

async function runAuto(server, baseUrl) {
  mkdirSync(screenshotDir, { recursive: true });
  const profileDir = mkdtempSync(join(tmpdir(), 'cuteui-model-gallery-'));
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
    const target = await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, {
      method: 'PUT',
    }).then((response) => response.json());
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolveOpen, reject) => {
      ws.addEventListener('open', resolveOpen, { once: true });
      ws.addEventListener('error', reject, { once: true });
    });
    const cdp = new Cdp(ws);
    ws.addEventListener('message', (event) => {
      const message = JSON.parse(String(event.data));
      if (message.method === 'Runtime.exceptionThrown') {
        const details = message.params.exceptionDetails;
        console.error(
          '[cuteui-gallery][page]',
          details.exception?.description ?? details.text ?? 'unknown exception',
        );
      }
      if (message.method === 'Runtime.consoleAPICalled' && message.params.type === 'error') {
        console.error(
          '[cuteui-gallery][page]',
          message.params.args.map((arg) => arg.value ?? arg.description ?? '').join(' '),
        );
      }
    });
    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1000,
      deviceScaleFactor: 1,
      mobile: false,
    });

    await cdp.send('Page.navigate', {
      url: `${baseUrl}/accept-cuteui-model.html?auto=1`,
    });
    let summary = null;
    const deadline = Date.now() + 150000;
    while (Date.now() < deadline) {
      await waitForTitle(cdp, 'done');
      const text = await cdp.evaluate("document.getElementById('result')?.textContent || ''");
      if (text && text !== 'running') {
        summary = JSON.parse(text);
        if (summary.error) throw new Error(summary.error);
        break;
      }
      await sleep(500);
    }
    if (!summary) throw new Error('等待真实浏览器渲染结果超时');
    for (const item of summary.results) {
      await captureElement(cdp, item.id, join(screenshotDir, `${item.id}.png`));
    }
    const report = {
      generatedAt: new Date().toISOString(),
      browser: browserPath(),
      outputs: outputsPath,
      summary,
    };
    mkdirSync(reportDir, { recursive: true });
    writeFileSync(reportPath, `${JSON.stringify(report, null, 2)}\n`, 'utf8');
    console.log(
      `[cuteui-gallery] 真实浏览器渲染 ${summary.passed}/${summary.total} 题通过，横向溢出：${summary.pageOverflowX ? '有' : '无'}`,
    );
    if (summary.failures.length > 0) {
      for (const failure of summary.failures) {
        console.log(
          `[cuteui-gallery] 失败 ${failure.id}：块 ${failure.renderedBlocks}/${failure.expectedBlocks}${failure.errors.length ? `，诊断：${failure.errors.join(' | ')}` : ''}${failure.invalid.length ? `，props 校验失败：${failure.invalid.join(' / ')}` : ''}`,
        );
      }
    }
    console.log(`[cuteui-gallery] 报告：${reportPath}`);
    console.log(`[cuteui-gallery] 截图：${screenshotDir}`);
    if (summary.failures.length > 0 || summary.pageOverflowX) process.exitCode = 1;
    ws.close();
  } finally {
    browser.kill();
    await sleep(300);
    try {
      rmSync(profileDir, { recursive: true, force: true });
    } catch {
      // Windows 上 Chrome 子进程退出可能晚于父进程，临时目录留给系统清理。
    }
  }
}

async function main() {
  if (!existsSync(outputsPath)) {
    throw new Error(`模型输出不存在：${outputsPath}（先跑 pnpm cuteui:eval --outputs ...）`);
  }
  const galleryData = buildGalleryData();
  const server = await createServer({
    root: uiRoot,
    server: {
      host: '127.0.0.1',
      port: portArg ? Number(portArg) : 0,
      strictPort: Boolean(portArg),
    },
    optimizeDeps: { exclude: ['quickjs-emscripten'] },
    plugins: [
      {
        name: 'cuteui-model-gallery-data',
        configureServer(vite) {
          vite.middlewares.use('/cuteui-model-gallery-data.json', (_req, res) => {
            res.setHeader('content-type', 'application/json; charset=utf-8');
            res.end(JSON.stringify(galleryData));
          });
        },
      },
    ],
    logLevel: 'silent',
  });
  await server.listen();
  const address = server.httpServer?.address();
  if (!address || typeof address === 'string') throw new Error('Vite 端口不可用');
  const baseUrl = `http://127.0.0.1:${address.port}`;

  try {
    if (auto) {
      await runAuto(server, baseUrl);
      return;
    }
    const url = `${baseUrl}/accept-cuteui-model.html`;
    console.log(`[cuteui-gallery] 人工验收页：${url}`);
    if (!noOpen) {
      const browser = spawn(browserPath(), ['--new-window', url], {
        detached: true,
        stdio: 'ignore',
      });
      browser.unref();
    }
    await new Promise(() => {});
  } finally {
    if (auto) await server.close().catch(() => undefined);
  }
}

main().catch((error) => {
  console.error('[cuteui-gallery] 执行失败：', error?.stack ?? error);
  process.exit(1);
});
