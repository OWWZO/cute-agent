import {
  createParser,
  createStreamingParser,
  type LibraryJSONSchema,
  type ParseResult,
} from '@openuidev/lang-core';

import spec from '@/generated/openui/spec.json';

// spec.json 由 scripts/openui-generate.mjs 生成；单层断言仍会做结构兼容检查，
// 生成器改动导致 shape 漂移时会在编译期而不是 parse 时才暴露。
const parser = createParser(spec.schema as LibraryJSONSchema, spec.root);

type Parser = ReturnType<typeof createParser>;
type LegacySpec = { schema: LibraryJSONSchema; root: string };

/**
 * 升级前的自研库 schema，只用于历史消息：
 * 旧程序里的 `Card(variant, gap)`、`Chart("bar", ...)` 与官方同名组件入参不兼容，
 * 用官方 parser 判会整段变成“界面暂时无法显示”。
 *
 * 这份 spec 有 112KB，改成按需动态加载，不进首屏 bundle；
 * 只有官方 parser 解析失败时才加载一次。
 */
let legacySpec: LegacySpec | null = null;
let legacyParser: Parser | null = null;
let legacyLoadPromise: Promise<void> | null = null;

export function isLegacySpecLoaded(): boolean {
  return legacyParser !== null;
}

export async function ensureLegacySpecLoaded(): Promise<void> {
  if (legacyParser) {
    return;
  }
  if (!legacyLoadPromise) {
    legacyLoadPromise = import('@/generated/openui/spec-legacy.json')
      .then((module) => {
        const loaded = module.default as unknown as LegacySpec;
        legacySpec = {
          schema: loaded.schema as LibraryJSONSchema,
          root: loaded.root
        };
        legacyParser = createParser(legacySpec.schema, legacySpec.root);
      })
      .catch((error) => {
        legacyLoadPromise = null;
        console.error('[openui] legacy spec load failed', error);
      });
  }
  return legacyLoadPromise;
}

/** 渲染时该用哪套库：默认官方，只有官方解析不了、旧库能解析时回落到旧库。 */
export type OpenUiLibraryKind = 'official' | 'legacy';

export function resolveOpenUiLibrary(text: string): OpenUiLibraryKind {
  if (diagnoseWith(text, parser, 'official').renderable) {
    return 'official';
  }
  if (!legacyParser) {
    return 'official';
  }
  return diagnoseWith(text, legacyParser, 'legacy').renderable ? 'legacy' : 'official';
}

/**
 * 同一次渲染里 `isRenderableProgram` 会被调用六七次（原文、两种纠偏结果、诊断），
 * 流式时每个 chunk 还要再来一遍。解析本身是 O(长度) 纯函数，按文本缓存结果最省事，
 * 也不需要引入增量的 streaming parser（三次调用的文本各不相同，没有单一流可推进）。
 */
const diagnosisCache = new Map<string, OpenUiDiagnostic>();
const DIAGNOSIS_CACHE_LIMIT = 64;

export interface OpenUiDiagnosticError {
  code?: string;
  message?: string;
  statementId?: string;
  path?: string;
  /** 缺省按 error 处理；warning 不阻止渲染，也不进修复 prompt。 */
  severity?: 'error' | 'warning';
}

/**
 * parser 诊断结果：isRenderableProgram 的展开形态。
 *
 * 意图修复链路（plans/038）靠它把"错在哪"交给模型 —— `incomplete` 的程序拿不到
 * statementId，但 REPLACE 块不需要 id，所以 incomplete 也照常送修。
 */
export interface OpenUiDiagnostic {
  renderable: boolean;
  incomplete: boolean;
  hasRoot: boolean;
  /** 致命问题：结构坏了，当前这棵树确实画不出来 */
  errors: OpenUiDiagnosticError[];
  /** 提醒：数据形态/游离语句，不影响当前这棵树渲染 */
  warnings: OpenUiDiagnosticError[];
  /** 解析中断/游离的语句名（供排查，不进模型 prompt） */
  orphaned: string[];
  /** 悬空引用的语句名（供排查，不进模型 prompt） */
  unresolved: string[];
}

type ParsedElement = {
  type?: string;
  typeName?: string;
  props?: Record<string, unknown>;
  statementId?: string;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
}

function hasOwn(value: Record<string, unknown>, key: string): boolean {
  return Object.prototype.hasOwnProperty.call(value, key);
}

