import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertTriangle, Check, CheckCheck, Loader2, MessageCircle, RotateCw, Send } from 'lucide-react';
import { whatsappApi, type BillWhatsApp, type WhatsAppMessage } from '../services/whatsappApi';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { useLatestRequest } from '../hooks/useLatestRequest';
import { PERMISSIONS } from '../lib/permissions';
import { cardClass, errorMessage } from './OrderShared';

/**
 * A bill's WhatsApp from the firm's own number, in its panel (a card like the panel's others): "WhatsApp: Sent · Delivered · Read"
 * for the latest send (automatic or by hand), or "Failed: <why>" with Send again and the old way,
 * "Send from my WhatsApp" (the panel's share). Not shown at all for a firm without a connected
 * number (nothing changes there); the panel leaves it out entirely (no read) while WhatsApp isn't
 * set up on Munim's server. Read again every few seconds while a send is on its way (a failed read
 * is tried again, a little later each time). Sending from the firm's number is for those who make
 * or change bills (as the server's rule).
 */

const time = (iso: string) => new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });

const STEPS: { key: 'SENT' | 'DELIVERED' | 'READ'; label: string }[] = [
  { key: 'SENT', label: 'Sent' },
  { key: 'DELIVERED', label: 'Delivered' },
  { key: 'READ', label: 'Read' },
];
const RANK: Record<WhatsAppMessage['status'], number> = { QUEUED: 0, SENDING: 0, FAILED: 0, SENT: 1, DELIVERED: 2, READ: 3 };
/** The longest wait between two reads while a send is on its way. */
const MAX_POLL_MS = 60_000;

function how(m: WhatsAppMessage): string {
  const way = m.kind === 'DOCUMENT' ? 'in their chat' : m.kind === 'TEMPLATE' ? 'with the bill template' : '';
  const who = m.auto ? (m.trigger === 'REPLY' ? 'after they messaged' : 'automatically') : m.by ? `by ${m.by}` : '';
  return [way, who].filter(Boolean).join(', ');
}

/** Still on its way: queued, sending, or sent in the last 2 minutes (delivered/read may follow). */
function moving(m: WhatsAppMessage | undefined): boolean {
  if (!m) return false;
  if (m.status === 'QUEUED' || m.status === 'SENDING') return true;
  return m.status === 'SENT' && !!m.sentAt && Date.now() - new Date(m.sentAt).getTime() < 120_000;
}

