import * as React from "react";
import type { VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";
import { Slot } from "radix-ui";
import { useDelayedFlag } from "@/hooks/useDelayedFlag";
import {
  BUTTON_DEFAULT_SIZE,
  BUTTON_DEFAULT_VARIANT,
  buttonVariants,
} from "./button-variants";
import { MoonSpinner } from "./MoonSpinner";

function Button({
  className,
  variant,
  size,
  asChild = false,
  loading = false,
  disabled,
  children,
  ...props
}: React.ComponentProps<"button"> &
  VariantProps<typeof buttonVariants> & {
    asChild?: boolean
    /**
     * 等待态（DESIGN §22.4/017）：立即禁用防重复点击并 aria-busy；
     * MoonSpinner 经 useDelayedFlag 300ms 后才出现、至少停留 500ms，
     * 快请求不闪。出现时覆盖在原内容上、原内容只淡出不卸载，
     * 按钮宽高纹丝不动。asChild 时子元素自理内容，只透传禁用语义。
     */
    loading?: boolean
  }) {
  const Comp = asChild ? Slot.Root : "button";
  // VariantProps 允许 null，这里统一收敛到 cva 的默认值，保证样式与 data-* 一致
  const resolvedVariant = variant ?? BUTTON_DEFAULT_VARIANT;
  const resolvedSize = size ?? BUTTON_DEFAULT_SIZE;
  const showSpinner = useDelayedFlag(loading, 300, 500);

  return (
    <Comp
      data-slot="button"
      data-variant={resolvedVariant}
      data-size={resolvedSize}
      data-loading={loading || undefined}
      disabled={disabled || loading || undefined}
      aria-busy={loading || undefined}
      className={cn(buttonVariants({
        variant: resolvedVariant,
        size: resolvedSize
      }), (loading || showSpinner) && "relative", className)}
      {...props}
    >
      {asChild ? (
        children
      ) : (
        <>
          <span
            className={cn(
              "inline-flex items-center gap-[inherit] transition-opacity duration-[var(--duration-feedback)] motion-reduce:transition-none",
              showSpinner && "opacity-0"
            )}
          >
            {children}
          </span>
          {showSpinner ? (
            <span
              aria-hidden="true"
              className="absolute inset-0 flex items-center justify-center"
            >
              <MoonSpinner size="sm" label="加载中" />
            </span>
          ) : null}
        </>
      )}
    </Comp>
  );
}

export { Button, buttonVariants };
