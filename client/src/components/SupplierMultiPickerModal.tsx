import { useState } from 'react';
import { ChevronDown, Search, X } from 'lucide-react';
import type { SupplierMini } from '../types';
import { useSupplierSearch } from '../hooks/useSupplierSearch';
import { SupplierSearchNote } from './SupplierPickerModal';

interface Props {
  open: boolean;
  /** The suppliers ticked now, with their names. */
  selected: SupplierMini[];
  onClose: () => void;
  onApply: (selected: SupplierMini[]) => void;
}

const savePrintLook: React.CSSProperties = {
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
  whiteSpace: 'nowrap' as const,
  fontFamily: 'inherit',
  outline: 'none',
};

/**
 * Modal-based multi-select picker styled to match the Customers "Filter by City"
 * pattern. Used by the Add/Edit Product form to attach suppliers. The suppliers are searched on
 * the server as you type (hooks/useSupplierSearch), never all read; the ones ticked stay ticked
 * whatever the search shows.
 */
export default function SupplierMultiPickerModal({ open, selected, onClose, onApply }: Props) {
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<Map<number, string>>(new Map());
  const { rows, total, failed } = useSupplierSearch(open, query);

  // The ticks as they are and a clean search, each time it opens. Done while rendering (as in Layout).
  const [shownOpen, setShownOpen] = useState(false);
  if (shownOpen !== open) {
    setShownOpen(open);
    if (open) {
      setPicked(new Map(selected.map((s) => [s.id, s.name])));
      setQuery('');
    }
  }

  if (!open) return null;

  const toggle = (s: SupplierMini) => {
    setPicked((prev) => {
      const next = new Map(prev);
      if (next.has(s.id)) next.delete(s.id); else next.set(s.id, s.name);
      return next;
    });
  };

  return (
    <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-[60] p-4 overflow-y-auto">
      <div className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-sm shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto">
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface">Select Suppliers</h3>
          <button onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close">
            <X size={20} />
          </button>
        </div>
        <div className="relative mb-4">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            placeholder="Search suppliers..."
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            autoFocus
            className="w-full pl-10 pr-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
          />
        </div>
        <div className="max-h-64 overflow-y-auto space-y-1 mb-5">
          {(rows ?? []).map((s) => {
            const checked = picked.has(s.id);
            return (
              <button
                key={s.id}
                type="button"
                onClick={() => toggle(s)}
                className={`w-full text-left px-4 py-2.5 rounded-xl text-sm font-medium transition-all flex items-center justify-between ${
                  checked
                    ? 'bg-primary-container/40 text-primary'
                    : 'text-on-surface-variant hover:bg-surface-container-low'
                }`}
              >
                <span className="truncate">{s.name}</span>
                <input
                  type="checkbox"
                  readOnly
                  checked={checked}
                  className="w-4 h-4 accent-primary pointer-events-none ml-3 shrink-0"
                />
              </button>
            );
          })}
          <SupplierSearchNote rows={rows} total={total} failed={failed} query={query} />
        </div>
        <div className="flex gap-3">
          <button
            type="button"
            onClick={onClose}
            style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '10px 16px', borderColor: '#c9c4b1' }}
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={() => { onApply([...picked].map(([id, name]) => ({ id, name }))); onClose(); }}
            style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '10px 16px' }}
          >
            Apply ({picked.size})
          </button>
        </div>
      </div>
    </div>
  );
}

/**
 * A product form's Suppliers field: the names of the suppliers ticked (two, then "+n more"),
 * opening {@link SupplierMultiPickerModal}. `known` names the product's suppliers already (from
 * the product); the ones ticked in the picker are named from it.
 */
export function SupplierMultiSelect({ ids, known, onChange }: {
  ids: number[];
  known?: SupplierMini[];
  onChange: (ids: number[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const [names, setNames] = useState<Map<number, string>>(() => new Map());
  const nameOf = (id: number) => names.get(id) ?? known?.find((s) => s.id === id)?.name ?? `Supplier ${id}`;
  const selected = ids.map((id) => ({ id, name: nameOf(id) }));
  const label = selected.length === 0 ? 'Select suppliers…'
    : selected.length <= 2 ? selected.map((s) => s.name).join(', ')
      : `${selected[0].name}, ${selected[1].name} +${selected.length - 2} more`;

  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none flex items-center justify-between hover:bg-surface-container-high transition-colors"
      >
        <span className="truncate">{label}</span>
        <ChevronDown size={14} className="text-outline shrink-0" />
      </button>
      <SupplierMultiPickerModal
        open={open}
        selected={selected}
        onClose={() => setOpen(false)}
        onApply={(list) => {
          setNames((m) => new Map([...m, ...list.map((s) => [s.id, s.name] as const)]));
          onChange(list.map((s) => s.id));
        }}
      />
    </>
  );
}
