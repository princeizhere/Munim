/**
 * Meta's Embedded Signup in the browser (Settings → WhatsApp): the Facebook JS SDK's `FB.login`
 * with the Embedded Signup configuration, as Meta's docs give it (v4; v5's answer is read too).
 * The popup hands back a code that lives 30 seconds, so the caller posts it to the server at once,
 * with the WhatsApp account and number ids from the popup's `WA_EMBEDDED_SIGNUP` message.
 */

interface FbLoginResponse {
  authResponse?: { code?: string } | null;
  status?: string;
}

interface FbSdk {
  init(options: Record<string, unknown>): void;
  login(callback: (response: FbLoginResponse) => void, options: Record<string, unknown>): void;
}

declare global {
  interface Window {
    FB?: FbSdk;
    fbAsyncInit?: () => void;
  }
}

let loading: Promise<FbSdk> | null = null;

/** How long Meta's SDK may take to download and start. */
const SDK_TIMEOUT_MS = 20_000;

/**
 * Loads Meta's SDK ahead, when Settings → WhatsApp opens: the popup must open straight from the
 * owner's click, and a click that first waits for the SDK to download is blocked as a popup.
 */
export function preloadSignup(appId: string, version: string): void {
  loadSdk(appId, version).catch(() => { /* tried again on the click, which says why */ });
}

/** Loads Meta's SDK once and starts it with Munim's app id. */
function loadSdk(appId: string, version: string): Promise<FbSdk> {
  if (loading) return loading;
  loading = new Promise<FbSdk>((resolve, reject) => {
    // A script that neither loads nor fails (a stalled connection) gives up after a while, so
    // "Connecting…" can't stay for ever; the next click tries again.
    const timer = window.setTimeout(() => {
      loading = null;
      reject(new Error("Meta's sign-in is taking too long to load. Check the internet connection and try again."));
    }, SDK_TIMEOUT_MS);
    const ready = () => {
      window.clearTimeout(timer);
      const fb = window.FB;
      if (!fb) { reject(new Error("Meta's sign-in didn't load")); return; }
      fb.init({ appId, autoLogAppEvents: true, xfbml: false, version });
      resolve(fb);
    };
    if (window.FB) { ready(); return; }
    window.fbAsyncInit = ready;
    const script = document.createElement('script');
    script.src = 'https://connect.facebook.net/en_US/sdk.js';
    script.async = true;
    script.defer = true;
    script.crossOrigin = 'anonymous';
    script.onerror = () => {
      window.clearTimeout(timer);
      loading = null;
      reject(new Error("Meta's sign-in couldn't load. Check the internet connection (or an ad blocker) and try again."));
    };
    document.body.appendChild(script);
  });
  return loading;
}

export interface SignupResult {
  code: string;
  wabaId: string | null;
  phoneNumberId: string | null;
  businessId: string | null;
  /** The number stays on the WhatsApp Business app (FINISH_WHATSAPP_BUSINESS_APP_ONBOARDING, or v5's is_on_biz_app). */
  businessApp: boolean;
}

/** Thrown when the owner closed the popup, or Meta reported an error in it. */
export class SignupStopped extends Error {
  readonly cancelled: boolean;

  constructor(message: string, cancelled: boolean) {
    super(message);
    this.cancelled = cancelled;
  }
}

/**
 * Opens Embedded Signup. `businessApp` asks to keep a number on the WhatsApp Business app
 * (coexistence). Resolves with the code and ids; rejects with SignupStopped when cancelled or refused.
 */
export async function embeddedSignup(opts: {
  appId: string; configId: string; version: string; solutionId?: string | null; businessApp: boolean;
}): Promise<SignupResult> {
  const fb = await loadSdk(opts.appId, opts.version);
  let session: { wabaId: string | null; phoneNumberId: string | null; businessId: string | null; businessApp: boolean } | null = null;
  let failure: SignupStopped | null = null;

  // Registered before the popup opens, so its message is never missed. Only Meta's own pages
  // (https, facebook.com or one of its subdomains: not "evilfacebook.com"), never this page itself.
  // The server checks the ids it's given against the business token anyway.
  const onMessage = (event: MessageEvent) => {
    if (typeof event.origin !== 'string' || !/^https:\/\/([a-z0-9-]+\.)*facebook\.com$/.test(event.origin)) return;
    if (!event.source || event.source === window) return;
    let data: { type?: string; event?: string; data?: Record<string, unknown> };
    try {
      data = typeof event.data === 'string' ? JSON.parse(event.data) : event.data;
    } catch {
      return;
    }
    if (!data || data.type !== 'WA_EMBEDDED_SIGNUP') return;
    const d = data.data ?? {};
    const str = (v: unknown) => (typeof v === 'string' && v ? v : typeof v === 'number' ? String(v) : null);
    if (data.event === 'CANCEL') {
      failure = new SignupStopped('The WhatsApp sign-up was closed before it finished.', true);
    } else if (data.event === 'ERROR') {
      // Meta's own words go to the console only; the page says it in Munim's (owner, 12 Nov 2026).
      const msg = str(d.error_message);
      if (msg) console.warn('WhatsApp sign-up error:', msg);
      failure = new SignupStopped('Meta stopped the sign-up.', false);
    } else if (data.event?.startsWith('FINISH')) {
      const accounts = Array.isArray(d.messaging_account_ids) ? d.messaging_account_ids : Array.isArray(d.waba_ids) ? d.waba_ids : [];
      session = {
        wabaId: str(d.waba_id) ?? str(accounts[0]),
        phoneNumberId: str(d.phone_number_id),
        businessId: str(d.business_id),
        businessApp: data.event === 'FINISH_WHATSAPP_BUSINESS_APP_ONBOARDING' || d.is_on_biz_app === true,
      };
    }
  };
  window.addEventListener('message', onMessage);

  try {
    const code = await new Promise<string | null>((resolve) => {
      const extras: Record<string, unknown> = { setup: opts.solutionId ? { solutionID: opts.solutionId } : {} };
      if (opts.businessApp) extras.featureType = 'whatsapp_business_app_onboarding';
      fb.login((response) => resolve(response?.authResponse?.code ?? null), {
        config_id: opts.configId,
        response_type: 'code',
        override_default_response_type: true,
        extras,
      });
    });
    // The popup's message can land just after the login answer.
    for (let i = 0; i < 15 && !session && !failure; i++) await new Promise((r) => setTimeout(r, 100));
    if (!code) throw failure ?? new SignupStopped('The WhatsApp sign-up was closed before it finished.', true);
    const s = session as { wabaId: string | null; phoneNumberId: string | null; businessId: string | null; businessApp: boolean } | null;
    return {
      code,
      wabaId: s?.wabaId ?? null,
      phoneNumberId: s?.phoneNumberId ?? null,
      businessId: s?.businessId ?? null,
      businessApp: s?.businessApp ?? opts.businessApp,
    };
  } finally {
    window.removeEventListener('message', onMessage);
  }
}
