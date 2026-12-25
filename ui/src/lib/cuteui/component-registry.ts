import { coreRegistry } from './components/core';
import { extendedComponents } from './components/extended';
import { ComponentRegistry, withGroup } from './registry';

export const componentRegistry = new ComponentRegistry();

for (const component of withGroup('核心', coreRegistry.list())) {
  componentRegistry.register(component);
}
for (const component of extendedComponents) {
  if (!componentRegistry.has(component.name)) {
    componentRegistry.register(component);
  }
}

const RESIDENT_EXTENSION_NAMES = ['Tabs', 'Form', 'Chart'];

export const CUTE_UI_RESIDENT_NAMES = [
  ...coreRegistry.names(),
  ...RESIDENT_EXTENSION_NAMES,
];

export const cuteUiResidentRegistry = new ComponentRegistry();
for (const name of CUTE_UI_RESIDENT_NAMES) {
  const component = componentRegistry.get(name);
  if (component) cuteUiResidentRegistry.register(component);
}

export const CUTE_UI_TAGS = componentRegistry.names();
