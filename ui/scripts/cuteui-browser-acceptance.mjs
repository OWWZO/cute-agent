/**
 * 浏览器级 Cute UI 验收：真实 Chrome 渲染全部注册组件，并用 DevTools 输入法协议验证中文组字。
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
const screenshotDir = join(reportDir, 'component-screens');
const reportPath = join(reportDir, 'browser-acceptance.json');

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
    await sleep(100);
  }
  const title = await cdp.evaluate('document.title');
  const result = await cdp.evaluate("document.getElementById('result')?.textContent || ''");
  throw new Error(`等待页面标题 ${expected} 超时（当前 ${title}：${result}）`);
}

async function navigate(cdp, url, title = 'done') {
  await cdp.send('Page.navigate', { url });
  await waitForTitle(cdp, title);
}

async function readResult(cdp) {
  const text = await cdp.evaluate("document.getElementById('result')?.textContent || ''");
  const parsed = JSON.parse(text);
  if (parsed.error) throw new Error(parsed.error);
  return parsed;
}

async function captureFullPage(cdp, path) {
  const metrics = await cdp.send('Page.getLayoutMetrics');
  const width = Math.max(1, Math.ceil(metrics.cssContentSize.width));
  const height = Math.max(1, Math.min(10000, Math.ceil(metrics.cssContentSize.height)));
  const shot = await cdp.send('Page.captureScreenshot', {
    format: 'png',
    captureBeyondViewport: true,
    clip: { x: 0, y: 0, width, height, scale: 1 },
  });
  writeFileSync(path, Buffer.from(shot.data, 'base64'));
}

async function runIme(cdp, baseUrl) {
  await navigate(cdp, `${baseUrl}/accept-cuteui.html?suite=ime`, 'ready');
  await cdp.evaluate("document.querySelector('input')?.focus()");
  await cdp.send('Input.imeSetComposition', { text: 'ni', selectionStart: 2, selectionEnd: 2 });
  await sleep(80);
  await cdp.evaluate("document.querySelector('#force-rerender')?.click()");
  await sleep(80);
  const composing = await readResult(cdp);
  await cdp.send('Input.insertText', { text: '你' });
  await sleep(150);
  await cdp.evaluate("document.querySelector('#force-rerender')?.click()");
  await sleep(80);
  const committed = await readResult(cdp);

  const passed =
    composing.inputValue === 'ni' &&
    composing.committed === '' &&
    composing.focused === true &&
    composing.revision >= 1 &&
    composing.events.includes('compositionstart') &&
    composing.events.includes('compositionupdate') &&
    !composing.events.includes('compositionend') &&
    committed.inputValue === '你' &&
    committed.committed === '你' &&
    committed.focused === true &&
    committed.events.includes('compositionend');
  return { passed, composing, committed };
}

async function runInteractions(cdp, baseUrl) {
  await navigate(cdp, `${baseUrl}/accept-cuteui.html?suite=interactions`, 'ready');
  await cdp.evaluate(`
    document.querySelector('[data-interaction="button"] button').click();
    document.querySelector('[data-interaction="switch"] input').click();
    document.querySelector('[data-interaction="checkbox"] input').click();
    (() => {
      const select = document.querySelector('[data-interaction="select"] select');
      Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set.call(select, 'B');
      select.dispatchEvent(new Event('change', { bubbles: true }));
    })();
    (() => {
      const slider = document.querySelector('[data-interaction="slider"] input');
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(slider, '65');
      slider.dispatchEvent(new Event('input', { bubbles: true }));
      slider.dispatchEvent(new Event('change', { bubbles: true }));
    })();
  `);
  await cdp.evaluate("document.querySelector('[data-interaction=\"text\"] input').focus()");
  await cdp.send('Input.insertText', { text: '单行' });
  await cdp.evaluate("document.querySelector('[data-interaction=\"textarea\"] textarea').focus()");
  await cdp.send('Input.insertText', { text: '多行' });
  await sleep(150);
  const state = await readResult(cdp);
  const passed =
    state.button === 1 &&
    state.text === '单行' &&
    state.textarea === '多行' &&
    state.select === 'B' &&
    state.slider === 65 &&
    state.switch === true &&
    state.checkbox === true;
  return { passed, state };
}

async function runInteractionMatrix(cdp, baseUrl) {
  await navigate(cdp, `${baseUrl}/accept-cuteui.html?suite=interaction-matrix`);
  const result = await readResult(cdp);
  return { ...result, ok: result.passed === result.total };
}

async function runComponents(cdp, baseUrl, theme, screenshots) {
  const all = [];
  let offset = 0;
  let total = 0;
  let batch = 1;
  let pageOverflowX = false;
  do {
    const url = `${baseUrl}/accept-cuteui.html?suite=components&offset=${offset}&limit=16&theme=${theme}&exclude=Modal`;
    await navigate(cdp, url);
    const result = await readResult(cdp);
    total = result.registryTotal ?? result.total;
    pageOverflowX = pageOverflowX || result.pageOverflowX === true;
    if (result.results.length === 0) break;
    all.push(...result.results);
    if (result.errors.length > 0) {
      throw new Error(`组件渲染错误：${result.errors.join('; ')}`);
    }
    if (screenshots) {
      await captureFullPage(cdp, join(screenshotDir, `contact-${String(batch).padStart(2, '0')}-${theme}.png`));
    }
    offset += result.results.length;
    batch += 1;
  } while (offset < total);
  const modalUrl = `${baseUrl}/accept-cuteui.html?suite=components&offset=0&limit=1&theme=${theme}&solo=Modal`;
  await navigate(cdp, modalUrl);
  const modal = await readResult(cdp);
  all.push(...modal.results);
  if (screenshots) {
    await captureFullPage(
      cdp,
      join(screenshotDir, `contact-${String(batch).padStart(2, '0')}-modal-${theme}.png`),
    );
  }

  return {
    theme,
    total,
    rendered: all.length,
    errors: [],
    pageOverflowX,
    empty: all.filter((item) => item.empty).map((item) => item.name),
    failures: all
      .filter((item) => item.width === 0 || item.height === 0 || item.empty)
      .map((item) => ({ name: item.name, width: item.width, height: item.height, empty: item.empty })),
    components: all,
  };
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
  const baseUrl = `http://127.0.0.1:${address.port}`;
  mkdirSync(screenshotDir, { recursive: true });

  const profileDir = mkdtempSync(join(tmpdir(), 'cuteui-accept-'));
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
    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width: 1440,
      height: 1000,
      deviceScaleFactor: 1,
      mobile: false,
    });

    const ime = await runIme(cdp, baseUrl);
    const interactions = await runInteractions(cdp, baseUrl);
    const interactionMatrix = await runInteractionMatrix(cdp, baseUrl);
    const light = await runComponents(cdp, baseUrl, 'light', true);
    const dark = await runComponents(cdp, baseUrl, 'dark', true);
    const report = {
      generatedAt: new Date().toISOString(),
      browser: browserPath(),
      ime,
      interactions,
      interactionMatrix,
      components: { light, dark },
    };
    writeFileSync(reportPath, `${JSON.stringify(report, null, 2)}\n`, 'utf8');
    console.log(`[cuteui-accept] IME：${ime.passed ? '通过' : '失败'}`);
    console.log(`[cuteui-accept] 交互：${interactions.passed ? '通过' : '失败'}`);
    console.log(
      `[cuteui-accept] 扩展交互矩阵：${interactionMatrix.ok ? '通过' : '失败'} ${interactionMatrix.passed}/${interactionMatrix.total}`,
    );
    console.log(
      `[cuteui-accept] 组件：light ${light.rendered}/${light.total}，dark ${dark.rendered}/${dark.total}`,
    );
    console.log(`[cuteui-accept] 报告：${reportPath}`);
    console.log(`[cuteui-accept] 截图：${screenshotDir}`);
    if (
      !ime.passed ||
      !interactions.passed ||
      !interactionMatrix.ok ||
      light.failures.length > 0 ||
      dark.failures.length > 0 ||
      light.pageOverflowX ||
      dark.pageOverflowX
    ) {
      process.exitCode = 1;
    }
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
  console.error('[cuteui-accept] 执行失败：', error?.stack ?? error);
  process.exit(1);
});
