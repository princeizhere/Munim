import { useEffect, useState } from 'react';
import { Loader2, X } from 'lucide-react';
import { savePrintLook } from './OrderShared';
import { PHONE_LENGTH, toPhoneDigits } from '../lib/phone';
import { OwnColumnFields } from './ListColumns';
import { formValues } from '../lib/columns';
import type { ColumnDef } from '../services/columnsApi';

export interface CustomerFormValues {
  name: string;
  phone: string;
  city: string;
  /** The firm's own Customers columns' values (16 Nov 2026), when the form shows them. */
  extra?: Record<string, string>;
}

interface CustomerFormModalProps {
  open: boolean;
  /** "New Customer" or "Edit Customer". */
  title: string;
  submitLabel: string;
  initial?: Partial<CustomerFormValues>;
  /** Save the (already trimmed) values. Throw to keep the modal open; the error is shown inline. */
  onSubmit: (values: CustomerFormValues) => Promise<void>;
  onClose: () => void;
  /** The firm's own Customers columns, shown below the usual fields (the Customers page only). */
  ownColumns?: ColumnDef[];
}

const inputCls =
  'w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
const labelCls = 'text-xs font-semibold text-outline uppercase tracking-wider';

/** What the form starts with: `initial`, phone cleaned to digits. */
const startValues = (initial?: Partial<CustomerFormValues>): CustomerFormValues => ({
  name: initial?.name ?? '',
  phone: toPhoneDigits(initial?.phone ?? ''),
  city: initial?.city ?? '',
  extra: initial?.extra,
});

/** The New / Edit Customer modal, shared by the Customers page, Take Order and the customer picker. */
export default function CustomerFormModal({ open, title, submitLabel, initial, onSubmit, onClose, ownColumns }: CustomerFormModalProps) {
  const [values, setValues] = useState<CustomerFormValues>(() => startValues(initial));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  // Start from `initial` each time it opens, not on every parent render. Done while rendering
  // (not in an effect), so it opens already filled in and nothing typed at once is lost.
  const [shownOpen, setShownOpen] = useState(open);
  if (shownOpen !== open) {
    setShownOpen(open);
    if (open) {
      setValues({ ...startValues(initial), extra: ownColumns?.length ? formValues(ownColumns, initial?.extra) : undefined });
      setError('');
    }
  }

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, saving, onClose]);

  if (!open) return null;

  const name = values.name.trim();
  const phoneOk = values.phone.length === 0 || values.phone.length === PHONE_LENGTH;
  const canSave = name.length > 0 && phoneOk && !saving;

  const submit = async () => {
    if (!canSave) return;
    setSaving(true);
    setError('');
    try {
      await onSubmit({ name, phone: values.phone, city: values.city.trim().replace(/\s+/g, ' '), extra: values.extra });
    } catch (err) {
      const msg = (err as { response?: { data?: { error?: string; details?: Record<string, string> } } })?.response?.data;
      setError((msg?.details && Object.values(msg.details)[0]) || msg?.error || "Couldn't save the customer");
    } finally {
      setSaving(false);
    }
  };

  const onEnter = (e: React.KeyboardEvent) => { if (e.key === 'Enter') { e.preventDefault(); submit(); } };

  return (
    // Above Bills' Add Bill review (z 50), whose customer picker opens it (the picker hides meanwhile).
    <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-[70] p-4 overflow-y-auto">
      <div role="dialog" aria-modal="true" aria-labelledby="customer-form-title" className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-md shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto">
        <div className="flex items-center justify-between mb-5">
          <h3 id="customer-form-title" className="text-lg font-bold text-on-surface">{title}</h3>
          <button type="button" onClick={onClose} disabled={saving} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        <div className="space-y-4">
          <div>
            <label htmlFor="customer-name" className={labelCls}>Name</label>
            <input
              id="customer-name"
              type="text"
              value={values.name}
              maxLength={150}
              autoFocus
              onChange={(e) => setValues({ ...values, name: e.target.value })}
              onKeyDown={onEnter}
              className={inputCls}
            />
          </div>
          <div>
            <label htmlFor="customer-phone" className={labelCls}>Phone</label>
            <input
              id="customer-phone"
              type="tel"
              inputMode="numeric"
              autoComplete="tel-national"
              pattern="[0-9]{10}"
              maxLength={PHONE_LENGTH}
              placeholder="10-digit mobile number"
              value={values.phone}
              onChange={(e) => setValues({ ...values, phone: toPhoneDigits(e.target.value) })}
              onPaste={(e) => {
                // maxLength would cut "+91 98260 12345" before onChange sees it; clean the full paste instead.
                e.preventDefault();
                const el = e.currentTarget;
                const pasted = e.clipboardData.getData('text');
                const start = el.selectionStart ?? values.phone.length;
                const end = el.selectionEnd ?? values.phone.length;
                const pastedDigits = toPhoneDigits(pasted);
                const next = values.phone.slice(0, start) + pastedDigits + values.phone.slice(end);
                setValues({ ...values, phone: toPhoneDigits(next) });
              }}
              onKeyDown={onEnter}
              className={inputCls}
            />
            {values.phone.length > 0 && !phoneOk && (
              <p className="text-[12px] text-red-600 mt-1">Enter all 10 digits ({values.phone.length}/10).</p>
            )}
          </div>
          <div>
            <label htmlFor="customer-city" className={labelCls}>City</label>
            <input
              id="customer-city"
              type="text"
              value={values.city}
              maxLength={100}
              onChange={(e) => setValues({ ...values, city: e.target.value })}
              onKeyDown={onEnter}
              className={inputCls}
            />
          </div>
          {ownColumns && values.extra && (
            <OwnColumnFields
              cols={ownColumns}
              values={values.extra}
              onChange={(extra) => setValues({ ...values, extra })}
              labelClassName={`block ${labelCls} mb-1`}
            />
          )}
          {error &&<div className="px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium" role="alert">{error}</div>}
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
              onClick={submit}
              disabled={!canSave}
              style={{
                ...savePrintLook,
                flex: 1,
                justifyContent: 'center',
                padding: '12px 16px',
                opacity: canSave ? 1 : 0.55,
                cursor: canSave ? 'pointer' : 'not-allowed',
              }}
            >
              {saving && <Loader2 size={14} className="animate-spin" />}
              {submitLabel}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
