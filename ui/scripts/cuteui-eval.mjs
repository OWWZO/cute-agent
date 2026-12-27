/**
 * Cute UI 30 题验收执行器。
 *
 * 默认跑 cases.json 内的 fixture，用于验证题目集和确定性验收器本身；
 * 通过 --outputs <json> 可以换成真实模型输出（id -> 代码或 { blocks: [代码] }）。
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const here = dirname(fileURLToPath(import.meta.url));
const uiRoot = resolve(here, '..');
const repoRoot = resolve(uiRoot, '..');
const casesPath = join(repoRoot, 'evals/cuteui/cases.json');
const reportDir = join(repoRoot, '.eval-runs/cuteui');
const reportPath = join(reportDir, 'report.json');

function argValue(name) {
  const index = process.argv.indexOf(name);
  return index >= 0 ? process.argv[index + 1] : null;
}

const outputPath = argValue('--outputs');
const outputs = outputPath ? JSON.parse(readFileSync(resolve(outputPath), 'utf8')) : null;
const cases = JSON.parse(readFileSync(casesPath, 'utf8'));

function codeBlocksFor(item) {
  if (outputs) {
    const output = outputs[item.id];
    let blocks = [];
    if (typeof output === 'string') blocks = [output];
    else if (output && Array.isArray(output.blocks)) blocks = output.blocks;
    else if (output && typeof output.code === 'string') blocks = [output.code];
    return blocks.every(
      (block) => typeof block === 'string' && block.trim().length > 0,
    )
      ? blocks
      : [];
  }
  return item.fixtureBlocks ?? (item.fixture ? [item.fixture] : []);
}

function walk(node, visit) {
  if (!node || typeof node === 'string') return;
  visit(node);
  for (const child of node.children ?? []) walk(child, visit);
}

const VISIBLE_PROP_KEYS = new Set([
  'title',
  'value',
  'label',
  'description',
  'text',
  'query',
  'placeholder',
  'unit',
  'columns',
  'rows',
  'items',
  'markers',
  'labels',
  'values',
  'tags',
]);

function propText(value) {
  if (value === null || value === undefined) return '';
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}

function viewText(node) {
  if (!node) return '';
  if (typeof node === 'string') return node;
  const props = Object.entries(node.props ?? {})
    .filter(([key]) => VISIBLE_PROP_KEYS.has(key))
    .map(([, value]) => propText(value))
    .join(' ');
  return `${props} ${(node.children ?? []).map(viewText).join('')}`;
}

function collectTags(node) {
  const tags = [];
  walk(node, (item) => tags.push(item.tag));
  return tags;
}

function hasProp(node, key) {
  let found = false;
  walk(node, (item) => {
    if (Object.prototype.hasOwnProperty.call(item.props ?? {}, key)) found = true;
  });
  return found;
}

function hasPropValue(node, key, expected) {
  let found = false;
  walk(node, (item) => {
    if (!Object.prototype.hasOwnProperty.call(item.props ?? {}, key)) return;
    if (JSON.stringify(item.props[key]) === JSON.stringify(expected)) found = true;
  });
  return found;
}

function countTag(node, tag) {
  let count = 0;
  walk(node, (item) => {
    if (item.tag === tag) count += 1;
  });
  return count;
}

function findHandler(node, eventName, tag) {
  let found = null;
  walk(node, (item) => {
    if (found) return;
    if (tag && item.tag !== tag) return;
    if (item.handlers?.[eventName]) found = { handlerId: item.handlers[eventName], node: item };
  });
  return found;
}

function assertExpectation(blockViews, blocks, expect, errors) {
  if (!expect) return;
  if (expect.blocks) {
    expect.blocks.forEach((expected, index) => {
      const view = blockViews[index];
      if (!view) {
        errors.push(`block[${index}] 未渲染`);
        return;
      }
      const tags = collectTags(view);
      for (const tag of expected.tags ?? []) {
        if (!tags.includes(tag)) errors.push(`block[${index}] 缺少组件 ${tag}`);
      }
      const text = viewText(view);
      for (const fragment of expected.text ?? []) {
        if (!text.includes(fragment)) errors.push(`block[${index}] 缺少文本 ${fragment}`);
      }
      for (const pattern of expected.textPatterns ?? []) {
        if (!new RegExp(pattern).test(text)) errors.push(`block[${index}] 文本不匹配 /${pattern}/`);
      }
    });
    return;
  }
  const view = blockViews[0];
  if (!view) return;
  const tags = collectTags(view);
  for (const tag of expect.tags ?? []) {
    if (!tags.includes(tag)) errors.push(`缺少组件 ${tag}`);
  }
  for (const group of expect.tagsAny ?? []) {
    if (!group.some((tag) => tags.includes(tag))) {
      errors.push(`缺少组件（任一）${group.join(' / ')}`);
    }
  }
  for (const [tag, min] of Object.entries(expect.minCounts ?? {})) {
    const actual = countTag(view, tag);
    if (actual < min) errors.push(`组件 ${tag} 数量 ${actual} 少于 ${min}`);
  }
  for (const key of expect.props ?? []) {
    if (!hasProp(view, key)) errors.push(`缺少 props.${key}`);
  }
  for (const group of expect.propsAny ?? []) {
    if (!group.some((key) => hasProp(view, key))) {
      errors.push(`缺少 props（任一）${group.join(' / ')}`);
    }
  }
  for (const [key, expected] of Object.entries(expect.propValues ?? {})) {
    if (!hasPropValue(view, key, expected)) {
      errors.push(`缺少 props.${key} = ${JSON.stringify(expected)}`);
    }
  }
  const text = viewText(view);
  for (const fragment of expect.text ?? []) {
    if (!text.includes(fragment)) errors.push(`缺少文本 ${fragment}`);
  }
  for (const pattern of expect.textPatterns ?? []) {
    if (!new RegExp(pattern).test(text)) errors.push(`文本不匹配 /${pattern}/`);
  }
}

function applyStep(step, blockViews, sessions, compiled, errors) {
  const blockIndex = step.block ?? 0;
  const handler = findHandler(blockViews[blockIndex], step.event, step.tag);
  if (!handler) {
    errors.push(`block[${blockIndex}] 找不到事件 ${step.event}${step.tag ? `（${step.tag}）` : ''}`);
    return null;
  }
  const result = sessions[blockIndex].dispatch(
    handler.handlerId,
    step.payload ?? {},
    compiled[blockIndex].sourceHash,
  );
  if (result.diagnostics.length > 0) {
    errors.push(...result.diagnostics.map((diagnostic) => diagnostic.message));
  }
  blockViews[blockIndex] = result.view;
  const targetBlock = step.targetBlock;
  if (targetBlock !== undefined) {
    const targetSession = sessions[targetBlock];
    const targetCompiled = compiled[targetBlock];
    if (!targetSession || !targetCompiled) {
      errors.push(`block[${targetBlock}] 未提供，无法验证跨块联动`);
      return null;
    }
    if (!result.sharedUpdates?.length) {
      return { blockIndex: targetBlock, view: blockViews[targetBlock] };
    }
    const sharedResult = targetSession.applyShared(result.sharedUpdates, targetCompiled.sourceHash);
    if (sharedResult.diagnostics.length > 0) {
      errors.push(...sharedResult.diagnostics.map((diagnostic) => diagnostic.message));
    }
    blockViews[targetBlock] = sharedResult.view;
    return { blockIndex: targetBlock, view: sharedResult.view };
  }
  return { blockIndex, view: result.view };
}

function runInteraction(interaction, blockViews, sessions, compiled, errors) {
  const steps = interaction.steps ?? [interaction];
  let last = null;
  for (const step of steps) {
    last = applyStep(step, blockViews, sessions, compiled, errors);
    if (!last) return false;
  }
  const finalIndex = interaction.targetBlock ?? last.blockIndex;
  const view = blockViews[finalIndex] ?? last.view;
  const text = viewText(view);
  if (interaction.text && !text.includes(interaction.text)) {
    errors.push(`交互后缺少文本 ${interaction.text}`);
    return false;
  }
  if (interaction.textPattern && !new RegExp(interaction.textPattern).test(text)) {
    errors.push(`交互后文本不匹配 /${interaction.textPattern}/`);
    return false;
  }
  return errors.length === 0;
}

async function runCase(item, compileSource, SandboxSession, tags, collectViewDiagnostics) {
  const sources = codeBlocksFor(item);
  const errors = [];
  if (outputs && sources.length === 0) {
    return {
      id: item.id,
      category: item.category,
      compilePass: false,
      renderPass: false,
      acceptancePass: false,
      errors: ['缺少有效的模型输出'],
    };
  }
  const compiled = [];
  for (const source of sources) {
    const outcome = compileSource(source, { final: true });
    compiled.push(outcome);
    if (outcome.status === 'error' || !outcome.code) {
      errors.push(
        ...outcome.diagnostics.map((diagnostic) => `${diagnostic.errorType}: ${diagnostic.message}`),
      );
      if (outcome.diagnostics.length === 0) errors.push('编译失败');
    }
  }
  const compilePass = errors.length === 0;
  if (!compilePass) {
    return {
      id: item.id,
      category: item.category,
      compilePass: false,
      renderPass: false,
      acceptancePass: false,
      errors,
    };
  }

  const sessions = [];
  try {
    const blockViews = [];
    let renderPass = true;
    for (const outcome of compiled) {
      const session = await SandboxSession.create({ tags });
      sessions.push(session);
      const render = session.load(outcome.code, outcome.sourceHash);
      blockViews.push(render.view);
      for (const diagnostic of render.diagnostics) {
        errors.push(`${diagnostic.errorType}: ${diagnostic.message}`);
      }
      if (render.view) {
        for (const diagnostic of collectViewDiagnostics(render.view)) {
          errors.push(`${diagnostic.errorType}: ${diagnostic.message}`);
        }
      }
      if (!render.view) renderPass = false;
    }
    if (!renderPass) {
      return {
        id: item.id,
        category: item.category,
        compilePass,
        renderPass,
        acceptancePass: false,
        errors,
      };
    }

    assertExpectation(blockViews, compiled, item.expect, errors);
    const interactionPass = item.interaction
      ? runInteraction(item.interaction, blockViews, sessions, compiled, errors)
      : true;
    return {
      id: item.id,
      category: item.category,
      compilePass,
      renderPass,
      acceptancePass: errors.length === 0 && interactionPass,
      errors,
    };
  } finally {
    for (const session of sessions) session.dispose();
  }
}

async function main() {
  const server = await createServer({
    root: uiRoot,
    server: { middlewareMode: true },
    appType: 'custom',
    optimizeDeps: { noDiscovery: true },
    logLevel: 'silent',
  });
  try {
    const { compileSource } = await server.ssrLoadModule('/src/lib/cuteui/compile.ts');
    const { SandboxSession } = await server.ssrLoadModule('/src/lib/cuteui/runtime/sandbox.ts');
    const { CUTE_UI_RENDER_TAGS } = await server.ssrLoadModule('/src/lib/cuteui/component-registry.ts');
    const { collectViewDiagnostics } = await server.ssrLoadModule(
      '/src/components/cuteui/ViewTree.tsx',
    );
    const results = [];
    for (const item of cases) {
      results.push(
        await runCase(item, compileSource, SandboxSession, CUTE_UI_RENDER_TAGS, collectViewDiagnostics),
      );
    }
    const summary = {
      total: results.length,
      compilePass: results.filter((item) => item.compilePass).length,
      renderPass: results.filter((item) => item.renderPass).length,
      acceptancePass: results.filter((item) => item.acceptancePass).length,
      source: outputPath ? `model-output:${outputPath}` : 'fixture',
      generatedAt: new Date().toISOString(),
      results,
    };
    mkdirSync(reportDir, { recursive: true });
    writeFileSync(reportPath, `${JSON.stringify(summary, null, 2)}\n`, 'utf8');
    console.log(
      `[cuteui-eval] 编译 ${summary.compilePass}/${summary.total}，渲染 ${summary.renderPass}/${summary.total}，验收 ${summary.acceptancePass}/${summary.total}`,
    );
    console.log(`[cuteui-eval] 报告：${reportPath}`);
    if (summary.acceptancePass !== summary.total) process.exitCode = 1;
  } finally {
    await server.close().catch(() => undefined);
  }
}

main().catch((error) => {
  console.error('[cuteui-eval] 执行失败：', error?.stack ?? error);
  process.exit(1);
});
