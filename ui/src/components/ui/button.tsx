import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";
import { Slot } from "radix-ui";

const DEFAULT_VARIANT = "default";
const DEFAULT_SIZE = "default";

// 按压只写 transform：global.css 已给 button/[role=button] 同写
// transform scale(0.97)，Tailwind scale-* 是独立 scale 属性会相乘
// 成双重缩放且 transition 的 transform 覆盖不到它。同写 transform
// 覆盖全局同值（asChild 锚点也有反馈），haspopup 触发器显式关。
const buttonVariants = cva(
  "group/button inline-flex shrink-0 items-center justify-center rounded-full border border-transparent bg-clip-padding text-ui-base font-normal whitespace-nowrap transition-[background-color,color,border-color,box-shadow,opacity,transform] outline-none select-none focus-visible:border-ring focus-visible:shadow-[var(--focus-ring)] active:not-aria-[haspopup]:[transform:scale(0.97)] active:aria-[haspopup]:[transform:none] disabled:pointer-events-none disabled:opacity-50 aria-invalid:border-destructive aria-invalid:ring-3 aria-invalid:ring-destructive/20 dark:aria-invalid:border-destructive/50 dark:aria-invalid:ring-destructive/40 [&_svg]:pointer-events-none [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-4 motion-reduce:transition-none motion-reduce:active:[transform:none]",
  {
    variants: {
      variant: {
        default: "font-medium bg-primary text-primary-foreground shadow-[0_1px_2px_rgba(0,122,255,0.24)] hover:bg-action-hover active:bg-action-hover",
        outline:
          "border-border bg-background hover:bg-muted hover:text-foreground aria-expanded:bg-muted aria-expanded:text-foreground dark:border-input-border dark:hover:bg-hover",
        secondary:
          "bg-secondary text-secondary-foreground hover:bg-[color-mix(in_oklch,var(--apple-fill-2),var(--apple-label)_5%)] aria-expanded:bg-secondary aria-expanded:text-secondary-foreground",
        ghost:
          "hover:bg-muted hover:text-foreground aria-expanded:bg-muted aria-expanded:text-foreground dark:hover:bg-muted/50",
        destructive:
          "bg-destructive/10 text-destructive hover:bg-destructive/20 focus-visible:border-destructive/40 focus-visible:ring-destructive/20 dark:bg-destructive/20 dark:hover:bg-destructive/30 dark:focus-visible:ring-destructive/40",
        link: "text-primary underline-offset-4 hover:underline",
        action:
          "font-medium border-action bg-action text-text-on-accent shadow-[0_1px_2px_rgba(0,122,255,0.24)] hover:border-action-hover hover:bg-action-hover",
        "action-outline":
          "border-line-strong bg-surface-raised text-text [box-shadow:var(--shadow-xs)] hover:bg-surface-sunken hover:text-text",
        plain:
          "hover:shadow-[inset_0_0_0_999px_var(--apple-fill-2)]",
        "danger-ghost":
          "text-danger hover:bg-muted hover:text-danger",
      },
      size: {
        default:
          "h-10 gap-1.5 px-4 has-data-[icon=inline-end]:pr-2 has-data-[icon=inline-start]:pl-2",
        xs: "h-7 gap-1 px-2.5 text-ui-sm in-data-[slot=button-group]:rounded-md has-data-[icon=inline-end]:pr-1.5 has-data-[icon=inline-start]:pl-1.5 [&_svg:not([class*='size-'])]:size-3",
        sm: "h-8 gap-1 px-3 text-ui-caption in-data-[slot=button-group]:rounded-md has-data-[icon=inline-end]:pr-1.5 has-data-[icon=inline-start]:pl-1.5 [&_svg:not([class*='size-'])]:size-3.5",
        lg: "h-11 gap-1.5 px-5 has-data-[icon=inline-end]:pr-2 has-data-[icon=inline-start]:pl-2",
        icon: "size-10",
        "icon-xs":
          "size-7 in-data-[slot=button-group]:rounded-md [&_svg:not([class*='size-'])]:size-3",
        "icon-sm":
          "size-8 in-data-[slot=button-group]:rounded-md",
        "icon-lg": "size-11",
      },
    },
    defaultVariants: {
      variant: DEFAULT_VARIANT,
      size: DEFAULT_SIZE,
    },
  }
);

function Button({
  className,
  variant,
  size,
  asChild = false,
  ...props
}: React.ComponentProps<"button"> &
  VariantProps<typeof buttonVariants> & {
    asChild?: boolean
  }) {
  const Comp = asChild ? Slot.Root : "button";
  // VariantProps 允许 null，这里统一收敛到 cva 的默认值，保证样式与 data-* 一致
  const resolvedVariant = variant ?? DEFAULT_VARIANT;
  const resolvedSize = size ?? DEFAULT_SIZE;

  return (
    <Comp
      data-slot="button"
      data-variant={resolvedVariant}
      data-size={resolvedSize}
      className={cn(buttonVariants({
        variant: resolvedVariant,
        size: resolvedSize
      }), className)}
      {...props}
    />
  );
}

export { Button, buttonVariants };
