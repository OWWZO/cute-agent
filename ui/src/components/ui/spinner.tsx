import { LoaderCircleIcon } from "lucide-react"

import { cn } from "@/lib/utils"

/**
 * The one inline/page loading spinner (MoonSpinner is the branded
 * exception in ChatView and stays untouched). Size and colour come
 * from className; pass aria-label when it is the only loading signal,
 * otherwise it stays aria-hidden like the hand-written icons it replaces.
 */
function Spinner({
  className,
  "aria-label": ariaLabel,
  ...props
}: React.ComponentProps<"svg">) {
  return (
    <LoaderCircleIcon
      data-slot="spinner"
      role={ariaLabel ? "status" : undefined}
      aria-label={ariaLabel}
      aria-hidden={ariaLabel ? undefined : true}
      className={cn("size-4 animate-spin", className)}
      {...props}
    />
  )
}

export { Spinner }
