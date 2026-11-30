/**
 * Quantities are decimal (2.5 kg haldi, 0.75 litre oil), up to 3 places. The server refuses
 * more places, 0 or less, and more than QTY_MAX, in the words of qtyProblem below.
 */
export const QTY_DECIMALS = 3;
export const QTY_MAX = 10_000_000;

/** Rounded to 3 places, so sums and steps carry no float noise (0.1 + 0.2 is 0.3). */
export function roundQty(n: number): number {
  return Math.round(n * 1000) / 1000 || 0;
}

const QTY = new Intl.NumberFormat('en-IN', { maximumFractionDigits: QTY_DECIMALS });

/** For display: 2.5, 3, 0.75, 1,200 (no trailing zeros). */
export function formatQty(n: number | null | undefined): string {
  if (n == null || isNaN(n)) return '—';
  return QTY.format(roundQty(n));
}

/**
 * A line's quantity in its unit: "2.5 kg", "3 bag", "12 PC"; just the number without a unit.
 * A product is billed in its own unit, with no conversion; each line keeps the unit it was made in.
 */
export function formatQtyUnit(n: number | null | undefined, unit: string | null | undefined): string {
  const u = unit?.trim();
  return u ? `${formatQty(n)} ${u}` : formatQty(n);
}

/** Longest unit a product or line keeps (the server's columns hold 20 characters). */
export const UNIT_MAX = 20;

/** A product's unit as saved: trimmed, at most 20 characters, blank as PC. */
export function cleanUnit(unit: string | null | undefined): string {
  const u = (unit ?? '').trim().slice(0, UNIT_MAX).trim();
  return u || 'PC';
}

/**
 * Units that are a box of pieces (the server's ProductService.BOX_UNITS, every big unit voice knows:
 * a CART, a PETI, a BORI…): a product in one is "Also sold as piece"; a bill line in one with no count
 * asks how many pieces are in it (owner, 22 Nov 2026).
 */
export const BOX_UNITS = new Set(['BOX', 'BOXES', 'DABBA', 'CASE', 'CASES', 'CS', 'CARTON', 'CARTONS', 'CARTOON', 'CARTOONS',
  'CTN', 'CTNS', 'CART', 'PETI', 'PETTI', 'PETHI', 'BAG', 'BAGS', 'BORI', 'KATTA', 'DOZEN', 'DOZ', 'BUNDLE', 'BUNDLES']);

/**
 * Stock in the product's big unit as well (owner, 22 Nov 2026: "so you don't have to divide in your
 * head"): 920 PC of Xpert Bar at 1 CART = 180 is "5 CART + 20 PC", 900 is "5 CART". Null when the
 * product has no big unit (or one of under 2), or there's less than one of it (or none, or a minus).
 */
export function inBigUnits(
  qty: number | null | undefined,
  product: { unit?: string | null; packUnit?: string | null; packSize?: number | null },
): string | null {
  const size = Number(product.packSize ?? 0);
  const big = (product.packUnit ?? '').trim();
  if (!big || !(size >= 2) || qty == null || !Number.isFinite(qty) || qty < size) return null;
  const whole = Math.floor(roundQty(qty / size) + 1e-9);
  const rest = roundQty(qty - whole * size);
  return rest > 0 ? `${formatQty(whole)} ${big} + ${formatQty(rest)} ${cleanUnit(product.unit)}` : `${formatQty(whole)} ${big}`;
}

/**
 * The box size of a line kept in its product's big unit, not its own: the product was opened into
 * pieces ("Also sold as piece") after the line was made, so its "5 BOX" stays 5 boxes (owner, 22 Nov
 * 2026; the server keeps saved bills, orders and purchases the same way). Null for any other line.
 */
export function keptInBox(
  unit: string | null | undefined,
  product: { unit?: string | null; packUnit?: string | null; packSize?: number | null },
): number | null {
  const u = (unit ?? '').trim().toUpperCase();
  const box = (product.packUnit ?? '').trim().toUpperCase();
  const size = product.packSize ?? 0;
  if (!u || u !== box || u === cleanUnit(product.unit).toUpperCase() || size < 2) return null;
  return size;
}

/**
 * Quantities added up per unit, never across units: ["2.5 kg", "2 Box"]. The unit most lines
 * use comes first. "box" and "Box" are one unit, and a line with no unit counts as PC.
 */
export function qtyTotals(lines: readonly { quantity: number; unit?: string | null }[]): string[] {
  const byUnit = new Map<string, { unit: string; quantity: number; lines: number }>();
  for (const l of lines) {
    const unit = cleanUnit(l.unit);
    const t = byUnit.get(unit.toLowerCase()) ?? { unit, quantity: 0, lines: 0 };
    byUnit.set(unit.toLowerCase(), { unit: t.unit, quantity: t.quantity + l.quantity, lines: t.lines + 1 });
  }
  return [...byUnit.values()].sort((a, b) => b.lines - a.lines).map((t) => formatQtyUnit(t.quantity, t.unit));
}

/** A total in its units: "4.5 kg", "2.5 kg · 2 Box"; past `max` units the rest are counted ("… · +3 more"). */
export function formatQtyTotal(lines: readonly { quantity: number; unit?: string | null }[], max = 2): string {
  const totals = qtyTotals(lines);
  if (totals.length === 0) return formatQty(0);
  return [...totals.slice(0, max), ...(totals.length > max ? [`+${totals.length - max} more`] : [])].join(' · ');
}

/** For a quantity box: "2.5", "1200" (no grouping). */
export function qtyText(n: number): string {
  return String(roundQty(n));
}

/** What a quantity box keeps while typing: digits and one point, at most 3 decimals ("2." stays). */
export function cleanQtyInput(raw: string): string {
  const s = raw.replace(/[^\d.]/g, '');
  const dot = s.indexOf('.');
  if (dot < 0) return s;
  return s.slice(0, dot + 1) + s.slice(dot + 1).replace(/\./g, '').slice(0, QTY_DECIMALS);
}

/** A typed quantity, or null when it isn't one (empty, ".", letters, more than 3 decimals). */
export function parseQty(text: string): number | null {
  const s = text.trim().replace(/,/g, '');
  if (!/^\d*\.?\d*$/.test(s) || !/\d/.test(s)) return null;
  const dot = s.indexOf('.');
  if (dot >= 0 && s.length - dot - 1 > QTY_DECIMALS) return null;
  return Number(s);
}

/** Why a quantity can't be saved, or null when it can. */
export function qtyProblem(n: number | null | undefined): string | null {
  if (n == null || isNaN(n) || n <= 0) return 'Quantity must be more than 0';
  if (roundQty(n) !== n) return 'Quantity can have at most 3 decimals';
  if (n > QTY_MAX) return 'Quantity is too large';
  return null;
}

/** One press of a +/− button: 1 more or 1 less, never below 0 (1.5 − 1 is 0.5, 0.5 − 1 is 0). */
export function stepQty(n: number, delta: number): number {
  return Math.max(0, roundQty(n + delta));
}

/** A line's amount as the server works it out: quantity × price, to the paisa, half up. */
export function lineAmount(qty: number, price: number): number {
  const exact = Number((qty * price).toFixed(7));
  return Number(`${Math.round(Number(`${exact}e2`))}e-2`);
}
