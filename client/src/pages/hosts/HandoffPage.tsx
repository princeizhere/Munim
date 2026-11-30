import { useEffect, useRef, useState } from 'react';
import { Navigate, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { isAxiosError } from 'axios';
import { useAuth } from '../../context/AuthContext';
import { authApi } from '../../services/authApi';
import { HostSplash } from '../../components/HostGate';
import { hostInfo, isFirmHost, leaveWhenConfirmed, safeNext } from '../../lib/hosts';
import {
  handoffErrorUrl, handoffFinishUrl, handoffPathFor, handoffReturnUrl, isHandoffState, markHandedOver, setHandoffFailed,
  takeHandoffCode, takesHandoffCode, type HandoffCode,
} from '../../lib/handoff';
import SignInFailedPage from './SignInFailedPage';

const SIGNING_IN = 'Signing you in…';

/**
 * `/auth/handoff`: one sign-in for every address when the sign-in cookie can't
 * be shared (lib/handoff.ts). The base address starts (gives a code to the
 * address that asked); a firm's, the app's or the admin console's finishes
 * (signs in with it).
 */
export default function HandoffPage({ mode }: { mode: 'start' | 'finish' }) {
  return mode === 'start' ? <HandoffStart /> : <HandoffFinish />;
}

/**
 * The base address, `?return=<address>&state=…`: once signed in here (the
 * sign-in page comes back to this page), a one-time code for that address, and
 * back there with it. An address that takes no code (www.) is just sent back
 * to, signed in or not.
 */
function HandoffStart() {
  const { user, loading, profileFresh } = useAuth();
  const [params] = useSearchParams();
  const { pathname, search } = useLocation();
  const back = handoffReturnUrl(params.get('return'));
  const state = params.get('state');
  if (!back || !isHandoffState(state)) return <Navigate to="/" replace />;
  if (!takesHandoffCode(back)) return <GoBack href={back.href} />;
  if (loading && !user) return <HostSplash message={SIGNING_IN} />;
  if (!user) return <Navigate to={`/login?next=${encodeURIComponent(pathname + search)}`} replace />;
  if (!profileFresh) return <HostSplash message={SIGNING_IN} />;
  return <GiveCode back={back.href} state={state} />;
}

/** Back to the page that asked, without a code. */
function GoBack({ href }: { href: string }) {
  useEffect(() => leaveWhenConfirmed(href, { replace: true }), [href]);
  return <HostSplash />;
}

function GiveCode({ back, state }: { back: string; state: string }) {
  useEffect(() => {
    let live = true;
    let cancelLeave = () => {};
    const url = new URL(back);
    const leave = (href: string) => {
      if (live) cancelLeave = leaveWhenConfirmed(href, { replace: true });
    };
    authApi.startHandoff(url.host)
      .then((res) => {
        const code = res.data?.code;
        leave(code ? handoffFinishUrl(url, state, code) : handoffErrorUrl(url, state));
      })
      .catch((err) => {
        // Signed out after all: api.ts sends the person to sign in here, which comes back to this page.
        if (isAxiosError(err) && err.response?.status === 401) return;
        leave(handoffErrorUrl(url, state));
      });
    return () => {
      live = false;
      cancelLeave();
    };
  }, [back, state]);
  return <HostSplash message={SIGNING_IN} />;
}

/**
 * A firm's, the app's or the admin console's address, `#code=…&state=…&next=…`:
 * this address's own session from the code, then the page that asked for sign-in.
 * Anything wrong, and it doesn't try again: a firm's address and the app's (which
 * have no sign-in page) say sign-in didn't carry over; the admin console's own
 * sign-in page shows.
 */
function HandoffFinish() {
  const { loading, login } = useAuth();
  const navigate = useNavigate();
  // Read once, as the page first shows; the fragment leaves the address bar then too.
  const taken = useRef<HandoffCode | null | undefined>(undefined);
  const started = useRef(false);
  // A firm's or the app's address after a failed hand-over: the page to come back to on trying again.
  const [failedPath, setFailedPath] = useState<string | null>(null);

  useEffect(() => {
    if (taken.current === undefined) taken.current = takeHandoffCode();
    // After the first profile answer (signed out, as a rule), so that answer can't undo this sign-in.
    if (loading || started.current) return;
    started.current = true;
    const answer = taken.current;
    const failed = () => {
      setHandoffFailed();
      if (isFirmHost() || hostInfo().kind === 'APP') setFailedPath(handoffPathFor(answer?.next ?? null));
      else navigate('/login', { replace: true });
    };
    (answer ? authApi.redeemHandoff(answer.code) : Promise.reject(new Error('No hand-over code')))
      // The same path as the sign-in form: the profile as this address uses it, and its firm pinned.
      .then((res) => login(res.data))
      .then(() => {
        markHandedOver();
        const next = safeNext(answer?.next ?? null);
        navigate(next?.startsWith('/') ? next : '/', { replace: true });
      })
      .catch(failed);
  }, [loading, login, navigate]);

  return failedPath !== null ? <SignInFailedPage path={failedPath} /> : <HostSplash message={SIGNING_IN} />;
}
