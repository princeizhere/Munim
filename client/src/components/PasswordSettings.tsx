import { useEffect, useState, type FormEvent } from 'react';
import { KeyRound, Loader2, X } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { authApi } from '../services/authApi';
import { MIN_PASSWORD, PASSWORD_RULE } from '../lib/password';
import { errorMessage } from './OrderShared';

/**
 * Settings → Personal Information → Change password: the person's own password, for every role
 * (Settings opens for everyone; only the firm's settings above it are the Owner's), in a popup. The
 * server checks the current password (wrong ones are counted, then locked for a while) and the new
 * password's rule, then signs the account out everywhere else; this device stays signed in. Saves on
 * its own (Personal Information doesn't need to be in edit mode), and closes once it's done.
 */

const labelClass =
  'block text-[11px] font-semibold text-on-surface-variant uppercase tracking-[0.05em] mb-2';
const inputClass =
  'w-full px-4 py-3 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 transition-shadow';

export default function PasswordDialog({ onClose }: { onClose: () => void }) {
  const { user } = useAuth();
  const { showToast } = useToast();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);

  // Esc closes it (not while it's saving), and the page behind doesn't scroll.
  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [onClose, saving]);

  const edit = (setter: (value: string) => void) => (e: { target: { value: string } }) => {
    setter(e.target.value);
    setError('');
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (next.length < MIN_PASSWORD) return setError(`Use at least ${MIN_PASSWORD} characters for the new password.`);
    if (next !== confirm) return setError("The two new passwords don't match.");
    setSaving(true);
    try {
      await authApi.changePassword(current, next);
      showToast("Password changed. You've been signed out on your other devices.", 'success');
      onClose();
    } catch (err) {
      // A wrong current password, too many tries or a weak new password: the server says which.
      setError(errorMessage(err, "Couldn't change the password. Try again."));
      setSaving(false);
    }
  };

  return (
    <div
      className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto"
      onClick={() => { if (!saving) onClose(); }}
    >
      <form
        onSubmit={submit}
        role="dialog"
        aria-modal="true"
        aria-labelledby="password-settings-title"
        onClick={(e) => e.stopPropagation()}
        className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-md shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
      >
        <div className="flex items-start justify-between gap-4 mb-1">
          <h3 id="password-settings-title" className="text-lg font-bold text-on-surface">Change Password</h3>
          <button type="button" onClick={onClose} disabled={saving} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        <p className="text-[13px] text-outline mb-5">You stay signed in here; your other devices are signed out.</p>

        {/* For password managers: which account the new password belongs to. */}
        <input type="email" value={user?.email ?? ''} autoComplete="username" readOnly hidden />
        <div className="space-y-4">
          <div>
            <label htmlFor="password-current" className={labelClass}>Current Password</label>
            <input id="password-current" type="password" value={current} onChange={edit(setCurrent)}
              autoComplete="current-password" autoFocus className={inputClass} />
          </div>
          <div>
            <label htmlFor="password-new" className={labelClass}>New Password</label>
            <input id="password-new" type="password" value={next} onChange={edit(setNext)}
              autoComplete="new-password" className={inputClass} />
            <p className="text-[11px] text-outline mt-1.5">{PASSWORD_RULE}.</p>
          </div>
          <div>
            <label htmlFor="password-confirm" className={labelClass}>Confirm New Password</label>
            <input id="password-confirm" type="password" value={confirm} onChange={edit(setConfirm)}
              autoComplete="new-password" className={inputClass} />
          </div>
        </div>

        {error && <div role="alert" className="mt-4 px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium break-words">{error}</div>}

        <div className="grid grid-cols-2 gap-3 mt-6">
          <button
            type="button"
            onClick={onClose}
            disabled={saving}
            className="inline-flex items-center justify-center px-5 py-3 rounded-xl text-sm font-semibold border border-outline-variant/60 bg-white text-on-surface-variant hover:bg-surface-container-low transition-colors disabled:opacity-60"
          >
            Cancel
          </button>
          <button
            type="submit"
            disabled={saving || !current || !next || !confirm}
            className="inline-flex items-center justify-center gap-2 px-5 py-3 bg-primary text-white rounded-xl text-sm font-semibold hover:bg-primary-light transition-colors disabled:opacity-60 disabled:cursor-not-allowed"
          >
            {saving ? <Loader2 size={16} className="animate-spin" /> : <KeyRound size={16} />}
            {saving ? 'Changing…' : 'Change Password'}
          </button>
        </div>
      </form>
    </div>
  );
}
