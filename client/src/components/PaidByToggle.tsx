/** How money was paid: Cash / UPI / Bank, as a segmented switch (same look as Billing's payment method). */
export type PaidBy = 'CASH' | 'UPI' | 'BANK';

const OPTIONS: { value: PaidBy; label: string }[] = [
  { value: 'CASH', label: 'Cash' },
  { value: 'UPI', label: 'UPI' },
  { value: 'BANK', label: 'Bank' },
];

export default function PaidByToggle({ value, onChange, label = 'Paid by' }: { value: PaidBy; onChange: (v: PaidBy) => void; label?: string }) {
  return (
    <div className="flex gap-1 p-1 rounded-xl" style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }} role="radiogroup" aria-label={label}>
      {OPTIONS.map((o) => {
        const active = value === o.value;
        return (
          <button
            key={o.value}
            type="button"
            role="radio"
            aria-checked={active}
            onClick={() => onChange(o.value)}
            className={`flex-1 px-2 py-1.5 rounded-lg text-[13px] font-semibold transition-colors ${
              active ? 'bg-white text-on-surface shadow-[0_1px_2px_rgba(41,38,27,0.12)]' : 'text-on-surface-variant'
            }`}
          >
            {o.label}
          </button>
        );
      })}
    </div>
  );
}
