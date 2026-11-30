import { useEffect, useState } from 'react';
import { isAxiosError } from 'axios';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { Eye, EyeOff, ArrowRight, ArrowLeft, Check, UserPlus } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { authApi } from '../services/authApi';
import { firstAccessiblePath, permissionsOf } from '../lib/permissions';
import { SUPPORT_HREF } from '../lib/contact';
import { LOGIN_CSS } from '../lib/loginStyles';
import { firmLabelOf, isMultiHost, leaveTo, marketingUrl, safeNext, webAddress } from '../lib/hosts';
import { postLoginDestination } from '../lib/hostFirm';
import { hostApi } from '../services/hostApi';
import { useHostInfo } from '../hooks/useHostInfo';
import HostLink from '../components/HostLink';

/** The same four true points the landing page hero makes. */
const POINTS = [
  'Understands Hindi and English',
  'Unlimited phones & staff',
  'Credit ledger built in',
  'Stock in bags, boxes and cases',
];

/**
 * The firm a sign-in here goes on to (its `next` is a page on a firm's address):
 * its name once the server has said it (only reviewed firms have a public name),
 * else its web address. Null for any other `next`, and until the server answers.
 */
function useNextFirmName(next: string | null): string | null {
  const safe = isMultiHost() ? safeNext(next) : null;
  let label: string | null = null;
  if (safe && !safe.startsWith('/')) label = firmLabelOf(new URL(safe).hostname);
  const [named, setNamed] = useState<{ label: string; name: string | null } | null>(null);
  useEffect(() => {
    if (!label) return;
    let live = true;
    hostApi.getFirm(label)
      .then((res) => {
        if (live) setNamed({ label, name: res.data?.name || null });
      })
      .catch(() => {
        if (live) setNamed({ label, name: null });
      });
    return () => {
      live = false;
    };
  }, [label]);
  if (!label || named?.label !== label) return null;
  return named.name ?? webAddress(label);
}

/* ────────────────────────────────────────────────────────────────────────────
   Login page — styled as part of the landing page: same warm background,
   ruled-ledger lines and glow, same top bar, same terracotta primary button.
   Styles are scoped under `.lg-root` and use the app's tokens from index.css.
   The one sign-in for every firm, on the base address (`<base>/login`): never a
   firm's name or logo as its title (a firm's address has no sign-in page). On
   the admin console's address it's the platform admin's sign-in.
   ──────────────────────────────────────────────────────────────────────────── */

