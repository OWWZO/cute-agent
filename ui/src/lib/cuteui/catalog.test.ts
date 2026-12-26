import { describe, expect, it } from 'vitest';
import { buildCatalogArtifacts, buildComponentExtended, buildComponentIndex } from './catalog';
import { componentRegistry, CUTE_UI_RESIDENT_NAMES } from './component-registry';
import { buildCuteUiPrompt } from './prompt';

describe('cute-ui component catalog', () => {
  it('keeps resident components only in the resident prompt', () => {
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const name of CUTE_UI_RESIDENT_NAMES) {
      expect(index).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
      expect(extended).not.toMatch(new RegExp(`^${name}\\(`, 'm'));
    }
  });

  it('lists every non-resident component in both extension artifacts', () => {
    const resident = new Set(CUTE_UI_RESIDENT_NAMES);
    const index = buildComponentIndex();
    const extended = buildComponentExtended();
    for (const component of componentRegistry.list()) {
      if (resident.has(component.name)) continue;
      expect(index).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
      expect(extended).toMatch(new RegExp(`^${component.name}\\(`, 'm'));
    }
  });

  it('lists every extension component by name and purpose in the resident prompt, without signatures', () => {
    const resident = new Set(CUTE_UI_RESIDENT_NAMES);
    const prompt = buildCuteUiPrompt();
    expect(prompt).toContain('## 扩展组件名单');
    for (const component of componentRegistry.list()) {
      if (resident.has(component.name)) continue;
      // 名单里有名字和分组，但参数签名不进常驻提示词，仍按需查询。
      expect(prompt).toContain(component.name);
      expect(prompt).not.toMatch(new RegExp(`^${component.name}\\(`, 'm'));
      if (component.group) expect(prompt).toContain(`${component.group}：`);
    }
  });

  it('surfaces strict component constraints and the pre-delivery checklist in generated prompts', () => {
    const resident = buildCuteUiPrompt();
    const extended = buildComponentExtended();

    expect(resident).toContain('## 交付前自检');
    expect(resident).toContain('必须先调用一次 `get_ui_components`');
    expect(resident).toContain('每个围栏都是独立界面');
    expect(resident).toContain('不要把数据放一个围栏');
    expect(resident).toContain('不要一上来就 return 后引用未声明的变量');
    expect(resident).toContain('大内容拆成多个独立界面块');
    expect(resident).toContain('一条消息最多 8 个 `cute-ui` 围栏');
    expect(resident).toContain('不要把几十项数据塞进一个大数组');
    expect(resident).toContain('HtmlView 只用于独立游戏、画布或必须完整 HTML 的嵌入页');
    expect(resident).toContain('没有把大数组、长 HTML 或大段样式放在第一个 Block 前');
    expect(resident).toContain('不要把对象当数组调用 `.filter`');
    expect(resident).toContain('不能直接引用 Block 内的局部状态');
    expect(resident).toContain('函数名必须和定义完全一致');
    expect(resident).toContain('const` / `let` 数据必须和 Block 在同一个围栏');
    expect(resident).toContain('裸插 ASCII');
    expect(resident).toContain('不要写 `<b>`');
    expect(resident).toContain('不能写小写 `<g>`');
    expect(resident).toContain('尤其是嵌套 map');
    expect(resident).toContain('模板字符串后没有多余 `}`');
    expect(resident).toContain('## 图片与 SearchImage');
    expect(resident).toContain('include_images');
    expect(resident).toContain('不要写 `<SearchImage query="..." />`');
    expect(resident).toContain('没有写 query-only 组件');

    expect(extended).toContain('size="small" 禁止 header/footer');
    expect(extended).toContain('rows 必须是数组');
    expect(extended).toContain('必须大写 G');
    expect(extended).toContain('color 只能是 "neutral"');
    expect(extended).toContain('strokeWidth/opacity 必须是数字');
    expect(extended).toContain('Legacy query-only props show a placeholder and never search');
  });

  it('builds the resident prompt from the same registry', () => {
    expect(buildCatalogArtifacts().resident).toBe(buildCuteUiPrompt());
  });
});
