import { useEffect, useLayoutEffect, useState } from 'react';
import { BrowserRouter, Routes, Route, Navigate, useLocation, useParams, useSearchParams } from 'react-router-dom';
import { AuthProvider, useAuth } from './context/AuthContext';
import { ToastProvider } from './context/ToastContext';
import Layout from './components/Layout';
import PageBoundary from './components/PageBoundary';
import {
  BillingPage, BillLinkPage, BillsPage, CustomersPage,
  InventoryPage, LandingPage, LoginPage, ProductsPage, SetPasswordPage, SettingsPage,
  SignUpPage, StaffPage, SuppliersPage, preloadOpeningPage, prefetchSignedInPages,
} from './lazyPages';
import FirmChooserPage from './pages/hosts/FirmChooserPage';
import NoAccessPage from './pages/hosts/NoAccessPage';
import FirmUnavailablePage from './pages/hosts/FirmUnavailablePage';
import HandoffPage from './pages/hosts/HandoffPage';
import SignInFailedPage from './pages/hosts/SignInFailedPage';
import HostGate, { HostSplash } from './components/HostGate';
import { PERMISSIONS, APP_HOST_PAGES, firmLandingPath, firstAccessiblePath } from './lib/permissions';
import { firmUrl, hostInfo, isMultiHost, leaveWhenConfirmed, safeNext, signInUrl } from './lib/hosts';
import { billPath } from './lib/bills';
import { appUrlFromHere, canEnter, contextFirmSubdomain, defaultFirm, hostFirmOf, postLoginDestination, type Destination } from './lib/hostFirm';
import { canGoToSignIn, handoffPathFor, isHandoffState, leaveForHandoff, leaveForSignIn, shouldHandOff } from './lib/handoff';
import { SIGNED_IN_CLASS, probablySignedIn } from './lib/signedInHint';
import { useHostConfirmed } from './hooks/useHostInfo';
import type { ReactNode } from 'react';
import type { User } from './types';

// The opening page's code downloads alongside the address and sign-in checks, not after them.
preloadOpeningPage();

/** Once someone is signed in: the code of the other pages they can open here, in the background. */
function PrefetchPages() {
  const { user } = useAuth();
  const signedIn = !!user;
  const admin = !!user?.accountPermissions?.includes(PERMISSIONS.PLATFORM_ADMIN);
  useEffect(() => (signedIn ? prefetchSignedInPages(admin) : undefined), [signedIn, admin]);
  return null;
}

function ProtectedRoute({ children }: { children: ReactNode }) {
  const { user, loading } = useAuth();

  // A cached profile is enough to paint the shell (sidebar + top bar) straight
  // away. Revalidation continues in the background; if it fails, `user` clears
  // and this falls through to the /login redirect below.
  if (user) {
    return <>{children}</>;
  }

  if (loading) {
    return <AppShellSkeleton />;
  }

  return <Navigate to="/login" replace />;
}

function PublicRoute({ children }: { children: ReactNode }) {
  const { user, loading, hasPermission } = useAuth();

  if (user) {
    return <Navigate to={firstAccessiblePath(hasPermission)} replace />;
  }

  if (loading) {
    return <AppShellSkeleton />;
  }

  return <>{children}</>;
}

/** Guards a route by permission (and, for Owner-only pages, the role in this tab's firm); sends users without access to their landing page. */
function RequirePermission({ permission, role, children }: { permission?: string; role?: string; children: ReactNode }) {
  const { firm, hasPermission } = useAuth();
  if ((permission && !hasPermission(permission)) || (role && firm?.role !== role)) {
    return <Navigate to={firstAccessiblePath(hasPermission)} replace />;
  }
  return <>{children}</>;
}

/**
 * `/`, the landing page. Someone signed in goes straight on to where Log in would take them: on
 * one host their first page (the admin console for the platform admin), with an address per firm
 * where the sign-in page sends them (postLoginDestination: the console, their firm's start page or
 * the firm chooser). Only once the server has said so for this page load: a cached profile isn't
 * enough, the session may have ended. While it's asked, someone signed in here lately
 * (lib/signedInHint.ts) sees the splash, not the landing page first; anyone else the landing page.
 * Signed out, or the session ended, it's the landing page (and the mark goes: AuthContext).
 * The policy pages stay open to everyone; search engines get the page drawn at build time
 * (prerender.tsx), which this doesn't change.
 */
