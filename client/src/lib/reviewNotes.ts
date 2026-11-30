/** Notes and pack sizes as the review tables show them (ReviewTable). */

/**
 * A reader's note, short and in plain words: "2 × ₹244.65 = ₹489.30, but the amount is ₹11,743.20"
 * reads "Amount doesn't match qty × price: check it".
 */
export function shortNote(note: string): string {
  const n = note.trim();
  if (!n) return '';
  if (/=.*but the amount is|amount (doesn'?t|does not) match|×.*amount/i.test(n)) return 'Amount doesn\'t match qty × price: check it';
  if (/\b\d+\s*[A-Za-z]{1,6}\s*=\s*\d+\s*(pieces|pcs)/i.test(n)) return n.replace(/\s*\(.*\)\s*$/, '');
  return n.length > 70 ? `${n.slice(0, 68)}…` : n;
}

/** A row's notes as one short line. */
export const notesText = (notes: string[]): string => [...new Set(notes.map(shortNote).filter(Boolean))].join(' · ');

/** "2 CS (48 pcs)": a billed qty in packs of `pack` pieces. */
export function packText(qty: number, unit: string, pack: number | undefined): string | null {
  if (!pack || !(pack > 1) || !(qty > 0)) return null;
  const pcs = Math.round(qty * pack * 1000) / 1000;
  return `${qty.toLocaleString('en-IN')} ${unit || 'CS'} (${pcs.toLocaleString('en-IN')} pcs)`;
}

/**
 * Prices against the MRP (owner, 14 Nov 2026: "never be able to add the sales price or cost price more
 * than the MRP"), counted per piece: a line billed in cases of `pack` pieces may cost up to MRP × pack
 * per case. With no pack, the limit is the MRP itself.
 */
const num = (v: unknown): number => {
  const n = typeof v === 'number' ? v : Number(String(v ?? '').replace(/,/g, '').trim());
  return Number.isFinite(n) ? n : 0;
};
/** A price as typed or read: a number, or 0 for none. */
export const priceOf = num;
/** The pieces per billed unit, or 1 when the bill shows none. */
export const packOf = (pack: unknown): number => { const n = num(pack); return n > 1 ? n : 1; };
/** The most a billed unit may cost or sell for: MRP × pack; 0 when there's no MRP. */
export const mrpLimit = (mrp: unknown, pack: unknown): number => {
  const m = num(mrp);
  return m > 0 ? Math.round(m * packOf(pack) * 100) / 100 : 0;
};
/** The unit a line in packs is billed in: a case, never a piece ("PC" read off a 1 CS = 24 line reads CS). */
const packUnit = (unit: string): string => {
  const u = unit.trim();
  return !u || /^(pc|pcs|piece|pieces|nos?|n)$/i.test(u) ? 'CS' : u;
};
/** A price above its MRP (per piece), or null: "Above MRP (₹280 a piece)", "Above MRP (₹6,720 a CS)". */
export function aboveMrpText(price: unknown, mrp: unknown, pack: unknown, unit: string): string | null {
  const p = num(price);
  const limit = mrpLimit(mrp, pack);
  if (!(p > 0) || !(limit > 0) || p <= limit + 0.005) return null;
  const rs = (n: number) => `₹${n.toLocaleString('en-IN', { maximumFractionDigits: 2 })}`;
  return packOf(pack) > 1 ? `Above MRP (${rs(limit)} a ${packUnit(unit)})` : `Above MRP (${rs(num(mrp))} a piece)`;
}
/** "per CS" under a price box on a line billed in packs, so the price is typed per case. */
export const perUnitText = (unit: string, pack: unknown): string | null =>
  (packOf(pack) > 1 ? `per ${packUnit(unit)}` : null);
