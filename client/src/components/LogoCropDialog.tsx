import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import { X } from 'lucide-react';
import { cropSquare, drawSquare, loadBitmap } from '../lib/image';
import {
  centred, clampFrame, minSide, pulledCorner, resized, sourceSquare, stageOf, startFrame, wholePhoto,
  type Corner, type Frame, type Photo,
} from '../lib/logoCrop';
import { savePrintLook } from './OrderShared';

/** The saved logo's side, in pixels (the server keeps it as sent). */
const OUT = 512;
const BAND = '#bd5733';
const CORNERS: Corner[] = ['tl', 'tr', 'bl', 'br'];

type Drag = { kind: 'move'; dx: number; dy: number } | { kind: 'corner'; corner: Corner; ax: number; ay: number };

/**
 * Adjust logo (Settings, owner 26 Nov 2026): before a shop logo is saved, the owner puts a square frame
 * on the part of the photo that is the logo, as Instagram does for a profile photo. A photo of a logo on
 * paper on a table came out tiny in the bill's small square; now only what's in the frame is saved.
 * <p>
 * Drag the frame to move it (or tap the photo to bring it there); pull a corner, use Size, scroll or the
 * keyboard (arrows move, + and − resize) to change its size. Whole photo puts all of it in the frame (a
 * wide photo gets white above and below); Centre moves it to the middle. As it moves, the logo is drawn
 * where Munim shows it: a bill's header, the top bar, a printed receipt. Save cuts the frame's square as
 * a 512 × 512 picture on white and hands it to `onSave`, which uploads it; the window stays open (Save
 * off) until that's done, and stays open if it fails.
 */
