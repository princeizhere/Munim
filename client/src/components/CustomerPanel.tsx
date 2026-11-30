import type { ReactNode } from 'react';
import { ChevronDown, X } from 'lucide-react';
import type { Customer } from '../types';
import { formatRs } from './OrderShared';

/**
 * The pieces the Customers page's side panels share (Payment History and Bill History), so the
 * two look and work alike: the panel over a blurred page, the customer card with its stacked
 * totals, and the month groups that open one at a time.
 */

const avatarColors = ['bg-blue-500', 'bg-pink-500', 'bg-emerald-500', 'bg-purple-500', 'bg-amber-500', 'bg-cyan-500', 'bg-red-500', 'bg-indigo-500'];

const initials = (name: string) => name.split(' ').map(w => w[0]).join('').toUpperCase().slice(0, 2);

/** A panel from the right over the dimmed, blurred page (full width on a phone). Clicking outside closes it. */
export function SidePanel({ title, onClose, children, wide = false }: {
  title: string; onClose: () => void; children: ReactNode;
  /** Room for a form of two columns (Settings' sections) rather than a list. */
  wide?: boolean;
}) {
  return (
    <div className="fixed inset-0 z-50">
      <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={onClose} />
      <div className={`absolute right-0 top-0 h-full w-full ${wide ? 'sm:max-w-[760px]' : 'sm:max-w-[440px]'} bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]`}>
        <div className="bg-white px-4 sm:px-6 py-4 flex items-center justify-between shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <h3 className="text-lg font-extrabold text-on-surface tracking-tight">{title}</h3>
          <button onClick={onClose} aria-label="Close" className="text-outline hover:text-on-surface transition-colors">
            <X size={20} />
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}

/** The customer at the top of a panel (avatar, name, city), with what the panel adds below. */
export function CustomerCard({ customer, children }: { customer: Customer; children?: ReactNode }) {
  return (
    <div className="bg-white mx-5 mt-5 rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
      <div className="flex items-center gap-3 mb-4">
        <div className={`w-10 h-10 rounded-full ${avatarColors[customer.id % avatarColors.length]} flex items-center justify-center text-white text-sm font-bold`}>
          {initials(customer.name)}
        </div>
        <div>
          <div className="text-sm font-semibold text-on-surface">{customer.name}</div>
          {customer.city && <div className="text-[11px] text-outline">{customer.city}</div>}
        </div>
      </div>
      {children}
    </div>
  );
}

/** The stacked totals under the customer, below a hairline. */
export function PanelTotals({ children }: { children: ReactNode }) {
  return <div className="pt-3 border-t border-surface-container-low space-y-2">{children}</div>;
}

/** One of the stacked totals in the customer card: its label on the left, the value on the right. */
export function PanelTotal({ label, children, valueClass = 'text-on-surface' }: {
  label: string;
  children: ReactNode;
  valueClass?: string;
}) {
  return (
    <div className="flex items-baseline justify-between gap-3">
      <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">{label}</div>
      <div className={`text-base font-extrabold ${valueClass}`}>{children}</div>
    </div>
  );
}

/**
 * The customer's total due, red while they owe; below zero, the advance they hold (money of a bill
 * moved to someone else, deleted or cancelled, which their next dues take).
 */
export function TotalDue({ customer }: { customer: Customer }) {
  if (customer.totalDue < 0) {
    return (
      <PanelTotal label="Advance" valueClass="text-emerald-700">
        Rs. {(-customer.totalDue).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
      </PanelTotal>
    );
  }
  return (
    <PanelTotal label="Total Due" valueClass={customer.totalDue > 0 ? 'text-red-500' : 'text-on-surface'}>
      Rs. {customer.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
    </PanelTotal>
  );
}

/** A month's group: its name, how many ("3 payments") and its total; the rows show while it's open. */
export function MonthCard({ label, count, total, open, onToggle, children }: {
  label: string;
  count: string;
  total: number;
  open: boolean;
  onToggle: () => void;
  children?: ReactNode;
}) {
  return (
    <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
      <button
        onClick={onToggle}
        aria-expanded={open}
        className="w-full flex items-center justify-between gap-3 px-5 py-3.5 hover:bg-surface-container-low/50 transition-colors"
      >
        <div className="flex items-center gap-2 min-w-0">
          <ChevronDown size={14} className={`shrink-0 text-outline transition-transform duration-200 ${open ? '' : '-rotate-90'}`} />
          <span className="text-sm font-semibold text-on-surface">{label}</span>
          <span className="text-[11px] text-outline">· {count}</span>
        </div>
        <span className="shrink-0 text-sm font-bold text-on-surface">{formatRs(total)}</span>
      </button>
      {open && children}
    </div>
  );
}

/** While a panel's months load: closed month cards. */
export function MonthCardsSkeleton({ count = 3 }: { count?: number }) {
  return (
    <>
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
          <div className="w-full flex items-center justify-between px-5 py-3.5">
            <div className="sk h-4 w-32" />
            <div className="sk h-4 w-24" />
          </div>
        </div>
      ))}
    </>
  );
}

/** A panel with nothing to list yet: a faint icon and one line. */
export function EmptyNote({ icon, text }: { icon: ReactNode; text: string }) {
  return (
    <div className="py-16 text-center">
      <div className="flex justify-center text-outline/30 mb-2">{icon}</div>
      <div className="text-sm text-outline">{text}</div>
    </div>
  );
}
