import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import {
  Boxes, Check, ChevronLeft, ChevronRight, Copy, Crown, FileText, Lock,
  Package, Pencil, Plus, Receipt, Settings, Shield, ShoppingCart, Trash2, Truck, User, UserCog, Users, X,
  type LucideIcon,
} from 'lucide-react';
import { peopleApi } from '../services/peopleApi';
import { useToast } from '../context/ToastContext';
import { ROLES } from '../lib/permissions';
import { errorMessage, savePrintLook } from './OrderShared';
import { ROLE_MENU as MENU, roleChipClass } from '../lib/staffRoles';
import type { Person, StaffRoleInfo, StaffRoles } from '../types';

/*
 * The owner's own staff roles (owner, 16 Nov 2026): a name and what the role may do, shared by all the
 * owner's firms. "Roles" on Staff lists them with the built-in ones; the editor makes and changes one.
 * The server keeps the same rules (RolePermissions#normalizeCustom); Settings and Staff stay the owners'.
 */

type Sub = { perm: string; label: string; needs: 'on' | 'edit' };
type Row =
  | { kind: 'switch'; perm: string; label: string; hint: string; sub?: Sub[] }
  | { kind: 'level'; view: string; manage: string; label: string; hint: string; sub?: Sub[] }
  | { kind: 'locked'; label: string; hint: string; lock: string };

const GROUPS: { title: string; rows: Row[] }[] = [
  {
    title: 'Selling',
    rows: [
      { kind: 'switch', perm: 'BILLING_CREATE', label: 'Make bills', hint: 'Billing page, by voice or by tap',
        sub: [{ perm: 'BILLING_PRICE_CHANGE', label: 'Change prices and give discounts on a bill', needs: 'on' }] },
      { kind: 'level', view: 'BILLS_VIEW', manage: 'BILLS_MANAGE', label: 'Bills', hint: 'Edit: record payments, edit and cancel bills',
        sub: [{ perm: 'BILLS_DELETE', label: 'Delete bills for good', needs: 'edit' }] },
    ],
  },
  {
    title: 'Stock',
    rows: [
      { kind: 'level', view: 'PRODUCTS_VIEW', manage: 'PRODUCTS_MANAGE', label: 'Products', hint: 'Edit: add and change products and their prices' },
      { kind: 'level', view: 'INVENTORY_VIEW', manage: 'INVENTORY_MANAGE', label: 'Inventory', hint: 'Edit: add, remove and move stock' },
      { kind: 'level', view: 'PURCHASES_VIEW', manage: 'PURCHASES_MANAGE', label: 'Purchases', hint: 'Edit: record purchases from suppliers' },
      { kind: 'level', view: 'SUPPLIERS_VIEW', manage: 'SUPPLIERS_MANAGE', label: 'Suppliers', hint: 'Edit: add suppliers and pay them' },
    ],
  },
  {
    title: 'Money',
    rows: [
      { kind: 'level', view: 'CUSTOMERS_VIEW', manage: 'CUSTOMERS_MANAGE', label: 'Customers', hint: 'Edit: add customers, collect payments',
        sub: [{ perm: 'DUES_CORRECT', label: 'Correct opening dues', needs: 'edit' }] },
    ],
  },
];

/** Every permission an own role may hold (the server's RolePermissions.CUSTOM_ALLOWED). */
const ALLOWED = new Set(GROUPS.flatMap((g) => g.rows.flatMap((r) => r.kind === 'switch'
  ? [r.perm, ...(r.sub ?? []).map((s) => s.perm)]
  : r.kind === 'level' ? [r.view, r.manage, ...(r.sub ?? []).map((s) => s.perm)] : [])));

/** Billing needs to find products and customers. */
const NEEDED_FOR_BILLING = ['PRODUCTS_VIEW', 'CUSTOMERS_VIEW'];

/** The rules the server keeps too: what goes with what. */
function normalize(input: Set<string>): Set<string> {
  const p = new Set([...input].filter((x) => ALLOWED.has(x)));
  if (!p.has('BILLING_CREATE')) p.delete('BILLING_PRICE_CHANGE');
  if (!p.has('BILLS_MANAGE')) p.delete('BILLS_DELETE');
  if (!p.has('CUSTOMERS_MANAGE')) p.delete('DUES_CORRECT');
  if (p.has('BILLING_CREATE')) NEEDED_FOR_BILLING.forEach((x) => p.add(x));
  for (const g of GROUPS) for (const r of g.rows) if (r.kind === 'level' && p.has(r.manage)) p.add(r.view);
  return p;
}

