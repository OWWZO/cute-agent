declare module 'prismjs/components/*';
declare module 'lucide-react/dynamic.mjs' {
  import type { ComponentType } from 'react';
  export type IconName = string;
  export const iconNames: string[];
  export const DynamicIcon: ComponentType<{
    name: IconName;
    size?: number;
    strokeWidth?: number;
    'aria-hidden'?: boolean;
    className?: string;
    fallback?: () => React.ReactNode;
  }>;
}
