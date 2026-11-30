import { useEffect, useState } from 'react';
import { Check, Loader2, Plus, X } from 'lucide-react';
import SelectMenu from './SelectMenu';
import QtyInput from './QtyInput';
import { categoryApi, productApi } from '../services/productApi';
import { UNIT_MAX } from '../lib/quantity';
import { errorMessage } from './OrderShared';
import { useToast } from '../context/ToastContext';
import { useAuth } from '../context/AuthContext';
import { PERMISSIONS } from '../lib/permissions';
import type { Category } from '../types';

const label = 'text-xs font-semibold text-outline uppercase tracking-wider';
/** Each field's label row: the same height with or without "+ New", so the boxes of a row line up. */
const labelRow = 'flex items-center justify-between gap-2 h-6';
const box = 'px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';

/**
 * A product form's Category: the firm's own categories, and a new one made right here. Every
 * shop sorts its goods differently (a kirana by food, a hardware shop by cement and pipes), so
 * the app starts with none. "+ New" beside the label opens a box for the name; while it's open
 * the field takes its whole row of the form's two-column grid.
 */
export function CategoryField({ categories, value, onChange, onCreated }: {
  categories: Category[];
  value: number | undefined;
  onChange: (id: number | undefined) => void;
  /** A category just made: add it to the page's list (this field then picks it). */
  onCreated: (category: Category) => void;
}) {
  const { showToast } = useToast();
  // Adding a category is the Owner's and a Manager's (PRODUCTS_MANAGE), as the server checks.
  const canAdd = useAuth().hasPermission(PERMISSIONS.PRODUCTS_MANAGE);
  const [name, setName] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const save = async () => {
    const wanted = name?.trim();
    if (!wanted || saving) return;
    // Already there (whatever the case): pick it, as the server refuses a second one.
    const existing = categories.find((c) => c.name.trim().toLowerCase() === wanted.toLowerCase());
    if (existing) {
      onChange(existing.id);
      setName(null);
      return;
    }
    setSaving(true);
    try {
      const { data } = await categoryApi.create(wanted);
      onCreated(data);
      onChange(data.id);
      setName(null);
      showToast(`Added category "${data.name}"`, 'success');
    } catch (err) {
      showToast(errorMessage(err, "Couldn't add the category"), 'error');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className={name !== null ? 'col-span-2' : ''}>
      <div className={labelRow}>
        <label className={label}>{name !== null ? 'New category' : 'Category'}</label>
        {name === null && canAdd && (
          <button
            type="button"
            onClick={() => setName('')}
            className="inline-flex items-center gap-0.5 text-xs font-semibold text-primary hover:underline"
          >
            <Plus size={12} />
            New
          </button>
        )}
      </div>
      {name === null ? (
        <SelectMenu
          value={value != null ? String(value) : ''}
          options={[
            { value: '', label: 'None' },
            ...categories.map((cat) => ({ value: String(cat.id), label: cat.name })),
          ]}
          onChange={(v) => onChange(v ? Number(v) : undefined)}
          ariaLabel="Category"
          buttonClassName="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none cursor-pointer"
        />
      ) : (
        <div className="mt-1 flex gap-2">
          <input
            type="text"
            value={name}
            onChange={(e) => setName(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') { e.preventDefault(); save(); }
              if (e.key === 'Escape') { e.stopPropagation(); setName(null); }
            }}
            placeholder="e.g. Cement, Snacks, Pipes"
            maxLength={100}
            autoFocus
            disabled={saving}
            aria-label="New category name"
            className={`${box} min-w-0 flex-1`}
          />
          <button
            type="button"
            onClick={save}
            disabled={saving || !name.trim()}
            aria-label="Add category"
            className="shrink-0 w-11 rounded-xl bg-primary text-white grid place-items-center hover:bg-primary-light transition-colors disabled:opacity-55 disabled:cursor-not-allowed"
          >
            {saving ? <Loader2 size={16} className="animate-spin" /> : <Check size={16} />}
          </button>
          <button
            type="button"
            onClick={() => setName(null)}
            disabled={saving}
            aria-label="Cancel new category"
            className="shrink-0 w-11 rounded-xl bg-surface-container-low text-outline grid place-items-center hover:text-on-surface transition-colors"
          >
            <X size={16} />
          </button>
        </div>
      )}
    </div>
  );
}

const sameUnit = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();

/**
 * A product form's Unit (owner, 19 Nov 2026), made like Category: a list of the units the firm's
 * products use (their own and their box unit), the most used first, and "+ New" beside the label to
 * type another. Nothing is suggested from outside the firm. A product is billed in its unit, with no
 * conversion; blank is saved as PC. A new unit needs no saving of its own: it's the product's once saved.
 */
export function UnitField({ value, onChange }: { value: string; onChange: (unit: string) => void }) {
  const [units, setUnits] = useState<string[]>([]);
  const [draft, setDraft] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    productApi.units()
      .then((res) => { if (live) setUnits(res.data); })
      .catch((err) => console.error('Failed to load units:', err));
    return () => { live = false; };
  }, []);

  const current = value.trim() || 'PC';
  const list = units.some((u) => sameUnit(u, current)) ? units : [current, ...units];
  const selected = list.find((u) => sameUnit(u, current)) ?? current;

  const save = () => {
    const unit = (draft ?? '').trim().slice(0, UNIT_MAX).trim();
    if (!unit) return;
    // Already a unit of the firm (whatever the capitals): pick that one.
    const existing = units.find((u) => sameUnit(u, unit));
    if (!existing) setUnits((us) => [...us, unit]);
    onChange(existing ?? unit);
    setDraft(null);
  };

  return (
    <div className="min-w-0">
      <div className={labelRow}>
        <label className={label}>{draft !== null ? 'New unit' : 'Unit'}</label>
        {draft === null && (
          <button
            type="button"
            onClick={() => setDraft('')}
            className="inline-flex items-center gap-0.5 text-xs font-semibold text-primary hover:underline"
          >
            <Plus size={12} />
            New
          </button>
        )}
      </div>
      {draft === null ? (
        <SelectMenu
          value={selected}
          options={list.map((u) => ({ value: u, label: u }))}
          onChange={onChange}
          ariaLabel="Unit"
          buttonClassName="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none cursor-pointer"
        />
      ) : (
        <div className="mt-1 flex gap-2">
          <input
            type="text"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') { e.preventDefault(); save(); }
              if (e.key === 'Escape') { e.stopPropagation(); setDraft(null); }
            }}
            placeholder="e.g. CARTON"
            maxLength={UNIT_MAX}
            autoFocus
            aria-label="New unit"
            className={`${box} min-w-0 flex-1`}
          />
          <button
            type="button"
            onClick={save}
            disabled={!draft.trim()}
            aria-label="Add unit"
            className="shrink-0 w-11 rounded-xl bg-primary text-white grid place-items-center hover:bg-primary-light transition-colors disabled:opacity-55 disabled:cursor-not-allowed"
          >
            <Check size={16} />
          </button>
          <button
            type="button"
            onClick={() => setDraft(null)}
            aria-label="Cancel new unit"
            className="shrink-0 w-11 rounded-xl bg-surface-container-low text-outline grid place-items-center hover:text-on-surface transition-colors"
          >
            <X size={16} />
          </button>
        </div>
      )}
    </div>
  );
}

/**
 * A product form's low-stock level: at or under it, the product is counted in Low Stock (the
 * Inventory and Products cards, and the Purchases suggestions).
 */
export function LowStockField({ value, onChange }: { value: number; onChange: (n: number) => void }) {
  return (
    <div>
      <div className={labelRow}>
        <label className={label}>Low Stock Alert</label>
      </div>
      <QtyInput value={value} onChange={onChange} aria-label="Low stock alert" className={`w-full mt-1 ${box}`} />    </div>
  );
}