const labelClass = 'text-xs font-semibold text-outline uppercase tracking-wider';
const fieldClass =
  'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';

/**
 * A dialog above whatever is open (Add staff member included): drawn at page level, and Escape closes
 * only this one.
 */
const openDialogs: symbol[] = [];

function TopDialog({ title, wide, flush, actions, onClose, children }: {
  title: string;
  wide?: boolean;
  /** No padding: the children lay out their own panes (Roles). */
  flush?: boolean;
  /** Buttons beside the close button. */
  actions?: ReactNode;
  onClose: () => void;
  children: ReactNode;
}) {
  const closeRef = useRef(onClose);
  useLayoutEffect(() => { closeRef.current = onClose; });
  useEffect(() => {
    // Only the dialog on top answers Escape (the editor over Roles, either over Add staff member).
    const me = Symbol('dialog');
    openDialogs.push(me);
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || openDialogs[openDialogs.length - 1] !== me) return;
      e.stopPropagation();
      closeRef.current();
    };
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      openDialogs.splice(openDialogs.indexOf(me), 1);
    };
  }, []);
  return createPortal(
    <div className={`fixed inset-0 bg-black/40 backdrop-blur-sm flex justify-center z-[60] overflow-y-auto ${
      'items-center p-4'}`}
      onMouseDown={(e) => { e.stopPropagation(); onClose(); }}>
      <div className={flush
        ? 'bg-white w-full max-w-3xl shadow-2xl rounded-2xl flex flex-col h-[min(580px,calc(100dvh-2rem))] sm:h-[min(640px,calc(100vh-2rem))] overflow-hidden'
        : `bg-white rounded-2xl p-5 sm:p-6 w-full ${wide ? 'max-w-4xl' : 'max-w-lg'} shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto`}
        onMouseDown={(e) => e.stopPropagation()} role="dialog" aria-label={title}>
        <div className={flush
          ? 'flex items-center justify-between gap-3 px-5 sm:px-6 py-4 border-b border-outline-variant/30 shrink-0'
          : 'flex items-center justify-between mb-5'}>
          <h3 className="text-lg font-bold text-on-surface flex items-center gap-2">
            <Shield size={18} className="text-primary" />
            {title}
          </h3>
          <div className="flex items-center gap-2">
            {actions}
            <button type="button" onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close">
              <X size={20} />
            </button>
          </div>
        </div>
        {children}
      </div>
    </div>,
    document.body,
  );
}

function Switch({ on, label, onChange }: { on: boolean; label: string; onChange: (on: boolean) => void }) {
  return (
    <button type="button" role="switch" aria-checked={on} aria-label={label} onClick={() => onChange(!on)}
      className={`relative w-9 h-5 shrink-0 rounded-full transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-primary/30 ${on ? 'bg-primary' : 'bg-outline-variant'}`}>
      <span className={`absolute top-0.5 left-0.5 w-4 h-4 rounded-full bg-white shadow transition-transform ${on ? 'translate-x-4' : ''}`} />
    </button>
  );
}

function Levels({ value, label, offLocked, onChange }: { value: 0 | 1 | 2; label: string; offLocked: boolean; onChange: (v: 0 | 1 | 2) => void }) {
  return (
    <div className="inline-flex gap-0.5 p-[3px] rounded-[10px] bg-surface-container-low border border-outline-variant/40 shrink-0" role="group" aria-label={label}>
      {(['Off', 'View', 'Edit'] as const).map((t, i) => {
        const on = value === i;
        const disabled = i === 0 && offLocked;
        return (
          <button key={t} type="button" aria-pressed={on} disabled={disabled} onClick={() => onChange(i as 0 | 1 | 2)}
            title={disabled ? 'Billing needs it' : undefined}
            className={`h-7 min-w-[46px] px-2 rounded-[7px] text-xs font-medium transition-colors disabled:opacity-40 disabled:cursor-not-allowed ${
              on ? `bg-white shadow-[0_1px_2px_rgba(41,38,27,0.12)] ${i === 2 ? 'text-primary' : 'text-on-surface'}` : 'text-on-surface-variant hover:text-on-surface'
            }`}>
            {t}
          </button>
        );
      })}
    </div>
  );
}