export default function LogoCropDialog({ file, firmName, firmAddress, onClose, onSave }: {
  file: File;
  firmName: string;
  firmAddress?: string | null;
  onClose: () => void;
  onSave: (logo: File) => Promise<void>;
}) {
  const [bitmap, setBitmap] = useState<ImageBitmap | HTMLImageElement | null>(null);
  const [failed, setFailed] = useState(false);
  const [frame, setFrame] = useState<Frame | null>(null);
  const [saving, setSaving] = useState(false);
  const stageRef = useRef<HTMLDivElement>(null);
  const [side, setSide] = useState(0); // the stage's width on screen
  const drag = useRef<Drag | null>(null);
  const [dragging, setDragging] = useState(false);
  const previews = useRef<(HTMLCanvasElement | null)[]>([]);

  const shownPhoto = useRef<HTMLCanvasElement>(null);

  useEffect(() => {
    let live = true;
    loadBitmap(file)
      .then((b) => {
        if (!live) return;
        setBitmap(b);
        setFrame(startFrame({ w: b.width, h: b.height }));
      })
      .catch(() => { if (live) setFailed(true); });
    return () => { live = false; };
  }, [file]);

  // The photo on the stage: drawn once from the decoded picture (up to 1,600 px on its long side).
  useEffect(() => {
    const c = shownPhoto.current;
    if (!c || !bitmap) return;
    const scale = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height));
    c.width = Math.max(1, Math.round(bitmap.width * scale));
    c.height = Math.max(1, Math.round(bitmap.height * scale));
    c.getContext('2d')?.drawImage(bitmap, 0, 0, c.width, c.height);
  }, [bitmap, side]);

  useLayoutEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const measure = () => setSide(el.clientWidth);
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, [bitmap]);

  const photo: Photo | null = bitmap ? { w: bitmap.width, h: bitmap.height } : null;
  const L = photo ? stageOf(photo) : 1;
  const k = side / L; // screen pixels per photo pixel

  // The previews follow the frame.
  useEffect(() => {
    if (!bitmap || !frame || !photo) return;
    const square = sourceSquare(frame, photo);
    previews.current.forEach((c) => { if (c) drawSquare(c, bitmap, square); });
  });

  const close = () => { if (!saving) onClose(); };

  /** The pointer's place on the stage, in photo pixels. */
  const at = (e: PointerEvent) => {
    const r = stageRef.current!.getBoundingClientRect();
    return { x: (e.clientX - r.left) / k, y: (e.clientY - r.top) / k };
  };

  const onDown = (e: PointerEvent<HTMLDivElement>) => {
    if (!photo || !frame || saving) return;
    const p = at(e);
    const corner = (e.target as HTMLElement).dataset.corner as Corner | undefined;
    if (corner) {
      drag.current = {
        kind: 'corner', corner,
        ax: corner === 'tl' || corner === 'bl' ? frame.x + frame.s : frame.x,
        ay: corner === 'tl' || corner === 'tr' ? frame.y + frame.s : frame.y,
      };
    } else {
      const inside = p.x >= frame.x && p.x <= frame.x + frame.s && p.y >= frame.y && p.y <= frame.y + frame.s;
      // A tap outside the frame brings it there.
      const f = inside ? frame : clampFrame({ x: p.x - frame.s / 2, y: p.y - frame.s / 2, s: frame.s }, photo);
      if (!inside) setFrame(f);
      drag.current = { kind: 'move', dx: p.x - f.x, dy: p.y - f.y };
    }
    e.currentTarget.setPointerCapture(e.pointerId);
    setDragging(true);
  };

  const onMove = (e: PointerEvent<HTMLDivElement>) => {
    const d = drag.current;
    if (!d || !photo || !frame) return;
    const p = at(e);
    setFrame(d.kind === 'move'
      ? clampFrame({ x: p.x - d.dx, y: p.y - d.dy, s: frame.s }, photo)
      : pulledCorner(d.corner, d.ax, d.ay, p.x, p.y, photo));
  };

  const onUp = () => { drag.current = null; setDragging(false); };

  // Scroll on the photo: bigger or smaller. (Not React's onWheel: it can't stop the page scrolling.)
  useEffect(() => {
    const el = stageRef.current;
    if (!el || !bitmap) return;
    const p = { w: bitmap.width, h: bitmap.height };
    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      setFrame((f) => (f ? resized(f, f.s * (e.deltaY < 0 ? 1.05 : 0.95), p) : f));
    };
    el.addEventListener('wheel', onWheel, { passive: false });
    return () => el.removeEventListener('wheel', onWheel);
  }, [bitmap]);

  const onKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (!photo || !frame) return;
    const step = L * 0.02;
    const moves: Record<string, [number, number]> = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
    if (moves[e.key]) {
      e.preventDefault();
      setFrame(clampFrame({ x: frame.x + moves[e.key][0], y: frame.y + moves[e.key][1], s: frame.s }, photo));
    } else if (e.key === '+' || e.key === '=' || e.key === '-' || e.key === '_') {
      e.preventDefault();
      setFrame(resized(frame, frame.s * (e.key === '+' || e.key === '=' ? 1.05 : 0.95), photo));
    }
  };

  const save = async () => {
    if (!bitmap || !frame || !photo || saving) return;
    setSaving(true);
    try {
      await onSave(await cropSquare(bitmap, sourceSquare(frame, photo), OUT));
    } catch {
      // onSave says what went wrong; the frame stays as it was, to try again.
      setSaving(false);
    }
  };

  const percent = frame ? Math.round((frame.s / L) * 1000) / 10 : 100;
  const minPercent = photo ? Math.ceil((minSide(photo) / L) * 1000) / 10 : 8;
  const preview = (i: number) => (c: HTMLCanvasElement | null) => { previews.current[i] = c; };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-labelledby="logo-crop-title"
      onMouseDown={close}
      onKeyDown={(e) => { if (e.key === 'Escape') close(); }}
      className="overflow-y-auto"
      style={{
        position: 'fixed', inset: 0, zIndex: 60, display: 'flex', alignItems: 'center', justifyContent: 'center', padding: 16,
        background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-3xl my-auto"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', padding: 20 }}
      >
        <div className="flex items-center justify-between">
          <h3 id="logo-crop-title" className="text-lg font-bold text-on-surface m-0">Adjust logo</h3>
          <button onClick={close} disabled={saving} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        <p className="text-[12.5px] text-outline mt-0.5 mb-4">
          Drag the box onto your logo. Pull a corner, or use Size, to make it bigger or smaller.
        </p>

        {failed ? (
          <div className="py-10 text-center text-sm text-red-600">Couldn't open that picture. Pick another one.</div>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-[minmax(0,1fr)_220px] gap-5 items-start">
            <div className="min-w-0">
              <div
                ref={stageRef}
                data-testid="logo-crop-stage"
                onPointerDown={onDown}
                onPointerMove={onMove}
                onPointerUp={onUp}
                onPointerCancel={onUp}
                className="relative w-full aspect-square overflow-hidden rounded-[14px] select-none"
                style={{ background: 'var(--surface-2)', touchAction: 'none' }}
              >
                {photo && frame && side > 0 && (
                  <>
                    <canvas
                      ref={shownPhoto}
                      aria-hidden
                      className="absolute pointer-events-none"
                      style={{ left: ((L - photo.w) / 2) * k, top: ((L - photo.h) / 2) * k, width: photo.w * k, height: photo.h * k }}
                    />
                    <div
                      data-testid="logo-crop-frame"
                      tabIndex={0}
                      role="group"
                      aria-label="Logo box: arrow keys move it, + and − change its size"
                      onKeyDown={onKey}
                      className="absolute cursor-move outline-2 outline-white focus-visible:outline-primary"
                      style={{
                        left: frame.x * k, top: frame.y * k, width: frame.s * k, height: frame.s * k,
                        borderRadius: '22%', outlineStyle: 'solid', boxShadow: '0 0 0 9999px rgba(20, 18, 12, 0.55)',
                      }}
                    >
                      {/* Thirds, while it moves */}
                      {dragging && (
                        <div aria-hidden className="absolute inset-0 pointer-events-none" style={{
                          borderRadius: 'inherit',
                          backgroundImage: 'linear-gradient(to right, transparent 33%, rgb(255 255 255 / 0.45) 33% calc(33% + 1px), transparent calc(33% + 1px) 66%, rgb(255 255 255 / 0.45) 66% calc(66% + 1px), transparent calc(66% + 1px)), linear-gradient(to bottom, transparent 33%, rgb(255 255 255 / 0.45) 33% calc(33% + 1px), transparent calc(33% + 1px) 66%, rgb(255 255 255 / 0.45) 66% calc(66% + 1px), transparent calc(66% + 1px))',
                        }} />
                      )}
                      {CORNERS.map((c) => (
                        <span
                          key={c}
                          data-corner={c}
                          aria-hidden
                          className="absolute w-[22px] h-[22px] rounded-full bg-white"
                          style={{
                            boxShadow: '0 1px 4px rgba(0,0,0,0.35)',
                            left: c.endsWith('l') ? -11 : undefined, right: c.endsWith('r') ? -11 : undefined,
                            top: c.startsWith('t') ? -11 : undefined, bottom: c.startsWith('b') ? -11 : undefined,
                            cursor: c === 'tl' || c === 'br' ? 'nwse-resize' : 'nesw-resize',
                          }}
                        />
                      ))}
                    </div>
                  </>
                )}
                {!photo && <div className="absolute inset-0 grid place-items-center text-sm text-outline">Opening…</div>}
              </div>
              <div className="flex items-center gap-3 mt-3">
                <label htmlFor="logo-crop-size" className="text-xs font-semibold text-outline uppercase tracking-wider">Size</label>
                <input
                  id="logo-crop-size"
                  type="range"
                  min={minPercent}
                  max={100}
                  step={0.5}
                  value={percent}
                  disabled={!photo}
                  onChange={(e) => { if (photo && frame) setFrame(resized(frame, (Number(e.target.value) / 100) * L, photo)); }}
                  className="flex-1 accent-primary"
                />
              </div>
              <div className="flex gap-2 mt-2.5">
                {[
                  { label: 'Whole photo', act: () => photo && setFrame(wholePhoto(photo)) },
                  { label: 'Centre', act: () => photo && frame && setFrame(centred(frame, photo)) },
                ].map((b) => (
                  <button
                    key={b.label}
                    type="button"
                    onClick={b.act}
                    disabled={!photo}
                    className="text-xs font-semibold px-2.5 py-1.5 rounded-full border border-outline-variant bg-white text-on-surface-variant hover:bg-surface-container-low"
                  >
                    {b.label}
                  </button>
                ))}
              </div>
            </div>

            {/* Where the logo shows in Munim, drawn from the frame as it moves. */}
            <div className="grid gap-3" data-testid="logo-crop-previews">
              <div>
                <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.06em] mb-1.5">On a bill</div>
                <div className="rounded-[14px] p-3.5 text-white flex items-center gap-2.5" style={{ background: BAND }}>
                  <canvas ref={preview(0)} width={138} height={138} data-testid="logo-preview-bill"
                    className="w-[46px] h-[46px] rounded-[14px] bg-white shrink-0" />
                  <div className="min-w-0">
                    <div className="text-sm font-bold leading-tight break-words">{firmName}</div>
                    {firmAddress && <div className="text-[10.5px] text-white/85 break-words">{firmAddress}</div>}
                  </div>
                </div>
              </div>
              <div>
                <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.06em] mb-1.5">Top bar</div>
                <div className="rounded-[14px] px-3 py-2.5 bg-white flex items-center gap-2.5" style={{ border: '1px solid var(--line)' }}>
                  <canvas ref={preview(1)} width={96} height={96}
                    className="w-8 h-8 rounded-lg shrink-0" style={{ border: '1px solid var(--line)' }} />
                  <span className="text-[13px] font-semibold text-on-surface truncate">{firmName}</span>
                </div>
              </div>
              <div>
                <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.06em] mb-1.5">Printed receipt</div>
                <div className="rounded-md p-3 bg-white text-center font-mono text-[11px] text-on-surface" style={{ border: '1px dashed var(--color-outline-variant)' }}>
                  <canvas ref={preview(2)} width={156} height={156} className="w-[52px] h-[52px] mx-auto mb-1.5" style={{ filter: 'grayscale(1)' }} />
                  <div className="break-words">{firmName}</div>
                </div>
              </div>
            </div>
          </div>
        )}

        <div className="flex gap-3 mt-5">
          <button
            type="button"
            onClick={close}
            disabled={saving}
            style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1', color: '#56523f' }}
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={() => { void save(); }}
            disabled={!photo || saving}
            style={{
              ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px',
              opacity: !photo || saving ? 0.55 : 1, cursor: !photo || saving ? 'not-allowed' : 'pointer',
            }}
          >
            {saving ? 'Saving…' : 'Save logo'}
          </button>
        </div>
      </div>
    </div>
  );
}
