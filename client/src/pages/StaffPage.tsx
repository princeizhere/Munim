import { useCallback, useEffect, useMemo, useState } from 'react';
import { Plus, X, UserCog, ShieldCheck, ShieldOff, ImageOff, KeyRound, Store, Trash2, Search, Shield, History, ChevronDown, ChevronUp } from 'lucide-react';
import { peopleApi } from '../services/peopleApi';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { ROLES, accessRoleLabel, isMainOwner } from '../lib/permissions';
import SelectMenu, { type SelectOption } from '../components/SelectMenu';
import { FilterButton, MultiFilterModal } from '../components/MultiFilter';
import { RoleEditor, RolesDialog } from '../components/StaffRoleDialogs';
import { roleChipClass, roleSummary } from '../lib/staffRoles';
import ConfirmDialog from '../components/ConfirmDialog';
import TablePager from '../components/TablePager';
import { usePagination } from '../lib/usePagination';
import { errorMessage, savePrintLook, searchClass } from '../components/OrderShared';
import RecordChanges, { RecordLastChange } from '../components/RecordChanges';
import { useRecordHistory } from '../hooks/useRecordHistory';
import { MIN_PASSWORD, PASSWORD_RULE } from '../lib/password';
import type { FirmAccess, FirmAssignment, Person, Role, StaffRoleInfo, StaffRoles } from '../types';

const avatarColors = ['bg-blue-500', 'bg-pink-500', 'bg-emerald-500', 'bg-purple-500', 'bg-amber-500', 'bg-cyan-500', 'bg-red-500', 'bg-indigo-500'];
const getAvatarColor = (id: number) => avatarColors[id % avatarColors.length];
const getInitials = (name: string) => name.split(' ').map((w) => w[0]).join('').toUpperCase().slice(0, 2);

const fieldClass =
  'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
const labelClass = 'text-xs font-semibold text-outline uppercase tracking-wider';
const gridCols = 'minmax(0,1.6fr) minmax(0,1.4fr) minmax(0,1fr) minmax(0,0.8fr) minmax(0,1.1fr)';
/** Firm and Role columns, one line per firm, so each firm sits beside its role. */
const firmRoleCols = 'minmax(0,1.4fr) minmax(0,1fr)';

/**
 * Staff — everyone who works for the owner, across all their firms. Each
 * person gets the firms they may open, with a role in each (for example Cashier
 * in one firm and Manager in another). A firm can have more owners (16 Nov 2026), and the owner can
 * make their own roles with the permissions they choose (Roles).
 * <p>
 * A Manager sees the people of the firms where they're Manager, in those firms only (decided
 * 27 Oct 2026). They can't change themselves, and for someone who also works in another firm,
 * switching them off, a new password and their photo are the Owner's (the server enforces all of it).
 */
