import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, CheckCircle2, Eye, EyeOff, FlaskConical, Loader2, MessageCircle, QrCode, RefreshCw, Unplug } from 'lucide-react';
import { whatsappApi, templateLabel, type WhatsAppView } from '../services/whatsappApi';
import { embeddedSignup, preloadSignup, SignupStopped } from '../lib/facebookSdk';
import { useToast } from '../context/ToastContext';
import ConfirmDialog from './ConfirmDialog';
import { errorMessage, shownError } from './OrderShared';
import Switch from './Switch';

/**
 * Settings → WhatsApp (Owner only): the firm's own WhatsApp number, so bills go from it.
 * Not connected: what it costs and needs, then Meta's sign-up (a new number, or the number on the
 * WhatsApp Business app, with what changes for it said first). Connected: the number, its status,
 * quality and limit, the bill template's review, "Send bills on WhatsApp automatically", the "Send my
 * bills" QR code (shown here only, not printed on bills: owner, 22 Nov 2026), this month's messages, Check status and Disconnect. Changes here save at once.
 * Settings shows it only when WhatsApp is set up on Munim's server (the profile's features.whatsapp);
 * if the server says otherwise here, nothing shows either (no "not set up" note).
 */

const cardClass = 'bg-white rounded-2xl border border-outline-variant/30 p-4 sm:p-6 mb-6';
const labelClass = 'block text-[11px] font-semibold text-on-surface-variant uppercase tracking-[0.05em] mb-1';

const outlineButton: React.CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #e9bfa8',
  color: '#56523f',
  borderRadius: 12,
  padding: '9px 13px',
  fontSize: 13,
  fontWeight: 600,
  boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)',
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  gap: 7,
  cursor: 'pointer',
  fontFamily: 'inherit',
  outline: 'none',
};

const greenButton =
  'inline-flex items-center justify-center gap-2 px-4 py-3 rounded-xl text-sm font-semibold text-white bg-[#1f9d55] hover:bg-[#188a49] transition-colors disabled:opacity-50 disabled:cursor-not-allowed';


const when = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit' });

const QUALITY: Record<string, string> = { GREEN: 'High', YELLOW: 'Medium', RED: 'Low', UNKNOWN: 'Not rated yet' };