/**
 * Make or change an own role: a name, then what it may do. "Copy to new role" on Roles starts it from a
 * built-in role's permissions; the side shows the menu the role's people will see.
 */
export function RoleEditor({ role, builtIn, ownerId, startFrom, onClose, onSaved }: {
  role: StaffRoleInfo | null;
  builtIn: StaffRoles['builtIn'];
  /** Whose firms a new role is for, when the caller looks after more than one owner's. */
  ownerId?: number;
  /** A new role copied from this built-in one ("Copy to new role" on Roles). */
  startFrom?: string;
  onClose: () => void;
  onSaved: (role: StaffRoleInfo) => void;
}) {
  const { showToast } = useToast();
  const [name, setName] = useState(role?.name ?? '');
  const [perms, setPerms] = useState<Set<string>>(() => normalize(new Set(
    role?.permissions ?? builtIn.find((b) => b.role === startFrom)?.permissions ?? [])));
  const [saving, setSaving] = useState(false);

  const update = (next: Set<string>) => setPerms(normalize(next));
  const toggle = (perm: string, on: boolean) => {
    const next = new Set(perms);
    if (on) next.add(perm); else next.delete(perm);
    update(next);
  };
  const levelOf = (r: Extract<Row, { kind: 'level' }>): 0 | 1 | 2 => (perms.has(r.manage) ? 2 : perms.has(r.view) ? 1 : 0);
  const setLevel = (r: Extract<Row, { kind: 'level' }>, v: 0 | 1 | 2) => {
    const next = new Set(perms);
    next.delete(r.view);
    next.delete(r.manage);
    if (v >= 1) next.add(r.view);
    if (v === 2) next.add(r.manage);
    update(next);
  };

  const pages = MENU.filter((m) => perms.has(m.perm)).length;
  const trimmed = name.trim();
  const valid = trimmed.length > 0 && perms.size > 0;

  const save = async () => {
    if (!valid) return;
    setSaving(true);
    try {
      const data = { name: trimmed, permissions: [...perms] };
      const res = role ? await peopleApi.updateRole(role.id, data) : await peopleApi.createRole({ ...data, ownerId });
      showToast(role ? `${res.data.name} saved` : `${res.data.name} added to your roles`, 'success');
      onSaved(res.data);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't save the role"), 'error');
    } finally {
      setSaving(false);
    }
  };

  return (
    <TopDialog title={role ? `Edit ${role.name}` : 'New role'} wide onClose={onClose}>
      <div className="space-y-4">
        <div>
          <label className={labelClass} htmlFor="role-name">Role name</label>
          <input id="role-name" type="text" value={name} maxLength={30} onChange={(e) => setName(e.target.value)}
            placeholder="Delivery Boy, Billing Clerk…" autoComplete="off" className={fieldClass} autoFocus={!role} />
        </div>
        <div className="grid gap-5 lg:grid-cols-[1fr_210px] items-start">
          <div className="rounded-xl border border-outline-variant/40 overflow-hidden">
            {GROUPS.map((g) => (
              <div key={g.title}>
                <div className="px-4 pt-3 pb-1.5 text-[10px] font-semibold text-outline uppercase tracking-[0.07em] bg-surface-container-low/60 border-t border-outline-variant/30 first:border-t-0">
                  {g.title}
                </div>
                {g.rows.map((r) => {
                  const on = r.kind === 'switch' ? perms.has(r.perm) : r.kind === 'level' ? levelOf(r) : 0;
                  const neededForBilling = r.kind === 'level' && perms.has('BILLING_CREATE') && NEEDED_FOR_BILLING.includes(r.view);
                  return (
                    <div key={r.label} className="border-t border-outline-variant/30">
                      <div className={`flex items-center gap-3 px-4 py-3 ${r.kind === 'locked' ? 'opacity-70' : ''}`}>
                        <div className="flex-1 min-w-0">
                          <div className="text-sm font-semibold text-on-surface">{r.label}</div>
                          <div className="text-[12px] text-outline">
                            {r.hint}
                            {neededForBilling && <span className="text-primary"> · needed for billing</span>}
                          </div>
                        </div>
                        {r.kind === 'locked' ? (
                          <span className="inline-flex items-center gap-1.5 text-xs text-outline shrink-0"><Lock size={14} />{r.lock}</span>
                        ) : r.kind === 'switch' ? (
                          <Switch on={!!on} label={r.label} onChange={(v) => toggle(r.perm, v)} />
                        ) : (
                          <Levels value={on as 0 | 1 | 2} label={r.label} offLocked={neededForBilling} onChange={(v) => setLevel(r, v)} />
                        )}
                      </div>
                      {r.kind !== 'locked' && (r.sub ?? [])
                        .filter((s) => (s.needs === 'edit' ? on === 2 : !!on))
                        .map((s) => (
                          <div key={s.perm} className="flex items-center gap-3 pl-8 pr-4 pb-3 -mt-1">
                            <span className="w-3 h-3 -mt-2 border-l-2 border-b-2 border-outline-variant/60 rounded-bl shrink-0" />
                            <div className="flex-1 text-[13px] text-on-surface-variant">{s.label}</div>
                            <Switch on={perms.has(s.perm)} label={s.label} onChange={(v) => toggle(s.perm, v)} />
                          </div>
                        ))}
                    </div>
                  );
                })}
              </div>
            ))}
          </div>

          <div className="rounded-xl bg-surface-container-low border border-outline-variant/30 p-4 lg:sticky lg:top-0">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Their menu</div>
            <div className="mt-2 space-y-0.5">
              {MENU.map((m) => {
                const has = perms.has(m.perm);
                const viewOnly = has && m.edit && !perms.has(m.edit);
                return (
                  <div key={m.label} className={`flex items-center gap-2 px-2 py-1.5 rounded-lg text-[13px] ${has ? 'text-on-surface' : 'text-outline/50 line-through'}`}>
                    <span className={`w-1.5 h-1.5 rounded-full shrink-0 ${has ? 'bg-primary' : 'bg-outline-variant/60'}`} />
                    {m.label}
                    {viewOnly && <span className="ml-auto text-[10px] font-medium text-outline no-underline">view only</span>}
                  </div>
                );
              })}
            </div>
            <div className="mt-3 pt-3 border-t border-outline-variant/40 text-[12px] text-outline">
              <b className="text-on-surface">{pages}</b> of {MENU.length} pages
            </div>
          </div>
        </div>

        <div className="flex flex-col-reverse sm:flex-row sm:items-center gap-3 pt-1">
          <p className="text-[12px] text-outline sm:flex-1">
            {role ? 'Saving changes it for everyone who has it, in every firm.' : 'Shared by all your firms. You can change it later.'}
          </p>
          <div className="flex gap-3 sm:w-80">
            <button type="button" onClick={onClose} style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1' }}>
              Cancel
            </button>
            <button type="button" onClick={save} disabled={saving || !valid}
              className="flex-1 inline-flex items-center justify-center gap-2 px-4 py-3 rounded-xl bg-primary text-white text-sm font-semibold transition-colors hover:bg-primary-light disabled:opacity-50 disabled:cursor-not-allowed">
              {saving ? 'Saving…' : role ? 'Save role' : 'Create role'}
            </button>
          </div>
        </div>
      </div>
    </TopDialog>
  );
}