function FrontDoor() {
  const { user, loading, profileFresh, hasPermission } = useAuth();
  // Decided once, as the page first shows: on one host a cached profile counts too.
  const [hinted] = useState(() => probablySignedIn() || !!user);
  if (user && profileFresh) {
    return (
      <AppRootShown>
        {isMultiHost()
          ? <GoTo dest={postLoginDestination(user, null)} />
          : <Navigate to={firstAccessiblePath(hasPermission)} replace />}
      </AppRootShown>
    );
  }
  if (loading && hinted) return <AppRootShown><HostSplash /></AppRootShown>;
  return <LandingPage />;
}

/**
 * The app's own #root in place of the landing page drawn at build time (landing.html, which keeps
 * #root hidden, and its drawn page too for someone signed in here lately: vite.config.ts), before
 * the browser paints, so the splash shows instead.
 */
function AppRootShown({ children }: { children: ReactNode }) {
  useLayoutEffect(() => {
    document.getElementById('prerendered')?.remove();
    document.getElementById('root')?.removeAttribute('hidden');
    document.documentElement.classList.remove(SIGNED_IN_CLASS);
  }, []);
  return <>{children}</>;
}


function AppRoutes() {
  return (
    <Routes>
      {/* Public marketing landing page — the front door at `/` (someone signed in goes on into the app). */}
      <Route path="/" element={<FrontDoor />} />
      <Route path="/login" element={<PublicRoute><LoginPage /></PublicRoute>} />
      {/* Sign up: anyone makes their account and their shop, no approval. */}
      <Route path="/signup" element={<PublicRoute><SignUpPage /></PublicRoute>} />
      {/* One-time link to choose a password (staff invite, or reset). */}
      <Route path="/set-password" element={<SetPasswordPage />} />
      {/* A bill its customer opens from WhatsApp (no sign-in). */}
      <Route path="/b/:token" element={<BillLinkPage />} />

      {/* Authenticated app. Pathless layout route so children keep their
          absolute URLs (/billing, /bills, …) now that `/` is the landing. */}
      <Route element={<ProtectedRoute><Layout /></ProtectedRoute>}>
        <Route path="billing" element={<RequirePermission permission={PERMISSIONS.BILLING_CREATE}><BillingPage /></RequirePermission>} />
        <Route path="products" element={<RequirePermission permission={PERMISSIONS.PRODUCTS_VIEW}><ProductsPage /></RequirePermission>} />
        <Route path="bills" element={<RequirePermission permission={PERMISSIONS.BILLS_VIEW}><BillsPage /></RequirePermission>} />
        <Route path="bills/:id" element={<OldBillAddress />} />
        <Route path="customers" element={<RequirePermission permission={PERMISSIONS.CUSTOMERS_VIEW}><CustomersPage /></RequirePermission>} />
        <Route path="suppliers" element={<RequirePermission permission={PERMISSIONS.SUPPLIERS_VIEW}><SuppliersPage /></RequirePermission>} />
        <Route path="inventory" element={<RequirePermission permission={PERMISSIONS.INVENTORY_VIEW}><InventoryPage /></RequirePermission>} />
        {/* One staff list across all the owner's firms (a Manager's: the firms they manage), with each person's firms and roles. */}
        <Route path="staff" element={<RequirePermission permission={PERMISSIONS.STAFF_MANAGE}><StaffPage /></RequirePermission>} />
        <Route path="settings" element={<SettingsPage />} />
      </Route>

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

/**
 * `/bills/<id>`, the old bill page's address (links and bookmarks from before 29 Oct 2026): a bill
 * opens in the Bills page's side panel now, so it's that, in place of this address.
 */
function OldBillAddress() {
  const { id = '' } = useParams();
  return <Navigate to={/^\d+$/.test(id) ? billPath(Number(id)) : '/bills'} replace />;
}

/* ───────────── One web address per firm (multi-host mode, lib/hosts.ts) ─────────────
   Each kind of address has its own route tree. On one host (no base domain, or
   an address outside it) AppRoutes above is used, exactly as before. */

/** This page's path, query and hash: kept on every move to another address. */
function useHere(): string {
  const { pathname, search, hash } = useLocation();
  return pathname + search + hash;
}

/**
 * Leaves for another of the app's addresses (a full page load), once this
 * address is confirmed for this page load: a cached answer may be out of date.
 */
function GoToUrl({ href }: { href: string }) {
  useEffect(() => leaveWhenConfirmed(href, { replace: true }), [href]);
  return <HostSplash />;
}

function GoTo({ dest }: { dest: Destination }) {
  return 'href' in dest ? <GoToUrl href={dest.href} /> : <Navigate to={dest.path} replace />;
}

/** The same page on the app's own address. */
function ToAppHost() {
  // From a firm's address (Staff), the app's pages keep that firm's look.
  return <GoToUrl href={appUrlFromHere(useHere())} />;
}

/** The same page on the base address, where the sign-in and password links are (from www.). */
function ToSignInHost() {
  return <GoToUrl href={signInUrl(useHere())} />;
}

/**
 * Signed out where sign-in is handed over from the base address (lib/handoff.ts):
 * signing in there, which hands the session back to `path` on this address.
 */
function HandoffBounce({ path }: { path: string }) {
  useEffect(() => leaveForHandoff(path), [path]);
  return <HostSplash message="Signing you in…" />;
}

/**
 * Signed out: to sign in, which brings the person back here. From a firm's address or
 * the app's straight to the sign-in on the base address (they have none); on the admin
 * console's to its own (or the base address's, handed over).
 */
function HostProtectedRoute({ children }: { children: ReactNode }) {
  const { user, loading } = useAuth();
  const here = useHere();
  if (user) return <>{children}</>;
  if (loading) return <AppShellSkeleton />;
  const kind = hostInfo().kind;
  if (kind === 'FIRM' || kind === 'APP') return <ToSignIn path={here} />;
  if (shouldHandOff()) return <HandoffBounce path={here} />;
  return <Navigate to={here === '/' ? '/login' : `/login?next=${encodeURIComponent(here)}`} replace />;
}

/**
 * Signed out on a firm's address or the app's: the sign-in on the base address, which
 * brings the person back to `path` here (lib/handoff.ts). When that can't work in this
 * tab (canGoToSignIn), a page saying so instead of a loop, once this address is
 * confirmed (as a refusal).
 */
function ToSignIn({ path }: { path: string }) {
  // Decided once: leaving marks this tab, which mustn't turn this page into the message.
  const [go] = useState(() => canGoToSignIn());
  useEffect(() => (go ? leaveForSignIn(path) : undefined), [go, path]);
  if (go) return <HostSplash />;
  return <RefusalGate refusal={<SignInFailedPage path={path} />}>{null}</RefusalGate>;
}

/**
 * A sign-in page asked for on a firm's address: typed, or an old link. There's none
 * here. /login goes to the sign-in on the base address, coming back to this firm's
 * start page; a password link (`link`) opens on the base address as it is. Nothing renders.
 */
function ToSignInPage({ link = false }: { link?: boolean }) {
  const { pathname, search, hash } = useLocation();
  const href = link ? signInUrl(pathname + search + hash) : null;
  useEffect(() => (href ? leaveWhenConfirmed(href, { replace: true }) : leaveForSignIn('/')), [href]);
  return null;
}

/**
 * `/login` on the app's address (bookmarks and links from before 31 Oct 2026, when the
 * sign-in was here): the sign-in on the base address, keeping where it goes next. A
 * `next` that is a path here becomes this address's page; anything safeNext refuses
 * is dropped, and a hand-over `state` is kept only as this app makes them.
 */
function AppLoginMoved() {
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  const state = params.get('state');
  const query = new URLSearchParams();
  if (next) query.set('next', next.startsWith('/') ? window.location.origin + next : next);
  if (isHandoffState(state)) query.set('state', state);
  const rest = query.toString();
  return <GoToUrl href={signInUrl(rest ? `/login?${rest}` : '/login')} />;
}

/** Why this address isn't for a signed-in person: a page saying so, or null when it is for them. */
type Refusal = (user: User) => ReactNode;

/**
 * Sign-in pages (the base address, and the admin console's own): someone already
 * signed in goes on, once their profile has loaded on this page. With `refuse`,
 * someone who was already signed in when they got here (a bookmark, a typed
 * address) is told why this address isn't for them, as on its other pages.
 */
function HostPublicRoute({ refuse, children }: { refuse?: Refusal; children: ReactNode }) {
  const { user, loading } = useAuth();
  if (loading && !user) return <AppShellSkeleton />;
  return <HostPublicReady refuse={refuse}>{children}</HostPublicReady>;
}

function HostPublicReady({ refuse, children }: { refuse?: Refusal; children: ReactNode }) {
  const { user, profileFresh } = useAuth();
  const [params] = useSearchParams();
  // Decided once, from the first profile answer: someone who signs in on this
  // page goes where the sign-in form sends them, with no refusal page on the way.
  const [arrivedSignedIn] = useState(() => !!user);
  // Decided once too: signed out where sign-in is handed over, the base address
  // signs them in instead; after a failed hand-over, this page's own form shows.
  const [handOff] = useState(() => !user && shouldHandOff());
  if (!user) return handOff ? <HandoffBounce path={handoffPathFor(params.get('next'))} /> : <>{children}</>;
  if (!profileFresh) return <AppShellSkeleton />;
  return (
    <RefusalGate refusal={arrivedSignedIn ? refuse?.(user) : null}>
      <GoTo dest={postLoginDestination(user, params.get('next'), params.get('state'))} />
    </RefusalGate>
  );
}

/**
 * The page, or why this address isn't for the person (`refusal`). A refusal
 * shows only once the address is confirmed for this page load: an out-of-date
 * cached answer must never tell someone they have no access.
 */
function RefusalGate({ refusal, children }: { refusal: ReactNode; children: ReactNode }) {
  const confirmed = useHostConfirmed();
  if (!refusal) return <>{children}</>;
  return confirmed ? <>{refusal}</> : <AppShellSkeleton />;
}

/** RequirePermission for the host trees: someone without access goes to this address's own start page. */
function HostRequirePermission({ permission, role, children }: { permission?: string; role?: string; children: ReactNode }) {
  const { firm, hasPermission } = useAuth();
  if ((permission && !hasPermission(permission)) || (role && firm?.role !== role)) {
    return <Navigate to={hostInfo().kind === 'FIRM' ? firmLandingPath(hasPermission) : '/'} replace />;
  }
  return <>{children}</>;
}

/**
 * The base address: the landing page (someone signed in goes on into the app: FrontDoor) and the
 * policy pages, and the one sign-in for everyone (`/login`), with password links and the start of
 * a hand-over (lib/handoff.ts). On www., the landing and policy pages, and the same sign-in on the
 * base address. Every other page lives on the app's or the admin console's address.
 */
function MarketingRoutes() {
  const base = hostInfo().kind === 'APEX';
  return (
    <Routes>
      <Route path="/" element={<FrontDoor />} />
      <Route path="/login" element={base ? <HostPublicRoute><LoginPage /></HostPublicRoute> : <ToSignInHost />} />
      <Route path="/signup" element={base ? <HostPublicRoute><SignUpPage /></HostPublicRoute> : <ToSignInHost />} />
      {/* One-time link to choose a password (new owner invite, or reset). */}
      <Route path="/set-password" element={base ? <SetPasswordPage /> : <ToSignInHost />} />
      {/* Hands this sign-in over to a firm's, the app's or the admin's address that asked (lib/handoff.ts). */}
      <Route path="/auth/handoff" element={base ? <HandoffPage mode="start" /> : <ToSignInHost />} />
      <Route path="*" element={<ToAppHost />} />
    </Routes>
  );
}

/**
 * A firm page (/billing, /bills?bill=12 …) asked for on the app's address: the same
 * page on the default firm's address, once the profile has loaded. Without a
 * default firm, the firm chooser.
 */
function ToDefaultFirm() {
  const { user, profileFresh } = useAuth();
  const { pathname } = useLocation();
  const here = useHere();
  if (!user || !profileFresh) return <AppShellSkeleton />;
  const section = '/' + (pathname.split('/')[1] ?? '');
  // Unknown paths under the app's own pages (e.g. /staff/x) stay here, or they'd bounce between addresses.
  const target = APP_HOST_PAGES.includes(section) || section === '/settings' ? null : defaultFirm(user);
  return target ? <GoToUrl href={firmUrl(target.subdomain, here)} /> : <Navigate to="/" replace />;
}

/**
 * The app's address: the firm chooser and the owner's account pages. No firm is open here.
 * It has no sign-in of its own: that's on the base address.
 */
function AccountRoutes() {
  return (
    <Routes>
      <Route path="/login/*" element={<AppLoginMoved />} />
      <Route path="/set-password/*" element={<ToSignInPage link />} />
      {/* Signs in with the base address's sign-in, handed over when the cookie isn't shared (lib/handoff.ts). */}
      <Route path="/auth/handoff" element={<HandoffPage mode="finish" />} />
      {/* A bill its customer opens from WhatsApp (no sign-in). */}
      <Route path="/b/:token" element={<BillLinkPage />} />
      <Route element={<HostProtectedRoute><Layout /></HostProtectedRoute>}>
        <Route index element={<FirmChooserPage />} />
        <Route path="staff" element={<HostRequirePermission permission={PERMISSIONS.STAFF_MANAGE}><StaffPage /></HostRequirePermission>} />
        <Route path="settings" element={<SettingsPage />} />
      </Route>
      <Route path="*" element={<HostProtectedRoute><ToDefaultFirm /></HostProtectedRoute>} />
    </Routes>
  );
}

/**
 * Who may use this firm's address, decided from the profile as normalized for
 * it: the firm's own people while it's open. Everyone else signed in gets a page saying why.
 */
function firmHostRefusal(user: User): ReactNode {
  const hostFirm = hostFirmOf(user);
  if (!hostFirm) return <NoAccessPage />;
  if (!canEnter(hostFirm) || !user.selectedFirm) return <FirmUnavailablePage firm={hostFirm} />;
  return null;
}

/** A firm's pages, for the people firmHostRefusal lets in. */
function FirmHostGate({ children }: { children: ReactNode }) {
  const { user } = useAuth();
  if (!user) return null;
  return <RefusalGate refusal={firmHostRefusal(user)}>{children}</RefusalGate>;
}

/** `/` on a firm's address: the first page of that firm the person can open. */
function FirmLanding() {
  const { hasPermission } = useAuth();
  return <Navigate to={firmLandingPath(hasPermission)} replace />;
}

/** `/` on a firm's address: the firm's first page the person can open (or why they can't). */
function FirmFrontDoor() {
  return <HostProtectedRoute><FirmHostGate><FirmLanding /></FirmHostGate></HostProtectedRoute>;
}

/**
 * A firm's own address: its workspace. It has no sign-in page: signing in is on the
 * base address only. Keep the firm pages in step with AppRoutes.
 */
function FirmHostRoutes() {
  return (
    <Routes>
      {/* Typed or old sign-in links: the base address, rendering nothing here. */}
      <Route path="/login/*" element={<ToSignInPage />} />
      <Route path="/set-password/*" element={<ToSignInPage link />} />
      {/* Signs in with the base address's sign-in, handed over when the cookie isn't shared (lib/handoff.ts). */}
      <Route path="/auth/handoff" element={<HandoffPage mode="finish" />} />
      {/* A bill its customer opens from WhatsApp (no sign-in). */}
      <Route path="/b/:token" element={<BillLinkPage />} />
      {/* Staff covers all the owner's firms, so it's on the app's address. */}
      <Route path="/staff/*" element={<ToAppHost />} />
      <Route index element={<FirmFrontDoor />} />
      <Route element={<HostProtectedRoute><FirmHostGate><Layout /></FirmHostGate></HostProtectedRoute>}>
        <Route path="billing" element={<HostRequirePermission permission={PERMISSIONS.BILLING_CREATE}><BillingPage /></HostRequirePermission>} />
        <Route path="products" element={<HostRequirePermission permission={PERMISSIONS.PRODUCTS_VIEW}><ProductsPage /></HostRequirePermission>} />
        <Route path="bills" element={<HostRequirePermission permission={PERMISSIONS.BILLS_VIEW}><BillsPage /></HostRequirePermission>} />
        <Route path="bills/:id" element={<OldBillAddress />} />
        <Route path="customers" element={<HostRequirePermission permission={PERMISSIONS.CUSTOMERS_VIEW}><CustomersPage /></HostRequirePermission>} />
        <Route path="suppliers" element={<HostRequirePermission permission={PERMISSIONS.SUPPLIERS_VIEW}><SuppliersPage /></HostRequirePermission>} />
        <Route path="inventory" element={<HostRequirePermission permission={PERMISSIONS.INVENTORY_VIEW}><InventoryPage /></HostRequirePermission>} />
        <Route path="settings" element={<SettingsPage />} />
      </Route>
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

/** The route tree for this page's address. UNKNOWN never gets here (HostGate). */
function HostRoutes() {
  const kind = isMultiHost() ? hostInfo().kind : null;
  if (!isMultiHost()) return <AppRoutes />;
  switch (kind) {
    case 'APEX':
    case 'WWW':
      return <MarketingRoutes />;
    case 'APP':
      // Its `?firm=` was already kept and dropped by HostGate, before the router read the address.
      return <AccountRoutes />;
    case 'ADMIN':
      // No admin console in this build: its old address sends people to the app.
      return <Routes><Route path="*" element={<ToAppHost />} /></Routes>;
    case 'FIRM':
      return <FirmHostRoutes />;
    default:
      return <AppRoutes />;
  }
}

export default function App() {
  return (
    <>
      <HostGate>
        <BrowserRouter>
          <ToastProvider>
            <AuthProvider>
              {/* Pages outside the app's shell (landing, sign-in, sign-up, bill link). */}
              <PageBoundary fallback={<HostSplash />}>
                <HostRoutes />
              </PageBoundary>
              <PrefetchPages />
            </AuthProvider>
          </ToastProvider>
        </BrowserRouter>
      </HostGate>
    </>
  );
}

/**
 * Skeleton for the authenticated app shell — reuses the real `.app` / `.sidebar`
 * / `.main` / `.topbar` classes so the sidebar column width, top bar height and
 * nav rhythm are exactly those of the loaded shell. Shown only when there is no
 * cached profile to render the real chrome from.
 */
function AppShellSkeleton() {
  // Same grouping as the sidebar that will show: Sidebar's NAV, 2 + 3 + 3 + 2 items
  // across four sections, or on the app's own address its one account section,
  // unless this tab came from a firm (`?firm=`) and borrows that firm's menu.
  const accountMenu = isMultiHost() && hostInfo().kind === 'APP' && !contextFirmSubdomain();
  const groups = accountMenu ? [4] : [2, 3, 3, 2];

  return (
    <div className="app">
      <aside className="sidebar">
        <div className="brand">
          <div className="sk" style={{ width: 34, height: 34, borderRadius: 10 }} />
          <div className="flex-1 min-w-0">
            <div className="sk" style={{ height: 14, width: 120 }} />
          </div>
        </div>

        <nav className="nav">
          {groups.map((count, gi) => (
            <div key={gi}>
              <div className="nav-section">
                <span className="sk" style={{ display: 'block', height: 9, width: 74 }} />
              </div>
              {Array.from({ length: count }).map((_, i) => (
                <div key={i} className="nav-item">
                  <span className="sk" style={{ width: 18, height: 18, borderRadius: 5, flexShrink: 0 }} />
                  <span className="sk" style={{ height: 13, width: 88 }} />
                </div>
              ))}
            </div>
          ))}
        </nav>

        <div className="sidebar-foot">
          <div className="sk" style={{ height: 34, width: '100%', borderRadius: 10 }} />
        </div>
      </aside>

      <div className="main">
        <div className="topbar">
          <div style={{ marginLeft: 'auto', display: 'flex', alignItems: 'center', gap: 10 }}>
            <div>
              <div className="sk" style={{ height: 13, width: 104 }} />
              <div className="sk" style={{ height: 10, width: 84, marginTop: 5 }} />
            </div>
            <div className="sk sk-circle" style={{ width: 34, height: 34 }} />
          </div>
        </div>
      </div>
    </div>
  );
}
