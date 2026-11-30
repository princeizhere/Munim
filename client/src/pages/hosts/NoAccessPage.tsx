import { Lock, LogOut } from 'lucide-react';
import HostMessage, { HostAction } from './HostMessage';
import { useAuth } from '../../context/AuthContext';
import { useHostInfo } from '../../hooks/useHostInfo';
import { appUrl, webAddress } from '../../lib/hosts';

/** Signed in on a firm's address that isn't one of the person's firms. */
export default function NoAccessPage() {
  const { user, logout } = useAuth();
  const host = useHostInfo();
  // Only reviewed firms have a public name; otherwise name the address itself.
  const name = host.firm?.name ?? (host.subdomain ? webAddress(host.subdomain) : 'this firm');

  return (
    <HostMessage
      icon={<Lock size={22} />}
      title={`You don't have access to ${name}`}
      actions={(
        <>
          <HostAction href={appUrl('/')} primary>Your firms</HostAction>
          <HostAction onClick={logout}><LogOut size={16} /> Log out</HostAction>
        </>
      )}
    >
      Signed in as <b className="text-on-surface">{user?.email}</b>
    </HostMessage>
  );
}
