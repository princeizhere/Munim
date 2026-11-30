import type { ReactNode } from 'react';
import { X } from 'lucide-react';

/**
 * The review table both review screens share (owner, 14 Nov 2026: "both should have same UI but the
 * content they show is different"): Inventory → Update Inventory and Products → Bulk Import's
 * review. One compact table edited in place: each row's tick and status label, its cells typed in
 * place, a problem as a short line under the row's name, the MRP cell with "Type it" / "MRP needed", and
 * the Sale and Cost price cells with "Sale price needed", "Above MRP (₹280 a piece)" and "per CS".
 *
 * The table fits the dialog at 1280 px and wider (fixed column widths, long names truncated with the
 * full name as a title); narrower, it scrolls sideways with the Item name column kept in view.
 */

/** A small box in a table cell. */
export const CELL_INPUT = 'w-full min-w-0 px-2 py-1 rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 disabled:opacity-60';
/** A pick-or-add box (category, company) in a table cell. */
export const CELL_SUGGEST = 'px-2 py-1 rounded-lg bg-surface-container-low text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 disabled:opacity-60';
/** A box's look when it needs something typed. */
export const CELL_NEEDS = 'bg-amber-50 ring-1 ring-amber-300';
export const CELL_OK = 'bg-surface-container-low';
/** A box's look when what's in it can't be saved (a price above the MRP). */
export const CELL_BAD = 'bg-[var(--danger-soft)] ring-1 ring-[var(--danger)]';
const TH = 'px-2 py-2 text-left text-[11px] font-semibold text-outline uppercase tracking-[0.05em] whitespace-nowrap';
/** The Item name column: kept in view while the table scrolls sideways (below 1280 px). */
const STICKY = 'sticky left-0 z-[1] bg-inherit';
/** A row's background, opaque so the sticky Item name cell hides what scrolls under it. */
export const ROW_PLAIN = 'bg-white';
export const ROW_WARN = 'bg-[color-mix(in_srgb,var(--warn-soft)_45%,white)]';
export const ROW_DANGER = 'bg-[color-mix(in_srgb,var(--danger-soft)_45%,white)]';

export interface ReviewColumn {
  key: string;
  label: string;
  /** Width in px (the table's columns are fixed, so nothing is cut off). */
  width: number;
  testId?: string;
  field?: string;
  /** The Item name column: sticky. */
  sticky?: boolean;
}

/** The table's frame, its headings and its body. Row is the first column (its tick and status label). */
export function ReviewTableShell({ columns, testId, children, rowWidth = 64, rowHead, footer }: {
  columns: ReviewColumn[];
  testId: string;
  children: ReactNode;
  rowWidth?: number;
  /** The Row column's heading (a tick box for the page); "Row" when none. */
  rowHead?: ReactNode;
  /** Under the table, inside its frame and not scrolled sideways with it (the pager). */
  footer?: ReactNode;
}) {
  const minWidth = rowWidth + columns.reduce((s, c) => s + c.width, 0);
  const table = (
      <table className="w-full text-sm border-collapse table-fixed" style={{ minWidth }}>
        <colgroup>
          <col style={{ width: rowWidth }} />
          {columns.map((c) => <col key={c.key} style={{ width: c.width }} />)}
        </colgroup>
        <thead>
          <tr className="bg-surface-container-low">
            <th className={TH}>{rowHead ?? 'Row'}</th>
            {columns.map((c) => (
              <th key={c.key} className={`${TH} ${c.sticky ? `${STICKY} bg-surface-container-low` : ''}`}
                data-testid={c.testId} data-field={c.field} title={c.label}>
                <span className="block truncate">{c.label}</span>
              </th>
            ))}
          </tr>
        </thead>
        <tbody>{children}</tbody>
      </table>
  );
  if (!footer) {
    return <div className="rounded-2xl border border-outline-variant/40 overflow-x-auto" data-testid={testId}>{table}</div>;
  }
  return (
    <div className="rounded-2xl border border-outline-variant/40 overflow-hidden" data-testid={testId}>
      <div className="overflow-x-auto">{table}</div>
      {footer}
    </div>
  );
}

/** A table cell; the Item name one sticky. */
export function ReviewCell({ children, sticky, className = '', title, testId }: {
  children?: ReactNode; sticky?: boolean; className?: string; title?: string; testId?: string;
}) {
  return (
    <td className={`px-2 py-1 align-top min-w-0 ${sticky ? STICKY : ''} ${className}`} title={title} data-testid={testId}>
      {children}
    </td>
  );
}

/** Read-only text in a cell, truncated with the full text as a title; a dash for none. */
export function CellText({ text, muted }: { text: string; muted?: boolean }) {
  const t = text.trim();
  return (
    <div className={`truncate py-1 ${!t || muted ? 'text-outline' : 'text-on-surface'}`} title={t || undefined}>
      {t || '—'}
    </div>
  );
}

export type RowStatus = 'new' | 'munim' | 'off' | 'unread' | 'check' | 'total';

const STATUS_TEXT: Record<RowStatus, string> = {
  new: 'New', munim: 'In Munim', off: 'Left out', unread: 'Unread', check: 'Check', total: 'Total',
};
const STATUS_LOOK: Record<RowStatus, string> = {
  new: 'text-[var(--ok)]', munim: 'text-outline', off: 'text-outline', unread: 'text-[var(--danger)]',
  check: 'text-amber-800', total: 'text-outline',
};

