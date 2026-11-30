import { useRef, type PointerEvent as ReactPointerEvent, type RefObject } from 'react';

/** Back to the sheet's own size (its classes), after a drag set one. */
export function clearSheetSize(el: HTMLElement | null) {
  if (!el) return;
  el.style.height = '';
  el.style.maxHeight = '';
}

/** The sheet at `px` tall, past its classes' own limit (a drag sets it). */
function setSheetHeight(el: HTMLElement, px: number) {
  el.style.maxHeight = 'none';
  el.style.height = `${px}px`;
}

/**
 * A bottom sheet's grab handle. Dragging it up or down resizes the sheet with the finger, up to 95%
 * of the space it opens in (its positioned parent, or the screen for a fixed sheet). Let go below
 * `min` px and it closes; a tap without a drag closes it too. Spread the result on the handle.
 */
export function useSheetDrag(sheet: RefObject<HTMLElement | null>, onClose: () => void, min = 180) {
  const drag = useRef<{ y: number; h: number; moved: boolean } | null>(null);
  /** The last press was a tap, not a drag: the click that follows closes the sheet. */
  const tap = useRef(true);

  const close = () => {
    clearSheetSize(sheet.current);
    onClose();
  };

  return {
    onPointerDown: (e: ReactPointerEvent<HTMLElement>) => {
      const el = sheet.current;
      if (!el) return;
      drag.current = { y: e.clientY, h: el.getBoundingClientRect().height, moved: false };
      e.currentTarget.setPointerCapture(e.pointerId);
    },
    onPointerMove: (e: ReactPointerEvent<HTMLElement>) => {
      const d = drag.current;
      const el = sheet.current;
      if (!d || !el) return;
      const dy = e.clientY - d.y;
      if (!d.moved && Math.abs(dy) < 4) return;
      d.moved = true;
      const room = ((el.offsetParent as HTMLElement | null)?.clientHeight || window.innerHeight) * 0.95;
      setSheetHeight(el, Math.min(room, Math.max(80, d.h - dy)));
    },
    onPointerUp: () => {
      const d = drag.current;
      const el = sheet.current;
      drag.current = null;
      tap.current = !d?.moved;
      if (d?.moved && el && el.getBoundingClientRect().height < min) close();
    },
    onPointerCancel: () => {
      drag.current = null;
    },
    onClick: () => {
      if (tap.current) close();
      tap.current = true;
    },
  };
}