export default function StaffPage() {
  const { user, firms } = useAuth();
  const { showToast } = useToast();
  const [people, setPeople] = useState<Person[]>([]);
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<number | null>(null);
  // The firms ticked (their ids); none: every firm's staff (owner, 19 Nov 2026: several).
  const [filter, setFilter] = useState<string[]>([]);
  const [filterOpen, setFilterOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [editing, setEditing] = useState<Person | 'new' | null>(null);
  const [resetFor, setResetFor] = useState<Person | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<Person | null>(null);
  const [deleting, setDeleting] = useState(false);
  /** The owner's own roles and which firms you give roles in (null until loaded, or from an older server). */
  const [roles, setRoles] = useState<StaffRoles | null>(null);
  const [rolesOpen, setRolesOpen] = useState(false);

  /** The firms you made (removed ones are already left out); another owner's firms you co-own aren't. */
  const ownFirms = useMemo(() => firms.filter((f) => isMainOwner(f)), [firms]);
  const isOwner = ownFirms.length > 0;
  /** The firms whose staff this page manages: the owner's own, or the ones where you're Manager or another owner. */
  const myFirms = useMemo(
    () => (isOwner ? ownFirms : firms.filter((f) => (f.role === 'MANAGER' || f.role === 'OWNER') && f.open)),
    [isOwner, ownFirms, firms],
  );

  const load = useCallback(async () => {
    try {
      const res = await peopleApi.list();
      setPeople(res.data);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't load the staff"), 'error');
    } finally {
      setLoading(false);
    }
  }, [showToast]);

  const loadRoles = useCallback(async () => {
    try {
      const res = await peopleApi.roles();
      setRoles(res.data);
      return res.data;
    } catch {
      return null; // An older server has no own roles: the built-in ones still work.
    }
  }, []);

  useEffect(() => { load(); loadRoles(); }, [load, loadRoles]);

  const replace = (p: Person) => setPeople((list) => list.map((x) => (x.id === p.id ? p : x)));

  const toggleActive = async (p: Person) => {
    setBusyId(p.id);
    try {
      const res = await peopleApi.setActive(p.id, !p.isActive);
      replace(res.data);
      showToast(res.data.isActive ? `${p.name} is enabled and can sign in again` : `${p.name} is disabled for every firm`, 'success');
    } catch (err) {
      showToast(errorMessage(err, p.isActive ? `Couldn't disable ${p.name}` : `Couldn't enable ${p.name}`), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const remove = async () => {
    if (!deleteTarget) return;
    setDeleting(true);
    try {
      await peopleApi.remove(deleteTarget.id);
      setPeople((list) => list.filter((x) => x.id !== deleteTarget.id));
      showToast(isOwner ? `${deleteTarget.name} is deleted from your staff` : `${deleteTarget.name} can't open your firms any more`,
        'success');
      setDeleteTarget(null);
    } catch (err) {
      showToast(errorMessage(err, `Couldn't remove ${deleteTarget.name}`), 'error');
    } finally {
      setDeleting(false);
    }
  };

  const removePhoto = async (p: Person) => {
    setBusyId(p.id);
    try {
      await peopleApi.removePhoto(p.id);
      replace({ ...p, avatarUrl: null });
      showToast(`Removed ${p.name}'s profile photo`, 'success');
    } catch (err) {
      showToast(errorMessage(err, "Couldn't remove the photo"), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const inFirm = filter.length === 0 ? people : people.filter((p) => p.firms.some((f) => filter.includes(String(f.shopId))));
  // The search: name, email, phone or one of their firms.
  const q = query.trim().toLowerCase();
  const shown = q
    ? inFirm.filter((p) => [p.name, p.email, p.phone ?? '', ...p.firms.map((f) => f.shopName)].some((t) => t.toLowerCase().includes(q)))
    : inFirm;
  const activeCount = people.filter((p) => p.isActive).length;
  // Pages like the Bills and Customers tables; back to page 1 when the firm filter or the search changes.
  const pager = usePagination(shown, `${filter.join(',')}|${q}`);

  if (loading) {
    return <div className="px-4 sm:px-6 lg:px-10 pt-8 text-sm text-outline">Loading staff…</div>;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Manage Staff</h1>
        <p className="text-sm text-outline mt-1">
          {isOwner
            ? 'Everyone who works for you, which of your firms each can open, and their role there.'
            : 'The people who work in the firms you manage, and their role there.'}
        </p>
      </div>

      <div className="grid grid-cols-3 gap-3 sm:gap-4 mb-6">
        {[
          { label: 'Staff', value: people.length },
          { label: 'Active', value: activeCount },
          { label: isOwner ? 'Your firms' : 'Firms you manage', value: myFirms.length },
        ].map((stat) => (
          <div key={stat.label} className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">{stat.label}</div>
            <div className="text-2xl font-extrabold text-on-surface">{stat.value}</div>
          </div>
        ))}
      </div>

      {/* Search, the firm filter to its right and Add staff member at the end of the row
          and Customers; on phones the search takes its own row and the buttons (with Roles, all three:
          owner, 16 Nov 2026) share the next. */}
      <div className={`mobile-toolbar ${roles ? 'mobile-toolbar-tight grid-cols-3' : 'grid-cols-2'} grid gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-4`}>
        <div className="relative col-span-full flex-1 min-w-0 sm:min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search by name, email, phone or firm..."
            aria-label="Search staff"
            className={searchClass}
          />
        </div>
        <FilterButton
          allLabel="All firms"
          picked={filter.map((id) => myFirms.find((f) => String(f.id) === id)?.name ?? 'Firm')}
          onOpen={() => setFilterOpen(true)}
          onClear={() => setFilter([])}
          style={savePrintLook}
          className="sm:min-w-[170px]"
          title="Show the staff of some firms"
        />
        <MultiFilterModal
          open={filterOpen}
          title="Firm"
          allLabel="All firms"
          options={myFirms.map((f) => ({ value: String(f.id), label: f.name }))}
          selected={filter.map((id) => ({ value: id, label: myFirms.find((f) => String(f.id) === id)?.name ?? 'Firm' }))}
          onApply={(picked) => { setFilterOpen(false); setFilter(picked.map((o) => o.value)); }}
          onClose={() => setFilterOpen(false)}
        />
        {roles && (
          <button type="button" onClick={() => setRolesOpen(true)} style={savePrintLook}>
            <Shield size={14} />
            Roles
          </button>
        )}
        <button type="button" onClick={() => setEditing('new')} style={savePrintLook}>
          <Plus size={14} />
          Add staff
        </button>
      </div>

      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        <div className="overflow-x-auto">
          <div className="min-w-[860px]">
            <div className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40" style={{ display: 'grid', gridTemplateColumns: gridCols, gap: 16 }}>
              {['Staff member', 'Firm', 'Role', 'Status', 'Actions'].map((h, i) => (
                // The person column reads left to right (avatar, then name), like the other lists
                // Recent Transactions; the rest are centred like the other tables.
                <span key={h} className={`text-[11px] font-semibold text-outline uppercase tracking-[0.05em] ${i === 0 ? 'text-left' : 'text-center'}`}>{h}</span>
              ))}
            </div>

            {/* You, the owner — of every firm, not editable here. (A Manager is listed with the rest.) */}
            {user && isOwner && (
              <div className="items-center px-4 sm:px-6 py-4 bg-white" style={{ display: 'grid', gridTemplateColumns: gridCols, gap: 16 }}>
                <PersonCell id={user.id} name={user.name} email={user.email} avatarUrl={user.avatarUrl} you />
                <FirmRoleCells rows={[{ key: 'all', firm: 'All your firms', role: 'OWNER' }]} />
                <div className="text-center"><span className="inline-block text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md bg-green-50 text-green-700">Active</span></div>
                <div className="text-center text-[12px] text-outline">—</div>
              </div>
            )}

            {pager.pageItems.length === 0 ? (
              <div className="px-6 py-12 text-center text-sm text-outline">
                {people.length === 0 ? 'No staff yet. Add the people who work in your firms.' : q ? 'No staff match your search.' : 'No staff in this firm yet.'}
              </div>
            ) : (
              pager.pageItems.map((p) => {
                const busy = busyId === p.id;
                // A Manager never changes themselves here.
                const you = !isOwner && p.id === user?.id;
                // Their sign-in, password and photo reach firms a Manager doesn't manage: the Owner's to change.
                const accountToo = isOwner || !p.worksElsewhere;
                return (
                  <div key={p.id} className="items-center px-4 sm:px-6 py-4 bg-white" style={{ display: 'grid', gridTemplateColumns: gridCols, gap: 16 }}>
                    <PersonCell id={p.id} name={p.name} email={p.email} avatarUrl={p.avatarUrl} you={you} />
                    <FirmRoleCells rows={p.firms.map((f) => ({ key: String(f.shopId), firm: f.shopName, role: f.role, roleName: f.roleName }))} />
                    <div className="text-center">
                      <span className={`inline-block text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md ${p.isActive ? 'bg-green-50 text-green-700' : 'bg-gray-100 text-gray-500'}`}>
                        {p.isActive ? 'Active' : 'Disabled'}
                      </span>
                    </div>
                    {you ? (
                      <div className="text-center text-[12px] text-outline">—</div>
                    ) : (
                    <div className="flex items-center justify-center gap-1">
                      <IconAction label="Manage access" onClick={() => setEditing(p)} disabled={busy}
                        className="text-primary hover:bg-primary-container/40">
                        <Store size={16} />
                      </IconAction>
                      {accountToo && (
                        <IconAction label="Set new password" onClick={() => setResetFor(p)} disabled={busy}
                          className="text-outline hover:text-on-surface hover:bg-surface-container-low">
                          <KeyRound size={16} />
                        </IconAction>
                      )}
                      {accountToo && p.avatarUrl && (
                        <IconAction label="Remove photo" onClick={() => removePhoto(p)} disabled={busy}
                          className="text-outline hover:text-red-600 hover:bg-red-50">
                          <ImageOff size={16} />
                        </IconAction>
                      )}
                      {accountToo && (
                        <IconAction label={p.isActive ? 'Disable' : 'Enable'} onClick={() => toggleActive(p)} disabled={busy}
                          className={p.isActive ? 'text-amber-600 hover:bg-amber-50' : 'text-emerald-700 hover:bg-emerald-50'}>
                          {p.isActive ? <ShieldOff size={16} /> : <ShieldCheck size={16} />}
                        </IconAction>
                      )}
                      <IconAction label={isOwner ? 'Delete' : 'Remove from your firms'} onClick={() => setDeleteTarget(p)} disabled={busy}
                        className="text-red-600 hover:bg-red-50">
                        <Trash2 size={16} />
                      </IconAction>
                    </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </div>
        <TablePager page={pager.page} totalPages={pager.totalPages} perPage={pager.perPage} onPage={pager.setPage} onPerPage={pager.setPerPage} />
      </div>

      {editing && (
        <PersonDialog
          person={editing === 'new' ? null : editing}
          firms={myFirms}
          roles={roles}
          reloadRoles={loadRoles}
          onShowRoles={roles ? () => setRolesOpen(true) : undefined}
          onClose={() => setEditing(null)}
          onSaved={(p, isNew) => {
            setEditing(null);
            if (isNew) setPeople((list) => [...list, p]);
            else replace(p);
          }}
        />
      )}
      {resetFor && <PasswordDialog person={resetFor} onClose={() => setResetFor(null)} />}
      {rolesOpen && roles && (
        <RolesDialog info={roles} people={people} youOwn={isOwner} onClose={() => setRolesOpen(false)}
          onChanged={() => { void loadRoles(); void load(); }} />
      )}
      <ConfirmDialog
        open={deleteTarget !== null}
        busy={deleting}
        title={isOwner ? 'Delete this staff member?' : 'Remove from your firms?'}
        message={
          deleteTarget && (isOwner ? (
            <>
              <span className="font-semibold text-on-surface">{deleteTarget.name}</span> is removed from all your firms and
              can't sign in any more. Bills, payments and stock changes they made stay as they are.
            </>
          ) : (
            <>
              <span className="font-semibold text-on-surface">{deleteTarget.name}</span> can't open the firms you manage any
              more. Their account stays; only the Owner can delete it.
            </>
          ))
        }
        confirmLabel={isOwner ? 'Delete' : 'Remove'}
        busyLabel={isOwner ? 'Deleting…' : 'Removing…'}
        onConfirm={() => void remove()}
        onCancel={() => setDeleteTarget(null)}
      />
    </div>
  );
}

/** An icon-only action; its name shows in a small label on hover or keyboard focus. */
function IconAction({ label, onClick, disabled, className, children }: {
  label: string; onClick: () => void; disabled?: boolean; className: string; children: React.ReactNode;
}) {
  return (
    <span className="relative group inline-flex">
      <button type="button" onClick={onClick} disabled={disabled} aria-label={label}
        className={`inline-flex items-center justify-center w-9 h-9 rounded-lg transition-colors disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-primary/30 ${className}`}>
        {children}
      </button>
      <span role="tooltip"
        className="pointer-events-none absolute bottom-full left-1/2 -translate-x-1/2 mb-1.5 whitespace-nowrap rounded-md bg-on-surface px-2 py-1 text-[11px] font-semibold text-white opacity-0 transition-opacity duration-150 group-hover:opacity-100 group-has-[:focus-visible]:opacity-100 z-10">
        {label}
      </span>
    </span>
  );
}

/**
 * The Firm and Role columns for one row. A person can work in several firms, so
 * each firm gets its own line with its role beside it.
 */
function FirmRoleCells({ rows }: { rows: { key: string; firm: string; role: Role; roleName?: string | null }[] }) {
  return (
    <div style={{ gridColumn: 'span 2', display: 'grid', gridTemplateColumns: firmRoleCols, columnGap: 16, rowGap: 8, alignItems: 'center' }}>
      {rows.length === 0 ? (
        <>
          <span className="text-center text-sm text-outline">No firms (can't sign in)</span>
          <span className="text-center text-sm text-outline">—</span>
        </>
      ) : rows.map((r) => (
        <div key={r.key} style={{ display: 'contents' }}>
          <span className="text-center text-sm font-medium text-on-surface truncate" title={r.firm}>{r.firm}</span>
          <span className="text-center">
            <span className={`inline-block text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md ${roleChipClass(r.role)}`}>{accessRoleLabel(r)}</span>
          </span>
        </div>
      ))}
    </div>
  );
}

function PersonCell({ id, name, email, avatarUrl, you }: { id: number; name: string; email: string; avatarUrl: string | null; you?: boolean }) {
  return (
    <div className="flex items-center gap-3 min-w-0">
      {avatarUrl ? (
        <img src={avatarUrl} alt="" className="w-9 h-9 shrink-0 rounded-full object-cover bg-surface-container" />
      ) : (
        <div className={`w-9 h-9 shrink-0 rounded-full ${getAvatarColor(id)} flex items-center justify-center text-white text-xs font-bold`}>
          {getInitials(name)}
        </div>
      )}
      <div className="min-w-0">
        <div className="text-sm font-semibold text-on-surface truncate">
          {name}{you && <span className="text-[11px] text-outline font-normal"> (you)</span>}
        </div>
        <div className="text-[11px] text-outline truncate">{email}</div>
      </div>
    </div>
  );
}

function DialogShell({ title, head, footer, onClose, children }: {
  title: string;
  /** In place of the title: the person's photo, name and email. */
  head?: React.ReactNode;
  /** Buttons in a bar that stays at the bottom while the rest scrolls. */
  footer?: React.ReactNode;
  onClose: () => void;
  children: React.ReactNode;
}) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  if (footer) {
    return (
      <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4" onMouseDown={onClose}>
        <div role="dialog" aria-label={title} onMouseDown={(e) => e.stopPropagation()}
          className="bg-white w-full max-w-lg shadow-2xl rounded-2xl flex flex-col max-h-[calc(100dvh-2rem)] overflow-hidden">
          <div className="flex items-start gap-3 px-5 sm:px-6 pt-5 pb-4 shrink-0">
            <div className="flex-1 min-w-0">
              {head ?? (
                <h3 className="text-lg font-bold text-on-surface flex items-center gap-2">
                  <UserCog size={18} className="text-primary" />
                  {title}
                </h3>
              )}
            </div>
            <button type="button" onClick={onClose} className="text-outline hover:text-on-surface -mr-1 mt-0.5" aria-label="Close">
              <X size={20} />
            </button>
          </div>
          <div className="flex-1 min-h-0 overflow-y-auto px-5 sm:px-6 pb-5">{children}</div>
          <div className="flex items-center justify-end gap-2 px-5 sm:px-6 py-3.5 border-t border-outline-variant/30 bg-surface-container-low/60 shrink-0">
            {footer}
          </div>
        </div>
      </div>
    );
  }
  return (
    <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto" onMouseDown={onClose}>
      <div className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-lg shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto" onMouseDown={(e) => e.stopPropagation()}>
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface flex items-center gap-2">
            <UserCog size={18} className="text-primary" />
            {title}
          </h3>
          <button type="button" onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close">
            <X size={20} />
          </button>
        </div>
        {children}
      </div>
    </div>
  );
}

/**
 * Pick the firms a person may open, with a role in each. Lists the owner's
 * firms (including ones still waiting for approval — access starts once they do).
 */
const NEW_ROLE = '__new_role__';
const customValue = (id: number) => `custom:${id}`;

function FirmAccessPicker({ firms, value, onChange, roles, onNewRole }: {
  firms: FirmAccess[];
  value: FirmAssignment[];
  onChange: (next: FirmAssignment[]) => void;
  roles: StaffRoles | null;
  /** "New role…" in a firm's list: make one, then give it in that firm. */
  onNewRole: (shopId: number) => void;
}) {
  const assignmentOf = (shopId: number) => value.find((a) => a.shopId === shopId);
  const roleOf = (shopId: number) => assignmentOf(shopId)?.role;
  const toggle = (shopId: number) =>
    onChange(roleOf(shopId) ? value.filter((a) => a.shopId !== shopId) : [...value, { shopId, role: 'CASHIER' }]);
  const pick = (shopId: number, v: string) => {
    if (v === NEW_ROLE) { onNewRole(shopId); return; }
    const next: FirmAssignment = v.startsWith('custom:')
      ? { shopId, role: 'CUSTOM', customRoleId: Number(v.slice(7)) }
      : { shopId, role: v as Role, customRoleId: null };
    onChange(value.map((a) => (a.shopId === shopId ? next : a)));
  };

  /**
   * A firm's list: Owner (if you may give it), the built-in roles, the firm's owner's own roles, and
   * "New role…" for an owner.
   */
  const optionsFor = (f: FirmAccess, current?: FirmAssignment): SelectOption[] => {
    const info = roles?.firms.find((x) => x.shopId === f.id);
    const canGiveOwner = info ? info.canGiveOwner : isMainOwner(f);
    const out: SelectOption[] = ROLES
      .filter((r) => r.value !== 'OWNER' || canGiveOwner || current?.role === 'OWNER')
      .map((r) => ({ value: r.value, label: r.label, description: r.description }));
    for (const r of roles?.roles ?? []) {
      if (info && r.ownerId === info.ownerId) {
        out.push({ value: customValue(r.id), label: r.name, description: roleSummary(r.permissions), section: 'Your roles' });
      }
    }
    if (info && roles?.editableOwners.includes(info.ownerId)) out.push({ value: NEW_ROLE, label: 'New role…', action: true });
    return out;
  };

  /** One line on what the firm's role allows. */
  const roleText = (a: FirmAssignment) => {
    if (a.role === 'CUSTOM') {
      const own = roles?.roles.find((r) => r.id === a.customRoleId);
      return own ? roleSummary(own.permissions) : 'Their own role';
    }
    return ROLES.find((r) => r.value === a.role)?.description ?? '';
  };

  if (firms.length === 0) return <p className="text-sm text-outline">You don't have a firm yet.</p>;
  return (
    <div className="rounded-xl border border-outline-variant/40 divide-y divide-outline-variant/30">
      {firms.map((f) => {
        const a = assignmentOf(f.id);
        return (
          <div key={f.id} className="flex items-center gap-3 px-4 py-3">
            <label className="flex items-center gap-3 flex-1 min-w-0 cursor-pointer">
              <input type="checkbox" checked={!!a} onChange={() => toggle(f.id)} className="w-4 h-4 shrink-0 accent-[var(--color-primary)]" />
              <span className="min-w-0">
                <span className={`block text-sm font-semibold truncate ${a ? 'text-on-surface' : 'text-outline'}`}>{f.name}</span>
                <span className={`block text-[12px] truncate ${a ? 'text-outline' : 'text-outline/70'}`}>
                  {a ? roleText(a) : "Can't open this firm"}
                </span>
                {!f.open && (
                  <span className="block text-[11px] text-amber-700">
                    Not open yet — access starts when it is
                  </span>
                )}
              </span>
            </label>
            {a && (
              <div className="w-36 sm:w-44 shrink-0">
                <SelectMenu
                  value={a.customRoleId ? customValue(a.customRoleId) : a.role}
                  options={optionsFor(f, a)}
                  onChange={(v) => pick(f.id, v)}
                  ariaLabel={`Role in ${f.name}`}
                  compact
                  buttonClassName="w-full h-9 px-3 bg-white rounded-lg text-[13px] text-on-surface border border-outline-variant/60 cursor-pointer"
                />
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}

/**
 * Add a person, or change which firms an existing person can open. An existing person's dialog
 * also says who added them and who changed them last, with every change (in which firm).
 */
function PersonDialog({ person, firms, roles, reloadRoles, onShowRoles, onClose, onSaved }: {
  person: Person | null;
  firms: FirmAccess[];
  roles: StaffRoles | null;
  reloadRoles: () => Promise<StaffRoles | null>;
  /** "What can each role do?": opens Roles on top. */
  onShowRoles?: () => void;
  onClose: () => void;
  onSaved: (p: Person, isNew: boolean) => void;
}) {
  const { showToast } = useToast();
  const [form, setForm] = useState({ name: '', email: '', password: '', phone: '' });
  /** "New role…" picked in this firm's list: the role editor is open, and the new role goes there. */
  const [newRoleFor, setNewRoleFor] = useState<number | null>(null);
  const [access, setAccess] = useState<FirmAssignment[]>(
    () => person?.firms.map((f) => ({ shopId: f.shopId, role: f.role, customRoleId: f.customRoleId ?? null })) ?? []
  );
  const [saving, setSaving] = useState(false);
  const [showChanges, setShowChanges] = useState(false);
  const record = useRecordHistory(person?.id ?? null, peopleApi.getHistory);

  const isNew = person == null;
  /** The access as a comparable key: Save stays off until it changes. */
  const accessKey = (list: FirmAssignment[]) => list
    .map((a) => `${a.shopId}:${a.role}:${a.customRoleId ?? ''}`).sort().join('|');
  const [startKey] = useState(() => accessKey(access));
  const valid = isNew
    ? form.name.trim() && form.email.trim() && form.password.length >= MIN_PASSWORD && access.length > 0
    : accessKey(access) !== startKey;
  const addedAt = record?.addedAt ?? person?.createdAt ?? null;

  const save = async () => {
    if (!valid) return;
    setSaving(true);
    try {
      if (isNew) {
        const res = await peopleApi.create({
          name: form.name.trim(), email: form.email.trim(), password: form.password,
          phone: form.phone.trim() || undefined, firms: access,
        });
        showToast(`${res.data.name} added`, 'success');
        onSaved(res.data, true);
      } else {
        const res = await peopleApi.setFirms(person.id, access);
        showToast(access.length ? `${person.name}'s access updated` : `${person.name} can't open any firm now`, 'success');
        onSaved(res.data, false);
      }
    } catch (err) {
      showToast(errorMessage(err, "Couldn't save the staff member"), 'error');
    } finally {
      setSaving(false);
    }
  };

  return (
    <DialogShell
      title={isNew ? 'Add staff member' : `Access for ${person.name}`}
      onClose={onClose}
      head={!isNew && (
        <div className="flex items-start gap-3 min-w-0">
          {person.avatarUrl ? (
            <img src={person.avatarUrl} alt="" className="w-11 h-11 shrink-0 rounded-full object-cover bg-surface-container" />
          ) : (
            <div className={`w-11 h-11 shrink-0 rounded-full ${getAvatarColor(person.id)} flex items-center justify-center text-white text-sm font-bold`}>
              {getInitials(person.name)}
            </div>
          )}
          <div className="min-w-0">
            <h3 className="text-lg font-bold text-on-surface leading-tight truncate">{person.name}</h3>
            <div className="text-[13px] text-outline truncate">{person.email}</div>
            {addedAt && (
              <div className="text-[12px] text-outline/80 mt-0.5 truncate">
                Added{record?.addedByName ? ` by ${record.addedByName}` : ''} ·{' '}
                {new Date(addedAt).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' })}
              </div>
            )}
          </div>
        </div>
      )}
      footer={(
        <>
          <button type="button" onClick={onClose}
            className="h-10 px-4 rounded-xl text-sm font-semibold text-on-surface-variant hover:bg-surface-container transition-colors">
            Cancel
          </button>
          <button type="button" onClick={save} disabled={saving || !valid}
            className="h-10 px-5 rounded-xl bg-primary text-white text-sm font-semibold transition-colors hover:bg-primary-light disabled:opacity-50 disabled:cursor-not-allowed">
            {saving ? 'Saving…' : isNew ? 'Add staff member' : 'Save access'}
          </button>
        </>
      )}
    >
      <div className="space-y-4">
        {isNew && (
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <div className="sm:col-span-2">
              <label className={labelClass}>Full name</label>
              <input type="text" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })}
                name="person-name" autoComplete="off" data-1p-ignore="" className={fieldClass} />
            </div>
            <div>
              <label className={labelClass}>Email</label>
              {/* Someone else's account: keep password managers from filling the owner's own login. */}
              <input type="email" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })}
                name="person-email" autoComplete="off" data-lpignore="true" data-1p-ignore="" data-form-type="other" className={fieldClass} />
            </div>
            <div>
              <label className={labelClass}>Phone (optional)</label>
              <input type="text" value={form.phone} onChange={(e) => setForm({ ...form, phone: e.target.value })} className={fieldClass} />
            </div>
            <div className="sm:col-span-2">
              <label className={labelClass}>Temporary password</label>
              <input type="password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })}
                placeholder={PASSWORD_RULE} name="person-temp-password" autoComplete="new-password"
                data-lpignore="true" data-1p-ignore="" data-form-type="other" className={fieldClass} />
            </div>
          </div>
        )}
        <div>
          <div className="flex items-baseline justify-between gap-3 mb-2">
            <span className={labelClass}>Firms they can open</span>
            {onShowRoles && (
              <button type="button" onClick={onShowRoles} className="text-[12px] font-semibold text-primary hover:underline whitespace-nowrap">
                What can each role do?
              </button>
            )}
          </div>
          <FirmAccessPicker firms={firms} value={access} onChange={setAccess} roles={roles} onNewRole={setNewRoleFor} />
        </div>
        {!isNew && record && record.history.length > 0 && (
          <div className="rounded-xl border border-outline-variant/40 overflow-hidden">
            <button type="button" onClick={() => setShowChanges((v) => !v)} aria-expanded={showChanges}
              className="w-full flex items-center gap-3 px-4 py-3 text-left hover:bg-surface-container-low transition-colors">
              <History size={16} className="text-outline shrink-0" />
              <span className="flex-1 min-w-0">
                <span className="block text-[13px] font-semibold text-on-surface">
                  Changes <span className="font-normal text-outline">· {record.history.length}</span>
                </span>
                {!showChanges && (
                  <span className="block text-[12px] text-outline truncate">
                    <RecordLastChange kind="staff" history={record.history} />
                  </span>
                )}
              </span>
              {showChanges ? <ChevronUp size={16} className="text-outline shrink-0" /> : <ChevronDown size={16} className="text-outline shrink-0" />}
            </button>
            {showChanges && (
              <div className="px-4 pb-4 pt-1">
                <RecordChanges kind="staff" history={record.history} showFirms={firms.length > 1} />
              </div>
            )}
          </div>
        )}
      </div>
      {newRoleFor !== null && roles && (
        <RoleEditor
          role={null}
          builtIn={roles.builtIn}
          ownerId={roles.firms.find((f) => f.shopId === newRoleFor)?.ownerId}
          onClose={() => setNewRoleFor(null)}
          onSaved={(made: StaffRoleInfo) => {
            const shopId = newRoleFor;
            setNewRoleFor(null);
            void reloadRoles();
            setAccess((list) => list.map((a) => (a.shopId === shopId ? { shopId, role: 'CUSTOM', customRoleId: made.id } : a)));
          }}
        />
      )}
    </DialogShell>
  );
}

/** For someone who forgot their password (there's no self-service reset). */
function PasswordDialog({ person, onClose }: { person: Person; onClose: () => void }) {
  const { showToast } = useToast();
  const [password, setPassword] = useState('');
  const [saving, setSaving] = useState(false);
  const save = async () => {
    if (password.length < MIN_PASSWORD) return;
    setSaving(true);
    try {
      await peopleApi.setPassword(person.id, password);
      showToast(`New password set for ${person.name}`, 'success');
      onClose();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't set the password"), 'error');
    } finally {
      setSaving(false);
    }
  };
  return (
    <DialogShell title={`New password for ${person.name}`} onClose={onClose}>
      <label className={labelClass}>New password</label>
      <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder={PASSWORD_RULE}
        autoComplete="new-password" data-lpignore="true" data-1p-ignore="" data-form-type="other" className={fieldClass} />
      <p className="text-[12px] text-outline mt-2">Tell them the new password; they can change it in Settings, under Change Password.</p>
      <div className="flex gap-3 pt-4">
        <button type="button" onClick={onClose} style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1' }}>
          Cancel
        </button>
        <button type="button" onClick={save} disabled={saving || password.length < MIN_PASSWORD}
          className="flex-1 inline-flex items-center justify-center gap-2 px-4 py-3 rounded-xl bg-primary text-white text-sm font-semibold transition-colors hover:bg-primary-light disabled:opacity-50 disabled:cursor-not-allowed">
          {saving ? 'Saving…' : 'Set password'}
        </button>
      </div>
    </DialogShell>
  );
}
