import { coreRegistry } from './components/core';
import { componentRegistry } from './component-registry';
import { buildCuteUiPrompt } from './prompt';
import {
  compactComponentSignature,
  formatComponentSignature,
  groupComponents,
} from './registry';

/** 常驻提示词里已经给出的组件，扩展目录里不重复。 */
const coreNames = new Set(coreRegistry.names());

function extensionGroups() {
  return [...groupComponents(componentRegistry)]
    .map(
      ([group, components]) =>
        [group, components.filter((component) => !coreNames.has(component.name))] as const,
    )
    .filter(([, components]) => components.length > 0);
}

/** 无参索引：只给组件名 + 一行签名，控制上下文占用。 */
export function buildComponentIndex(): string {
  const parts = [
    'cute-ui 扩展组件索引（核心组件已在系统提示词里）。',
    '用 get_ui_components 工具按 names / category / query 取完整签名。',
  ];
  for (const [group, components] of extensionGroups()) {
    parts.push('', `### ${group}`, ...components.map(compactComponentSignature));
  }
  return `${parts.join('\n')}\n`;
}

/** 完整目录：签名 + 描述 + 事件，供按需查询返回。 */
export function buildComponentExtended(): string {
  const parts = [
    'cute-ui 扩展组件完整契约（核心组件已在系统提示词里）。',
    '签名里的 ? 表示可选；props 用 JSX 属性传入。',
  ];
  for (const [group, components] of extensionGroups()) {
    parts.push('', `### ${group}`, ...components.map(formatComponentSignature));
  }
  return `${parts.join('\n')}\n`;
}

export interface CatalogArtifacts {
  resident: string;
  index: string;
  extended: string;
}

export function buildCatalogArtifacts(): CatalogArtifacts {
  return {
    resident: buildCuteUiPrompt(),
    index: buildComponentIndex(),
    extended: buildComponentExtended(),
  };
}