/** The pages a role's tiles show on Roles, in the menu's order. `edit`: what makes it more than view-only. */
const TILES: { label: string; icon: LucideIcon; perm: string; edit?: string }[] = [
  { label: 'Billing', icon: Receipt, perm: 'BILLING_CREATE' },
  { label: 'Bills', icon: FileText, perm: 'BILLS_VIEW', edit: 'BILLS_MANAGE' },
  { label: 'Products', icon: Package, perm: 'PRODUCTS_VIEW', edit: 'PRODUCTS_MANAGE' },
  { label: 'Inventory', icon: Boxes, perm: 'INVENTORY_VIEW', edit: 'INVENTORY_MANAGE' },
  { label: 'Purchases', icon: ShoppingCart, perm: 'PURCHASES_VIEW', edit: 'PURCHASES_MANAGE' },
  { label: 'Suppliers', icon: Truck, perm: 'SUPPLIERS_VIEW', edit: 'SUPPLIERS_MANAGE' },
  { label: 'Customers', icon: Users, perm: 'CUSTOMERS_VIEW', edit: 'CUSTOMERS_MANAGE' },
  // Staff is account-level (STAFF_MANAGE): owners', and a Manager's in their firms (PeopleService).
  { label: 'Staff', icon: UserCog, perm: 'STAFF' },
  { label: 'Settings', icon: Settings, perm: 'SETTINGS_MANAGE' },
];

