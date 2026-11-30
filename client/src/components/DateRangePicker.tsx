import { useEffect, useMemo, useState, type CSSProperties } from 'react';
import { createPortal } from 'react-dom';
import { CalendarDays, ChevronDown, ChevronLeft, ChevronRight, RotateCcw, X } from 'lucide-react';

import {
  addDays,
  endOfMonth,
  fmtDay,
  formatRange,
  monthGrid,
  parseIsoDate,
  PRESETS,
  presetFor,
  startOfMonth,
  toIsoDate,
  WEEKDAYS,
  type DateRange,
} from '../lib/dateRange';

/**
 * A themed date-range picker: a button that opens a calendar in a window in the middle of the
 * screen, over the blurred page (as the app's other pop-ups). Click a start date, then an end date
 * (or "Just <day>" after one click for a single day). Quick picks cover the usual ranges, and
 * Clear goes back to today.
 */

// ── Component ───────────────────────────────────────────────────────────────

interface Props {
  value: DateRange;
  onChange: (range: DateRange) => void;
  /** Latest selectable day (default: today). */
  max?: string;
  ariaLabel?: string;
  buttonStyle?: CSSProperties;
  buttonClassName?: string;
}

const PANEL_WIDTH = 360;
/** The backdrop the window sits on, as the app's other pop-ups. */
const BACKDROP: CSSProperties = {
  position: 'fixed', inset: 0, zIndex: 60, display: 'flex', alignItems: 'center', justifyContent: 'center',
  padding: 16, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
};

