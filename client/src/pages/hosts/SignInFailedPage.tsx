import { LogIn } from 'lucide-react';
import HostMessage, { HostAction } from './HostMessage';
import { useHostInfo } from '../../hooks/useHostInfo';
import { appUrl, webAddress } from '../../lib/hosts';
import { leaveForSignIn, resetHandoff } from '../../lib/handoff';

/**
 * Signed out on a firm's (or the app's) address when going to the sign-in can't bring
 * the person back signed in (lib/handoff.ts canGoToSignIn): a hand-over failed in this
 * tab, or the sign-in didn't reach this address. Neither has a sign-in of its own, so
 * this says so, with a way to try again (`path` here, afterwards).
 */
export default function SignInFailedPage({ path }: { path: string }) {
  const host = useHostInfo();
  const address = host.subdomain ? webAddress(host.subdomain) : 'this address';
  const tryAgain = () => {
    resetHandoff();
    leaveForSignIn(path);
  };

  return (
    <HostMessage
      icon={<LogIn size={22} />}
      title="You're not signed in here"
      actions={(
        <>
          <HostAction onClick={tryAgain} primary>Try again</HostAction>
          <HostAction href={appUrl('/')}>Your firms</HostAction>
        </>
      )}
    >
      Signing in on Munim didn't carry over to <b className="text-on-surface">{address}</b>. If your browser blocks
      cookies for this site, allow them, then try again.
    </HostMessage>
  );
}
