/* eslint-disable react-refresh/only-export-components */
import { useEffect, useMemo, useState } from 'react';
import { createRoot } from 'react-dom/client';
import '@/lib/openui/disableDevtools';
import '@/global.css';
import './cuteui.css';
import { CuteUiMarkdown } from '@/components/cuteui/CuteUiMarkdown';
import { loadOpenUiStyles } from '@/lib/openui/loadOpenUiStyles';
import { loadCuteUiStyles } from '@/lib/cuteui/loadCuteUiStyles';
import { applyTheme } from '@/lib/theme';

interface GalleryCase {
  id: string;
  category: string;
  prompt: string;
  acceptance: string[];
  blocks: string[];
  content: string;
}

interface GalleryData {
  model: string;
  generatedAt: string;
  cases: GalleryCase[];
}

const AUTO_TIMEOUT_MS = 90000;

function finishAutoCheck(cards: HTMLElement[]): void {
  const results = cards.map((card) => {
    const expectedBlocks = Number(card.dataset.galleryBlocks ?? 1);
    const renderedBlocks = card.querySelectorAll('.cute-ui-block').length;
    const errors = Array.from(card.querySelectorAll('[data-cute-error]')).map((element) =>
      (element.textContent ?? '').trim().slice(0, 240),
    );
    const invalid = Array.from(
      card.querySelectorAll<HTMLElement>('[data-cute-invalid], [data-cute-tag]'),
    ).map(
      (element) =>
        element.dataset.cuteInvalid ?? element.dataset.cuteTag ?? 'invalid',
    );
    const rect = card.getBoundingClientRect();
    return {
      id: card.dataset.galleryCase ?? '',
      expectedBlocks,
      renderedBlocks,
      errors,
      invalid,
      height: Math.round(rect.height),
      textLength: (card.innerText ?? '').trim().length,
      passed: renderedBlocks >= expectedBlocks && errors.length === 0 && invalid.length === 0,
    };
  });
  const summary = {
    total: results.length,
    passed: results.filter((item) => item.passed).length,
    failures: results.filter((item) => !item.passed),
    pageOverflowX: document.documentElement.scrollWidth > window.innerWidth + 1,
    results,
  };
  const output = document.getElementById('result');
  if (output) output.textContent = JSON.stringify(summary);
  document.title = 'done';
}