export default function WhatsAppSettings() {
  const { showToast } = useToast();
  const [view, setView] = useState<WhatsAppView | null>(null);
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState('');
  // Connecting: a new number, or the number on the WhatsApp Business app (coexistence).
  const [kind, setKind] = useState<'new' | 'app'>('app');
  const [pin, setPin] = useState('');
  const [showPin, setShowPin] = useState(false);
  const [confirmOff, setConfirmOff] = useState(false);

  const load = useCallback((check = false) => {
    return whatsappApi.get(check)
      .then((r) => { setView(r.data); setFailed(false); })
      .catch((err) => {
        setFailed(true);
        // With the settings already on screen, a failed Check status would otherwise change nothing.
        if (check) showToast(errorMessage(err, "Couldn't check the WhatsApp status. Try again."), 'error');
      });
  }, [showToast]);

  useEffect(() => { load(); }, [load]);

  // Meta's SDK ready before the owner clicks, so the sign-up popup isn't blocked.
  const signup = view?.signup;
  useEffect(() => {
    if (signup) preloadSignup(signup.appId, signup.graphVersion);
  }, [signup]);

  const run = async (what: string, fn: () => Promise<{ data: WhatsAppView }>, done?: string) => {
    setBusy(what);
    setError('');
    try {
      const r = await fn();
      setView(r.data);
      if (done) showToast(done, 'success');
    } catch (err) {
      setError(errorMessage(err, 'Something went wrong. Try again.'));
    } finally {
      setBusy(null);
    }
  };

  /**
   * Meta's sign-up, then the server. Reconnecting keeps the number's kind (on the WhatsApp Business
   * app or not) and sends no PIN: the server registers it again with the one it had.
   */
  const connect = async (reconnect = false) => {
    if (!view?.signup) return;
    if (!reconnect && kind === 'new' && pin && pin.length !== 6) {
      setError('The two-step verification PIN is 6 digits.');
      return;
    }
    setBusy('connect');
    setError('');
    try {
      const result = await embeddedSignup({
        appId: view.signup.appId,
        configId: view.signup.configId,
        version: view.signup.graphVersion,
        solutionId: view.signup.solutionId,
        businessApp: reconnect ? !!view.connection?.coexistence : kind === 'app',
      });
      // Straight to the server: Meta's code lasts 30 seconds.
      const r = await whatsappApi.connect({
        code: result.code,
        wabaId: result.wabaId,
        phoneNumberId: result.phoneNumberId,
        businessId: result.businessId,
        coexistence: result.businessApp,
        pin: !reconnect && kind === 'new' && pin ? pin : null,
      });
      setView(r.data);
      setPin('');
      showToast('WhatsApp connected', 'success');
    } catch (err) {
      if (err instanceof SignupStopped) {
        if (!err.cancelled) setError(`${err.message} Munim can add only 10 new businesses a week until Meta approves it, so if it stopped again, try again in a few days.`);
      } else {
        setError(shownError(err, "Couldn't connect WhatsApp. Try again."));
      }
    } finally {
      setBusy(null);
    }
  };

  if (failed && !view) {
    return (
      <div className={cardClass}>
        <h3 className="text-sm font-bold text-on-surface uppercase tracking-wider mb-2">WhatsApp</h3>
        <p className="text-sm text-outline">Couldn't load the WhatsApp settings. Reload the page to try again.</p>
      </div>
    );
  }
  if (!view) {
    return (
      <div className={cardClass} aria-busy>
        <h3 className="text-sm font-bold text-on-surface uppercase tracking-wider mb-2">WhatsApp</h3>
        <div className="flex items-center gap-2 text-sm text-outline"><Loader2 size={16} className="animate-spin" /> Loading…</div>
      </div>
    );
  }

  // Not set up on Munim's server: no section at all.
  if (!view.available) return null;

  const c = view.connection;
  const needsReconnect = c?.status === 'NEEDS_RECONNECT';

  return (
    <section className={cardClass} aria-labelledby="whatsapp-settings-title" data-testid="whatsapp-settings">
      <div className="flex items-start justify-between gap-3 mb-1">
        <h3 id="whatsapp-settings-title" className="text-sm font-bold text-on-surface uppercase tracking-wider flex items-center gap-2">
          <MessageCircle size={16} className="text-[#1f9d55]" /> WhatsApp
        </h3>
        {c && (
          <span className={`text-[11px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md ${needsReconnect ? 'bg-red-100 text-red-700' : 'bg-green-100 text-green-800'}`}>
            {needsReconnect ? 'Needs reconnecting' : 'Connected'}
          </span>
        )}
      </div>
      <p className="text-[13px] text-outline mb-5">Send bills from your shop's own WhatsApp number, automatically when they're saved.</p>

      {error && <div role="alert" className="mb-4 px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium break-words">{error}</div>}

      {!c ? (
        <NotConnected
          view={view}
          kind={kind}
          setKind={setKind}
          pin={pin}
          setPin={setPin}
          busy={busy}
          onConnect={() => connect()}
          onTest={() => run('test', whatsappApi.connectTest, 'Trial WhatsApp number connected')}
        />
      ) : (
        <div className="space-y-5">
          {/* The number */}
          <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
            <div className="min-w-0">
              <div className="text-lg font-bold text-on-surface break-words">{c.displayNumber ?? 'Your number'}</div>
              <div className="text-sm text-outline break-words">
                {c.verifiedName ?? '—'}
                {c.coexistence && ' · also on the WhatsApp Business app'}
              </div>
            </div>
            {c.mode === 'TEST' && (
              <span className="inline-flex items-center gap-1 text-[11px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md bg-sky-100 text-sky-800">
                <FlaskConical size={12} /> Test mode
              </span>
            )}
          </div>
          {c.mode === 'TEST' && (
            <p className="text-[13px] text-sky-800 bg-sky-50 rounded-xl px-3 py-2.5">
              This is Meta's test number. It sends only to the numbers (up to 5) added as recipients in Meta's app dashboard,
              and customers see Meta's test name, not your shop.
            </p>
          )}

          {needsReconnect && (
            <div role="alert" className="rounded-xl bg-red-50 px-4 py-3 text-sm text-red-800 space-y-3">
              <div className="flex gap-2"><AlertTriangle size={16} className="shrink-0 mt-0.5" /><span className="break-words">{c.problem ?? 'WhatsApp needs to be reconnected.'} Until then, bills are shared from your own WhatsApp.</span></div>
              {c.mode === 'LIVE' && view.signup && (
                <button type="button" className={greenButton} disabled={busy !== null} onClick={() => connect(true)}>
                  {busy === 'connect' ? <Loader2 size={15} className="animate-spin" /> : <RefreshCw size={15} />} Reconnect
                </button>
              )}
            </div>
          )}
          {c.pausedReason && !needsReconnect && (
            <div className="rounded-xl bg-amber-50 px-4 py-3 text-sm text-amber-900 flex gap-2">
              <AlertTriangle size={16} className="shrink-0 mt-0.5" />
              <span className="break-words">{c.pausedReason}{c.pausedUntil ? ` Paused until ${when(c.pausedUntil)}.` : ''}</span>
            </div>
          )}
          {!view.webhooks && (
            <div className="rounded-xl bg-amber-50 px-4 py-3 text-[13px] text-amber-900">
              Munim's server isn't receiving WhatsApp's updates yet, so bills show "Sent" but never "Delivered", and customers'
              messages don't open the free 24-hour chat.
            </div>
          )}

          {/* Automatic sending */}
          <div className="flex items-start justify-between gap-4 rounded-xl bg-surface-container-low px-4 py-3">
            <div className="min-w-0">
              <div className="text-sm font-semibold text-on-surface">Send bills on WhatsApp automatically</div>
              <div className="text-[13px] text-outline">
                Each bill goes as soon as it's saved, to its customer's mobile (not to customers who replied STOP). Off: send each one
                from the bill.
              </div>
            </div>
            <Switch
              on={c.autoSend}
              label="Send bills on WhatsApp automatically"
              disabled={busy !== null}
              onChange={(v) => run('auto', () => whatsappApi.setAutoSend(v), v ? 'Bills will be sent automatically' : 'Automatic sending off')}
            />
          </div>

          {/* Status details */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div>
              <span className={labelClass}>Bill template</span>
              <div className="text-sm text-on-surface flex items-start gap-1.5">
                {(c.templateStatus === 'APPROVED' || c.templateStatus === 'FLAGGED') && <CheckCircle2 size={15} className="text-green-600 shrink-0 mt-0.5" />}
                <span className="break-words">{templateLabel(c.templateStatus)}</span>
              </div>
              {c.templateCategory === 'MARKETING' && (
                <div className="text-[12px] text-amber-700 mt-1">Meta filed it as a marketing template, which costs more per bill.</div>
              )}
              {c.templateReason && <div className="text-[12px] text-red-700 mt-1 break-words">{c.templateReason}</div>}
              {(c.templateStatus === 'NOT_CREATED' || c.templateStatus === 'REJECTED' || !c.templateStatus) && !needsReconnect && (
                <button type="button" style={{ ...outlineButton, marginTop: 8 }} disabled={busy !== null}
                  onClick={() => run('template', whatsappApi.retryTemplate, 'Bill message sent to WhatsApp for approval')}>
                  {busy === 'template' ? <Loader2 size={14} className="animate-spin" /> : <RefreshCw size={14} />} Make the template again
                </button>
              )}
              <div className="text-[12px] text-outline mt-1">Used when the customer hasn't messaged you in the last 24 hours.</div>
            </div>
            <div>
              <span className={labelClass}>Daily limit</span>
              <div className="text-sm text-on-surface">{c.limit ?? '250 customers a day'}</div>
              <div className="text-[12px] text-outline mt-1">
                New customers you can send a bill template to each day (no limit inside the 24-hour chat).
                {!c.verified && ' Raise it to 2,000: verify your business in Meta Business Suite → Security Centre (GST, Udyam or Shop licence).'}
              </div>
            </div>
            <div>
              <span className={labelClass}>Quality</span>
              <div className="text-sm text-on-surface">{(c.qualityRating && QUALITY[c.qualityRating]) || 'Not rated yet'}</div>
              <div className="text-[12px] text-outline mt-1">Drops when customers block or report your number.</div>
            </div>
            <div>
              <span className={labelClass}>This month</span>
              <div className="text-sm text-on-surface">
                {view.usage.freeForm} in the chat · {view.usage.template} with the template
                {view.usage.failed > 0 ? ` · ${view.usage.failed} failed` : ''}
              </div>
              <div className="text-[12px] text-outline mt-1">
                Bills in the chat are free for the first 1,000 a month ({Math.max(0, 1000 - view.usage.freeFormOnNumber).toLocaleString('en-IN')} left);
                template bills are charged by Meta (about ₹0.12 + GST each) to your payment method in WhatsApp Manager.
              </div>
            </div>
          </div>

          {/* The "Send my bills" QR code (bills don't print it) */}
          {c.qrLink && (
            <div className="flex flex-col sm:flex-row sm:items-center gap-4 rounded-xl border border-outline-variant/40 p-4">
              {c.qrImage ? (
                <img src={c.qrImage} alt="Send my bills WhatsApp QR code" className="w-28 h-28 object-contain bg-white rounded-lg border border-outline-variant/40" />
              ) : (
                <div className="w-28 h-28 rounded-lg bg-surface-container-low flex items-center justify-center text-outline"><QrCode size={32} /></div>
              )}
              <div className="min-w-0 text-[13px] text-on-surface-variant">
                <div className="text-sm font-semibold text-on-surface mb-1">"Send my bills" QR code</div>
                Show it at your counter or share it. Customers scan it and send the message: that opens the 24-hour chat, so their
                bills come free, and counts as their OK to get bills on WhatsApp.
                <div className="mt-1 break-all text-outline">{c.qrLink}</div>
              </div>
            </div>
          )}

          {c.pin && (
            <div className="text-[13px] text-on-surface-variant flex flex-wrap items-center gap-2">
              <span>Two-step verification PIN set on the number:</span>
              <span className="font-mono font-semibold text-on-surface">{showPin ? c.pin : '••••••'}</span>
              <button type="button" onClick={() => setShowPin((v) => !v)} className="text-outline hover:text-on-surface inline-flex items-center gap-1">
                {showPin ? <EyeOff size={14} /> : <Eye size={14} />} {showPin ? 'Hide' : 'Show'}
              </button>
            </div>
          )}
          {c.connectedAt && (
            <div className="text-[12px] text-outline">Connected {when(c.connectedAt)}{c.connectedByName ? ` by ${c.connectedByName}` : ''}</div>
          )}

          <div className="flex flex-wrap gap-2">
            <button type="button" style={outlineButton} disabled={busy !== null} onClick={async () => { setBusy('check'); await load(true); setBusy(null); }}>
              {busy === 'check' ? <Loader2 size={14} className="animate-spin" /> : <RefreshCw size={14} />} Check status
            </button>
            <button type="button" style={{ ...outlineButton, borderColor: '#f1c0c0', color: 'var(--danger)' }} disabled={busy !== null}
              onClick={() => setConfirmOff(true)}>
              <Unplug size={14} /> Disconnect
            </button>
          </div>
        </div>
      )}

      <ConfirmDialog
        open={confirmOff}
        busy={busy === 'disconnect'}
        icon={Unplug}
        title="Disconnect WhatsApp?"
        message="Bills stop going from your number, and the QR code stops working. Bills can still be shared from your own WhatsApp. You can connect again any time."
        confirmLabel="Disconnect"
        busyLabel="Disconnecting…"
        onCancel={() => setConfirmOff(false)}
        onConfirm={async () => {
          await run('disconnect', whatsappApi.disconnect, 'WhatsApp disconnected');
          setConfirmOff(false);
        }}
      />
    </section>
  );
}

/** Before Meta's popup: what it does, what it costs, and what changes for a number on the WhatsApp Business app. */
function NotConnected({ view, kind, setKind, pin, setPin, busy, onConnect, onTest }: {
  view: WhatsAppView;
  kind: 'new' | 'app';
  setKind: (k: 'new' | 'app') => void;
  pin: string;
  setPin: (p: string) => void;
  busy: string | null;
  onConnect: () => void;
  onTest: () => void;
}) {
  // A PIN is all 6 digits or none: a short one would fail only after Meta's one-time code is used up.
  const pinShort = kind === 'new' && pin.length > 0 && pin.length < 6;
  const option = (k: 'new' | 'app', title: string, text: string) => (
    <label className={`flex gap-3 rounded-xl border p-3 cursor-pointer ${kind === k ? 'border-primary bg-primary-container/30' : 'border-outline-variant/50'}`}>
      <input type="radio" name="whatsapp-number-kind" checked={kind === k} onChange={() => setKind(k)} className="mt-1 accent-primary" />
      <span className="min-w-0">
        <span className="block text-sm font-semibold text-on-surface">{title}</span>
        <span className="block text-[13px] text-outline">{text}</span>
      </span>
    </label>
  );

  return (
    <div className="space-y-4">
      <div className="text-[13px] text-on-surface-variant space-y-2">
        <p>
          Munim sends each bill's PDF from your number to the customer's mobile; a customer who replies STOP gets no more until
          they reply START. If the customer messaged you in the last 24 hours it goes in their chat, free for your first 1,000 a month;
          otherwise it goes with Munim's bill template, which Meta charges (about ₹0.12 + GST a bill).
        </p>
        <ul className="list-disc pl-5 space-y-1">
          <li>You'll sign in with Facebook, and Meta's sign-up sets up your business. No GST needed to start: up to 250 new customers a day until you verify your business.</li>
          <li><b>Choose INR as the billing currency</b> when Meta asks: it can't be changed later. Then add a payment method in WhatsApp Manager for the charged bills.</li>
          <li>Send nothing but bills from this number: no offers.</li>
        </ul>
      </div>

      <div className="grid grid-cols-1 gap-2">
        {option('app', 'The number on my WhatsApp Business app', 'Keep using the app on your phone; bills sent by Munim show in your chats.')}
        {option('new', 'A new number, only for Munim', "Not on WhatsApp or the WhatsApp Business app now (or delete it from the app first). Chats on it can't be read on the phone.")}
      </div>

      {kind === 'app' ? (
        <div className="rounded-xl bg-amber-50 px-4 py-3 text-[13px] text-amber-900">
          <div className="font-semibold mb-1">What changes on your WhatsApp Business app</div>
          <ul className="list-disc pl-5 space-y-0.5">
            <li>Your chats stay, with up to 6 months of history, and you keep chatting from the phone.</li>
            <li>Broadcast lists become read-only.</li>
            <li>WhatsApp Desktop on Windows is logged out and can't be linked again (WhatsApp Web and Mac can).</li>
            <li>Open the app on your phone at least every 2 weeks, or the link to Munim drops.</li>
            <li>Needs WhatsApp Business 2.24.17 or newer: update it first.</li>
          </ul>
        </div>
      ) : (
        <div>
          <label htmlFor="whatsapp-pin" className={labelClass}>Two-step verification PIN (only if the number already has one)</label>
          <input
            id="whatsapp-pin"
            inputMode="numeric"
            aria-invalid={pinShort}
            maxLength={6}
            value={pin}
            onChange={(e) => setPin(e.target.value.replace(/\D/g, '').slice(0, 6))}
            placeholder="6 digits"
            className="w-full sm:w-48 px-4 py-3 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
          />
          {pinShort
            ? <p role="alert" className="text-[12px] text-red-700 mt-1">The PIN is 6 digits.</p>
            : <p className="text-[12px] text-outline mt-1">Leave it empty and Munim sets a new PIN, shown here after connecting.</p>}
        </div>
      )}

      <div className="flex flex-col sm:flex-row sm:flex-wrap gap-2">
        <button type="button" className={greenButton} disabled={!view.liveAvailable || busy !== null || pinShort} onClick={onConnect}
          title={view.liveAvailable ? undefined : "Connecting your own number isn't set up on Munim yet"}>
          {busy === 'connect' ? <Loader2 size={15} className="animate-spin" /> : <MessageCircle size={15} />}
          {busy === 'connect' ? 'Connecting…' : 'Connect WhatsApp'}
        </button>
        {view.testAvailable && (
          <button type="button" style={outlineButton} disabled={busy !== null || !!view.testUsedBy} onClick={onTest}>
            {busy === 'test' ? <Loader2 size={14} className="animate-spin" /> : <FlaskConical size={14} />} Use Meta's test number
          </button>
        )}
      </div>
      {!view.liveAvailable && (
        <p className="text-[12px] text-outline">Connecting your own number isn't switched on on Munim's server yet{view.testAvailable ? '; you can try it with Meta\'s test number' : ''}.</p>
      )}
      {view.testUsedBy && <p className="text-[12px] text-outline">Meta's test number is being used by {view.testUsedBy}. The Munim team can move it here.</p>}
    </div>
  );
}
