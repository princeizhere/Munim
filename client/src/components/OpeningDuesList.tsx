import { useEffect, useMemo, useState } from 'react';
import { Loader2, Pencil, Trash2, X } from 'lucide-react';
import { customerApi, type OpeningDue } from '../services/customerApi';
import { dueLabel, rs, shortDay } from '../lib/payments';
import { useConfirm } from './ConfirmDialog';
import { errorMessage, formatRs, savePrintLook } from './OrderShared';
import { useToast } from '../context/ToastContext';

/**
 * A customer's opening dues (paper bills brought in with Import Dues, or added with Add Due), in the
 * Bill History panel on the Customers page (Payment History until 25 Nov 2026): each one's number (Munim's, OD-02-09-26-0001), the number written
 * on the paper when there was one, its date, amount and what's still owed on it, oldest first.
 * Shows nothing for a customer with none.
 * <p>
 * The Owner and a Manager (`canCorrect`: DUES_CORRECT) can fix one that was read or typed wrong:
 * edit its date and amount (not below what's paid on it; the number stays), or delete one with
 * nothing paid on it. The list then reads itself again and `onChanged` lets the page refresh the
 * customer.
 */
export default function OpeningDuesList({ customerId, canCorrect = false, onChanged }: {
  customerId: number;
  canCorrect?: boolean;
  onChanged?: () => void;
}) {
  const opening = useMemo(() => ({ customerId }), [customerId]);
  // Bumped after an edit or delete: the same customer's list is read again (shown until then).
  const [version, setVersion] = useState(0);
  const [loaded, setLoaded] = useState<{ opening: { customerId: number }; dues: OpeningDue[] } | null>(null);
  useEffect(() => {
    let live = true;
    customerApi.getOpeningDues(opening.customerId)
      .then((res) => { if (live) setLoaded({ opening, dues: res.data }); })
      .catch(() => { if (live) setLoaded({ opening, dues: [] }); });
    return () => { live = false; };
  }, [opening, version]);
  const [editing, setEditing] = useState<OpeningDue | null>(null);
  // The one being deleted: a second click while it runs would send it again.
  const [deleting, setDeleting] = useState<number | null>(null);
  const [confirm, confirmDialog] = useConfirm();
  const { showToast } = useToast();
  const dues = loaded && loaded.opening === opening ? loaded.dues : [];
  if (dues.length === 0) return null;

  const changed = () => {
    setVersion((v) => v + 1);
    onChanged?.();
  };

  const remove = async (d: OpeningDue) => {
    if (deleting !== null) return;
    const paid = paidOn(d);
    if (paid > 0) {
      showToast(`Can't delete: ${formatRs(paid)} is already paid. Edit the amount instead.`, 'error');
      return;
    }
    const ok = await confirm({
      title: 'Delete this opening due?',
      message: `${labelOf(d)} (${rs(d.amount)}) will be removed and the customer's due goes down by ${rs(d.due)}.`,
      confirmLabel: 'Delete',
    });
    if (!ok) return;
    setDeleting(d.id);
    try {
      await customerApi.deleteOpeningDue(customerId, d.id);
      showToast('Opening due deleted', 'success');
      changed();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't delete the opening due"), 'error');
    } finally {
      setDeleting(null);
    }
  };

  const left = dues.reduce((s, d) => s + d.due, 0);
  const open = dues.filter((d) => d.due > 0).length;
  return (
    <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]" data-testid="opening-dues">
      <div className="flex items-baseline justify-between gap-3 mb-3">
        <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Opening dues</div>
        <div className="text-xs text-on-surface-variant">
          {open} of {dues.length} not cleared · <span className="font-semibold text-on-surface">{rs(left)} left</span>
        </div>
      </div>
      <div className="divide-y divide-surface-container-low">
        {dues.map((d) => (
          <div key={d.id} className="py-2.5 flex items-start justify-between gap-3" data-testid="opening-due">
            <div className="min-w-0 flex-1">
              {/* Its whole number, wrapped when it doesn't fit: never cut off. */}
              <div className="text-sm font-semibold text-on-surface break-words">{labelOf(d)}</div>
              <div className="text-xs text-on-surface-variant mt-0.5">
                {d.billDate ? shortDay(d.billDate) : 'No date: counts as the oldest'}
                <span className="mx-1">·</span>
                {writtenOf(d) && <>Written as {writtenOf(d)}<span className="mx-1">·</span></>}
                {d.source === 'TYPED' ? 'Typed by hand' : 'From a photo'}
                {d.addedBy && <> by {d.addedBy}</>}
              </div>
            </div>
            <div className="text-right shrink-0">
              <div className="text-sm font-semibold text-on-surface">{rs(d.amount)}</div>
              <div className={`text-xs font-semibold ${d.due > 0 ? 'text-primary' : 'text-emerald-700'}`}>
                {d.due <= 0 ? 'Cleared' : d.due < d.amount ? `${rs(d.due)} left` : 'Unpaid'}
              </div>
            </div>
            {canCorrect && (
              <div className="flex items-center gap-0.5 shrink-0 -mr-1">
                <button
                  type="button"
                  onClick={() => setEditing(d)}
                  aria-label={`Edit ${labelOf(d)}`}
                  data-tooltip="Edit"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                >
                  <Pencil size={15} />
                </button>
                <button
                  type="button"
                  onClick={() => { void remove(d); }}
                  disabled={deleting === d.id}
                  aria-label={`Delete ${labelOf(d)}`}
                  data-tooltip="Delete"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-red-500 hover:bg-red-50 transition-colors disabled:opacity-50"
                >
                  <Trash2 size={15} />
                </button>
              </div>
            )}
          </div>
        ))}
      </div>
      {editing && (
        <EditOpeningDue
          customerId={customerId}
          due={editing}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            showToast('Opening due saved', 'success');
            changed();
          }}
        />
      )}
      {confirmDialog}
    </div>
  );
}