function isNumericValue(value: unknown): boolean {
  if (typeof value === 'number') {
    return Number.isFinite(value);
  }
  if (typeof value !== 'string' || value.trim() === '') {
    return false;
  }
  const cleaned = value
    .trim()
    .replace(/[０-９．，％]/g, (char) => String.fromCharCode(char.charCodeAt(0) - 0xfee0))
    .replace(/[,\s%]/g, '');
  return /^-?\d+(?:\.\d+)?(?:万|亿)?(?:元|美元)?$/.test(cleaned);
}

/**
 * 解析期拿不到字面值的表达式（引用、运算、函数调用）在 AST 里是对象；
 * 它的真实数字要等运行时求值，不能按“不是数字”判死。
 */
function isRuntimeValue(value: unknown): boolean {
  return value !== null && typeof value === 'object';
}

/**
 * `@Each` 等动态数据在解析阶段还是 AST；裸中文键此时已经被 parser 换成 "?"。
 * 递归检查动态对象模板，避免把静默丢字段误判成可渲染。
 */
function hasDiscardedObjectKey(value: unknown): boolean {
  if (Array.isArray(value)) {
    return value.some(hasDiscardedObjectKey);
  }
  if (!isRecord(value)) {
    return false;
  }
  if (
    value.k === 'Obj' &&
    Array.isArray(value.entries) &&
    value.entries.some(
      (entry) => Array.isArray(entry) && entry[0] === '?'
    )
  ) {
    return true;
  }
  return Object.values(value).some(hasDiscardedObjectKey);
}

function chartDiagnostics(element: ParsedElement): OpenUiDiagnosticError[] {
  const props = element.props ?? {};
  const statementId = element.statementId;
  const errors: OpenUiDiagnosticError[] = [];
  const push = (
    code: string,
    path: string,
    message: string,
    severity: 'error' | 'warning' = 'error'
  ) => {
    errors.push({ code, path, message, statementId, severity });
  };

  const data = props.data;
  if (data === undefined || data === null) {
    push('chart-data-empty', '/data', 'Chart data must contain at least one object row');
    return errors;
  }
  // @GroupBy / @Pivot 等函数在解析阶段是动态节点，真实行要等运行时才产生。
  // 但裸中文键被 parser 丢弃时，动态对象模板里已经会出现 "?"，必须在这里拦截。
  if (!Array.isArray(data)) {
    if (hasDiscardedObjectKey(data)) {
      push(
        'chart-keys-lost',
        '/data',
        'Chart object keys were discarded by the parser; quote every data key with double quotes'
      );
    }
    return errors;
  }
  if (data.length === 0 || !data.every(isRecord)) {
    push('chart-data-empty', '/data', 'Chart data must contain at least one object row');
    return errors;
  }
  if ((props.x !== undefined && props.x !== null && typeof props.x !== 'string')
      || (props.series !== undefined && props.series !== null && !Array.isArray(props.series))) {
    return errors;
  }

  const rows = data as Record<string, unknown>[];
  const first = rows[0];
  const keys = Object.keys(first);
  if (keys.includes('?')) {
    push(
      'chart-keys-lost',
      '/data',
      'Chart object keys were discarded by the parser; quote every data key with double quotes'
    );
  }

  const requestedX = typeof props.x === 'string' && props.x.trim() ? props.x : null;
  const x = requestedX
    ?? keys.find((key) => typeof first[key] === 'string')
    ?? keys[0];
  if (!x || (requestedX !== null && !hasOwn(first, requestedX))
      || !rows.every((row) => hasOwn(row, x))) {
    push('chart-x-missing', '/x', `Chart x key "${requestedX ?? x ?? ''}" is missing from data rows`);
  }

  const requestedSeries = Array.isArray(props.series)
    ? props.series.filter((item): item is string => typeof item === 'string' && Boolean(item))
    : [];
  const series = requestedSeries.length
    ? requestedSeries
    : keys.filter((key) => key !== x && isNumericValue(first[key]));

  if (series.length === 0) {
    // 没写 series 时由 Renderer 按数据推断；推断源是运行时表达式就不能判死。
    const hasRuntimeSeries = keys.some(
      (key) => key !== x && rows.some((row) => isRuntimeValue(row[key]))
    );
    if (!hasRuntimeSeries) {
      push('chart-series-empty', '/series', 'Chart has no numeric series to draw');
    }
    return errors;
  }

  const missingSeries = series.filter((key) => !rows.every((row) => hasOwn(row, key)));
  if (missingSeries.length > 0) {
    // 稀疏数据是合法输入：缺行按断点画，不拦渲染。
    push(
      'chart-series-missing',
      '/series',
      `Chart series ${missingSeries.map((key) => `"${key}"`).join(', ')} missing from data rows`,
      'warning'
    );
  }

  const emptySeries = series.filter((key) => {
    const values = rows
      .filter((row) => hasOwn(row, key))
      .map((row) => row[key]);
    if (values.some(isRuntimeValue)) {
      return false;
    }
    return values.length > 0 && !values.some(isNumericValue);
  });
  if (emptySeries.length > 0) {
    push(
      'chart-series-no-number',
      '/series',
      `Chart series ${emptySeries.map((key) => `"${key}"`).join(', ')} has no numeric values`
    );
  }

  return errors;
}

