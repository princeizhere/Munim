import { useEffect, useState } from 'react';
import { Outlet, useLocation } from 'react-router-dom';
import { Loader2, LogOut, Store } from 'lucide-react';
import Sidebar from './Sidebar';
import TopBar from './TopBar';
import HostLink from './HostLink';
import PageBoundary, { PageSkeleton } from './PageBoundary';
import { preloadMenuPages } from '../lazyPages';
import { useAuth } from '../context/AuthContext';
import { ACCOUNT_PAGES } from '../lib/permissions';
import { appUrl, hostInfo, isMultiHost } from '../lib/hosts';

/** What the app's frame tells the page it shows (useOutletContext): the sidebar folded to its icons. */
export interface LayoutOutletContext {
  sidebarCollapsed: boolean;
}

export default function Layout() {
  const [collapsed, setCollapsed] = useState(false);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const location = useLocation();
  const { firm, switching, serverOutOfStep } = useAuth();
  // The app's own address (one address per firm): the person's account, where no firm is open.
  const accountMode = isMultiHost() && hostInfo().kind === 'APP';

  // Close the mobile drawer whenever the route changes — otherwise tapping a
  // nav link leaves the drawer open over the new page. Done while rendering
  // (not in an effect), so the new page never shows under an open drawer.
  const [drawerPath, setDrawerPath] = useState(location.pathname);
  if (drawerPath !== location.pathname) {
    setDrawerPath(location.pathname);
    setDrawerOpen(false);
  }

  // Lock body scroll while the mobile drawer is open.
  useEffect(() => {
    if (!drawerOpen) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { document.body.style.overflow = prev; };
  }, [drawerOpen]);

  const className =
    'app' +
    (collapsed ? ' collapsed' : '') +
    (drawerOpen ? ' drawer-open' : '');

  const section = '/' + (location.pathname.split('/')[1] ?? '');
  const needsFirm = !ACCOUNT_PAGES.includes(section);

  let content;
  if (serverOutOfStep) {
    content = <OutOfStep />;
  } else if (switching) {
    // Pages unmount (stopping their requests, drafts and voice) until the new firm is loaded.
    content = (
      <div className="firm-switching" role="status">
        <Loader2 size={22} className="animate-spin" aria-hidden />
        Opening firm…
      </div>
    );
  } else if (!firm && needsFirm && !accountMode) {
    content = <NoOpenFirm />;
  } else {
    // Keyed by firm: every page mounts fresh for the firm it shows.
    content = (
      <PageBoundary fallback={<PageSkeleton />}>
        <Outlet key={firm?.id ?? 'no-firm'} context={{ sidebarCollapsed: collapsed } satisfies LayoutOutletContext} />
      </PageBoundary>
    );
  }

  return (
    <div className={className}>
      <div className="drawer-backdrop" onClick={() => setDrawerOpen(false)} aria-hidden />
      <Sidebar
        collapsed={collapsed}
        onToggleCollapsed={() => setCollapsed((c) => !c)}
        onCloseDrawer={() => setDrawerOpen(false)}
      />
      <div className="main">
        {/* Opening the menu (phones) starts downloading the code of the pages it lists. */}
        <TopBar onOpenDrawer={() => { setDrawerOpen(true); preloadMenuPages(); }} />
        {content}
      </div>
    </div>
  );
}

/** No firm can be opened: all are waiting, suspended or ended, or access was removed. */
function NoOpenFirm() {
  const { user, logout } = useAuth();
  const owner = !!user?.isOwner;
  return (
    <div className="p-6 md:p-10 flex justify-center">
      <div className="bg-white w-full max-w-md text-center p-8" style={{ borderRadius: 'var(--r-xl)', boxShadow: 'var(--shadow-2)' }}>
        <div className="w-12 h-12 mx-auto rounded-2xl grid place-items-center mb-4" style={{ background: 'var(--accent-soft)', color: 'var(--color-primary)' }}>
          <Store size={22} />
        </div>
        <h2 className="text-lg font-bold text-on-surface m-0">No firm is open right now</h2>
        {owner ? (
          <>
            <p className="text-sm text-on-surface-variant mt-2">
              Open one of your firms from Your firms.
            </p>
            <HostLink href={appUrl('/')} className="inline-flex mt-5 px-5 py-2.5 rounded-xl text-sm font-semibold text-white bg-primary hover:opacity-90">
              Your firms
            </HostLink>
          </>
        ) : (
          <>
            <p className="text-sm text-on-surface-variant mt-2">
              Your firms are paused or you've been removed. Ask the owner.
            </p>
            <button type="button" onClick={logout} className="inline-flex items-center gap-2 mt-5 px-5 py-2.5 rounded-xl text-sm font-semibold border border-outline-variant hover:bg-surface-container-low">
              <LogOut size={16} /> Log out
            </button>
          </>
        )}
      </div>
    </div>
  );
}

/** The server is older than this app: saving is blocked so nothing lands in the wrong firm. */
function OutOfStep() {
  return (
    <div className="p-6 md:p-10 flex justify-center">
      <div className="bg-white w-full max-w-md text-center p-8" style={{ borderRadius: 'var(--r-xl)', boxShadow: 'var(--shadow-2)' }}>
        <h2 className="text-lg font-bold text-on-surface m-0">The app is being updated</h2>
        <p className="text-sm text-on-surface-variant mt-2">Please try again in a minute.</p>
        <button type="button" onClick={() => window.location.reload()} className="inline-flex mt-5 px-5 py-2.5 rounded-xl text-sm font-semibold text-white bg-primary hover:opacity-90">
          Reload
        </button>
      </div>
    </div>
  );
}
