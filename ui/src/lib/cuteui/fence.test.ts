import { describe, expect, it } from 'vitest';
import {
  collectCuteUiBlocks,
  cuteUiBlockId,
  splitCuteUiBlocks,
  splitStreamingCuteUiBlocks,
} from './fence';

describe('splitCuteUiBlocks', () => {
  it('keeps markdown text and ui blocks in order', () => {
    const markdown = [
      '前言段落\n',
      '```cute-ui\n',
      'function Block() { return <Stack />; }\n',
      '```\n',
      '结尾段落\n',
    ].join('');

    const segments = splitCuteUiBlocks(markdown);
    expect(segments.map((s) => s.kind)).toEqual(['text', 'ui', 'text']);
    const block = segments[1];
    expect(block.kind === 'ui' && block.code).toBe('function Block() { return <Stack />; }\n');
    expect(block.kind === 'ui' && block.closed).toBe(true);
    expect(segments[2].kind === 'text' && segments[2].text).toBe('结尾段落\n');
  });

  it('ignores other fences', () => {
    const markdown = ['```js\n', 'const x = 1;\n', '```\n'].join('');
    const segments = splitCuteUiBlocks(markdown);
    expect(segments).toEqual([{ kind: 'text', text: markdown }]);
  });

  it('marks an unclosed block so streaming can keep rendering', () => {
    const blocks = collectCuteUiBlocks('```cute-ui\nfunction Block() {\n');
    expect(blocks).toHaveLength(1);
    expect(blocks[0].closed).toBe(false);
    expect(blocks[0].code).toBe('function Block() {\n');
  });

  it('numbers multiple blocks in order and assigns stable ids', () => {
    const md = [
      '```cute-ui\nfunction Block() { return <Stack />; }\n```\n',
      '中间文字\n',
      '```cute-ui\nfunction Block() { return <Card />; }\n```\n',
    ].join('');
    const blocks = collectCuteUiBlocks(md);
    expect(blocks.map((b) => b.index)).toEqual([0, 1]);
    expect(blocks[0].blockId).not.toBe(blocks[1].blockId);
  });

  it('keeps block id stable from the first streamed character', () => {
    const first = cuteUiBlockId(0);
    const second = cuteUiBlockId(0);
    expect(first).toBe(second);
  });

  it('returns a single text segment when there is no ui block', () => {
    const md = '只有文字\n没有围栏\n';
    expect(splitCuteUiBlocks(md)).toEqual([{ kind: 'text', text: md }]);
  });

  it('holds back a partially streamed opening fence', () => {
    expect(splitStreamingCuteUiBlocks('说明\n```cute-')).toEqual([
      { kind: 'text', text: '说明\n' },
    ]);
  });

  it('does not put a partially streamed closing fence into the code', () => {
    const segments = splitStreamingCuteUiBlocks(
      '```cute-ui\nfunction Block() { return <Stack />; }\n``',
    );
    expect(segments).toHaveLength(1);
    const block = segments[0];
    expect(block.kind === 'ui' && block.code).toBe(
      'function Block() { return <Stack />; }\n',
    );
  });
});
