import { LogOut, Store } from 'lucide-react';
import HostMessage, { HostAction } from './HostMessage';
import { useAuth } from '../../context/AuthContext';
import { appUrl } from '../../lib/hosts';
import { isMainOwner } from '../../lib/permissions';
import type { FirmAccess, FirmStatus } from '../../types';

const TITLE: Partial<Record<FirmStatus, (name: string) => string>> = {
  PENDING: (name) => `${name} is waiting for approval`,
  UNPAID: (name) => `${name} is waiting for payment`,
  REJECTED: (name) => `${name}'s request was rejected`,
  NOT_STARTED: (name) => `${name} hasn't started yet`,
  SUSPENDED: (name) => `${name} is suspended`,
  PLAN_EXPIRED: (name) => `${name}'s plan has expired`,
};

/**
 * Signed in on the address of one of the person's firms, but that firm can't be opened right now.
 * A Plan Expired firm shows its Renew page (PlanExpiredPage) instead and never comes here.
 */
export default function FirmUnavailablePage({ firm }: { firm: FirmAccess }) {
  const { logout } = useAuth();
  const owner = isMainOwner(firm);
  const title = TITLE[firm.status]?.(firm.name) ?? `${firm.name} can't be opened right now`;
  const hint = owner ? 'Munim support can tell you what it needs.' : 'Ask the owner about it.';

  return (
    <HostMessage
      icon={<Store size={22} />}
      title={title}
      actions={(
        <>
          <HostAction href={appUrl('/')} primary>Your firms</HostAction>
          <HostAction onClick={logout}><LogOut size={16} /> Log out</HostAction>
        </>
      )}
    >
      {hint}
    </HostMessage>
  );
}
