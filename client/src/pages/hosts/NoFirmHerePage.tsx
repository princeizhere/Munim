import { SearchX } from 'lucide-react';
import HostMessage, { HostAction } from './HostMessage';
import { marketingUrl, signInUrl } from '../../lib/hosts';

/**
 * An address under the app's domain that isn't a firm: an unknown or reserved
 * name, or a firm whose address went away. Shown by HostGate with no providers
 * (no sign-in, no app state).
 */
export default function NoFirmHerePage() {
  return (
    <HostMessage
      icon={<SearchX size={22} />}
      title="No firm at this address"
      actions={(
        <>
          <HostAction href={signInUrl('/login')} primary>Go to sign in</HostAction>
          <HostAction href={marketingUrl('/')}>Munim home</HostAction>
        </>
      )}
    >
      Check the web address, or sign in to see your firms.
    </HostMessage>
  );
}
