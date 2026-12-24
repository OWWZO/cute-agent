import { useEffect, useState } from "react";
import { useReducedMotion } from "motion/react";

export function useProductFlight() {
  const reduced = useReducedMotion();
  const [enabled, setEnabled] = useState(false);
  useEffect(() => {
    if (reduced) {
      setEnabled(false);
      return;
    }
    const query = window.matchMedia("(min-width: 821px) and (min-height: 760px) and (prefers-reduced-motion: no-preference)");
    const sync = () => setEnabled(query.matches);
    sync();
    query.addEventListener("change", sync);
    return () => query.removeEventListener("change", sync);
  }, [reduced]);
  return enabled;
}
