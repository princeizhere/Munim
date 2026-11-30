import { useEffect, useState } from 'react';
import { ChevronDown, Search, X } from 'lucide-react';
import type { Supplier, SupplierMini } from '../types';
import { supplierApi } from '../services/supplierApi';
import { useSupplierSearch } from '../hooks/useSupplierSearch';

/** Under the list: what's shown of how many, or why nothing is. */
export function SupplierSearchNote({ rows, total, failed, query }: {
  rows: Supplier[] | null; total: number; failed: boolean; query: string;
}) {
  const text = failed
    ? "Couldn't load suppliers. Check the connection and type again."
    : rows === null
      ? 'Loading suppliers…'
      : rows.length === 0
        ? (query.trim() ? 'No suppliers found' : 'No suppliers added yet.')
        : total > rows.length ? `First ${rows.length} of ${total} · type more to narrow` : null;
  return text ? <div className="px-4 py-6 text-center text-sm text-outline">{text}</div> : null;
}

interface Props {
  open: boolean;
  title?: string;
  /** The choice for none at the top (All Suppliers, No preference); left out, a supplier must be picked. */
  noneLabel?: string;
  selectedId?: number | null;
  onSelect: (supplier: SupplierMini | null) => void;
  onClose: () => void;
}

/**
 * Picks one supplier, searched on the server (hooks/useSupplierSearch): the Purchases page's
 * supplier filter and the supplier of a purchase or a plan. Styled as the City filter's picker.
 */
export default function SupplierPickerModal(props: Props) {
  // Closed, it's gone: each time it opens, the search starts empty.
  if (!props.open) return null;
  return <SupplierPicker {...props} />;
}

function SupplierPicker({ title = 'Select Supplier', noneLabel, selectedId, onSelect, onClose }: Props) {
  const [query, setQuery] = useState('');
  const { rows, total, failed } = useSupplierSearch(true, query);
  const pick = (s: SupplierMini | null) => {
    onSelect(s);
    onClose();
  };
  const option = (active: boolean) => `w-full text-left px-4 py-2.5 rounded-xl text-sm font-medium transition-all ${
    active ? 'bg-primary-container/40 text-primary' : 'text-on-surface-variant hover:bg-surface-container-low'
  }`;

  return (
    <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-[60] p-4 overflow-y-auto">
      <div className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-sm shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto">
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface">{title}</h3>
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
        <div role="listbox" aria-label={title} className="max-h-64 overflow-y-auto space-y-1">
          {noneLabel && !query && (
            <button role="option" aria-selected={selectedId == null} onClick={() => pick(null)} className={option(selectedId == null)}>
              {noneLabel}
            </button>
          )}
          {(rows ?? []).map((s) => (
            <button key={s.id} role="option" aria-selected={selectedId === s.id} onClick={() => pick({ id: s.id, name: s.name })}
              className={option(selectedId === s.id)}>
              {s.company ? `${s.name} (${s.company})` : s.name}
            </button>
          ))}
          <SupplierSearchNote rows={rows} total={total} failed={failed} query={query} />
        </div>
      </div>
    </div>
  );
}

/**
 * A form's supplier field: the supplier picked (by name) or the placeholder, opening
 * {@link SupplierPickerModal}. A supplier set without its name (a plan's, carried into a purchase)
 * is read by its id once, for its name.
 */
export function SupplierSelect({ value, onChange, placeholder, noneLabel, ariaLabel, buttonClassName }: {
  value: number | undefined;
  onChange: (id: number | undefined) => void;
  placeholder: string;
  noneLabel?: string;
  ariaLabel: string;
  buttonClassName: string;
}) {
  const [open, setOpen] = useState(false);
  const [named, setNamed] = useState<SupplierMini | null>(null);
  useEffect(() => {
    if (value == null || named?.id === value) return;
    let live = true;
    supplierApi.getById(value)
      .then((res) => { if (live) setNamed({ id: res.data.id, name: res.data.name }); })
      .catch(() => {});
    return () => { live = false; };
  }, [value, named]);

  return (
    <>
      <button type="button" onClick={() => setOpen(true)} aria-label={ariaLabel}
        className={`${buttonClassName} flex items-center justify-between gap-2 text-left`}>
        <span className={`truncate ${value == null ? 'text-outline' : ''}`}>
          {value == null ? placeholder : named?.id === value ? named.name : '…'}
        </span>
        <ChevronDown size={14} className="text-outline shrink-0" />
      </button>
      <SupplierPickerModal
        open={open}
        title={ariaLabel}
        noneLabel={noneLabel}
        selectedId={value ?? null}
        onSelect={(s) => {
          setNamed(s);
          onChange(s?.id);
        }}
        onClose={() => setOpen(false)}
      />
    </>
  );
}