const EXTRAS = [
  { perm: 'BILLING_PRICE_CHANGE', label: 'Change prices and give discounts on a bill' },
  { perm: 'BILLS_DELETE', label: 'Delete bills for good' },
  { perm: 'DUES_CORRECT', label: 'Correct opening dues' },
];

/** One role on Roles: a built-in one or an own one, with who has it. */
type Entry = {
  key: string;
  name: string;
  /** The built-in role, or CUSTOM: its chip colour. The list has no coloured dots (owner, 19 Nov 2026). */
  role: string;
  ready: boolean;
  permissions: string[];
  count: number;
  custom?: StaffRoleInfo;
};

const countText = (n: number) => (n === 1 ? '1 person' : `${n} people`);

function Section({ title, count, children }: { title: string; count?: number; children: ReactNode }) {
  return (
    <div className="mt-5">
      <div className="flex items-center gap-2 mb-2">
        <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.06em]">{title}</span>
        {count != null && <span className="text-[11px] font-semibold text-outline-variant">{count}</span>}
      </div>
      {children}
    </div>
  );
}

function Tiles({ tiles, full }: { tiles: typeof TILES; full: boolean }) {
  return (
    <div className="grid grid-cols-2 sm:grid-cols-3 gap-2">
      {tiles.map((t) => {
        const Icon = t.icon;
        return (
          <div key={t.label} className={`flex items-center gap-2.5 px-3 py-2.5 rounded-xl text-[13px] min-w-0 ${
            full ? 'bg-white border border-primary/25 text-on-surface font-medium' : 'bg-surface-container-low border border-transparent text-on-surface-variant'}`}>
            <Icon size={16} className={`shrink-0 ${full ? 'text-primary' : 'text-outline'}`} />
            <span className="truncate">{t.label}</span>
          </div>
        );
      })}
    </div>
  );
}

/**
 * Every role (16 Nov 2026 redesign): a short list (name and how many people) and, beside it, what the
 * chosen role can do as page tiles. Built-in roles are fixed and can be copied into a new own role; own
 * roles can be changed, and deleted while nobody has them. On phones the list comes first, then the role.
 */
