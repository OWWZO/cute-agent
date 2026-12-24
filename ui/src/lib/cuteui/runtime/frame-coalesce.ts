export interface FrameScheduler {
  request: (callback: () => void) => number;
  cancel: (id: number) => void;
}

const defaultScheduler: FrameScheduler = {
  request: (callback) => requestAnimationFrame(callback),
  cancel: (id) => cancelAnimationFrame(id),
};

/**
 * 高频事件（拖动滑杆等）按帧合并：同一帧内只保留最后一次事件。
 */
export function createFrameCoalescer<A>(
  run: (arg: A) => void,
  scheduler: FrameScheduler = defaultScheduler,
) {
  let pending: { arg: A } | null = null;
  let frame: number | null = null;

  return {
    push(arg: A): void {
      pending = { arg };
      if (frame !== null) return;
      frame = scheduler.request(() => {
        frame = null;
        const next = pending;
        pending = null;
        if (next) run(next.arg);
      });
    },
    cancel(): void {
      if (frame !== null) scheduler.cancel(frame);
      frame = null;
      pending = null;
    },
  };
}