const paise = (n: number) => Math.round(n * 100);

/** What payments have already paid on it: the amount can't go below this, and it can't be deleted. */
const paidOn = (d: OpeningDue) => paise(d.amount - d.due) / 100;

const labelOf = (d: OpeningDue) => dueLabel({ kind: 'OPENING_DUE', reference: d.reference, date: d.billDate });

/** The number written on the paper, when it isn't already the number shown (opening dues from before 28 Oct 2026). */
const writtenOf = (d: OpeningDue) => (d.writtenRef && d.writtenRef !== d.reference ? d.writtenRef : null);

const today = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

const inputCls =
  'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
const labelCls = 'text-xs font-semibold text-outline uppercase tracking-wider';

/**
 * Edit one opening due: its date (or none) and amount, which can't go below what's paid on it.
 * Its number is Munim's and is only shown, with the number written on the paper.
 */
function EditOpeningDue({ customerId, due, onClose, onSaved }: {
  customerId: number;
  due: OpeningDue;
  onClose: () => void;
  onSaved: () => void;
}) {
  const [date, setDate] = useState(due.billDate ?? '');
  const [amount, setAmount] = useState(String(due.amount));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const paid = paidOn(due);
  const value = Number(amount);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [saving, onClose]);

  const problem = amount.trim() === '' || !(value > 0) ? 'Enter the amount'
    : paise(value) < paise(paid) ? `${rs(paid)} is already paid on it, so the amount can't be less.`
    : date && date > today() ? 'The date is in the future'
    : null;

  const save = async () => {
    if (problem || saving) return;
    if (date === (due.billDate ?? '') && paise(value) === paise(due.amount)) {
      onClose(); // nothing changed
      return;
    }
    setSaving(true);
    setError('');
    try {
      await customerApi.updateOpeningDue(customerId, due.id, { billDate: date || null, amount: value });
      onSaved();
    } catch (err) {
      setError(errorMessage(err, "Couldn't save the opening due"));
      setSaving(false);
    }
  };

  const onEnter = (e: React.KeyboardEvent) => { if (e.key === 'Enter') { e.preventDefault(); void save(); } };
  const shown = error || (amount.trim() === '' ? null : problem);

  return (
    <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-[60] p-4 overflow-y-auto">
      <div role="dialog" aria-modal="true" aria-labelledby="opening-due-edit-title" className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-sm shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto">
        <div className="flex items-center justify-between">
          <h3 id="opening-due-edit-title" className="text-lg font-bold text-on-surface">Edit opening due</h3>
          <button type="button" onClick={onClose} disabled={saving} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        {/* The number is Munim's: shown, never typed or changed. */}
        <p className="text-[13px] text-on-surface-variant mt-1 mb-5" data-testid="opening-due-number">
          {due.reference ? `No. ${due.reference}` : 'No number'}
          {writtenOf(due) && ` · written as ${writtenOf(due)}`}
        </p>
        <div className="space-y-4">
          <div>
            <div className="flex items-baseline justify-between gap-3">
              <label htmlFor="opening-due-date" className={labelCls}>Date</label>
              {date && (
                <button type="button" onClick={() => setDate('')} className="text-xs font-semibold text-primary hover:underline">
                  No date
                </button>
              )}
            </div>
            <input
              id="opening-due-date"
              type="date"
              value={date}
              max={today()}
              onChange={(e) => setDate(e.target.value)}
              onKeyDown={onEnter}
              className={inputCls}
            />
            {!date && <p className="text-[12px] text-on-surface-variant mt-1">No date: it counts as the oldest due.</p>}
          </div>
          <div>
            <label htmlFor="opening-due-amount" className={labelCls}>Amount</label>
            <input
              id="opening-due-amount"
              type="number"
              inputMode="decimal"
              min={0}
              step="0.01"
              value={amount}
              autoFocus
              onChange={(e) => setAmount(e.target.value)}
              onKeyDown={onEnter}
              className={inputCls}
            />
            {paid > 0 && <p className="text-[12px] text-on-surface-variant mt-1">Already paid on it: {rs(paid)}</p>}
          </div>
          {shown && <div className="px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium" role="alert">{shown}</div>}
          <div className="flex gap-3 pt-2">
            <button
              type="button"
              onClick={onClose}
              disabled={saving}
              style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1', color: '#56523f' }}
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => { void save(); }}
              disabled={problem != null || saving}
              style={{
                ...savePrintLook,
                flex: 1,
                justifyContent: 'center',
                padding: '12px 16px',
                opacity: problem == null && !saving ? 1 : 0.55,
                cursor: problem == null && !saving ? 'pointer' : 'not-allowed',
              }}
            >
              {saving && <Loader2 size={14} className="animate-spin" />}
              Save
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
