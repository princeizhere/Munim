import { useEffect } from 'react';
import { isAxiosError } from 'axios';
import { Minus, Plus, X } from 'lucide-react';
import { orderDraftKeysOf } from '../lib/firmDrafts';
import { stepQty } from '../lib/quantity';
import QtyInput from './QtyInput';

/* eslint-disable react-refresh/only-export-components -- shared styles and helpers live beside the
   shared modals on purpose; editing this file reloads the page in development instead of hot-swapping. */
/** Shared styles, helpers and modals for the Take Order and Pending Orders pages. */

export const savePrintLook: React.CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #e9bfa8',
  color: '#56523f',
  borderRadius: 12,
  padding: '10px 14px',
  fontSize: 13,
  fontWeight: 600,
  boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)',
  display: 'inline-flex',
  alignItems: 'center',
  gap: 8,
  cursor: 'pointer',
  transition: 'background 0.15s, border-color 0.15s, color 0.15s',
  whiteSpace: 'nowrap' as const,
  fontFamily: 'inherit',
  outline: 'none',
};

export const primaryBtn =
  'inline-flex items-center justify-center gap-2 px-5 py-2.5 bg-primary text-white rounded-xl text-sm font-semibold hover:bg-primary-light transition-colors disabled:opacity-55 disabled:cursor-not-allowed';
export const inputClass =
  'w-full px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
export const searchClass =
  'w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]';
export const cardClass = 'bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)]';

export const formatRs = (n: number) =>
  `Rs. ${n.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

export const formatWhen = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });

export const errorMessage = (err: unknown, fallback: string) => {
  if (isAxiosError<{ error?: string; message?: string; details?: Record<string, string> }>(err)) {
    const data = err.response?.data;
    const detail = data?.details ? Object.values(data.details)[0] : undefined;
    return detail || data?.error || data?.message || fallback;
  }
  return fallback;
};

/**
 * As errorMessage, and also the app's own words: an Error the app throws itself (lib/image,
 * lib/importJob...). Never a browser or network error's text ("Network Error", "Request failed with
 * status code 502", "Cannot read properties of undefined"): the page says `fallback` then (owner, 4 Nov 2026).
 */
export const shownError = (err: unknown, fallback: string) => {
  if (isAxiosError(err)) return errorMessage(err, fallback);
  // The app's own are plain Errors (or its own kinds of them); TypeError and the like are the browser's.
  const builtIn = err instanceof TypeError || err instanceof RangeError || err instanceof SyntaxError
    || err instanceof ReferenceError || err instanceof EvalError || err instanceof URIError
    || (typeof DOMException !== 'undefined' && err instanceof DOMException);
  return err instanceof Error && !builtIn && err.message ? err.message : fallback;
};

// ── Pieces ────────────────────────────────────────────────────────────────

/**
 * In place of a list (or chart) that couldn't be read: says so, with Retry, so a failed read
 * never looks like an empty firm.
 */
export function LoadFailed({ text, onRetry, className = 'px-6 py-12' }: { text: string; onRetry: () => void; className?: string }) {
  return (
    <div className={`${className} text-center text-sm text-outline`} role="alert">
      <span>
        {text}{' '}
        <button type="button" onClick={onRetry} className="font-semibold text-primary hover:underline">Retry</button>
      </span>
    </div>
  );
}

/**
 * `disabled`: the order is being sent, so its quantities can't change. Takes decimals
 * (2.5 kg); − from 1 or less gives 0, which the pages read as "remove the line". `unit`,
 * when given, shows after the number ("2 bag"): the line is ordered in the product's unit.
 */
export function QtyStepper({ value, onChange, disabled = false, unit }: {
  value: number;
  onChange: (q: number) => void;
  disabled?: boolean;
  unit?: string | null;
}) {
  return (
    <div className={`shrink-0 inline-flex items-center rounded-xl border border-primary-fixed-dim bg-white ${disabled ? 'opacity-55' : ''}`}>
      <button
        type="button"
        onClick={() => onChange(stepQty(value, -1))}
        disabled={disabled}
        className="w-8 h-8 flex items-center justify-center text-on-surface-variant hover:text-on-surface disabled:cursor-not-allowed"
        aria-label="Decrease quantity"
      >
        <Minus size={14} />
      </button>
      <QtyInput
        role="spinbutton"
        aria-valuenow={value}
        value={value}
        disabled={disabled}
        // An emptied box (or "0.") keeps the line as it was; − or × removes it.
        onChange={(q) => { if (q > 0) onChange(Math.min(q, 99999)); }}
        className="w-14 text-center text-sm font-semibold text-on-surface outline-none bg-transparent"
        aria-label="Quantity"
      />
      {unit && <span className="pr-1 max-w-[3.5rem] truncate text-[11px] text-outline" title={unit}>{unit}</span>}
      <button
        type="button"
        onClick={() => onChange(stepQty(value, 1))}
        disabled={disabled}
        className="w-8 h-8 flex items-center justify-center text-on-surface-variant hover:text-on-surface disabled:cursor-not-allowed"
        aria-label="Increase quantity"
      >
        <Plus size={14} />
      </button>
    </div>
  );
}

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: React.ReactNode }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  return (
    <div
      className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto"
      onMouseDown={onClose}
    >
      <div
        className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-md shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        onMouseDown={(e) => e.stopPropagation()}
      >
        <div className="flex items-start justify-between gap-3 mb-4">
          <h3 className="text-lg font-bold text-on-surface">{title}</h3>
          <button type="button" onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close">
            <X size={20} />
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}

// ── Draft storage ─────────────────────────────────────────────────────────

/** Drop any saved Take Order draft in the firm that is an edit of `orderId` (e.g. after that order is cancelled or billed). */
export function clearDraftIfEditing(shopId: number | null, orderId: number) {
  for (const key of orderDraftKeysOf(shopId)) {
    try {
      const raw = localStorage.getItem(key);
      if (raw && (JSON.parse(raw) as { orderId?: number | null }).orderId === orderId) {
        localStorage.removeItem(key);
      }
    } catch { /* storage unavailable, or a draft that can't be read */ }
  }
}
