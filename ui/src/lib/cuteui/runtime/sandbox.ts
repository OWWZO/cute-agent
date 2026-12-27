import { getQuickJS, type QuickJSContext, type QuickJSRuntime } from 'quickjs-emscripten';
import { BANNED_IDENTIFIERS } from '../banned';
import type {
  JsonValue,
  SandboxAction,
  SandboxDiagnostic,
  SandboxIntervalRequest,
  SandboxQueryRequest,
  SandboxRender,
  SharedUpdate,
  ViewNode,
} from '../protocol';
import { PRELUDE_SOURCE } from './prelude';

export interface SandboxOptions {
  /** QuickJS 堆上限，默认 32MiB */
  memoryLimitBytes?: number;
  /** QuickJS 栈上限，默认 512KiB */
  stackSizeBytes?: number;
  /** 单次求值期限，默认 500ms */
  deadlineMs?: number;
  /** 视图树节点数上限，默认 2000 */
  maxNodes?: number;
  /** 已注册组件名：在沙箱里绑定为同名标签字符串，`<Stack>` 才能编译成 h("Stack", ...) */
  tags?: string[];
}

export interface SandboxLoadOptions {
  /** 流式 partial 允许在缺少尚未流到的数据标识符时，用可丢弃占位先渲染静态骨架 */
  preview?: boolean;
}

interface LoadedCode {
  code: string;
  stubs: string[];
}

const DEFAULT_MEMORY_LIMIT = 32 * 1024 * 1024;
const DEFAULT_STACK_SIZE = 512 * 1024;
const DEFAULT_DEADLINE_MS = 500;
const DEFAULT_MAX_NODES = 2000;

/** 阶段 1 的占位组件名；阶段 2 起由注册表传入 */
export const DEFAULT_TAGS = [
  'Stack',
  'Row',
  'Grid',
  'Card',
  'Text',
  'Heading',
  'Button',
  'Input',
  'Textarea',
  'Select',
  'Slider',
  'Switch',
  'Checkbox',
  'MetricCard',
  'Table',
];

interface RenderedPayload {
  view: ViewNode | null;
  collisions: string[];
  shared?: Record<string, JsonValue>;
  sharedValues?: Record<string, JsonValue>;
  queries?: SandboxQueryRequest[];
  intervals?: SandboxIntervalRequest[];
}

function countNodes(node: ViewNode | string | null): number {
  if (node === null || typeof node === 'string') return 0;
  let count = 1;
  for (const child of node.children) count += countNodes(child);
  return count;
}

function emptyRender(diagnostics: SandboxDiagnostic[]): SandboxRender {
  return { view: null, actions: [], diagnostics, collisions: [] };
}

/**
 * 单块沙箱会话：在一个 QuickJS 上下文里执行编译产物、渲染视图树、派发事件。
 * 纯同步；超时/内存超限/异常都会转成结构化诊断，不抛到宿主。
 */
export class SandboxSession {
  private disposed = false;
  private lastGood: LoadedCode | null = null;
  private tags = new Set<string>();

  private constructor(
    private readonly runtime: QuickJSRuntime,
    private readonly vm: QuickJSContext,
    private readonly options: Required<Omit<SandboxOptions, 'tags'>>,
  ) {}

  static async create(options: SandboxOptions = {}): Promise<SandboxSession> {
    const resolved: Required<Omit<SandboxOptions, 'tags'>> = {
      memoryLimitBytes: options.memoryLimitBytes ?? DEFAULT_MEMORY_LIMIT,
      stackSizeBytes: options.stackSizeBytes ?? DEFAULT_STACK_SIZE,
      deadlineMs: options.deadlineMs ?? DEFAULT_DEADLINE_MS,
      maxNodes: options.maxNodes ?? DEFAULT_MAX_NODES,
    };
    const QuickJS = await getQuickJS();
    const runtime = QuickJS.newRuntime();
    runtime.setMemoryLimit(resolved.memoryLimitBytes);
    runtime.setMaxStackSize(resolved.stackSizeBytes);
    const vm = runtime.newContext();
    const session = new SandboxSession(runtime, vm, resolved);
    session.evaluate(PRELUDE_SOURCE);
    session.declareTags(options.tags ?? DEFAULT_TAGS);
    return session;
  }

  /** 把已注册组件名绑定成沙箱全局标签常量 */
  declareTags(tags: string[]): void {
    this.tags = new Set(tags);
  }

