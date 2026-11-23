import { clsx, type ClassValue } from "clsx";
import { extendTailwindMerge } from "tailwind-merge";

const twMerge = extendTailwindMerge({
  extend: {
    classGroups: {
      "font-size": [
        {
          text: [
            "ui-2xs",
            "ui-xs",
            "ui-sm",
            "ui-caption",
            "ui-base",
            "ui-lg",
            "ui-xl",
            "display-sm",
            "display-md",
            "display-lg",
            "display-xl",
            "display-2xl",
            "display-3xl",
            "display-4xl",
          ],
        },
      ],
    },
  },
});

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}
