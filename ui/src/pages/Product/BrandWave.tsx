import { useLayoutEffect, useRef, type RefObject } from "react";
import { motion, useMotionTemplate, useMotionValue, useReducedMotion, useScroll, useTransform } from "motion/react";

type BrandWaveProps = {
  container: RefObject<HTMLDivElement | null>;
  animated: boolean;
};

export function BrandWave({ container, animated }: BrandWaveProps) {
  const origin = useRef<HTMLDivElement>(null);
  const reduced = useReducedMotion();
  const { scrollY } = useScroll({ container });
  const flight = useMotionValue({ dx: 0, dy: 0, scale: 1, distance: 1 });
  const lightX = useMotionValue(28);
  const lightY = useMotionValue(16);
  const reflection = useMotionTemplate`radial-gradient(circle at ${lightX}% ${lightY}%, color-mix(in srgb, var(--paper) 46%, transparent), transparent 33%)`;

  useLayoutEffect(() => {
    if (!animated) return;
    const start = origin.current;
    const end = document.querySelector<HTMLElement>(".product-brand .product-orb");
    const root = container.current;
    if (!start || !end || !root || reduced) return;
    function measure() {
      if (!start || !end || !root) return;
      const stage = start.closest<HTMLElement>(".product-hero");
      if (!stage) return;
      const from = start.getBoundingClientRect();
      const to = end.getBoundingClientRect();
      const stageTop = stage.getBoundingClientRect().top;
      const bar = document.querySelector<HTMLElement>(".product-bar")?.getBoundingClientRect().height ?? 64;
      const originInHero = from.top + from.height / 2 - stageTop;
      const distance = Math.max(240, stage.offsetHeight * 0.72);
      flight.set({
        dx: to.left + to.width / 2 - (from.left + from.width / 2),
        dy: to.top + to.height / 2 - bar + distance - originInHero,
        scale: to.width / from.width,
        distance,
      });
    }
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(root);
    observer.observe(start);
    return () => observer.disconnect();
  }, [animated, container, flight, reduced]);

  const progress = useTransform(() => Math.min(1, Math.max(0, scrollY.get() / flight.get().distance)));
  const flightProgress = useTransform(progress, [0.04, 1], [0, 1]);
  const horizontal = useTransform(() => flight.get().dx * flightProgress.get());
  const vertical = useTransform(() => flight.get().dy * flightProgress.get());
  const scale = useTransform(() => 1 + (flight.get().scale - 1) * flightProgress.get());
  const landing = useTransform(flightProgress, [0.72, 0.94], [1, 0]);
  const silkOpacity = useTransform(progress, [0, 0.38], [1, 0]);
  const silkScale = useTransform(progress, [0, 0.5], [1, 0.92]);

  return (
    <div className="product-wave" aria-hidden="true">
      <div className="product-wave-clip">
        <motion.div className="product-silk" style={animated ? { opacity: silkOpacity, scale: silkScale } : { opacity: 1, scale: 1 }}>
          <div />
        </motion.div>
      </div>
      <div ref={origin} className="product-origin">
        <motion.div className="product-orb product-flight" style={animated ? { x: horizontal, y: vertical, scale, opacity: landing } : { x: 0, y: 0, scale: 1, opacity: 1 }}
            onPointerMove={event => {
              const rect = event.currentTarget.getBoundingClientRect();
              lightX.set((event.clientX - rect.left) / rect.width * 100);
              lightY.set((event.clientY - rect.top) / rect.height * 100);
            }}
            onPointerLeave={() => { lightX.set(28); lightY.set(16); }}>
          <motion.div style={{ background: reduced ? undefined : reflection }} />
        </motion.div>
      </div>
    </div>
  );
}
