import { useCallback, useEffect, useMemo, useState } from 'react';
import { Pencil, Plus, Power, PowerOff, Star, Trash2, Warehouse as WarehouseIcon, X } from 'lucide-react';
import { warehouseApi, type Warehouse } from '../services/warehouseApi';
import { useToast } from '../context/ToastContext';
import { errorMessage } from './OrderShared';
import SettingsSectionHeader from './SettingsSectionHeader';

/** Outlined-peach button — same look as the site's other modal / toolbar buttons. */
const outlineButton: React.CSSProperties = {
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
  justifyContent: 'center',
  gap: 8,
  cursor: 'pointer',
  transition: 'background 0.15s, border-color 0.15s, color 0.15s',
  whiteSpace: 'nowrap',
  fontFamily: 'inherit',
  outline: 'none',
};

const inputClass =
  'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';

/** A row's icon buttons (edit, make default, switch off), and the empty slot where a row has no such action. */
const iconButton =
  'w-8 h-8 rounded-lg flex items-center justify-center text-on-surface-variant transition-colors disabled:opacity-50';
const emptySlot = <span className="w-8 h-8 shrink-0" aria-hidden />;

/** A warehouse as shown: the saved one with any unsaved edits on top, or a new one not saved yet. */
interface Row {
  key: string;
  id: number | null;
  /** The firm's built-in Shop: shown, not changed here. */
  isShop: boolean;
  name: string;
  address: string | null;
  active: boolean;
  productCount: number;
  dirty: boolean;
}

interface Edit { name?: string; address?: string | null; active?: boolean }
interface Added { key: string; name: string; address: string | null }

/**
 * Settings → Warehouses (Owner only): add, rename, set default, deactivate.
 * Read-only until Edit. While editing, every change is kept as a draft (marked
 * "Unsaved"); the section's Save applies them, Cancel throws them away.
 * `shopId`: this tab's firm, fixed when Save is pressed.
 */