/** The Row cell: its tick (or X for a row added by hand), its number and its status label. */
export function RowTickCell({ n, status, checked, onToggle, onRemove, disabled, label, statusTitle, tickTestId }: {
  n: number;
  status: RowStatus;
  /** Undefined = no tick (an unread row, a total). */
  checked?: boolean;
  onToggle?: (on: boolean) => void;
  /** A row added by hand: an X takes it away. */
  onRemove?: () => void;
  disabled?: boolean;
  label: string;
  statusTitle?: string;
  tickTestId?: string;
}) {
  return (
    <td className="px-2 py-1.5 align-top whitespace-nowrap">
      {onRemove ? (
        <button type="button" onClick={onRemove} disabled={disabled} aria-label={label}
          className="inline-flex items-center gap-1 text-xs font-semibold text-outline hover:text-[var(--danger)]" data-testid={tickTestId}>
          <X size={13} />{n}
        </button>
      ) : (
        <label className="inline-flex items-center gap-1.5 text-xs text-outline">
          {checked !== undefined && (
            <input type="checkbox" checked={checked} onChange={(e) => onToggle?.(e.target.checked)} disabled={disabled}
              aria-label={label} data-testid={tickTestId} className="accent-[var(--color-primary)]" />
          )}
          {n}
        </label>
      )}
      <div className={`text-[10px] font-semibold ${STATUS_LOOK[status]}`} title={statusTitle}>{STATUS_TEXT[status]}</div>
    </td>
  );
}

/** A problem with the row, in plain words, as a small line under its name. */
export function RowNote({ text, tone = 'warn', testId }: { text: string; tone?: 'warn' | 'danger' | 'info'; testId?: string }) {
  if (!text) return null;
  const look = tone === 'danger' ? 'text-[var(--danger)]' : tone === 'info' ? 'text-outline' : 'text-amber-800';
  return <div className={`mt-0.5 text-[11px] leading-snug truncate ${look}`} title={text} data-testid={testId}>{text}</div>;
}

/** The MRP cell: a yellow box with "Type it" while a kept product row has none; its words on hover. */
export function MrpCellInput({ value, onChange, needed, placeholder, disabled, label, testId }: {
  value: string;
  onChange: (v: string) => void;
  needed: boolean;
  placeholder?: string;
  disabled?: boolean;
  label: string;
  testId: string;
}) {
  return (
    <>
      <input type="number" min={0} step={0.01} inputMode="decimal" value={value} disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        placeholder={needed ? 'Type it' : placeholder ?? '—'} aria-label={label}
        title={needed ? 'No MRP for this product: type it' : undefined}
        data-testid={testId}
        className={`${CELL_INPUT} ${needed ? CELL_NEEDS : CELL_OK}`} />
    </>
  );
}

/**
 * The lines under a price box: "Sale price needed" (amber), "Above MRP (₹280 a piece)" (red), and the
 * unit it is typed per on a line billed in packs ("per CS").
 */
export function PriceCellNotes({ needed, above, perUnit, testId }: {
  needed?: string | null; above?: string | null; perUnit?: string | null; testId?: string;
}) {
  return (
    <>
      {needed && <div className="mt-0.5 text-[11px] text-amber-800">{needed}</div>}
      {above && <div className="mt-0.5 text-[11px] leading-snug truncate text-[var(--danger)]" title={above} data-testid={testId}>{above}</div>}
      {perUnit && <div className="mt-0.5 text-[11px] text-outline truncate">{perUnit}</div>}
    </>
  );
}

/**
 * A Sale price or Cost price box: amber with "Sale price needed" while a kept product row has none, red
 * with "Above MRP (…)" above its MRP, and "per CS" under it on a line billed in packs. A box needing a
 * sale price carries data-needs="sale-price" (the browser checks type one there).
 */
export function PriceCellInput({ value, onChange, needed, neededText = 'Sale price needed', above, perUnit, placeholder, disabled, label, title, testId, numeric = true, max }: {
  value: string;
  onChange: (v: string) => void;
  needed?: boolean;
  neededText?: string;
  above?: string | null;
  perUnit?: string | null;
  placeholder?: string;
  disabled?: boolean;
  label: string;
  title?: string;
  testId: string;
  /** A number box (Update Inventory) or a text box (an import's cell, kept as read). */
  numeric?: boolean;
  /** The most it may be (MRP × pack), as data-max for the browser checks; 0 or none = no MRP yet. */
  max?: number;
}) {
  return (
    <>
      <input type={numeric ? 'number' : 'text'} min={numeric ? 0 : undefined} step={numeric ? 0.01 : undefined} inputMode="decimal"
        value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)}
        placeholder={needed ? 'Type it' : placeholder ?? '—'} aria-label={label}
        title={above ?? (needed ? neededText : title ?? (value || undefined))}
        data-testid={testId} data-needs={needed ? 'sale-price' : undefined} data-max={max && max > 0 ? max : undefined}
        aria-invalid={above ? true : undefined}
        className={`${CELL_INPUT} ${above ? CELL_BAD : needed ? CELL_NEEDS : CELL_OK}`} />
      {/* A missing price is the yellow box itself, with its words on hover (owner, 15 Nov 2026: no
          "Sale price needed" line on every row); above the MRP still says so in red. */}
      <PriceCellNotes above={above} perUnit={perUnit} testId={`${testId}-above`} />
    </>
  );
}
