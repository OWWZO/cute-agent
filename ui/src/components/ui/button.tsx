import * as React from "react";
import type { VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";
import { Slot } from "radix-ui";
import {
  BUTTON_DEFAULT_SIZE,
  BUTTON_DEFAULT_VARIANT,
  buttonVariants,
} from "./button-variants";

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
  const resolvedVariant = variant ?? BUTTON_DEFAULT_VARIANT;
  const resolvedSize = size ?? BUTTON_DEFAULT_SIZE;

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
