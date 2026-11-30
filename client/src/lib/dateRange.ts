/**
 * Date-range helpers shared by the date-range picker and the pages that use it.
 * Dates are local calendar days as "YYYY-MM-DD", never UTC, so "today" is the shop's today.
 */

export interface DateRange {
  from: string;
  to: string;
}

// ── Local-date helpers ──────────────────────────────────────────────────────

const pad = (n: number) => String(n).padStart(2, '0');
export const toIsoDate = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
export const parseIsoDate = (iso: string) => {
  const [y, m, d] = iso.split('-').map(Number);
  return new Date(y, m - 1, d);
};
export const addDays = (iso: string, n: number) => {
  const d = parseIsoDate(iso);
  d.setDate(d.getDate() + n);
  return toIsoDate(d);
};
export const startOfMonth = (iso: string) => `${iso.slice(0, 7)}-01`;
export const endOfMonth = (iso: string) => {
  const d = parseIsoDate(startOfMonth(iso));
  return toIsoDate(new Date(d.getFullYear(), d.getMonth() + 1, 0));
};
const minIso = (a: string, b: string) => (a < b ? a : b);

/** The current month so far: 1st → today. */
export const thisMonthRange = (): DateRange => {
  const today = toIsoDate(new Date());
  return { from: startOfMonth(today), to: today };
};

/** The month containing `iso`, cut off at today. */
export const monthRangeOf = (iso: string): DateRange => ({
  from: startOfMonth(iso),
  to: minIso(endOfMonth(iso), toIsoDate(new Date())),
});

export interface Preset {
  label: string;
  range: () => DateRange;
}

export const PRESETS: Preset[] = [
  { label: 'Today', range: () => { const t = toIsoDate(new Date()); return { from: t, to: t }; } },
  { label: 'Yesterday', range: () => { const y = addDays(toIsoDate(new Date()), -1); return { from: y, to: y }; } },
  { label: 'Last 7 days', range: () => { const t = toIsoDate(new Date()); return { from: addDays(t, -6), to: t }; } },
  { label: 'This month', range: thisMonthRange },
  {
    label: 'Last month',
    range: () => {
      const firstOfThis = parseIsoDate(startOfMonth(toIsoDate(new Date())));
      const lastOfPrev = toIsoDate(new Date(firstOfThis.getFullYear(), firstOfThis.getMonth(), 0));
      return { from: startOfMonth(lastOfPrev), to: lastOfPrev };
    },
  },
];

export const presetFor = (r: DateRange) => PRESETS.find((p) => { const x = p.range(); return x.from === r.from && x.to === r.to; });

export const fmtDay = (iso: string, withYear = true) =>
  parseIsoDate(iso).toLocaleDateString('en-IN', withYear ? { day: 'numeric', month: 'short', year: 'numeric' } : { day: 'numeric', month: 'short' });

/** "This month", "22 Oct 2026", or "1 Oct – 22 Oct 2026". */
export function formatRange(r: DateRange): string {
  const preset = presetFor(r);
  if (preset) return preset.label;
  if (r.from === r.to) return fmtDay(r.from);
  const sameYear = r.from.slice(0, 4) === r.to.slice(0, 4);
  return `${fmtDay(r.from, !sameYear)} – ${fmtDay(r.to)}`;
}

/** Always written out in full (for sentences like "No bills from … to …"). */
export function describeRange(r: DateRange): string {
  return r.from === r.to ? `on ${fmtDay(r.from)}` : `from ${fmtDay(r.from)} to ${fmtDay(r.to)}`;
}

export const WEEKDAYS = ['Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa', 'Su'];

/** 6 weeks × 7 days (Monday first) covering the month that starts at `firstIso`. */
export function monthGrid(firstIso: string): string[] {
  const first = parseIsoDate(firstIso);
  const offset = (first.getDay() + 6) % 7; // Monday = 0
  const start = addDays(firstIso, -offset);
  return Array.from({ length: 42 }, (_, i) => addDays(start, i));
}

/** Whole days from `fromIso` to `toIso` (0 when the same day). */
export function daysBetween(fromIso: string, toIso: string): number {
  return Math.round((parseIsoDate(toIso).getTime() - parseIsoDate(fromIso).getTime()) / 86_400_000);
}