export default function LoginPage() {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [show, setShow] = useState(false);
  const [loading, setLoading] = useState(false);
  // A failed sign-in is said in a toast, not on the page (owner, 15 Nov 2026).
  const { showToast } = useToast();
  // Two-step sign-in (the Munim admin's account): asked for once the server says it's needed.
  const [codeNeeded, setCodeNeeded] = useState(false);
  const [code, setCode] = useState('');
  const { login } = useAuth();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const host = useHostInfo();
  const onAdminHost = isMultiHost() && host.kind === 'ADMIN';
  const nextFirm = useNextFirmName(params.get('next'));

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    let leaving = false;
    try {
      const res = await authApi.login({ email, password, ...(codeNeeded ? { code } : {}) });
      // May move to the firm this person last used.
      const me = await login(res.data);
      if (isMultiHost()) {
        // Back to the page that asked for sign-in, else the right address for this person.
        const dest = postLoginDestination(me, params.get('next'), params.get('state'));
        if ('href' in dest) {
          leaving = true;
          // The sign-in route sees the new profile and decides the same move; leaveTo starts it once.
          leaveTo(dest.href, { replace: true });
        } else {
          navigate(dest.path, { replace: true });
        }
        return;
      }
      // Land on the first page this user's role can access in that firm (not
      // everyone can bill). Computed from the fresh profile since the
      // AuthContext `user` state hasn't updated yet here.
      const perms = permissionsOf(me);
      navigate(firstAccessiblePath((p) => perms.has(p)), { replace: true });
    } catch (err) {
      const data = isAxiosError<{ error?: string; code?: string }>(err) ? err.response?.data : undefined;
      if (data?.code === 'TWO_STEP_REQUIRED') {
        // The password was right: now the code. The first ask isn't an error, only a wrong code is.
        if (codeNeeded) showToast(data.error || 'That code isn\'t right.', 'error');
        setCodeNeeded(true);
        setCode('');
      } else {
        showToast(data?.error || "Couldn't sign in. Please try again.", 'error');
      }
    } finally {
      // Stays busy while the browser moves to another address.
      if (!leaving) setLoading(false);
    }
  };

  return (
    <div className="lg-root login-shell">
      <style>{LOGIN_CSS}</style>
      <div className="lg-bg" aria-hidden />

      <header className="lg-top">
        <HostLink href={marketingUrl('/')} className="lg-brand" aria-label="Munim home">
          <span className="lg-brand-mark" aria-hidden />
          <span>MUNIM</span>
        </HostLink>
        <HostLink href={marketingUrl('/')} className="lg-back">
          <ArrowLeft size={16} /> Back to home
        </HostLink>
      </header>

      <main className="lg-main">
        <section className="lg-pitch" aria-label="About Munim">
          <span className="lg-eyebrow"><span className="lg-eyebrow-dot" /> Voice billing for wholesale traders</span>
          <h2>
            Speak the order.
            <br />
            <span className="lg-accent">Get the bill.</span>
          </h2>
          <p className="lg-lede">
            Say the order out loud. Munim writes the bill in bags, boxes and cases, reduces your stock and
            updates the customer’s balance.
          </p>
          <ul className="lg-points">
            {POINTS.map((p) => (
              <li key={p}><Check size={15} /> {p}</li>
            ))}
          </ul>
        </section>

        <section className="lg-card" aria-labelledby="lg-title">
          {onAdminHost ? (
            <>
              <h1 id="lg-title">Platform admin sign in</h1>
              <p className="lg-sub">The Munim team's console for firms, plans and payments.</p>
            </>
          ) : (
            <>
              <h1 id="lg-title">Welcome back</h1>
              {/* Where signing in leads, when it's a firm's page: a quiet line, not the firm's sign-in. */}
              <p className="lg-sub" style={{ overflowWrap: 'anywhere' }}>
                {nextFirm ? `You'll go to ${nextFirm} after signing in.` : 'Sign in to continue to your shop.'}
              </p>
            </>
          )}


          <form onSubmit={handleSubmit}>
            <label htmlFor="login-email" className="lg-label">Email</label>
            <input
              id="login-email"
              className="lg-input"
              type="email"
              autoComplete="email"
              value={email}
              onChange={(e) => { setEmail(e.target.value); setCodeNeeded(false); }}
              required
              autoFocus
              placeholder="name@company.com"
            />

            <div className="lg-label-row">
              <label htmlFor="login-password" className="lg-label">Password</label>
              {/* No self-serve reset yet: the shop owner or our support resets passwords. */}
              <a className="lg-link" href={SUPPORT_HREF} target="_blank" rel="noopener noreferrer">
                Forgot password?
              </a>
            </div>
            <div className="lg-pass">
              <input
                id="login-password"
                className="lg-input"
                type={show ? 'text' : 'password'}
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
                placeholder="••••••••"
              />
              <button
                type="button"
                className="lg-eye"
                onClick={() => setShow((s) => !s)}
                aria-label={show ? 'Hide password' : 'Show password'}
              >
                {show ? <EyeOff size={16} /> : <Eye size={16} />}
              </button>
            </div>

            {codeNeeded && (
              <>
                <div className="lg-label-row">
                  <label htmlFor="login-code" className="lg-label">Sign-in code</label>
                </div>
                <input
                  id="login-code"
                  className="lg-input"
                  type="text"
                  inputMode="text"
                  autoComplete="one-time-code"
                  value={code}
                  onChange={(e) => setCode(e.target.value)}
                  required
                  autoFocus
                  maxLength={64}
                  placeholder="6-digit code"
                />
                <p className="lg-sub" style={{ fontSize: 13 }}>
                  From your authenticator app. Lost your phone? Type one of your recovery codes.
                </p>
              </>
            )}

            <button type="submit" className="lg-submit" disabled={loading}>
              {loading ? 'Signing in…' : <>Sign in <ArrowRight size={16} /></>}
            </button>
          </form>

          {!onAdminHost && (
            <div className="lg-new">
              New to Munim?
              <HostLink className="lg-link strong" href={marketingUrl('/signup')}>
                <UserPlus size={15} /> Sign up free
              </HostLink>
            </div>
          )}
        </section>
      </main>
    </div>
  );
}

