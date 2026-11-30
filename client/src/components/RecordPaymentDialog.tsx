import { useEffect, useState } from 'react';
import { X } from 'lucide-react';
import { customerApi } from '../services/customerApi';
import type { Customer, CustomerPayment } from '../types';
import { useToast } from '../context/ToastContext';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { useOpenDues } from '../hooks/useOpenDues';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { againstNote, paidOnNote, paymentDateProblem, planPayment, todayIso, type PaymentChoice } from '../lib/payments';
import { errorMessage, formatRs, savePrintLook } from './OrderShared';
import { AllocationChoice, PaymentPreview } from './PaymentAllocation';
import PaymentDateField from './PaymentDateField';

/**
 * Record Payment for a customer, from the Customers page and from a bill's row on the Bills page.
 * Lump sum (oldest dues first, the default) or bill by bill; the customer's unpaid bills and opening
 * dues are read when it opens, to preview what the payment pays. Opened from a bill, it starts bill
 * by bill on that bill, for what's due on it. Says what was recorded, then hands the payment to
 * `onRecorded` (the page closes it and updates its figures).
 */
export default function RecordPaymentDialog({ customer, bill, onClose, onRecorded }: {
  customer: Customer;
  bill?: { id: number; due: number };
  onClose: () => void;
  onRecorded: (payment: CustomerPayment) => void;
}) {
  const shopId = usePageFirmId();
  const { showToast } = useToast();
  const scope = `customer-payment:${customer.id}`;
  const [amount, setAmount] = useState(bill ? String(bill.due) : '');
  const [mode, setMode] = useState('CASH');
  // The day it was paid (yyyy-mm-dd): today, or an earlier day.
  const [date, setDate] = useState(todayIso);
  const [choice, setChoice] = useState<PaymentChoice>(bill
    ? { allocation: 'BILL_BY_BILL', pick: { kind: 'BILL', id: bill.id } }
    : { allocation: 'LUMP_SUM', pick: null });
  const [saving, setSaving] = useState(false);

  // A new payment each time it opens: never taken for a retry of an earlier one (lib/saveRequestId).
  useEffect(() => clearSaveRequestId(shopId, scope, true), [shopId, scope]);

  const open = useOpenDues(customer.id);
  const plan = planPayment(open ?? [], customer.totalDue, Number(amount), choice, date);
  // Not more than the total due, and a day it can be dated; bill by bill also needs the list, and
  // a bill it can pay.
  const blocked = plan.problem != null || paymentDateProblem(date) != null
    || (choice.allocation === 'BILL_BY_BILL' && open === undefined);

  // Not closed while the payment is being saved: it can't be called back, and a new window
  // would send it again with a fresh id.
  const close = () => { if (!saving) onClose(); };

  const save = async () => {
    // One request per payment: the button stays disabled until the answer is back.
    if (!amount || saving || blocked) return;
    setSaving(true);
    try {
      const { allocation, pick } = choice;
      const body = {
        amount: Number(amount), paymentMode: mode, allocation, paidOn: date,
        ...(pick ? (pick.kind === 'BILL' ? { billId: pick.id } : { openingDueId: pick.id }) : {}),
      };
      // Same payment resent (e.g. the reply was lost) → same id → recorded once.
      const res = await customerApi.recordPayment(customer.id, { ...body, clientRequestId: saveRequestId(shopId, scope, body, true) });
      clearSaveRequestId(shopId, scope, true);
      showToast(`${formatRs(res.data.amount)} recorded${paidOnNote(date)}${againstNote(res.data)}`, 'success');
      onRecorded(res.data);
    } catch (err) {
      console.error('Failed to record payment:', err);
      showToast(errorMessage(err, "Couldn't record the payment"), 'error');
      setSaving(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      onMouseDown={close}
      className="overflow-y-auto"
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 50,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 16,
        background: 'rgba(41, 38, 27, 0.35)',
        backdropFilter: 'blur(8px)',
        WebkitBackdropFilter: 'blur(8px)',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-lg my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{
          borderRadius: 'var(--r-xl)',
          boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
          padding: 20,
        }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface m-0">Record Payment</h3>
          <button onClick={close} disabled={saving} className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        <div className="mb-4">
          <div className="text-sm font-semibold text-on-surface">{customer.name}</div>
          <div className="text-xs text-outline">
            {customer.totalDue < 0
              ? `Nothing due: Rs. ${(-customer.totalDue).toLocaleString('en-IN', { minimumFractionDigits: 2 })} advance, which their next bill takes`
              : `Due: Rs. ${customer.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}`}
          </div>
        </div>
        <div className="space-y-4">
          <AllocationChoice value={choice} onChange={setChoice} />
          {/* Amount and the day it was paid side by side; stacked on a phone. */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-start">
            <div className="min-w-0">
              <label htmlFor="customer-pay-amount" className="text-xs font-semibold text-outline uppercase tracking-wider">Amount</label>
              <input
                id="customer-pay-amount"
                type="number"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
                placeholder="Enter amount"
                autoFocus
                className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
              />
            </div>
            <PaymentDateField id="customer-pay-date" value={date} onChange={setDate} />
          </div>
          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Payment Mode</label>
            {/* Clean segmented control — track has its own subtle background,
                only the ACTIVE option gets a white pill + soft shadow.
                Inactive options are flat text only (no border, no ring). */}
            <div
              className="flex gap-1 mt-1 p-1 rounded-xl"
              style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}
            >
              {['CASH', 'UPI'].map((m) => {
                const active = mode === m;
                return (
                  <button
                    key={m}
                    type="button"
                    onClick={() => setMode(m)}
                    aria-pressed={active}
                    style={{
                      flex: 1,
                      padding: '10px 14px',
                      borderRadius: 8,
                      border: 'none',
                      fontSize: 14,
                      fontWeight: 600,
                      cursor: 'pointer',
                      transition: 'background 0.15s, color 0.15s, box-shadow 0.15s',
                      background: active ? '#ffffff' : 'transparent',
                      color: active ? '#29261b' : '#56523f',
                      boxShadow: active
                        ? '0 1px 2px rgba(41, 38, 27, 0.12), 0 1px 0 rgba(41, 38, 27, 0.04)'
                        : 'none',
                    }}
                  >
                    {m === 'CASH' ? 'Cash' : 'UPI'}
                  </button>
                );
              })}
            </div>
          </div>
          <PaymentPreview
            open={open}
            amount={Number(amount)}
            plan={plan}
            choice={choice}
            onChange={setChoice}
            onPickAmount={(due) => setAmount(String(due))}
          />
          <div className="flex gap-3 pt-2">
            <button
              type="button"
              onClick={close}
              disabled={saving}
              style={{
                ...savePrintLook,
                flex: 1,
                justifyContent: 'center',
                padding: '12px 16px',
                borderColor: '#c9c4b1',
                color: '#56523f',
              }}
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={save}
              disabled={!amount || saving || blocked}
              style={{
                ...savePrintLook,
                flex: 1,
                justifyContent: 'center',
                padding: '12px 16px',
                opacity: !amount || saving || blocked ? 0.55 : 1,
                cursor: !amount || saving || blocked ? 'not-allowed' : 'pointer',
              }}
            >
              {saving ? 'Saving…' : 'Record Payment'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