export default function WarehouseSettings({ shopId }: { shopId: number }) {
  const { showToast } = useToast();
  const [warehouses, setWarehouses] = useState<Warehouse[]>([]);
  const [loading, setLoading] = useState(true);
  // The add / rename popup. The row buttons work at once; Save and Cancel show once anything is
  // changed (owner, 19 Nov 2026).
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [editing, setEditing] = useState<Row | 'new' | null>(null);
  // Drafts
  const [edits, setEdits] = useState<Record<number, Edit>>({});
  const [added, setAdded] = useState<Added[]>([]);
  const [defaultKey, setDefaultKey] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      const res = await warehouseApi.getAllWithTotals();
      setWarehouses(res.data);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't load the warehouses"), 'error');
    } finally {
      setLoading(false);
    }
  }, [showToast]);

  useEffect(() => { void load(); }, [load]);

  const savedDefaultKey = useMemo(() => {
    const d = warehouses.find((w) => w.isDefault);
    return d ? `id:${d.id}` : null;
  }, [warehouses]);
  const effectiveDefault = defaultKey ?? savedDefaultKey;

  const rows: Row[] = useMemo(() => [
    ...warehouses.map((w) => {
      const e = edits[w.id] ?? {};
      return {
        key: `id:${w.id}`, id: w.id, isShop: !!w.isShop,
        name: e.name ?? w.name,
        address: e.address !== undefined ? e.address : w.address,
        active: e.active ?? w.active,
        productCount: w.productCount ?? 0,
        dirty: Object.keys(e).length > 0 || (defaultKey !== null && defaultKey !== savedDefaultKey && (defaultKey === `id:${w.id}`)),
      };
    }),
    ...added.map((a) => ({ key: a.key, id: null, isShop: false, name: a.name, address: a.address, active: true, productCount: 0, dirty: true })),
  ], [warehouses, edits, added, defaultKey, savedDefaultKey]);

  const dirty = added.length > 0 || Object.keys(edits).length > 0 || (defaultKey !== null && defaultKey !== savedDefaultKey);

  const editSaved = (id: number, change: Edit) => {
    const original = warehouses.find((w) => w.id === id)!;
    setEdits((prev) => {
      const next: Edit = { ...prev[id], ...change };
      // Drop fields that are back to their saved value, so "Unsaved" disappears when undone.
      if (next.name === original.name) delete next.name;
      if (next.address !== undefined && (next.address ?? null) === (original.address ?? null)) delete next.address;
      if (next.active === original.active) delete next.active;
      const copy = { ...prev };
      if (Object.keys(next).length) copy[id] = next; else delete copy[id];
      return copy;
    });
  };

  /** Applies the drafts for `firmId`; resolves to the number of changes applied. */
  const commit = async (firmId: number) => {
    let count = 0;
    // What has been applied so far. If a later call fails, only these are dropped
    // from the drafts, so Save again retries the rest without re-creating anything.
    const createdKeys = new Set<string>();
    const renamedIds = new Set<number>();
    const toggledIds = new Set<number>();
    let defaultApplied = false;
    try {
      for (const a of added) {
        await warehouseApi.create({ name: a.name, address: a.address ?? undefined, makeDefault: effectiveDefault === a.key }, firmId);
        createdKeys.add(a.key); count++;
        if (effectiveDefault === a.key) defaultApplied = true;
      }
      for (const [id, e] of Object.entries(edits)) {
        const w = warehouses.find((x) => x.id === Number(id))!;
        if (e.name !== undefined || e.address !== undefined) {
          await warehouseApi.update(w.id, { name: e.name ?? w.name, address: (e.address !== undefined ? e.address : w.address) ?? undefined }, firmId);
          renamedIds.add(w.id); count++;
        }
      }
      // Activations before the default (only an active one can be made default), deactivations
      // after it, so the old default can be deactivated in the same save.
      const toggle = async (active: boolean) => {
        for (const [id, e] of Object.entries(edits)) {
          if (e.active === active) {
            await warehouseApi.setActive(Number(id), e.active, firmId);
            toggledIds.add(Number(id)); count++;
          }
        }
      };
      await toggle(true);
      if (effectiveDefault && effectiveDefault !== savedDefaultKey && effectiveDefault.startsWith('id:')) {
        await warehouseApi.makeDefault(Number(effectiveDefault.slice(3)), firmId);
        defaultApplied = true; count++;
      }
      await toggle(false);
      return count;
    } finally {
      setAdded((prev) => prev.filter((a) => !createdKeys.has(a.key)));
      setEdits((prev) => {
        const next: Record<number, Edit> = {};
        for (const [id, e] of Object.entries(prev)) {
          const rest: Edit = { ...e };
          if (renamedIds.has(Number(id))) { delete rest.name; delete rest.address; }
          if (toggledIds.has(Number(id))) delete rest.active;
          if (Object.keys(rest).length) next[Number(id)] = rest;
        }
        return next;
      });
      if (defaultApplied) setDefaultKey(null);
      await load();
    }
  };

  // Save: this section's drafts only. If a change fails, the ones already applied are kept,
  // the rest stay as drafts with the error above them, and the section stays open to retry.
  const save = async () => {
    if (!dirty) { setError(''); return; }
    const firmId = shopId;
    setSaving(true);
    setError('');
    try {
      await commit(firmId);
      showToast('Warehouses saved', 'success');
    } catch (err) {
      setError(errorMessage(err, "Couldn't save the warehouses. Try again."));
    } finally {
      setSaving(false);
    }
  };

  const cancel = () => {
    setEdits({});
    setAdded([]);
    setDefaultKey(null);
    setEditing(null);
    setError('');
  };

  return (
    <div className="bg-white rounded-2xl border border-outline-variant/30 p-4 sm:p-6 mb-6">
      <SettingsSectionHeader
        title="Warehouses"
        titleId="warehouses-title"
        note="Godowns where you keep stock. Bills, purchases and stock moves use the default unless you pick another."
        editing={dirty}
        saving={saving}
        error={error}
        onCancel={cancel}
        onSave={save}
        className="mb-5"
      />

      {loading ? (
        <WarehouseRowsSkeleton />
      ) : (
        <div className="divide-y divide-outline-variant/30 rounded-xl border border-outline-variant/30">
          {rows.map((w) => {
            const isDefault = effectiveDefault === w.key;
            return (
              <div key={w.key} className={`flex items-center gap-3 px-4 py-3 ${w.active ? '' : 'opacity-60'}`}>
                <div className="w-9 h-9 rounded-lg bg-surface-container-low flex items-center justify-center text-on-surface-variant shrink-0">
                  <WarehouseIcon size={16} />
                </div>
                <div className="flex-1 min-w-0">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-sm font-semibold text-on-surface break-words min-w-0">{w.name}</span>
                    {isDefault && (
                      <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-primary/10 text-primary text-[10px] font-bold uppercase tracking-wide">
                        <Star size={10} /> Default
                      </span>
                    )}
                    {w.isShop && (
                      <span className="px-2 py-0.5 rounded-md bg-surface-container-high text-on-surface-variant text-[10px] font-bold uppercase tracking-wide">
                        Built in
                      </span>
                    )}
                    {!w.active && (
                      <span className="px-2 py-0.5 rounded-md bg-gray-100 text-gray-500 text-[10px] font-bold uppercase tracking-wide">Inactive</span>
                    )}
                    {w.dirty && (
                      <span className="px-2 py-0.5 rounded-md bg-amber-50 text-amber-700 text-[10px] font-bold uppercase tracking-wide">
                        {w.id === null ? 'New · unsaved' : 'Unsaved'}
                      </span>
                    )}
                  </div>
                  <div className="text-xs text-outline mt-0.5">
                    {w.isShop && (isDefault ? 'Your shop: stock is kept and billed here · ' : 'Loose stock at the counter, for items packed at the shop · ')}
                    {w.id === null ? 'Added when you save' : `${w.productCount} product${w.productCount === 1 ? '' : 's'} in stock`}
                    {w.address ? ` · ${w.address}` : ''}
                  </div>
                </div>
                {/* Three slots (edit, make default, switch off or remove), left
                    empty where a row has no such action, so the icons stand in straight columns.
                    The Shop is built in: never renamed or switched off; it may be the default. */}
                {(
                <div className="flex items-center gap-1 shrink-0">
                  {w.isShop ? emptySlot : (
                    <button
                      type="button"
                      onClick={() => setEditing(w)}
                      disabled={saving}
                      className={`${iconButton} hover:bg-surface-container-high`}
                      aria-label={`Edit ${w.name}`}
                      data-tooltip="Edit"
                    >
                      <Pencil size={14} />
                    </button>
                  )}
                  {!isDefault && w.active ? (
                    <button
                      type="button"
                      onClick={() => setDefaultKey(w.key)}
                      disabled={saving}
                      className={`${iconButton} hover:bg-surface-container-high`}
                      aria-label="Make default"
                      data-tooltip="Make default"
                    >
                      <Star size={14} />
                    </button>
                  ) : emptySlot}
                  {w.isShop || (isDefault && w.id !== null) ? emptySlot : w.id === null ? (
                    <button
                      type="button"
                      onClick={() => {
                        setAdded((prev) => prev.filter((a) => a.key !== w.key));
                        if (defaultKey === w.key) setDefaultKey(null);
                      }}
                      disabled={saving}
                      className={`${iconButton} hover:bg-red-50 hover:text-red-600`}
                      aria-label="Remove"
                      data-tooltip="Remove"
                      data-tooltip-align="end"
                    >
                      <Trash2 size={14} />
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={() => editSaved(w.id!, { active: !w.active })}
                      disabled={saving}
                      className={`${iconButton} ${w.active ? 'hover:bg-red-50 hover:text-red-600' : 'hover:bg-emerald-50 hover:text-emerald-700'}`}
                      aria-label={w.active ? 'Deactivate' : 'Activate'}
                      data-tooltip={w.active ? 'Deactivate' : 'Activate'}
                      data-tooltip-align="end"
                    >
                      {w.active ? <PowerOff size={14} /> : <Power size={14} />}
                    </button>
                  )}
                </div>
                )}
              </div>
            );
          })}
        </div>
      )}

      {!loading && (
        <button type="button" onClick={() => setEditing('new')} disabled={saving} style={outlineButton} className="mt-3 w-full sm:w-auto disabled:opacity-50">
          <Plus size={14} />
          Add Warehouse
        </button>
      )}

      {editing && (
        <WarehouseDialog
          warehouse={editing === 'new' ? null : editing}
          onClose={() => setEditing(null)}
          onApply={({ name, address, makeDefault }) => {
            if (editing === 'new') {
              const key = `new:${Date.now()}`;
              setAdded((prev) => [...prev, { key, name, address }]);
              if (makeDefault) setDefaultKey(key);
            } else if (editing.id === null) {
              setAdded((prev) => prev.map((a) => (a.key === editing.key ? { ...a, name, address } : a)));
            } else {
              editSaved(editing.id, { name, address });
            }
            setEditing(null);
          }}
        />
      )}
    </div>
  );
}