export function RolesDialog({ info, people, youOwn, onClose, onChanged }: {
  info: StaffRoles;
  people: Person[];
  /** The caller is a firm's main owner ("like you" on Owner). */
  youOwn: boolean;
  onClose: () => void;
  /** After a role was made, changed or deleted: load the roles (and staff) again. */
  onChanged: () => void;
}) {
  const { showToast } = useToast();
  const [editing, setEditing] = useState<{ role: StaffRoleInfo | null; startFrom?: string } | null>(null);
  const [confirmDelete, setConfirmDelete] = useState<number | null>(null);
  const [busy, setBusy] = useState(false);
  const [selected, setSelected] = useState<string>(() => (info.roles[0] ? `c${info.roles[0].id}` : 'MANAGER'));
  const [phoneDetail, setPhoneDetail] = useState(false);
  const canMake = info.editableOwners.length > 0;

  const own: Entry[] = info.roles.map((r) => ({
    key: `c${r.id}`, name: r.name, role: 'CUSTOM', ready: false, permissions: r.permissions, count: r.people,
    custom: r,
  }));
  const ready: Entry[] = ROLES.map((r) => {
    const holders = people.filter((p) => p.firms.some((f) => f.role === r.value));
    return {
      key: r.value, name: r.label, role: r.value, ready: true, count: holders.length,
      permissions: info.builtIn.find((b) => b.role === r.value)?.permissions ?? [],
    };
  });
  const all = [...own, ...ready];
  const current = all.find((e) => e.key === selected) ?? ready.find((e) => e.key === 'MANAGER') ?? all[0];

  const choose = (key: string) => { setSelected(key); setConfirmDelete(null); setPhoneDetail(true); };

  const remove = async (r: StaffRoleInfo) => {
    setBusy(true);
    try {
      await peopleApi.deleteRole(r.id);
      showToast(`${r.name} deleted`, 'success');
      setConfirmDelete(null);
      setPhoneDetail(false);
      onChanged();
    } catch (err) {
      showToast(errorMessage(err, `Couldn't delete ${r.name}`), 'error');
    } finally {
      setBusy(false);
    }
  };

  const item = (e: Entry) => {
    const on = e.key === current.key;
    return (
      <button key={e.key} type="button" onClick={() => choose(e.key)} aria-current={on ? 'true' : undefined}
        className={`w-full flex items-center gap-2.5 px-5 sm:px-3 py-3.5 sm:py-2.5 sm:rounded-lg text-left text-sm transition-colors ${
          on ? 'text-on-surface sm:bg-primary-container/45 sm:text-primary sm:font-semibold' : 'text-on-surface hover:bg-surface-container'}`}>
        <span className="flex-1 truncate">{e.name}</span>
        {e.count > 0 && (
          <span className={`inline-flex items-center gap-1 text-xs ${on ? 'sm:text-primary text-outline' : 'text-outline'}`}>
            <User size={12} />{e.count}
          </span>
        )}
        <ChevronRight size={16} className="text-outline-variant shrink-0 sm:hidden" />
      </button>
    );
  };

  const has = new Set(current.role === 'OWNER'
    ? [...TILES.flatMap((t) => (t.edit ? [t.perm, t.edit] : [t.perm])), ...EXTRAS.map((x) => x.perm)]
    : current.permissions);
  if (current.role === 'MANAGER') has.add('STAFF');
  const full = TILES.filter((t) => (t.edit ? has.has(t.edit) : has.has(t.perm)));
  const view = TILES.filter((t) => t.edit && has.has(t.perm) && !has.has(t.edit));
  const extras = EXTRAS.filter((x) => has.has(x.perm));
  const custom = current.custom;

  return (
    <>
      <TopDialog title="Roles" flush onClose={onClose}
        actions={canMake && (
          <button type="button" onClick={() => setEditing({ role: null })}
            className="inline-flex items-center gap-1.5 h-9 px-3.5 rounded-xl bg-primary text-white text-sm font-semibold hover:bg-primary-light">
            <Plus size={16} />New role
          </button>
        )}>
        <div className="flex-1 min-h-0 flex sm:grid sm:grid-cols-[230px_1fr] sm:grid-rows-1">
          <nav aria-label="Roles"
            className={`${phoneDetail ? 'hidden' : 'flex-1'} sm:block min-h-0 overflow-y-auto sm:border-r border-outline-variant/30 sm:bg-surface-container-low/50 py-3`}>
            <div className="px-5 sm:px-4 pb-1.5 text-[11px] font-semibold text-outline uppercase tracking-[0.06em]">Your roles</div>
            {own.length > 0 ? (
              <div className="divide-y divide-outline-variant/25 sm:divide-y-0 sm:px-2 sm:space-y-0.5">{own.map(item)}</div>
            ) : (
              <div className="px-5 sm:px-4 py-2 text-[13px] text-outline">None yet</div>
            )}
            <div className="px-5 sm:px-4 pt-5 pb-1.5 text-[11px] font-semibold text-outline uppercase tracking-[0.06em]">Ready-made</div>
            <div className="divide-y divide-outline-variant/25 sm:divide-y-0 sm:px-2 sm:space-y-0.5">{ready.map(item)}</div>
          </nav>

          <section aria-label={current.name}
            className={`${phoneDetail ? 'flex-1' : 'hidden'} sm:block min-h-0 overflow-y-auto px-5 sm:px-6 pt-4 sm:pt-6 pb-6`}>
            {/* One line: (back, on phones) the role, then what can be done with it. */}
            <div className="flex items-center gap-2">
              <button type="button" onClick={() => setPhoneDetail(false)} aria-label="Back to roles"
                className="sm:hidden w-8 h-8 -ml-1.5 shrink-0 rounded-lg grid place-items-center text-on-surface-variant hover:bg-surface-container-low">
                <ChevronLeft size={18} />
              </button>
              <span className={`min-w-0 truncate inline-flex items-center gap-1 text-[11px] font-bold uppercase tracking-wider px-2.5 py-1 rounded-md ${roleChipClass(current.role)}`}>
                {current.role === 'OWNER' && <Crown size={12} className="shrink-0" />}<span className="truncate">{current.name}</span>
              </span>
              {current.ready ? (
                canMake && current.role !== 'OWNER' && (
                  <button type="button" onClick={() => setEditing({ role: null, startFrom: current.role })}
                    className="ml-auto shrink-0 inline-flex items-center gap-1.5 h-8 px-3 rounded-lg border border-outline-variant/60 text-xs font-semibold text-on-surface-variant hover:bg-surface-container-low whitespace-nowrap">
                    <Copy size={14} /><span className="sm:hidden">Copy</span><span className="hidden sm:inline">Copy to new role</span>
                  </button>
                )
              ) : custom?.editable && (
                <div className="ml-auto shrink-0 flex items-center gap-1.5">
                  <button type="button" onClick={() => setEditing({ role: custom })}
                    className="inline-flex items-center gap-1.5 h-8 px-3 rounded-lg border border-outline-variant/60 text-xs font-semibold text-on-surface hover:bg-surface-container-low">
                    <Pencil size={14} />Edit
                  </button>
                  <button type="button" onClick={() => setConfirmDelete(custom.id)} disabled={custom.people > 0}
                    aria-label={`Delete ${custom.name}`}
                    title={custom.people > 0 ? `Give its ${countText(custom.people)} another role first` : `Delete ${custom.name}`}
                    className="w-8 h-8 rounded-lg grid place-items-center text-red-600 hover:bg-red-50 disabled:text-outline/40 disabled:hover:bg-transparent disabled:cursor-not-allowed">
                    <Trash2 size={16} />
                  </button>
                </div>
              )}
            </div>

            {custom && confirmDelete === custom.id && (
              <div className="mt-4 flex flex-wrap items-center gap-2 rounded-lg bg-red-50 border border-red-100 px-3 py-2">
                <span className="flex-1 text-[13px] text-red-800">Delete {custom.name}? Nobody has it.</span>
                <button type="button" onClick={() => setConfirmDelete(null)} disabled={busy}
                  className="px-3 h-8 rounded-lg text-xs font-semibold text-on-surface bg-white border border-outline-variant/60">Cancel</button>
                <button type="button" onClick={() => void remove(custom)} disabled={busy}
                  className="px-3 h-8 rounded-lg text-xs font-semibold text-white bg-red-600 hover:bg-red-700 disabled:opacity-60 inline-flex items-center gap-1">
                  <Check size={13} />{busy ? 'Deleting…' : 'Delete'}
                </button>
              </div>
            )}

            {full.length > 0 && <Section title="Full access" count={full.length}><Tiles tiles={full} full /></Section>}
            {view.length > 0 && <Section title="View only" count={view.length}><Tiles tiles={view} full={false} /></Section>}
            {extras.length > 0 && (
              <Section title="Also allowed">
                <div className="space-y-1.5">
                  {extras.map((x) => (
                    <div key={x.perm} className="flex items-center gap-2 text-[13px] text-on-surface">
                      <Check size={16} className="text-primary shrink-0" />{x.label}
                    </div>
                  ))}
                </div>
              </Section>
            )}
            {current.role === 'OWNER' && (
              <p className="mt-5 text-[12px] text-outline">
                {youOwn ? "The firm's plan and payments stay with you." : "The firm's plan and payments stay with the main owner."}
              </p>
            )}
          </section>
        </div>
      </TopDialog>
      {editing && (
        <RoleEditor
          role={editing.role}
          startFrom={editing.startFrom}
          builtIn={info.builtIn}
          ownerId={info.editableOwners[0]}
          onClose={() => setEditing(null)}
          onSaved={(r) => { setEditing(null); setSelected(`c${r.id}`); onChanged(); }}
        />
      )}
    </>
  );
}
