/**
 * The mouse wheel over a number box the cursor is in scrolls the page; it never changes the number
 * (owner, 15 Nov 2026: scrolling the bill's review changed a sale price). The browser steps the value
 * only while the box has focus, so it loses focus as the wheel turns over it, everywhere at once.
 */
export function installWheelNumbers(): void {
  document.addEventListener('wheel', (e) => {
    const box = document.activeElement;
    if (box instanceof HTMLInputElement && box.type === 'number' && e.target === box) box.blur();
  }, { passive: true, capture: true });
}
