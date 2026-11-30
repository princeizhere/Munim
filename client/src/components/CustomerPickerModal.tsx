import { useEffect, useMemo, useRef, useState } from 'react';
import { Search, X, Check, UserCircle2, Plus, UserPlus } from 'lucide-react';
import type { Customer } from '../types';
import Avatar from './Avatar';
import CustomerFormModal, { type CustomerFormValues } from './CustomerFormModal';
import { savePrintLook } from './OrderShared';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { PERMISSIONS } from '../lib/permissions';
import { customerApi } from '../services/customerApi';
import { useLatestRequest } from '../hooks/useLatestRequest';

/** The most customers a search shows; typing more narrows it. */
const PICK_SIZE = 30;

interface Props {
  open: boolean;
  /**
   * A short list known already, filtered here as you type: Loading &amp; Delivery's customers with a
   * bill in the view, for someone who can't see every customer. Left out (everywhere else), the
   * picker searches the firm's customers on the server as you type (a pause of 300 ms, at most
   * {@link PICK_SIZE} shown), and shows the most recently billed ones before anything is typed,
   * so no page downloads every customer.
   */
  customers?: Customer[];
  /** The short list is still being read. */
  loading?: boolean;
  selectedId?: number | null;
  onSelect: (customer: Customer | null) => void;
  onClose: () => void;
  /** Hide the "Walk-in Customer" option (e.g. when filtering an existing list rather than creating a bill). */
  hideWalkIn?: boolean;
  /**
   * Set where the customer is picked for a bill (Billing, Bills' Add Bill): shows Add customer to
   * those who may add customers. The new customer is then picked.
   */
  allowAdd?: boolean;
}