/**
 * Skeleton for the warehouse list — same bordered, divided list and row layout
 * (icon tile, name + stock line) as the real rows, read-only as the section opens.
 */
function WarehouseRowsSkeleton() {
  return (
    <div className="divide-y divide-outline-variant/30 rounded-xl border border-outline-variant/30">
      {[0, 1].map((i) => (
        <div key={i} className="flex items-center gap-3 px-4 py-3">
          <div className="sk w-9 h-9 rounded-lg shrink-0" />
          <div className="flex-1 min-w-0">
            <div className="sk h-4 w-32" />
            <div className="sk h-3 w-48 max-w-full mt-1.5" />
          </div>
        </div>
      ))}
    </div>
  );
}

/** Add / rename popup — same shell as the site's compact modals (e.g. Record Payment). */
function WarehouseDialog({
  warehouse,
  onClose,
  onApply,
}: {
  warehouse: Row | null;
  onClose: () => void;
  onApply: (values: { name: string; address: string | null; makeDefault: boolean }) => void;
}) {
  const [name, setName] = useState(warehouse?.name ?? '');
  const [address, setAddress] = useState(warehouse?.address ?? '');
  const [makeDefault, setMakeDefault] = useState(false);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  // Nothing is sent to the server here; the change is saved with the Warehouses section's Save.
  const save = () => {
    if (!name.trim()) return;
    onApply({ name: name.trim(), address: address.trim() || null, makeDefault });
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={warehouse ? 'Edit warehouse' : 'Add warehouse'}
      onMouseDown={onClose}
      className="overflow-y-auto"
      style={{
        position: 'fixed', inset: 0, zIndex: 50, display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 16, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-sm my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', padding: 20 }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface m-0">{warehouse ? 'Edit Warehouse' : 'Add Warehouse'}</h3>
          <button onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close"><X size={20} /></button>
        </div>
        <div className="space-y-4">
          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Name</label>
            <input
              type="text"
              value={name}
              maxLength={100}
              autoFocus
              onChange={(e) => setName(e.target.value)}
              onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); save(); } }}
              placeholder="e.g. Godown 2"
              className={inputClass}
            />
          </div>
          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Address (optional)</label>
            <input
              type="text"
              value={address}
              maxLength={300}
              onChange={(e) => setAddress(e.target.value)}
              placeholder="e.g. Industrial Area, Plot 12"
              className={inputClass}
            />
          </div>
          {!warehouse && (
            <label className="flex items-center gap-2 text-sm text-on-surface cursor-pointer">
              <input type="checkbox" checked={makeDefault} onChange={(e) => setMakeDefault(e.target.checked)} className="accent-[#d97757]" />
              Make this the default warehouse
            </label>
          )}
          <div className="flex gap-3 pt-2">
            <button type="button" onClick={onClose}
              style={{ ...outlineButton, flex: 1, padding: '12px 16px', borderColor: '#c9c4b1' }}>
              Cancel
            </button>
            <button type="button" onClick={save} disabled={!name.trim()}
              style={{ ...outlineButton, flex: 1, padding: '12px 16px', opacity: !name.trim() ? 0.55 : 1 }}>
              {warehouse ? 'Done' : 'Add Warehouse'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