export default function BillWhatsAppStatus({ billId, createdAt, version, onShare, onChanged }: {
  billId: number;
  /** When the bill was saved: just saved, its automatic send may not be queued yet. */
  createdAt: string;
  /** Changes when the bill does (read again). */
  version: number;
  /** The old way: share from the trader's own WhatsApp (the panel's WhatsApp button). */
  onShare: () => void;
  /** A send was made here (optional: the bill's panel has nothing else to refresh). */
  onChanged?: () => void;
}) {
  const { showToast } = useToast();
  const { hasPermission } = useAuth();
  const maySend = hasPermission(PERMISSIONS.BILLING_CREATE) || hasPermission(PERMISSIONS.BILLS_MANAGE);
  const [data, setData] = useState<BillWhatsApp | null>(null);
  const [sending, setSending] = useState(false);
  const [showAll, setShowAll] = useState(false);
  // Reads that failed in a row: polling goes on after one, more slowly.
  const [misses, setMisses] = useState(0);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);

  // Each read (a poll, or the bill changed) replaces the one before, so an older answer can't land on a newer one.
  const nextRead = useLatestRequest();
  const load = useCallback(() => {
    const signal = nextRead();
    return whatsappApi.bill(billId, signal)
      .then((r) => { if (!signal.aborted) { setData(r.data); setMisses(0); } })
      .catch(() => { if (!signal.aborted) setMisses((n) => n + 1); });
  }, [billId, nextRead]);

  useEffect(() => { load(); }, [load, version]);

  const latest = data?.messages[0];
  // Saved in the last minute, with the firm sending by itself: its send may not be queued yet.
  const justSaved = Date.now() - new Date(createdAt).getTime() < 60_000;
  const young = !!data && data.state === 'CONNECTED' && data.autoSend && data.canSend && data.messages.length === 0 && justSaved;
  // No poll while a send runs: its answer is the newest. A send waiting to be tried again
  // (WhatsApp was busy) is read again around its next try, not every few seconds until then.
  useEffect(() => {
    if (timer.current) clearTimeout(timer.current);
    if (!sending && (moving(latest) || young)) {
      const retryIn = latest?.status === 'QUEUED' && latest.nextAttemptAt ? Date.parse(latest.nextAttemptAt) - Date.now() + 1000 : 0;
      const every = (young ? 2500 : 3000) * Math.min(misses + 1, 5);
      timer.current = setTimeout(load, Math.min(Math.max(every, retryIn), MAX_POLL_MS));
    }
    return () => { if (timer.current) clearTimeout(timer.current); };
  }, [data, latest, load, young, misses, sending]);

  if (!data) return null;
  const connected = data.state === 'CONNECTED' || data.state === 'NEEDS_RECONNECT';
  if (!connected && data.messages.length === 0) return null;

  const send = async () => {
    if (sending) return;
    nextRead(); // a read still on its way is older than this send's answer
    setSending(true);
    try {
      const r = await whatsappApi.send(billId);
      setData(r.data);
      const m = r.data.messages[0];
      if (m?.status === 'FAILED') showToast("Couldn't send the bill on WhatsApp", 'error');
      else if (m?.status === 'QUEUED') showToast('WhatsApp is busy; Munim will try again shortly', 'info');
      else showToast('Bill sent on WhatsApp', 'success');
      onChanged?.();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't send the bill on WhatsApp"), 'error');
      load();
    } finally {
      setSending(false);
    }
  };

  const fallback = (
    <button type="button" onClick={onShare} className="text-[13px] font-semibold text-[#1f9d55] hover:underline">
      Send from my WhatsApp
    </button>
  );
  const sendButton = (label: string) => maySend && data.canSend && (
    <button
      type="button"
      onClick={send}
      disabled={sending}
      className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl text-[13px] font-semibold text-white bg-[#1f9d55] hover:bg-[#188a49] transition-colors disabled:opacity-50"
    >
      {sending ? <Loader2 size={14} className="animate-spin" /> : label === 'Send again' ? <RotateCw size={14} /> : <Send size={14} />}
      {sending ? 'Sending…' : label}
    </button>
  );

  return (
    <div className={`${cardClass} overflow-hidden`} data-testid="bill-whatsapp">
      {/* The head, as the bill panel's other cards */}
      <div className="flex items-center gap-2 min-w-0 px-5 py-3.5">
        <MessageCircle size={15} className="text-[#1f9d55] shrink-0" />
        <span className="text-sm font-semibold text-on-surface">WhatsApp</span>
        {data.test && <span className="text-[11px] text-outline">· test number</span>}
      </div>
      <div className="px-5 py-3.5 border-t border-surface-container-low space-y-3">
        {latest ? (
          <Latest m={latest} />
        ) : (
          <div className="text-sm text-on-surface-variant">
            {young ? 'Sending from your number…' : data.stopped ? 'Not sent: the customer replied STOP' : 'Not sent on WhatsApp yet.'}
          </div>
        )}
        {latest?.status === 'FAILED' && latest.error && (
          <div className="flex gap-2 text-[13px] text-red-700"><AlertTriangle size={14} className="shrink-0 mt-0.5" /><span className="break-words">{latest.error}</span></div>
        )}
        {latest?.status === 'QUEUED' && latest.nextAttemptAt && (
          <div className="text-[13px] text-amber-800 break-words">
            {latest.error ?? 'Waiting to try again.'} Next try {time(latest.nextAttemptAt)}.
          </div>
        )}
        {!data.canSend && data.cannotSend && (latest?.status === 'FAILED' || !latest) && (
          <div className="text-[13px] text-on-surface-variant break-words">{data.cannotSend}</div>
        )}
        {(!latest || latest.status === 'FAILED' || RANK[latest.status] > 0) && (
          <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
            {sendButton(latest ? 'Send again' : 'Send on WhatsApp')}
            {(!latest || latest.status === 'FAILED' || !data.canSend) && fallback}
          </div>
        )}
        {data.windowOpen && !data.stopped && (
          <div className="text-[12px] text-outline">The customer messaged you in the last 24 hours: bills go in their chat, free.</div>
        )}
        {data.messages.length > 1 && (
          <div>
            <button type="button" onClick={() => setShowAll((v) => !v)} className="text-[12px] font-semibold text-outline hover:text-on-surface">
              {showAll ? 'Hide earlier sends' : `Earlier sends (${data.messages.length - 1})`}
            </button>
            {showAll && (
              <ul className="mt-2 space-y-1.5">
                {data.messages.slice(1).map((m) => (
                  <li key={m.id} className="text-[12px] text-on-surface-variant break-words">
                    {time(m.createdAt)} · {m.status === 'FAILED' ? `Failed${m.error ? `: ${m.error}` : ''}` : statusWord(m)}{how(m) ? ` · ${how(m)}` : ''}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

function statusWord(m: WhatsAppMessage): string {
  return m.status === 'READ' ? 'Read' : m.status === 'DELIVERED' ? 'Delivered' : m.status === 'SENT' ? 'Sent' : 'Waiting';
}

/** "Sent · Delivered · Read", each lit once reached, with when, to whom and how. */
function Latest({ m }: { m: WhatsAppMessage }) {
  if (m.status === 'FAILED') {
    return <div className="text-sm font-semibold text-red-700" data-testid="bill-whatsapp-status">WhatsApp: failed</div>;
  }
  if (m.status === 'QUEUED' || m.status === 'SENDING') {
    return (
      <div className="flex items-center gap-2 text-sm text-on-surface" data-testid="bill-whatsapp-status">
        <Loader2 size={14} className="animate-spin text-outline" /> WhatsApp: {m.status === 'SENDING' ? 'sending' : 'waiting to send'}
        {m.to ? ` to ${m.to}` : ''}
      </div>
    );
  }
  const rank = RANK[m.status];
  const at = m.readAt ?? m.deliveredAt ?? m.sentAt;
  return (
    <div>
      <div className="flex flex-wrap items-center gap-x-1.5 gap-y-1 text-sm" data-testid="bill-whatsapp-status">
        <span className="font-semibold text-on-surface">WhatsApp:</span>
        {STEPS.map((s, i) => {
          const reached = rank >= i + 1;
          return (
            <span key={s.key} data-step={s.key} data-reached={reached} className={`inline-flex items-center gap-1 ${reached ? (s.key === 'READ' ? 'text-sky-700 font-semibold' : 'text-green-700 font-semibold') : 'text-outline'}`}>
              {i > 0 && <span className="text-outline font-normal">·</span>}
              {s.key === 'READ' ? <CheckCheck size={14} /> : reached ? <Check size={14} /> : null}
              {s.label.toLowerCase()}
            </span>
          );
        })}
      </div>
      <div className="text-[12px] text-outline mt-1 break-words">
        {m.to ? `To ${m.to}` : ''}{at ? ` · ${time(at)}` : ''}{how(m) ? ` · ${how(m)}` : ''}
      </div>
    </div>
  );
}
