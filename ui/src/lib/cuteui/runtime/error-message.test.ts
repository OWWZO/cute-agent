import { describe, expect, it } from 'vitest';
import { formatRuntimeError } from './error-message';

describe('formatRuntimeError', () => {
  it('keeps Error messages readable', () => {
    expect(formatRuntimeError(new Error('runtime worker failed'))).toBe('runtime worker failed');
  });

  it('formats QuickJS-style error objects with name and message', () => {
    expect(
      formatRuntimeError({
        name: 'ReferenceError',
        message: "'getParts' is not defined",
      }),
    ).toBe("ReferenceError: 'getParts' is not defined");
  });

  it('never falls back to [object Object] for plain objects with a message', () => {
    expect(formatRuntimeError({ message: 'sandbox failed' })).toBe('sandbox failed');
    expect(formatRuntimeError({ code: 500 })).toBe('{"code":500}');
  });
});
