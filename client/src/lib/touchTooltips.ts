/**
 * `data-tooltip` labels on touch screens. With a mouse the label shows on hover (index.css); a
 * phone has no hover, so pressing and holding the button shows it instead, the way Android and
 * iOS label their icon buttons. That long press doesn't also press the button; a normal tap still
 * does. Installed once, for the whole app.
 */
const HOLD_MS = 450;
const SHOW_MS = 1500;
/** A finger that moves this far is scrolling, not holding. */
const MOVE_PX = 10;

export function installTouchTooltips(): void {
  let holdTimer = 0;
  let hideTimer = 0;
  let start: { x: number; y: number } | null = null;
  let shown: HTMLElement | null = null;
  // The button whose label a long press just showed: the click the browser may send when the
  // finger lifts is swallowed, so holding to read the label never opens anything.
  let swallow: { el: HTMLElement; until: number } | null = null;

  const hide = () => {
    window.clearTimeout(hideTimer);
    shown?.classList.remove('tip-on');
    shown = null;
  };
  const stopHold = () => {
    window.clearTimeout(holdTimer);
    holdTimer = 0;
    start = null;
  };

  document.addEventListener('pointerdown', (e) => {
    if (e.pointerType !== 'touch') return;
    hide();
    stopHold();
    const el = (e.target as Element | null)?.closest<HTMLElement>('[data-tooltip]');
    if (!el?.dataset.tooltip) return;
    start = { x: e.clientX, y: e.clientY };
    holdTimer = window.setTimeout(() => {
      holdTimer = 0;
      shown = el;
      el.classList.add('tip-on');
    }, HOLD_MS);
  }, { passive: true });

  document.addEventListener('pointermove', (e) => {
    if (start && Math.hypot(e.clientX - start.x, e.clientY - start.y) > MOVE_PX) stopHold();
  }, { passive: true });

  const release = () => {
    stopHold();
    if (!shown) return;
    swallow = { el: shown, until: Date.now() + 600 };
    hideTimer = window.setTimeout(hide, SHOW_MS);
  };
  document.addEventListener('pointerup', release);
  document.addEventListener('pointercancel', release);

  // Capture phase, so it runs before React's own click handling.
  document.addEventListener('click', (e) => {
    if (swallow && Date.now() < swallow.until && swallow.el.contains(e.target as Node)) {
      e.preventDefault();
      e.stopPropagation();
    }
    swallow = null;
  }, true);

  // No "copy / select" menu over the label.
  document.addEventListener('contextmenu', (e) => {
    if ((holdTimer || shown) && (e.target as Element | null)?.closest?.('[data-tooltip]')) e.preventDefault();
  });
}