function ModelGalleryApp() {
  const params = useMemo(() => new URLSearchParams(window.location.search), []);
  const auto = params.has('auto');
  const [data, setData] = useState<GalleryData | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [theme, setTheme] = useState<'light' | 'dark'>(
    params.get('theme') === 'dark' ? 'dark' : 'light',
  );
  const [category, setCategory] = useState('全部');

  useEffect(() => {
    applyTheme(theme, true);
  }, [theme]);

  useEffect(() => {
    fetch('/cuteui-model-gallery-data.json')
      .then((response) => {
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        return response.json() as Promise<GalleryData>;
      })
      .then(setData)
      .catch((cause: unknown) => {
        setError(cause instanceof Error ? cause.message : String(cause));
      });
  }, []);

  useEffect(() => {
    if (!auto || !data) return;
    const startedAt = Date.now();
    const timer = window.setInterval(() => {
      const cards = Array.from(
        document.querySelectorAll<HTMLElement>('[data-gallery-case]'),
      );
      if (cards.length === 0) return;
      const allSettled = cards.every((card) => {
        const expectedBlocks = Number(card.dataset.galleryBlocks ?? 1);
        const renderedBlocks = card.querySelectorAll('.cute-ui-block').length;
        const errors = card.querySelectorAll('[data-cute-error]').length;
        return renderedBlocks >= expectedBlocks || errors > 0;
      });
      if (!allSettled && Date.now() - startedAt < AUTO_TIMEOUT_MS) return;
      window.clearInterval(timer);
      window.setTimeout(() => finishAutoCheck(cards), 500);
    }, 250);
    return () => window.clearInterval(timer);
  }, [auto, data]);

  if (error) {
    return (
      <main className="mx-auto max-w-[var(--container-reading)] p-8 text-sm text-foreground">
        加载模型输出失败：{error}
      </main>
    );
  }
  if (!data) {
    return (
      <main className="mx-auto max-w-[var(--container-reading)] p-8 text-sm text-muted-foreground">
        正在加载模型输出…
      </main>
    );
  }

  const categories = ['全部', ...Array.from(new Set(data.cases.map((item) => item.category)))];
  const visible =
    category === '全部' ? data.cases : data.cases.filter((item) => item.category === category);

  return (
    <main className="mx-auto max-w-[var(--container-composer)] px-5 pb-24 text-foreground">
      <header className="sticky top-0 z-20 -mx-5 mb-2 flex flex-wrap items-center gap-3 border-b border-border bg-background px-5 py-3">
        <div className="min-w-0">
          <h1 className="m-0 text-base font-semibold">Cute UI 真实浏览器人工验收</h1>
          <p className="m-0 mt-0.5 text-xs text-muted-foreground">
            模型 {data.model} · {data.cases.length} 题 · 走真实编译 Worker + QuickJS 沙箱 + 宿主组件
          </p>
        </div>
        <div className="ml-auto flex items-center gap-2">
          <select
            aria-label="按分类筛选"
            className="rounded-lg border border-border bg-card px-2 py-1.5 text-xs text-foreground"
            value={category}
            onChange={(event) => setCategory(event.target.value)}
          >
            {categories.map((item) => (
              <option key={item} value={item}>
                {item}
              </option>
            ))}
          </select>
          <button
            type="button"
            className="rounded-lg border border-border bg-card px-3 py-1.5 text-xs text-foreground"
            onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')}
          >
            {theme === 'dark' ? '切到亮色' : '切到暗色'}
          </button>
        </div>
      </header>

      <p className="m-0 mt-3 text-xs leading-relaxed text-muted-foreground">
        每个卡片上方是题目与验收点，下方是模型生成的界面。请直接操作：输入、滑杆、开关、按钮、跨块联动；界面内有诊断会显示警告条。
      </p>

      {visible.map((item, index) => (
        <section
          key={item.id}
          data-gallery-case={item.id}
          data-gallery-blocks={item.blocks.length}
          className="mt-6 overflow-hidden rounded-xl border border-border bg-card"
        >
          <div className="grid gap-1.5 border-b border-border px-4 py-3">
            <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1 text-xs text-muted-foreground">
              <strong className="text-sm text-foreground">
                #{index + 1} {item.id}
              </strong>
              <span>{item.category}</span>
              {item.blocks.length > 1 ? <span>· {item.blocks.length} 个界面块</span> : null}
            </div>
            <p className="m-0 text-sm leading-relaxed">{item.prompt}</p>
            <ul className="m-0 list-disc pl-5 text-xs leading-relaxed text-muted-foreground">
              {item.acceptance.map((line) => (
                <li key={line}>{line}</li>
              ))}
            </ul>
          </div>
          <div className="px-4 py-4">
            <CuteUiMarkdown
              content={item.content}
              sessionId="cuteui-model-gallery"
              messageId={item.id}
            />
          </div>
          <details className="border-t border-dashed border-border px-4 py-2 text-xs text-muted-foreground">
            <summary className="cursor-pointer select-none">查看模型源码</summary>
            <pre className="mt-2 max-h-64 overflow-auto rounded-lg bg-muted p-3 text-ui-sm leading-relaxed">
              {item.blocks.join('\n\n')}
            </pre>
          </details>
        </section>
      ))}
    </main>
  );
}

async function main(): Promise<void> {
  const root = document.getElementById('root');
  if (!root) throw new Error('root element missing');
  const result = document.getElementById('result');
  if (result) result.style.display = 'none';
  await Promise.all([loadOpenUiStyles(), loadCuteUiStyles()]);
  createRoot(root).render(<ModelGalleryApp />);
}

void main().catch((cause: unknown) => {
  const output = document.getElementById('result');
  if (output) output.textContent = JSON.stringify({ error: String(cause) });
  document.title = 'error';
});
