export type CompileErrorType =
  | 'incomplete'
  | 'syntax'
  | 'banned-api'
  | 'unknown-component'
  | 'limit'
  | 'infrastructure';

/** 阶段 0 定版的编译诊断形态；阶段 3 起随视图树诊断一起发往后端 Autofix。 */
export interface CompileDiagnostic {
  blockId?: string;
  phase: 'compile';
  errorType: CompileErrorType;
  /** 1-based 行号 */
  line: number;
  /** 1-based 列号 */
  column: number;
  message: string;
  snippet: string;
  sourceHash: string;
}

export type CompileStatus =
  /** 原文就是完整合法的 JS/JSX */
  | 'complete'
  /** 原文残缺，但补全后得到可编译的“最后闭合子树”版本 */
  | 'partial'
  /** 仍是没写完的中间态，不产诊断、不渲染 */
  | 'incomplete'
  /** 确定为语法错误，需要修复 */
  | 'error';

export interface CompileOutcome {
  status: CompileStatus;
  /** 编译产物（JS，JSX 已转成 h(...) / Fragment 调用）；仅 complete/partial 有值 */
  code: string | null;
  diagnostics: CompileDiagnostic[];
  sourceHash: string;
}

export interface LineColumn {
  line: number;
  column: number;
}
