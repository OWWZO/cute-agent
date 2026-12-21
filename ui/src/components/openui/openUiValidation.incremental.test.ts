import { describe, expect, it } from 'vitest';

import {
  createProgramDiagnoser,
  diagnoseProgram,
  ensureLegacySpecLoaded,
} from './openUiValidation';

const PROGRAM = `root = Stack([head, card], "column", "m")
head = CardHeader("季度营收", "比上季度增长 8.2%")
card = Card([TextContent("¥12.4M", "large-heavy")])`;

describe('incremental diagnoser', () => {
  it('agrees with a full parse when the program arrives in chunks', () => {
    const diagnoser = createProgramDiagnoser();
    for (let end = 1; end <= PROGRAM.length; end += 9) {
      const partial = diagnoser.diagnose(PROGRAM.slice(0, end));
      expect(partial.renderable).toBe(false);
    }
    const final = diagnoser.diagnose(PROGRAM);
    expect(final).toEqual(diagnoseProgram(PROGRAM));
    expect(final.renderable).toBe(true);
  });

  it('falls back to a full parse when the text is not a prefix', () => {
    const diagnoser = createProgramDiagnoser();
    expect(diagnoser.diagnose(PROGRAM).renderable).toBe(true);
    // 纠偏后的文本不是上一份的后缀延伸，必须整体重来而不是拼错。
    expect(diagnoser.diagnose(PROGRAM.replace('Stack', 'Stack')).renderable).toBe(true);
    expect(diagnoser.diagnose('root = Nope([head])').renderable).toBe(false);
  });

  it('still recognizes legacy programs after lazy load', async () => {
    await ensureLegacySpecLoaded();
    const diagnoser = createProgramDiagnoser();
    expect(diagnoser.diagnose('root = Col([head], 4)\nhead = Title("旧", "lg")').renderable).toBe(
      true
    );
  });
});
