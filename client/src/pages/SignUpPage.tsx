import { useState, type FormEvent } from 'react';
import { isAxiosError } from 'axios';
import { useNavigate } from 'react-router-dom';
import { ArrowLeft, ArrowRight, Check, Eye, EyeOff } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { accessApi } from '../services/accessApi';
import { firstAccessiblePath, permissionsOf } from '../lib/permissions';
import { LOGIN_CSS } from '../lib/loginStyles';
import { isMultiHost, leaveTo, marketingUrl } from '../lib/hosts';
import { postLoginDestination } from '../lib/hostFirm';
import HostLink from '../components/HostLink';

/** The same points the sign-in page makes. */
const POINTS = [
  'Understands Hindi and English',
  'Unlimited phones & staff',
  'Credit ledger built in',
  'Your shop is ready the moment you sign up',
];

/**
 * Sign up: anyone types their name, email, password and shop name (phone and address if they like),
 * and their account and shop are made at once, with no call or approval. They're signed in and go
 * straight to their shop, as after a sign-in.
 */
export default function SignUpPage() {
  const [form, setForm] = useState({ name: '', email: '', phone: '', password: '', shopName: '', address: '' });
  const [show, setShow] = useState(false);
  const [loading, setLoading] = useState(false);
  const { showToast } = useToast();
  const { login } = useAuth();
  const navigate = useNavigate();
  const set = (k: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [k]: e.target.value }));
  const phoneProblem = form.phone && !/^[6-9]\d{9}$/.test(form.phone) ? 'Enter a 10-digit mobile number' : null;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (phoneProblem || loading) return;
    setLoading(true);
    let leaving = false;
    try {
      const res = await accessApi.signUp({
        name: form.name.trim(),
        email: form.email.trim(),
        phone: form.phone.trim() || undefined,
        password: form.password,
        shopName: form.shopName.trim(),
        address: form.address.trim() || undefined,
      });
      const me = await login(res.data);
      showToast(`Welcome to Munim! ${form.shopName.trim()} is ready.`, 'success');
      if (isMultiHost()) {
        const dest = postLoginDestination(me, null, null);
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
      const data = isAxiosError<{ error?: string; errors?: Record<string, string> }>(err) ? err.response?.data : undefined;
      const firstField = data?.errors ? Object.values(data.errors)[0] : undefined;
      showToast(data?.error || firstField || "Couldn't sign up. Please try again.", 'error');
    } finally {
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
            Sign up in a minute. Add your products, then say the order out loud: Munim writes the bill, reduces
            your stock and adds the amount to the customer’s account.
          </p>
          <ul className="lg-points">
            {POINTS.map((p) => (
              <li key={p}><Check size={15} /> {p}</li>
            ))}
          </ul>
        </section>

        <section className="lg-card" aria-labelledby="signup-title">
          <h1 id="signup-title">Create your account</h1>
          <p className="lg-sub">Free. No call, no approval, no card.</p>

          <form onSubmit={(e) => void submit(e)}>
            <label htmlFor="signup-name" className="lg-label">Your name</label>
            <input id="signup-name" className="lg-input" value={form.name} onChange={set('name')} required maxLength={100}
              autoComplete="name" autoFocus placeholder="Ramesh Gupta" />

            <label htmlFor="signup-shop" className="lg-label">Shop name</label>
            <input id="signup-shop" className="lg-input" value={form.shopName} onChange={set('shopName')} required maxLength={150}
              autoComplete="organization" placeholder="Shree Ganesh Traders" />

            <label htmlFor="signup-email" className="lg-label">Email</label>
            <input id="signup-email" className="lg-input" type="email" value={form.email} onChange={set('email')} required
              maxLength={150} autoComplete="email" placeholder="name@company.com" />

            <label htmlFor="signup-phone" className="lg-label">Mobile number <span style={{ fontWeight: 400 }}>(optional)</span></label>
            <input id="signup-phone" className="lg-input" value={form.phone} onChange={set('phone')} inputMode="numeric"
              maxLength={10} autoComplete="tel-national" placeholder="9876543210"
              aria-invalid={!!phoneProblem} aria-describedby={phoneProblem ? 'signup-phone-problem' : undefined} />
            {phoneProblem && <p id="signup-phone-problem" className="lg-sub" style={{ color: '#b42f2f', marginTop: 4 }}>{phoneProblem}</p>}

            <label htmlFor="signup-address" className="lg-label">Shop address <span style={{ fontWeight: 400 }}>(optional)</span></label>
            <input id="signup-address" className="lg-input" value={form.address} onChange={set('address')} maxLength={300}
              autoComplete="street-address" placeholder="Main Road, Sausar" />

            <label htmlFor="signup-password" className="lg-label">Password</label>
            <div className="lg-pass">
              <input id="signup-password" className="lg-input" type={show ? 'text' : 'password'} value={form.password}
                onChange={set('password')} required minLength={8} autoComplete="new-password" placeholder="At least 8 characters" />
              <button type="button" className="lg-eye" onClick={() => setShow((s) => !s)} aria-label={show ? 'Hide password' : 'Show password'}>
                {show ? <EyeOff size={16} /> : <Eye size={16} />}
              </button>
            </div>

            <button type="submit" className="lg-submit" disabled={loading}>
              {loading ? 'Creating your shop…' : <>Sign up <ArrowRight size={16} /></>}
            </button>
          </form>

          <div className="lg-new">
            Already have an account?
            <HostLink className="lg-link strong" href={marketingUrl('/login')}>Sign in</HostLink>
          </div>
        </section>
      </main>
    </div>
  );
}
