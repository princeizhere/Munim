import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ArrowLeft, ArrowRight, Check, Eye, EyeOff, Loader2 } from 'lucide-react';
import { isAxiosError } from 'axios';
import { accessApi } from '../services/accessApi';
import { useAuth } from '../context/AuthContext';
import { firstAccessiblePath, permissionsOf } from '../lib/permissions';
import { LOGIN_CSS } from '../lib/loginStyles';
import { SUPPORT_HREF } from '../lib/contact';
import { isMultiHost, leaveTo, marketingUrl } from '../lib/hosts';
import { postLoginDestination } from '../lib/hostFirm';
import HostLink from '../components/HostLink';
import { MIN_PASSWORD, PASSWORD_RULE } from '../lib/password';
import type { LinkCheck } from '../types';

const POINTS = ['Bills, stock and credit in one place', 'Unlimited phones and staff logins', 'Hindi and English voice billing'];

/**
 * The link's token: after # (never sent to a server, so it stays out of access logs), or
 * after ?token= in links made before.
 */
function linkToken(): string {
  return new URLSearchParams(window.location.hash.slice(1)).get('token')
    ?? new URLSearchParams(window.location.search).get('token') ?? '';
}

/**
 * Choosing a password from a one-time link: the invite a new owner gets when we
 * set up their business, or a reset. The link works once and expires; after
 * choosing a password the person is signed straight in.
 */
export default function SetPasswordPage() {
  const [token] = useState(linkToken);
  const navigate = useNavigate();
  const { login } = useAuth();
  const [check, setCheck] = useState<LinkCheck | null>(null);
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [show, setShow] = useState(false);
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    // Read once: then out of the address bar and the browser history.
    if (token) window.history.replaceState(window.history.state, '', window.location.pathname);
    if (!token) {
      setCheck({ valid: false, name: null, email: null, purpose: null });
      return;
    }
    accessApi.checkLink(token)
      .then((r) => setCheck(r.data))
      .catch(() => setCheck({ valid: false, name: null, email: null, purpose: null }));
  }, [token]);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError('');
    if (password.length < MIN_PASSWORD) return setError(`Choose a password of at least ${MIN_PASSWORD} characters.`);
    if (password !== confirm) return setError("The two passwords don't match.");
    setSaving(true);
    let leaving = false;
    try {
      const res = await accessApi.setPassword(token, password);
      const me = await login(res.data);
      if (isMultiHost()) {
        // The right address for this person: their firm's own, usually.
        const dest = postLoginDestination(me, null);
        if ('href' in dest) {
          leaving = true;
          leaveTo(dest.href, { replace: true });
        } else {
          navigate(dest.path, { replace: true });
        }
        return;
      }
      const perms = permissionsOf(me);
      navigate(firstAccessiblePath((p) => perms.has(p)), { replace: true });
    } catch (err) {
      setError((isAxiosError<{ error?: string }>(err) && err.response?.data?.error) || "Couldn't set the password. Try again.");
    } finally {
      // Stays busy while the browser moves to another address.
      if (!leaving) setSaving(false);
    }
  };

  const invite = check?.purpose === 'INVITE';

  return (
    <div className="lg-root login-shell">
      <style>{LOGIN_CSS}</style>
      <div className="lg-bg" aria-hidden />

      <header className="lg-top">
        <HostLink href={marketingUrl('/')} className="lg-brand" aria-label="Munim home">
          <span className="lg-brand-mark" aria-hidden />
          <span>MUNIM</span>
        </HostLink>
        <Link to="/login" className="lg-back">
          <ArrowLeft size={16} /> Sign in
        </Link>
      </header>

      <main className="lg-main">
        <section className="lg-pitch" aria-label="About Munim">
          <span className="lg-eyebrow"><span className="lg-eyebrow-dot" /> Voice billing for wholesale traders</span>
          <h2>
            Your business
            <br />
            <span className="lg-accent">is ready.</span>
          </h2>
          <p className="lg-lede">Choose a password and you’re in. You can add your staff and products right after.</p>
          <ul className="lg-points">
            {POINTS.map((p) => <li key={p}><Check size={15} /> {p}</li>)}
          </ul>
        </section>

        <section className="lg-card" aria-labelledby="sp-title">
          {check === null ? (
            <p className="lg-sub" role="status"><Loader2 size={16} className="animate-spin" style={{ display: 'inline' }} /> Checking your link…</p>
          ) : !check.valid ? (
            <>
              <h1 id="sp-title">This link has expired</h1>
              <p className="lg-sub">
                Login links work once and only for 3 days. Ask us for a new one, or sign in if you’ve already set your password.
              </p>
              <Link to="/login" className="lg-submit" style={{ textDecoration: 'none', marginTop: 20 }}>
                Go to sign in <ArrowRight size={16} />
              </Link>
              <div className="lg-new">
                Need a new link?
                <a className="lg-link strong" href={SUPPORT_HREF} target="_blank" rel="noopener noreferrer">Contact support</a>
              </div>
            </>
          ) : (
            <>
              <h1 id="sp-title">{invite ? `Welcome, ${check.name?.split(' ')[0] ?? ''}` : 'Choose a new password'}</h1>
              <p className="lg-sub">
                {invite ? 'Choose a password for ' : 'For '}<b>{check.email}</b>. You’ll sign in with this email.
              </p>

              {error && <div className="lg-error" role="alert">{error}</div>}

              <form onSubmit={submit}>
                <input type="email" value={check.email ?? ''} autoComplete="username" readOnly hidden />
                <label htmlFor="sp-password" className="lg-label">New password</label>
                <div className="lg-pass">
                  <input
                    id="sp-password"
                    className="lg-input"
                    type={show ? 'text' : 'password'}
                    autoComplete="new-password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    required
                    minLength={MIN_PASSWORD}
                    autoFocus
                    placeholder={PASSWORD_RULE}
                  />
                  <button type="button" className="lg-eye" onClick={() => setShow((s) => !s)} aria-label={show ? 'Hide password' : 'Show password'}>
                    {show ? <EyeOff size={16} /> : <Eye size={16} />}
                  </button>
                </div>
                <label htmlFor="sp-confirm" className="lg-label" style={{ marginTop: 18, display: 'block' }}>Type it again</label>
                <input
                  id="sp-confirm"
                  className="lg-input"
                  type={show ? 'text' : 'password'}
                  autoComplete="new-password"
                  value={confirm}
                  onChange={(e) => setConfirm(e.target.value)}
                  required
                />
                <button type="submit" className="lg-submit" disabled={saving}>
                  {saving ? 'Saving…' : <>Save and sign in <ArrowRight size={16} /></>}
                </button>
              </form>
            </>
          )}
        </section>
      </main>
    </div>
  );
}
