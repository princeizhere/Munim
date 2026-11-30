import { useOutletContext } from 'react-router-dom';

/**
 * Class names the platform admin's list pages share. They're the shop's own list
 * styles (Customers, Bills), so the console looks like the rest of the app.
 */

/** Page padding, as on the shop's pages. */
export const pagePad = 'px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20';
/** Small uppercase label on stat cards and table headers. */
export const headCell = 'text-[11px] font-semibold text-outline uppercase tracking-[0.05em]';
/** A table header cell. */
export const th = `${headCell} text-center`;
/** A form field's label in a dialog. */
export const fieldLabel = 'block text-xs font-semibold text-outline uppercase tracking-wider';
/** Icon-only row actions (with a `data-tooltip` hover label). */
export const iconBtn = 'w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors';
export const dangerIconBtn = 'w-7 h-7 rounded-lg flex items-center justify-center text-red-500 hover:bg-red-50 transition-colors';
export const primaryIconBtn = 'w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors';
/** A table row that opens something when clicked. */
export const clickableRow = 'cursor-pointer hover:bg-surface-container-low/60 transition-colors';

/** How a payment was received, for the admin's payment forms. */
export const PAYMENT_METHODS = [
  { value: 'UPI', label: 'UPI' },
  { value: 'BANK_TRANSFER', label: 'Bank transfer' },
  { value: 'CASH', label: 'Cash' },
  { value: 'CARD', label: 'Card' },
  { value: 'OTHER', label: 'Other' },
];

/** Colours for a status tag, by tone (the same tones as `subStatusPill`). */
export const TONE: Record<string, string> = {
  ok: 'bg-emerald-50 text-emerald-700',
  info: 'bg-blue-50 text-blue-700',
  warn: 'bg-amber-50 text-amber-700',
  danger: 'bg-red-50 text-red-600',
  neutral: 'bg-surface-container-high text-on-surface-variant',
};

/** Midnight on the first of the month that `at` (epoch ms) falls in. */
export function monthStart(at: number): Date {
  const d = new Date(at);
  d.setDate(1);
  d.setHours(0, 0, 0, 0);
  return d;
}

/** What the console's layout (components/AdminLayout) gives its pages. */
export interface AdminOutlet {
  /** Reads the sidebar's counts again (after an action that changes them). */
  refreshBadges: () => void;
}

const noop = () => {};

/** For a console page: reads the sidebar's counts again (nothing outside the console). */
export function useRefreshBadges(): () => void {
  return useOutletContext<AdminOutlet | undefined>()?.refreshBadges ?? noop;
}
