import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from "react";
import { motion, useMotionTemplate, useMotionValue, useReducedMotion, useScroll, useTransform } from "motion/react";

type BrandWaveProps = {
  container: RefObject<HTMLDivElement | null>;
  pinned: boolean;
};

export function useProductPinned() {
  const reduced = useReducedMotion();
  const [pinned, setPinned] = useState(false);
  useEffect(() => {
    if (reduced) {
      setPinned(false);
      return;
    }
    const query = window.matchMedia("(min-width: 821px) and (min-height: 760px) and (prefers-reduced-motion: no-preference)");
    const sync = () => setPinned(query.matches);
    sync();
    query.addEventListener("change", sync);
    return () => query.removeEventListener("change", sync);
  }, [reduced]);
  return pinned;
}

export function BrandWave({ container, pinned }: BrandWaveProps) {
  const origin = useRef<HTMLDivElement>(null);
  const reduced = useReducedMotion();
  const { scrollY } = useScroll({ container });
  const flight = useMotionValue({ dx: 0, dy: 0, scale: 1, pinEnd: 1 });
  const lightX = useMotionValue(28);
  const lightY = useMotionValue(16);
  const reflection = useMotionTemplate`radial-gradient(circle at ${lightX}% ${lightY}%, color-mix(in srgb, var(--paper) 46%, transparent), transparent 33%)`;

  useLayoutEffect(() => {
    if (!pinned) return;
    const start = origin.current;
    const end = document.querySelector<HTMLElement>(".product-brand .product-orb");
    const root = container.current;
    if (!start || !end || !root || reduced) return;
    function measure() {
      if (!start || !end || !root) return;
      const stage = start.closest<HTMLElement>(".product-hero");
      const overview = start.closest<HTMLElement>(".product-overview");
      if (!stage || !overview) return;
      const from = start.getBoundingClientRect();
      const to = end.getBoundingClientRect();
      const stageRect = stage.getBoundingClientRect();
      flight.set({
        dx: to.left + to.width / 2 - (stageRect.left + stageRect.width / 2),
        dy: to.top + to.height / 2 - (from.top + from.height / 2),
        scale: to.width / from.width,
        pinEnd: Math.max(1, overview.offsetHeight - stage.offsetHeight),
      });
    }
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(root);
    observer.observe(start);
    return () => observer.disconnect();
  }, [container, flight, pinned, reduced]);

  const progress = useTransform(() => Math.min(1, Math.max(0, scrollY.get() / flight.get().pinEnd)));
  const flightProgress = useTransform(progress, [0.16, 1], [0, 1]);
  const horizontal = useTransform(() => flight.get().dx * flightProgress.get() ** 1.25);
  const vertical = useTransform(() => flight.get().dy * flightProgress.get());
  const scale = useTransform(() => 1 + (flight.get().scale - 1) * flightProgress.get());
  const landing = useTransform(flightProgress, [0.9, 1], [1, 0]);
  const silkOpacity = useTransform(progress, [0, 0.38], [1, 0]);
  const silkScale = useTransform(progress, [0, 0.5], [1, 0.92]);

  return (
    <div className="product-wave" aria-hidden="true">
      <motion.div className="product-silk" style={pinned ? { opacity: silkOpacity, scale: silkScale } : undefined}>
        <div />
      </motion.div>
      <div ref={origin} className="product-origin">
        <motion.div className="product-orb product-flight" style={pinned ? { x: horizontal, y: vertical, scale, opacity: landing } : undefined}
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