function collectChartDiagnostics(value: unknown): OpenUiDiagnosticError[] {
  const errors: OpenUiDiagnosticError[] = [];

  const visit = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isRecord(node)) {
      return;
    }
    const element = node as ParsedElement;
    if (element.type === 'element' && element.typeName === 'Chart') {
      errors.push(...chartDiagnostics(element));
    }
    if (element.props) {
      Object.values(element.props).forEach(visit);
    }
  };

  visit(value);
  return errors;
}

/**
 * 与 openui 的 isValid 同义：没有截断、没有未知组件/参数错误、没有悬空引用、root 存在。
 *
 * 只在流结束后判定 —— 流中间 `incomplete` / `unresolved` 是正常状态，那时候报错会满屏闪。
 *
 * 两套库任一能渲染就算可渲染：旧程序是合法历史数据，不该被当成错误送去付费修复。
 */
export function isRenderableProgram(text: string): boolean {
  if (diagnoseWith(text, parser, 'official').renderable) {
    return true;
  }
  return legacyParser !== null
    && diagnoseWith(text, legacyParser, 'legacy').renderable;
}

/**
 * 增量诊断器：流式输出时程序只会在末尾追加，`push(delta)` 只解析新增部分。
 *
 * 传入的文本若不是上一次的前缀（例如换成了纠偏后的另一份文本），自动退回全量 `set`，
 * 所以调用方可以按任意顺序喂多种文本，结果始终正确。
 * 每个消息段落持有一个实例，不要跨段落复用。
 */
export interface OpenUiProgramDiagnoser {
  diagnose(text: string): OpenUiDiagnostic;
}

export function createProgramDiagnoser(): OpenUiProgramDiagnoser {
  const official = createStreamingParser(spec.schema as LibraryJSONSchema, spec.root);
  let legacy: ReturnType<typeof createStreamingParser> | null = null;
  const seen: Record<OpenUiLibraryKind, string> = { official: '', legacy: '' };

  const feed = (kind: OpenUiLibraryKind, text: string): ParseResult | null => {
    if (kind === 'legacy') {
      if (!legacyParser || !legacySpec) {
        return null;
      }
      if (!legacy) {
        legacy = createStreamingParser(legacySpec.schema, legacySpec.root);
      }
    }
    const target = kind === 'official' ? official : legacy!;
    const previous = seen[kind];
    if (text !== previous) {
      if (text.startsWith(previous)) {
        target.push(text.slice(previous.length));
      } else {
        target.set(text);
      }
      seen[kind] = text;
    }
    return target.getResult();
  };

  return {
    diagnose(text: string): OpenUiDiagnostic {
      if (!text.trim()) {
        return emptyDiagnostic();
      }
      const officialDiagnosis = diagnoseResult(feed('official', text)!);
      if (officialDiagnosis.renderable) {
        return officialDiagnosis;
      }
      const legacyResult = feed('legacy', text);
      if (!legacyResult) {
        return officialDiagnosis;
      }
      const legacyDiagnosis = diagnoseResult(legacyResult);
      return legacyDiagnosis.renderable ? legacyDiagnosis : officialDiagnosis;
    },
  };
}

