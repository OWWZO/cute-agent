import React from 'react';
import { cn } from "@/lib/utils";
import { Spinner } from "@/components/ui/spinner";
import { AnimatedOrb } from '../chat/AnimatedOrb';

interface LoadingProps {
  loading?: boolean;
  className?: string;
  children?: React.ReactNode;
  /** 用品牌球体替代通用 spinner；页面级空等场景更统一 */
  branded?: boolean;
  /**
   * 延迟淡入（默认开）：150ms 内完成的加载不闪 Loading，
   * 超过才 feedback 档淡入。已有遮罩承担延迟时关掉，避免叠延迟。
   */
  delayedEnter?: boolean;
}

const LOADING_CONTAINER_CLASS = 'flex flex-col items-center justify-center w-full';
const TEXT_CLASS = 'mt-6 text-lg text-chat-text-soft';

/**
 * Loading 组件
 *
 * @param loading - 是否显示加载动画
 * @param className - 自定义类名
 * @param children - 自定义加载文本
 * @param branded - 使用 AnimatedOrb 品牌球体而非通用 spinner
 */
const Loading: CuteType.FC<LoadingProps> = React.memo(({ loading, className, children, branded = false, delayedEnter = true }) => {
  if (!loading) return null;

  const label = children || '加载中';

  return (
    <div
      className={cn(LOADING_CONTAINER_CLASS, delayedEnter && 'cute-loading-enter', className)}
      role="status"
      aria-live="polite"
    >
      {branded ? (
        // 球体自带呼吸感，不再叠加 spinner：两个动画同时转会互相干扰。
        <>
          <AnimatedOrb size={40} />
          <p className={TEXT_CLASS}>{label}</p>
        </>
      ) : (
        <div className="flex items-center gap-2">
          <Spinner className="size-5 text-action" />
          <p className={TEXT_CLASS}>{label}</p>
        </div>
      )}
    </div>
  );
});

Loading.displayName = 'Loading';

export default Loading;