export default function CustomerPickerModal({
  open,
  customers,
  loading = false,
  selectedId,
  onSelect,
  onClose,
  hideWalkIn = false,
  allowAdd = false,
}: Props) {
  const [query, setQuery] = useState('');
  const inputRef = useRef<HTMLInputElement>(null);
  const { hasPermission } = useAuth();
  const { showToast } = useToast();
  // The server refuses a new customer without CUSTOMERS_MANAGE, or in a read-only firm.
  const canAdd = allowAdd && hasPermission(PERMISSIONS.CUSTOMERS_MANAGE);
  // The New Customer form, pre-filled from the search; null when closed. While it's open the picker
  // hides and the form shows alone; Cancel brings the picker back with the search as it was.
  const [adding, setAdding] = useState<Partial<CustomerFormValues> | null>(null);
  const isAdding = adding !== null;
  // Searching on the server: the last answer (null until the first), the search it was for, how
  // many it found in all (none before anything is typed), and the search whose read failed.
  const searching = customers === undefined;
  const [found, setFound] = useState<{ text: string; rows: Customer[]; total: number | null } | null>(null);
  const [failedFor, setFailedFor] = useState<string | null>(null);
  const nextRead = useLatestRequest();
  const text = query.trim();
  const failed = failedFor === text;
  // The search on screen hasn't been answered yet.
  const pending = found?.text !== text && !failed;

  // A clean search, and no form, each time it opens. Done while rendering (as in Layout).
  const [shownOpen, setShownOpen] = useState(open);
  if (shownOpen !== open) {
    setShownOpen(open);
    if (open) {
      setQuery('');
      setAdding(null);
      setFound(null);
      setFailedFor(null);
    }
  }

  // The server's answer for what's typed, once typing pauses (at once for the recent customers).
  // A newer search, or closing, cancels the one still on its way.
  useEffect(() => {
    if (!open || !searching) return;
    const signal = nextRead();
    const timer = setTimeout(() => {
      const read = text
        ? customerApi.list(0, PICK_SIZE, { q: text }, signal).then((res) => ({ text, rows: res.data.content, total: res.data.totalElements }))
        : customerApi.recent(PICK_SIZE, signal).then((res) => ({ text, rows: res.data, total: null }));
      read.then(
        (answer) => { if (!signal.aborted) setFound(answer); },
        () => { if (!signal.aborted) setFailedFor(text); },
      );
    }, text ? 300 : 0);
    return () => clearTimeout(timer);
  }, [open, searching, text, nextRead]);

  // Lock body scroll while it's open (the form included).
  useEffect(() => {
    if (!open) return;
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.body.style.overflow = prevOverflow;
    };
  }, [open]);

  // Focus the search when it opens, and again when the form closes and the picker comes back.
  useEffect(() => {
    if (open && !isAdding) inputRef.current?.focus();
  }, [open, isAdding]);

  // Esc closes it, except while the form is open (Esc closes the form).
  useEffect(() => {
    if (!open || isAdding) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, isAdding, onClose]);

  const filtered = useMemo(() => {
    if (customers === undefined) return found?.rows ?? [];
    const q = query.trim().toLowerCase();
    if (!q) return customers;
    return customers.filter(
      (c) =>
        c.name.toLowerCase().includes(q) ||
        (c.phone || '').toLowerCase().includes(q) ||
        (c.city || '').toLowerCase().includes(q),
    );
  }, [customers, found, query]);
  const busy = searching ? found === null && !failed : loading;

  if (!open) return null;

  const pick = (c: Customer | null) => {
    onSelect(c);
    onClose();
  };

  /** Pre-fill from the search, as Take Order does: a number goes into Phone, anything else into Name. */
  const startAdding = () => {
    const q = query.trim().replace(/\s+/g, ' ');
    setAdding(!q ? {} : /^[\d\s+()-]+$/.test(q) ? { phone: q } : { name: q });
  };

  /** Cancel, X or Esc: back to the picker, search as it was (and focused, by the effect above). */
  const stopAdding = () => setAdding(null);

  // Errors propagate to the form, which shows the server's message and stays open.
  const addCustomer = async (values: CustomerFormValues) => {
    const res = await customerApi.create({
      name: values.name,
      phone: values.phone || undefined,
      city: values.city || undefined,
    });
    setAdding(null);
    showToast(`Added ${res.data.name} to this bill`, 'success');
    pick(res.data);
  };

  return (
    // Clicks stay in here (the picker and the form), so a dialog the picker sits in (Bills' Add Bill)
    // doesn't take them as a click outside it.
    <div style={{ display: 'contents' }} onMouseDown={(e) => e.stopPropagation()}>
      {!isAdding && (
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Select customer"
        onMouseDown={onClose}
        style={{
          position: 'fixed',
          inset: 0,
          zIndex: 60,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          padding: '16px',
          background: 'rgba(41, 38, 27, 0.35)',
          backdropFilter: 'blur(8px)',
          WebkitBackdropFilter: 'blur(8px)',
          animation: 'fadeIn 0.18s ease-out',
        }}
      >
        <div
          onMouseDown={(e) => e.stopPropagation()}
          style={{
            width: '100%',
            maxWidth: 480,
            maxHeight: 'min(560px, calc(100vh - 32px))',
            background: 'var(--surface)',
            borderRadius: 'var(--r-xl)',
            boxShadow:
              '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden',
          }}
        >
          {/* Header — title, close */}
          <div
            style={{
              padding: '16px 20px',
              borderBottom: '1px solid var(--line)',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 12,
            }}
          >
            <div style={{ flex: 1, minWidth: 0 }}>
              <h2 style={{ margin: 0, fontSize: 15, fontWeight: 600, letterSpacing: '-0.01em' }}>
                Select customer
              </h2>
              <p
                style={{
                  margin: '2px 0 0',
                  fontSize: 12,
                  color: 'var(--ink-3)',
                }}
              >
                {!searching
                  ? (loading ? 'Loading customers…' : `${customers.length} customer${customers.length === 1 ? '' : 's'} · type to search`)
                  : failed
                    ? "Couldn't load customers. Check the connection and type again."
                    : found === null
                      ? 'Loading customers…'
                      : pending
                        ? 'Searching…'
                        : found.total == null
                          ? 'Recent customers · type to search them all'
                          : found.total > found.rows.length
                            ? `First ${found.rows.length} of ${found.total} · type more to narrow`
                            : `${found.total} found`}
              </p>
            </div>
            <button
              onClick={onClose}
              aria-label="Close"
              className="icon-btn"
              style={{ width: 32, height: 32 }}
            >
              <X size={16} />
            </button>
          </div>

          {/* Search, and Add customer beside it (just "Add" on a phone) */}
          <div style={{ padding: '14px 20px 12px', display: 'flex', alignItems: 'center', gap: 8 }}>
            <div style={{ position: 'relative', flex: 1, minWidth: 0 }}>
              <Search
                size={16}
                style={{
                  position: 'absolute',
                  left: 12,
                  top: '50%',
                  transform: 'translateY(-50%)',
                  color: 'var(--ink-3)',
                  pointerEvents: 'none',
                }}
              />
              <input
                ref={inputRef}
                type="text"
                placeholder="Search by name, phone, or city…"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                style={{
                  width: '100%',
                  height: 40,
                  padding: '0 10px 0 36px',
                  borderRadius: 10,
                  background: 'var(--surface-2)',
                  border: '1px solid transparent',
                  outline: 'none',
                  fontSize: 13,
                  textOverflow: 'ellipsis',
                }}
                onFocus={(e) => {
                  e.currentTarget.style.borderColor = 'var(--line-2)';
                  e.currentTarget.style.background = 'var(--surface)';
                }}
                onBlur={(e) => {
                  e.currentTarget.style.borderColor = 'transparent';
                  e.currentTarget.style.background = 'var(--surface-2)';
                }}
              />
            </div>
            {canAdd && (
              <button
                type="button"
                onClick={startAdding}
                aria-label="Add customer"
                style={{ ...savePrintLook, height: 40, padding: '0 12px', gap: 6, borderRadius: 10, flexShrink: 0 }}
              >
                <Plus size={14} />
                <span className="sm:hidden">Add</span>
                <span className="hidden sm:inline">Add customer</span>
              </button>
            )}
          </div>

          {/* List */}
          <div
            style={{
              flex: 1,
              overflowY: 'auto',
              padding: '4px 8px 12px',
            }}
          >
            {/* Walk-in option always at the top (hidden when used as a filter) */}
            {!hideWalkIn && (
            <button
              onClick={() => pick(null)}
              style={{
                width: '100%',
                display: 'flex',
                alignItems: 'center',
                gap: 12,
                padding: '10px 12px',
                borderRadius: 10,
                background: !selectedId ? 'var(--accent-soft)' : 'transparent',
                transition: 'background 0.12s',
                textAlign: 'left',
              }}
              onMouseEnter={(e) => {
                if (selectedId) e.currentTarget.style.background = 'var(--hover)';
              }}
              onMouseLeave={(e) => {
                if (selectedId) e.currentTarget.style.background = 'transparent';
              }}
            >
              <div
                style={{
                  width: 32,
                  height: 32,
                  borderRadius: '50%',
                  background: 'var(--surface-2)',
                  display: 'grid',
                  placeItems: 'center',
                  color: 'var(--ink-3)',
                  flexShrink: 0,
                }}
              >
                <UserCircle2 size={18} />
              </div>
              <div style={{ flex: 1, minWidth: 0 }}>
                <div style={{ fontSize: 13, fontWeight: 500, color: 'var(--ink)' }}>
                  Walk-in Customer
                </div>
                <div style={{ fontSize: 11, color: 'var(--ink-3)' }}>No customer record</div>
              </div>
              {!selectedId && <Check size={16} style={{ color: 'var(--accent-2)' }} />}
            </button>
            )}

            {/* Filtered results */}
            {busy && filtered.length === 0 ? (
              <div style={{ padding: '32px 16px', textAlign: 'center', fontSize: 13, color: 'var(--ink-3)' }}>
                Loading customers…
              </div>
            ) : filtered.length === 0 ? (
              <div
                style={{
                  padding: '32px 16px',
                  textAlign: 'center',
                  fontSize: 13,
                  color: 'var(--ink-3)',
                }}
              >
                {query.trim() ? `No customers match "${query}"` : 'No customers yet'}
                {canAdd && (
                  <div>
                    <button
                      type="button"
                      onClick={startAdding}
                      className="mt-3 inline-flex items-center gap-1.5 text-sm font-semibold text-primary hover:underline"
                    >
                      <UserPlus size={14} />
                      {query.trim() ? `Add "${query.trim()}" as a new customer` : 'Add a customer'}
                    </button>
                  </div>
                )}
              </div>
            ) : (
              filtered.map((c) => {
                const active = selectedId === c.id;
                return (
                  <button
                    key={c.id}
                    onClick={() => pick(c)}
                    style={{
                      width: '100%',
                      display: 'flex',
                      alignItems: 'center',
                      gap: 12,
                      padding: '10px 12px',
                      borderRadius: 10,
                      background: active ? 'var(--accent-soft)' : 'transparent',
                      transition: 'background 0.12s',
                      textAlign: 'left',
                    }}
                    onMouseEnter={(e) => {
                      if (!active) e.currentTarget.style.background = 'var(--hover)';
                    }}
                    onMouseLeave={(e) => {
                      if (!active) e.currentTarget.style.background = 'transparent';
                    }}
                  >
                    <Avatar name={c.name} size="md" square />
                    <div style={{ flex: 1, minWidth: 0 }}>
                      <div
                        style={{
                          fontSize: 13,
                          fontWeight: 500,
                          color: 'var(--ink)',
                          whiteSpace: 'nowrap',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                        }}
                      >
                        {c.name}
                      </div>
                      <div
                        style={{
                          fontSize: 11,
                          color: 'var(--ink-3)',
                          whiteSpace: 'nowrap',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                        }}
                      >
                        {[c.phone, c.city].filter(Boolean).join(' · ') || '—'}
                      </div>
                    </div>
                    {c.totalDue > 0 && (
                      <span
                        style={{
                          fontSize: 10,
                          fontWeight: 600,
                          letterSpacing: '0.06em',
                          textTransform: 'uppercase',
                          padding: '3px 7px',
                          borderRadius: 999,
                          background: 'var(--danger-soft)',
                          color: 'var(--danger)',
                          flexShrink: 0,
                        }}
                      >
                        Due
                      </span>
                    )}
                    {active && <Check size={16} style={{ color: 'var(--accent-2)', flexShrink: 0 }} />}
                  </button>
                );
              })
            )}
          </div>
        </div>
      </div>
      )}

      <CustomerFormModal
        open={adding !== null}
        title="New Customer"
        submitLabel="Add to bill"
        initial={adding ?? undefined}
        onSubmit={addCustomer}
        onClose={stopAdding}
      />
    </div>
  );
}