/** 空输入与 parse 异常共用的「尚不可渲染」诊断，避免两处字面量漂移。 */
function emptyDiagnostic(): OpenUiDiagnostic {
  return {
    renderable: false,
    incomplete: true,
    hasRoot: false,
    errors: [],
    warnings: [],
    orphaned: [],
    unresolved: []
  };
}

/**
 * 跑一次 parser 并保留完整诊断信息；parse 抛异常时按"结构崩坏"处理。
 *
 * 不指定库时按实际会用的那套诊断：官方能渲染就用官方，否则用旧库 —— 这样报错里的
 * 组件名和参数跟渲染时一致，意图修复不会照着另一套库去改。两套都不行时报官方错误。
 */
export function diagnoseProgram(text: string, kind?: OpenUiLibraryKind): OpenUiDiagnostic {
  if (kind) {
    if (kind === 'legacy') {
      return legacyParser
        ? diagnoseWith(text, legacyParser, 'legacy')
        : emptyDiagnostic();
    }
    return diagnoseWith(text, parser, 'official');
  }
  const official = diagnoseWith(text, parser, 'official');
  if (official.renderable) {
    return official;
  }
  if (!legacyParser) {
    return official;
  }
  const legacy = diagnoseWith(text, legacyParser, 'legacy');
  return legacy.renderable ? legacy : official;
}

function diagnoseWith(text: string, active: Parser, kind: OpenUiLibraryKind): OpenUiDiagnostic {
  const key = `${kind}\0${text}`;
  const cached = diagnosisCache.get(key);
  if (cached) {
    return cached;
  }
  const result = runDiagnosis(text, active);
  if (diagnosisCache.size >= DIAGNOSIS_CACHE_LIMIT) {
    const oldest = diagnosisCache.keys().next().value;
    if (oldest !== undefined) diagnosisCache.delete(oldest);
  }
  diagnosisCache.set(key, result);
  return result;
}

function runDiagnosis(text: string, active: Parser): OpenUiDiagnostic {
  if (!text.trim()) {
    return emptyDiagnostic();
  }
  try {
    return diagnoseResult(active.parse(text));
  } catch (error) {
    // parser 本身崩溃（而非截断）时也要把原因带给意图修复链路，否则与"输入不完整"无法区分。
    const message = error instanceof Error ? error.message : String(error);
    console.error('[openui] parser crashed', error);
    return {
      renderable: false,
      incomplete: true,
      hasRoot: false,
      errors: [
        {
          code: 'parser-crash',
          message
        }
      ],
      warnings: [],
      orphaned: [],
      unresolved: []
    };
  }
}

/** 把一次解析结果翻译成诊断；全量与增量解析共用这一段。 */
function diagnoseResult(result: ParseResult): OpenUiDiagnostic {
  {
    const meta = result.meta;
    const parserErrors: OpenUiDiagnosticError[] = (meta.errors ?? []).map((error) => {
      const raw = error as unknown as Record<string, unknown>;
      return {
        code: typeof raw.code === 'string' ? raw.code : undefined,
        message: typeof raw.message === 'string' ? raw.message : undefined,
        statementId: typeof raw.statementId === 'string' ? raw.statementId : undefined,
        path: typeof raw.path === 'string' ? raw.path : undefined,
      };
    });
    const allErrors = [
      ...parserErrors,
      ...(result.root === null ? [] : collectChartDiagnostics(result.root))
    ];
    // 只有“结构上画不出来”才致命：解析错误、悬空引用、截断、没有 root。
    // 图表数据形态（稀疏行、运行时才求值的系列）和游离语句只是提醒；
    // 把它们当致命会让合法界面永久停在“正在准备界面…”。
    const errors = allErrors.filter((error) => error.severity !== 'warning');
    const warnings: OpenUiDiagnosticError[] = [
      ...allErrors.filter((error) => error.severity === 'warning'),
      ...meta.orphaned.map((name) => ({
        code: 'statement-orphaned',
        message: `Statement "${name}" is not referenced by root`,
        severity: 'warning' as const,
      })),
    ];
    const renderable =
      !meta.incomplete &&
      errors.length === 0 &&
      meta.unresolved.length === 0 &&
      result.root !== null;
    return {
      renderable,
      incomplete: Boolean(meta.incomplete),
      hasRoot: result.root !== null,
      errors,
      warnings,
      orphaned: [...meta.orphaned],
      unresolved: [...meta.unresolved],
    };
  }
}
