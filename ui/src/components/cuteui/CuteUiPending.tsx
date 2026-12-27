export function CuteUiPending() {
  return (
    <div
      className="cute-ui-pending my-3"
      role="status"
      aria-live="polite"
      data-cute-ui-pending
    >
      <div className="cute-ui-pending-lines" aria-hidden="true">
        <span className="cute-skeleton cute-ui-pending-title" />
        <span className="cute-skeleton cute-ui-pending-line" />
        <span className="cute-skeleton cute-ui-pending-line is-short" />
      </div>
      <span className="cute-ui-pending-copy">正在准备界面…</span>
    </div>
  );
}
