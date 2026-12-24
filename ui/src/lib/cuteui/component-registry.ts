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

export const CUTE_UI_TAGS = componentRegistry.names();