  /**
   * 组件标签在转译产物里形如 h(Math, props)。不能把 Math/Map 写成全局变量，
   * 否则会覆盖 QuickJS 内置对象；这里只把已注册标签改成字符串字面量。
   */
  private prepareCode(code: string): string {
    return code.replace(/\bh\(([A-Za-z_$][A-Za-z0-9_$]*)\b/g, (match, name: string) =>
      this.tags.has(name) ? `h(${JSON.stringify(name)}` : match,
    );
  }

  private wrapCode(code: string, stubs: string[] = []): string {
    const declarations = stubs
      .map((name) => `  var ${name} = __cute.previewValue();`)
      .join('\n');
    return `(function () {\n${declarations ? `${declarations}\n` : ''}${this.prepareCode(code)}\n  if (typeof Block === 'function') globalThis.__cuteBlock = Block;\n})();\n0`;
  }

  private resetCandidate(): void {
    this.evaluate('__cute.resetTransient(); globalThis.__cuteBlock = undefined; 0');
  }

  private restoreState(snapshotJson: string): void {
    this.evaluate(`__cute.restore(${JSON.stringify(snapshotJson)}); __cute.resetTransient(); 0`);
  }

  private missingIdentifier(error: unknown): string | null {
    if (!error || typeof error !== 'object') return null;
    const info = error as { name?: string; message?: string };
    if (info.name !== 'ReferenceError') return null;
    const match = /['"]?([A-Za-z_$][\w$]*)['"]? is not defined/.exec(
      info.message ?? '',
    );
    if (!match) return null;
    const name = match[1];
    if (
      name === 'Block' ||
      name === '__cute' ||
      name === '__cuteBlock' ||
      BANNED_IDENTIFIERS.has(name)
    ) {
      return null;
    }
    return name;
  }

  private restoreLastGood(before: string, good: LoadedCode | null): void {
    try {
      this.restoreState(before);
      this.resetCandidate();
      if (!good) return;
      this.evaluate(this.wrapCode(good.code, good.stubs));
      this.evaluate(`__cute.setPreviewMode(${good.stubs.length > 0}); 0`);
      this.renderInternal();
      this.evaluate('__cute.drainActions(); 0');
    } catch {
      // 回滚本身失败时保留诊断返回；宿主仍持有最后有效视图，不把异常抛到主线程。
    }
  }

  /** 载入编译产物（定义 Block）并渲染出第一棵视图树 */
  load(code: string, sourceHash?: string, options: SandboxLoadOptions = {}): SandboxRender {
    const before = this.snapshot();
    const previousGood = this.lastGood;
    const stubs: string[] = [];
    try {
      for (;;) {
        try {
          if (stubs.length > 0) this.restoreState(before);
          this.resetCandidate();
          this.evaluate(this.wrapCode(code, stubs));
          this.evaluate(`__cute.setPreviewMode(${stubs.length > 0}); 0`);
          const render = this.renderInternal(sourceHash);
          if (!render.view) {
            if (render.diagnostics.length > 0) {
              this.restoreLastGood(before, previousGood);
              return render;
            }
            this.restoreState(before);
            this.resetCandidate();
            this.evaluate(this.wrapCode(code, stubs));
            this.evaluate(`__cute.setPreviewMode(${stubs.length > 0}); 0`);
            this.lastGood = { code, stubs: stubs.slice() };
            return render;
          }
          this.lastGood = { code, stubs: stubs.slice() };
          return render;
        } catch (error) {
          const missing = options.preview ? this.missingIdentifier(error) : null;
          if (missing && !stubs.includes(missing) && stubs.length < 8) {
            stubs.push(missing);
            continue;
          }
          throw error;
        }
      }
    } catch (error) {
      const failed = emptyRender([this.diagnose(error, sourceHash)]);
      this.restoreLastGood(before, previousGood);
      return failed;
    }
  }

  /** 派发一次事件：执行 handler → 重新渲染 → 返回新视图树 */
  dispatch(handlerId: string, event: JsonValue, sourceHash?: string): SandboxRender {
    const before = this.snapshot();
    const good = this.lastGood;
    try {
      this.evaluate(`__cute.setPreviewMode(${good?.stubs.length ? 'true' : 'false'}); 0`);
      this.evaluate(
        `__cute.dispatch(${JSON.stringify(handlerId)}, ${JSON.stringify(event)}); 0`,
      );
      const render = this.renderInternal(sourceHash);
      if (!render.view) this.restoreLastGood(before, good);
      return render;
    } catch (error) {
      this.restoreLastGood(before, good);
      return emptyRender([this.diagnose(error, sourceHash)]);
    }
  }

  snapshot(): string {
    return String(this.evaluate('__cute.snapshot()'));
  }

  restore(snapshotJson: string): void {
    this.evaluate(`__cute.restore(${JSON.stringify(snapshotJson)}); 0`);
    this.lastGood = null;
  }

  /** 接收同消息其他块广播来的 useValue 更新，然后重新渲染 */
  applyShared(updates: SharedUpdate[], sourceHash?: string): SandboxRender {
    const before = this.snapshot();
    const good = this.lastGood;
    try {
      this.evaluate(`__cute.setPreviewMode(${good?.stubs.length ? 'true' : 'false'}); 0`);
      this.evaluate(`__cute.applyShared(${JSON.stringify(updates)}); 0`);
      const render = this.renderInternal(sourceHash);
      if (!render.view) this.restoreLastGood(before, good);
      return render;
    } catch (error) {
      this.restoreLastGood(before, good);
      return emptyRender([this.diagnose(error, sourceHash)]);
    }
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.vm.dispose();
    this.runtime.dispose();
  }

  private renderInternal(sourceHash?: string): SandboxRender {
    const raw = String(this.evaluate('__cute.render()'));
    const parsed = JSON.parse(raw) as RenderedPayload;
    const actionsRaw = String(this.evaluate('__cute.drainActions()'));
    const actions = JSON.parse(actionsRaw) as SandboxAction[];
    const sharedUpdates: SharedUpdate[] = Object.entries(parsed.shared ?? {}).map(
      ([key, value]) => ({ key, value: value as JsonValue }),
    );
    const sharedValues = parsed.sharedValues ?? {};
    const queries = parsed.queries ?? [];
    const intervals = parsed.intervals ?? [];
    const diagnostics: SandboxDiagnostic[] = [];

    for (const key of parsed.collisions) {
      diagnostics.push({
        phase: 'runtime',
        errorType: 'collision',
        message: `useValue key 重复声明: ${key}`,
        sourceHash,
      });
    }
    const nodeCount = countNodes(parsed.view);
    if (nodeCount > this.options.maxNodes) {
      diagnostics.push({
        phase: 'runtime',
        errorType: 'tree-limit',
        message: `视图树节点数超限: ${nodeCount} > ${this.options.maxNodes}`,
        sourceHash,
      });
      return {
        view: null,
        actions,
        diagnostics,
        collisions: parsed.collisions,
        sharedUpdates,
        sharedValues,
        queries,
        intervals,
      };
    }
    return {
      view: parsed.view,
      actions,
      diagnostics,
      collisions: parsed.collisions,
      sharedUpdates,
      sharedValues,
      queries,
      intervals,
    };
  }

  private evaluate(code: string): unknown {
    const deadline = Date.now() + this.options.deadlineMs;
    this.runtime.setInterruptHandler(() => Date.now() > deadline);
    const result = this.vm.evalCode(code, 'cute-ui.js');
    if (result.error) {
      const dumped = this.vm.dump(result.error);
      result.error.dispose();
      throw dumped;
    }
    const value = this.vm.dump(result.value);
    result.value.dispose();
    return value;
  }

  private diagnose(error: unknown, sourceHash?: string): SandboxDiagnostic {
    const info =
      error && typeof error === 'object'
        ? (error as { name?: string; message?: string })
        : { name: 'Error', message: String(error) };
    const name = info.name ?? 'Error';
    const message = info.message ?? String(error);

    if (/interrupted/i.test(message) || /out of memory/i.test(message)) {
      return {
        phase: 'runtime',
        errorType: 'budget',
        message: /out of memory/i.test(message) ? '沙箱内存超限，已终止' : '执行超时，已终止',
        sourceHash,
      };
    }
    if (name === 'ReferenceError') {
      const match = /['"]?([\w$]+)['"]? is not defined/.exec(message);
      if (match && BANNED_IDENTIFIERS.has(match[1])) {
        return {
          phase: 'runtime',
          errorType: 'banned-api',
          message: `禁用 API: ${match[1]}`,
          sourceHash,
        };
      }
    }
    return {
      phase: 'runtime',
      errorType: 'runtime',
      message: `${name}: ${message}`,
      sourceHash,
    };
  }
}
