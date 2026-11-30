import type { ReactNode } from 'react';
import { marketingUrl } from '../../lib/hosts';

/**
 * The full-page message the host pages share ("No firm at this address", "You
 * don't have access …"): the app's brand on top and one card, in the look of
 * the "No firm is open" card. Plain links only, so it also works outside the
 * router (NoFirmHerePage renders with no providers).
 */
export default function HostMessage({ icon, title, children, actions, testId }: {
  icon: ReactNode;
  title: string;
  children?: ReactNode;
  actions: ReactNode;
  /** For the browser checks (the page, e.g. Plan Expired's). */
  testId?: string;
}) {
  return (
    // Fixed to the viewport and scrolling itself: the page body doesn't scroll in this app.
    <div className="fixed inset-0 overflow-y-auto flex flex-col" style={{ background: 'var(--bg)' }} data-testid={testId}>
      <header className="h-16 shrink-0 flex items-center px-4 sm:px-8">
        <a href={marketingUrl('/')} className="inline-flex items-center gap-2.5" aria-label="Munim home">
          <span className="brand-mark" aria-hidden />
          <span className="brand-name">MUNIM</span>
        </a>
      </header>
      <main className="flex-1 flex items-center justify-center px-4 pt-2 pb-16">
        <div className="bg-white w-full max-w-md text-center p-6 sm:p-8" style={{ borderRadius: 'var(--r-xl)', boxShadow: 'var(--shadow-2)' }}>
          <div className="w-12 h-12 mx-auto rounded-2xl grid place-items-center mb-4" style={{ background: 'var(--accent-soft)', color: 'var(--color-primary)' }}>
            {icon}
          </div>
          <h1 className="text-lg font-bold text-on-surface m-0 break-words">{title}</h1>
          {children && <div className="text-sm text-on-surface-variant mt-2 break-words">{children}</div>}
          <div className="flex flex-wrap justify-center gap-2.5 mt-5">{actions}</div>
        </div>
      </main>
    </div>
  );
}

const actionClass = 'inline-flex items-center justify-center gap-2 px-5 py-2.5 rounded-xl text-sm font-semibold';

/** A link (to another address) or a button in a HostMessage card. */
export function HostAction({ href, onClick, primary = false, children }: {
  href?: string;
  onClick?: () => void;
  primary?: boolean;
  children: ReactNode;
}) {
  const className = primary
    ? `${actionClass} text-white bg-primary hover:opacity-90`
    : `${actionClass} border border-outline-variant hover:bg-surface-container-low`;
  return href
    ? <a href={href} className={className}>{children}</a>
    : <button type="button" onClick={onClick} className={className}>{children}</button>;
}
