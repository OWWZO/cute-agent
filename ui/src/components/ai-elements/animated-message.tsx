import React, { memo } from "react";
import { motion, AnimatePresence } from "motion/react";
import { DURATION, EASE_OUT, useMotionConfig } from "@/lib/motion";

interface AnimatedMessageListProps {
  children: React.ReactNode;
  className?: string;
}

/**
 * 消息列表动画容器
 * 为新消息添加平滑的进入动画
 */
export const AnimatedMessageList: React.FC<AnimatedMessageListProps> = ({
  children,
  className,
}) => {
  const childrenArray = React.Children.toArray(children);
  const { reduce, duration, ease, fade } = useMotionConfig();

  return (
    <div className={className}>
      <AnimatePresence mode="popLayout">
        {childrenArray.map((child, index) => (
          <motion.div
            key={index}
            initial={fade.initial}
            animate={fade.animate}
            exit={reduce ? { opacity: 0 } : fade.exit}
            transition={{
              duration,
              ease,
            }}
          >
            {child}
          </motion.div>
        ))}
      </AnimatePresence>
    </div>
  );
};

/**
 * 单个消息的动画包装器
 */
interface AnimatedMessageProps {
  children: React.ReactNode;
  isNew?: boolean;
  delay?: number;
}

export const AnimatedMessage = memo(
  ({ children, isNew = false, delay = 0 }: AnimatedMessageProps) => {
    const { reduce, duration, ease, fade } = useMotionConfig();

    return (
      <motion.div
        initial={isNew ? fade.initial : false}
        animate={fade.animate}
        transition={{
          duration,
          delay: reduce ? 0 : delay,
          ease,
        }}
      >
        {children}
      </motion.div>
    );
  }
);

AnimatedMessage.displayName = "AnimatedMessage";

/**
 * 交错动画容器
 */
interface StaggerContainerProps {
  children: React.ReactNode;
  className?: string;
  staggerDelay?: number;
}

export const StaggerContainer: React.FC<StaggerContainerProps> = ({
  children,
  className,
  staggerDelay = 0.05,
}) => {
  const { reduce, duration, ease } = useMotionConfig();

  return (
    <motion.div
      className={className}
      initial="hidden"
      animate="visible"
      variants={{
        hidden: { opacity: 0 },
        visible: {
          opacity: 1,
          transition: {
            duration,
            ease,
            staggerChildren: reduce ? 0 : staggerDelay,
          },
        },
      }}
    >
      {children}
    </motion.div>
  );
};

/**
 * 交错动画子项
 */
interface StaggerItemProps {
  children: React.ReactNode;
  className?: string;
}

export const StaggerItem: React.FC<StaggerItemProps> = ({ children, className }) => {
  const { reduce } = useMotionConfig();

  return (
    <motion.div
      className={className}
      variants={{
        hidden: reduce ? { opacity: 0 } : {
          opacity: 0,
          y: 8
        },
        visible: {
          opacity: 1,
          y: 0,
          transition: {
            duration: reduce ? DURATION.reduced : DURATION.message,
            ease: EASE_OUT,
          },
        },
      }}
    >
      {children}
    </motion.div>
  );
};

export default AnimatedMessageList;