export default function DateRangePicker({ value, onChange, max, ariaLabel = 'Date range', buttonStyle, buttonClassName = '' }: Props) {
  const maxDay = max ?? toIsoDate(new Date());
  const [open, setOpen] = useState(false);

  // Draft selection while the calendar is open.
  const [start, setStart] = useState<string | null>(null);
  const [end, setEnd] = useState<string | null>(null);
  const [hover, setHover] = useState<string | null>(null);
  const [viewMonth, setViewMonth] = useState(startOfMonth(value.to));

  const openPanel = () => {
    setStart(value.from);
    setEnd(value.to);
    setHover(null);
    setViewMonth(startOfMonth(value.to));
    setOpen(true);
  };

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [open]);

  const apply = (r: DateRange) => {
    // The range already shown: nothing to read again.
    if (r.from !== value.from || r.to !== value.to) onChange(r);
    setOpen(false);
  };

  const pickDay = (day: string) => {
    if (day > maxDay) return;
    if (!start || end) {
      // Start a new range.
      setStart(day);
      setEnd(null);
      return;
    }
    // Second click finishes the range (either order).
    apply(day < start ? { from: day, to: start } : { from: start, to: day });
  };

  const days = useMemo(() => monthGrid(viewMonth), [viewMonth]);
  const todayIso = toIsoDate(new Date());
  const canGoNext = startOfMonth(addDays(endOfMonth(viewMonth), 1)) <= startOfMonth(maxDay);
  const viewLabel = parseIsoDate(viewMonth).toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });

  // Range shown on the grid: the finished draft, or start → hovered day while picking.
  const lo = start && !end && hover ? (hover < start ? hover : start) : start;
  const hi = start && !end && hover ? (hover < start ? start : hover) : end ?? start;

  const activePreset = presetFor(value);
  const pickClass = 'px-1 py-2 rounded-xl text-xs font-semibold text-center whitespace-nowrap transition-colors border';

  return (
    <>
      <button
        type="button"
        aria-label={ariaLabel}
        aria-haspopup="dialog"
        aria-expanded={open}
        onClick={openPanel}
        className={`flex items-center justify-between gap-2 text-left ${buttonClassName}`}
        style={buttonStyle}
      >
        <span className="flex items-center gap-2 min-w-0">
          <CalendarDays size={14} className="shrink-0" />
          <span className="truncate">{formatRange(value)}</span>
        </span>
        <ChevronDown size={14} className={`shrink-0 text-outline transition-transform duration-150 ${open ? 'rotate-180' : ''}`} />
      </button>

      {open && createPortal(
        // A press on the blurred page around the window closes it.
        <div style={BACKDROP} onMouseDown={(e) => { if (e.target === e.currentTarget) setOpen(false); }}>
          <div
            role="dialog"
            aria-modal="true"
            aria-label="Choose dates"
            style={{ width: PANEL_WIDTH, maxWidth: '100%', maxHeight: 'calc(100vh - 32px)' }}
            className="rounded-2xl bg-white border border-outline-variant/40 shadow-[0_24px_64px_-16px_rgba(41,38,27,0.30)] animate-[slideIn_0.12s_ease-out] overflow-y-auto overscroll-contain"
          >
            <div className="flex items-center justify-between px-4 pt-4">
              <div className="text-base font-bold text-on-surface">Choose dates</div>
              <button
                type="button"
                onClick={() => setOpen(false)}
                aria-label="Close"
                className="w-8 h-8 -mr-1 rounded-lg flex items-center justify-center text-outline hover:text-on-surface hover:bg-surface-container-high"
              >
                <X size={18} />
              </button>
            </div>

            {/* Quick picks, three equal buttons to a row; the last one, Clear, goes back to today. */}
            <div className="grid grid-cols-3 gap-2 px-4 pt-3">
              {PRESETS.map((p) => {
                const active = activePreset?.label === p.label;
                return (
                  <button
                    key={p.label}
                    type="button"
                    onClick={() => apply(p.range())}
                    aria-pressed={active}
                    className={`${pickClass} ${active
                      ? 'bg-primary border-primary text-white'
                      : 'bg-white border-outline-variant/60 text-on-surface-variant hover:bg-surface-container-low'}`}
                  >
                    {p.label}
                  </button>
                );
              })}
              <button
                type="button"
                onClick={() => apply({ from: todayIso, to: todayIso })}
                className={`${pickClass} inline-flex items-center justify-center gap-1 bg-surface-container-low border-transparent text-on-surface-variant hover:bg-surface-container-high`}
              >
                <RotateCcw size={12} />
                Clear
              </button>
            </div>

            {/* Calendar */}
            <div className="px-4 pt-3 pb-4">
              <div className="flex items-center justify-between mb-2">
                <button
                  type="button"
                  onClick={() => setViewMonth(startOfMonth(addDays(viewMonth, -1)))}
                  aria-label="Previous month"
                  className="w-8 h-8 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high"
                >
                  <ChevronLeft size={16} />
                </button>
                <div className="text-sm font-bold text-on-surface" aria-live="polite">{viewLabel}</div>
                <button
                  type="button"
                  onClick={() => setViewMonth(startOfMonth(addDays(endOfMonth(viewMonth), 1)))}
                  disabled={!canGoNext}
                  aria-label="Next month"
                  className="w-8 h-8 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high disabled:opacity-30 disabled:cursor-not-allowed"
                >
                  <ChevronRight size={16} />
                </button>
              </div>

              <div className="grid grid-cols-7 mb-1">
                {WEEKDAYS.map((w) => (
                  <div key={w} className="text-center text-[10px] font-semibold text-outline uppercase tracking-wider py-1">{w}</div>
                ))}
              </div>

              <div className="grid grid-cols-7" onMouseLeave={() => setHover(null)}>
                {days.map((day) => {
                  const inMonth = day.slice(0, 7) === viewMonth.slice(0, 7);
                  const disabled = day > maxDay;
                  const isStart = lo !== null && day === lo;
                  const isEnd = hi !== null && day === hi;
                  const inRange = lo !== null && hi !== null && day > lo && day < hi;
                  const isEdge = isStart || isEnd;
                  return (
                    <div
                      key={day}
                      className={`relative py-0.5 ${inRange || (isStart && hi && hi !== lo) || (isEnd && lo && lo !== hi) ? 'bg-primary/10' : ''} ${
                        isStart && hi !== lo ? 'rounded-l-lg' : ''} ${isEnd && hi !== lo ? 'rounded-r-lg' : ''}`}
                    >
                      <button
                        type="button"
                        disabled={disabled}
                        onClick={() => pickDay(day)}
                        onMouseEnter={() => setHover(day)}
                        aria-label={parseIsoDate(day).toLocaleDateString('en-IN', { day: 'numeric', month: 'long', year: 'numeric' })}
                        aria-pressed={isEdge}
                        className={`mx-auto w-9 h-9 rounded-lg text-[13px] tabular-nums transition-colors flex items-center justify-center ${
                          isEdge
                            ? 'bg-primary text-white font-bold'
                            : disabled
                              ? 'text-outline/40 cursor-not-allowed'
                              : `${inMonth ? 'text-on-surface' : 'text-outline/60'} hover:bg-surface-container-high`
                        } ${day === todayIso && !isEdge ? 'ring-1 ring-primary/50 font-semibold' : ''}`}
                      >
                        {Number(day.slice(8))}
                      </button>
                    </div>
                  );
                })}
              </div>

              <div className="flex items-center justify-between gap-2 mt-3 pt-3 border-t border-outline-variant/30">
                <span className="text-xs text-outline min-w-0">
                  {start && !end ? 'Now pick the end date' : 'Pick a start date'}
                </span>
                {start && !end && (
                  <button
                    type="button"
                    onClick={() => apply({ from: start, to: start })}
                    className="shrink-0 px-3 py-1.5 rounded-lg bg-primary text-white text-xs font-semibold hover:bg-primary-light transition-colors"
                  >
                    Just {fmtDay(start, false)}
                  </button>
                )}
              </div>
            </div>
          </div>
        </div>,
        document.body,
      )}
    </>
  );
}
