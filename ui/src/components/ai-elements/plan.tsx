"use client";

import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible";
import { cn } from "@/lib/utils";
import { ChevronDown } from "lucide-react";
import type { ComponentProps, RefObject } from "react";
import { createContext, useContext, useEffect, useRef, useState } from "react";
import { Shimmer } from "./shimmer";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";

type PlanContextValue = {
  isStreaming: boolean;
  /** 展开/收起时钉住触发按钮位置（pinScroll 锚点）。 */
  headRef: RefObject<HTMLButtonElement | null>;
};

const PlanContext = createContext<PlanContextValue | null>(null);

const usePlan = () => {
  const context = useContext(PlanContext);
  if (!context) {
    throw new Error("Plan components must be used within Plan");
  }
  return context;
};

/** 每次从非流式重新进入流式时递增，强制 Shimmer 重挂载，避免 motion 第二次循环把字「洗没」 */
function useShimmerRemountKey(isStreaming: boolean) {
  const [key, setKey] = useState(0);
  const wasStreamingRef = useRef(false);

  useEffect(() => {
    if (isStreaming && !wasStreamingRef.current) {
      setKey((k) => k + 1);
    }
    wasStreamingRef.current = isStreaming;
  }, [isStreaming]);

  return key;
}

export type PlanProps = ComponentProps<typeof Collapsible> & {
  isStreaming?: boolean;
};

export const Plan = ({
  className,
  isStreaming = false,
  children,
  onOpenChange,
  ...props
}: PlanProps) => {
  const [headRef, pinScroll] = usePinScrollOnToggle<HTMLButtonElement>();
  return (
  <PlanContext.Provider value={{ isStreaming, headRef }}>
    <Collapsible
      asChild
      data-slot="plan"
      onOpenChange={(next) => {
        // 手动展开/收起钉住标题，贴底时不被展开内容顶出视口。
        pinScroll({ expanding: next });
        onOpenChange?.(next);
      }}
      {...props}
    >
      <Card
        className={cn(
          "gap-0 rounded-xl border-0 bg-chat-surface-soft/92 py-0 text-chat-text shadow-sm ring-0",
          className
        )}
      >
        {children}
      </Card>
    </Collapsible>
  </PlanContext.Provider>
  );
};

export type PlanHeaderProps = ComponentProps<typeof CardHeader>;

export const PlanHeader = ({ className, ...props }: PlanHeaderProps) => (
  <CardHeader
    className={cn(
      "flex flex-row items-center justify-between gap-3 space-y-0 px-5 pb-3 pt-4",
      className
    )}
    data-slot="plan-header"
    {...props}
  />
);

export type PlanTitleProps = Omit<
  ComponentProps<typeof CardTitle>,
  "children"
> & {
  children: string;
};

export const PlanTitle = ({ children, className, ...props }: PlanTitleProps) => {
  const { isStreaming } = usePlan();
  const shimmerKey = useShimmerRemountKey(isStreaming);

  return (
    <CardTitle
      className={cn(
        "text-[length:var(--content-font-size)] font-semibold leading-snug text-chat-text",
        className
      )}
      data-slot="plan-title"
      {...props}
    >
      {isStreaming ? (
        <Shimmer key={shimmerKey} as="span">
          {children}
        </Shimmer>
      ) : (
        children
      )}
    </CardTitle>
  );
};

export type PlanContentProps = ComponentProps<typeof CardContent>;

export const PlanContent = ({ className, ...props }: PlanContentProps) => (
  <CollapsibleContent asChild>
    <CardContent
      className={cn("space-y-2 px-5 pb-5 pt-0", className)}
      data-slot="plan-content"
      {...props}
    />
  </CollapsibleContent>
);

export type PlanTriggerProps = ComponentProps<typeof CollapsibleTrigger>;

export const PlanTrigger = ({ className, ...props }: PlanTriggerProps) => {
  const { headRef } = usePlan();
  return (
  <CollapsibleTrigger asChild>
    <Button
      ref={headRef}
      className={cn(
        "size-9 shrink-0 rounded-full text-chat-text-soft transition-colors hover:bg-chat-surface-muted data-[state=open]:bg-chat-surface-muted/80 [&_svg]:transition-transform data-[state=open]:[&_svg]:rotate-180",
        className
      )}
      data-slot="plan-trigger"
      size="icon"
      variant="ghost"
      {...props}
    >
      <ChevronDown className="size-4" strokeWidth={2} />
      <span className="sr-only">展开或收起任务进度</span>
    </Button>
  </CollapsibleTrigger>
  );
};
