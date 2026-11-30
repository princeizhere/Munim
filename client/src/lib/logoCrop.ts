/**
 * The square a shop logo is cut from (Settings, owner 26 Nov 2026), in the photo's own pixels.
 *
 * The crop window shows the photo inside a square "stage" whose side is the photo's long side, the
 * photo centred in it. The frame lives in that stage, so it can reach past a wide photo's top and
 * bottom (that part comes out white): a square frame as big as the stage holds the whole photo.
 * Kept in photo pixels, the frame is the same whatever size the window is drawn at.
 */
export interface Photo { w: number; h: number }
export interface Frame { x: number; y: number; s: number }

/** The stage's side, in photo pixels: the photo's long side. */
export const stageOf = (p: Photo) => Math.max(p.w, p.h);

/** The smallest frame: 8% of the stage, and never under 16 photo pixels (a tiny photo). */
export const minSide = (p: Photo) => Math.min(stageOf(p), Math.max(16, stageOf(p) * 0.08));

/** The frame kept to a size it can have and inside the stage. */
export function clampFrame(f: Frame, p: Photo): Frame {
  const L = stageOf(p);
  const s = Math.min(L, Math.max(minSide(p), f.s));
  return { s, x: Math.min(L - s, Math.max(0, f.x)), y: Math.min(L - s, Math.max(0, f.y)) };
}

/** Where it starts: a square as big as the photo's short side, in the middle (a square photo: all of it). */
export function startFrame(p: Photo): Frame {
  const L = stageOf(p);
  const s = Math.min(p.w, p.h);
  return clampFrame({ x: (L - s) / 2, y: (L - s) / 2, s }, p);
}

/** The whole photo in the frame (a wide one with white above and below). */
export function wholePhoto(p: Photo): Frame {
  return { x: 0, y: 0, s: stageOf(p) };
}

/** The same size, moved to the middle. */
export function centred(f: Frame, p: Photo): Frame {
  const L = stageOf(p);
  return clampFrame({ x: (L - f.s) / 2, y: (L - f.s) / 2, s: f.s }, p);
}

/** Bigger or smaller to side `s`, around its middle. */
export function resized(f: Frame, s: number, p: Photo): Frame {
  const cx = f.x + f.s / 2;
  const cy = f.y + f.s / 2;
  const L = stageOf(p);
  const side = Math.min(L, Math.max(minSide(p), s));
  return clampFrame({ x: cx - side / 2, y: cy - side / 2, s: side }, p);
}

export type Corner = 'tl' | 'tr' | 'bl' | 'br';

/**
 * A corner pulled to (px, py): the frame stays square and the opposite corner (ax, ay) stays put;
 * it grows only as far as the stage lets it on that side.
 */
export function pulledCorner(corner: Corner, ax: number, ay: number, px: number, py: number, p: Photo): Frame {
  const L = stageOf(p);
  const left = corner === 'tl' || corner === 'bl';
  const top = corner === 'tl' || corner === 'tr';
  // How far it can grow from the fixed corner towards the pulled one.
  const room = Math.min(left ? ax : L - ax, top ? ay : L - ay);
  const s = Math.min(room, Math.max(minSide(p), Math.max(Math.abs(px - ax), Math.abs(py - ay))));
  return { s, x: left ? ax - s : ax, y: top ? ay - s : ay };
}

/** The frame's square of the photo, in the photo's pixels (it can start before 0 or end past the photo). */
export function sourceSquare(f: Frame, p: Photo) {
  const L = stageOf(p);
  return { x: f.x - (L - p.w) / 2, y: f.y - (L - p.h) / 2, size: f.s };
}
