import { lazyPage, prefetchPages, type Preloadable } from './lib/lazyPage';
import { cachedHostInfo, hostInfo, isMultiHost } from './lib/hosts';

/* Each page's code downloads when it's first opened (or ahead of time, below), not with the
   app: the app's own file then holds only the shell, so every first load starts sooner. */
export const LandingPage = lazyPage(() => import('./pages/LandingPage'));
export const LoginPage = lazyPage(() => import('./pages/LoginPage'));
export const SignUpPage = lazyPage(() => import('./pages/SignUpPage'));
export const SetPasswordPage = lazyPage(() => import('./pages/SetPasswordPage'));
export const BillLinkPage = lazyPage(() => import('./pages/BillLinkPage'));
export const BillingPage = lazyPage(() => import('./pages/BillingPage'));
export const ProductsPage = lazyPage(() => import('./pages/ProductsPage'));
export const BillsPage = lazyPage(() => import('./pages/BillsPage'));
export const CustomersPage = lazyPage(() => import('./pages/CustomersPage'));
export const SuppliersPage = lazyPage(() => import('./pages/SuppliersPage'));
export const InventoryPage = lazyPage(() => import('./pages/InventoryPage'));
export const SettingsPage = lazyPage(() => import('./pages/SettingsPage'));
export const StaffPage = lazyPage(() => import('./pages/StaffPage'));

/** A firm's pages, most used first. */
const FIRM_PAGES: Preloadable[] = [
  BillingPage, BillsPage, CustomersPage, ProductsPage, InventoryPage,
  SuppliersPage, SettingsPage,
];
/** The owner's account pages (on the app's own address when each firm has one). */
const ACCOUNT_PAGES: Preloadable[] = [StaffPage, SettingsPage];

/** The page each address section opens, by its first path part. */
const PAGE_BY_SECTION: Record<string, Preloadable> = {
  login: LoginPage, signup: SignUpPage, 'set-password': SetPasswordPage, b: BillLinkPage,
  billing: BillingPage, products: ProductsPage, bills: BillsPage,
  customers: CustomersPage, suppliers: SuppliersPage, inventory: InventoryPage,
  settings: SettingsPage, staff: StaffPage,
};

/** The code a path opens (`/customers`), or none for a path not listed. */
function pagesAt(pathname: string): Preloadable[] {
  const [, section = ''] = pathname.split('/');
  return PAGE_BY_SECTION[section] ? [PAGE_BY_SECTION[section]] : [];
}

/** Starts downloading the code of the page a link goes to (on hover, focus or touch), ahead of the click. */
export function preloadPageAt(pathname: string) {
  pagesAt(pathname).forEach((page) => void page.preload());
}

/**
 * The code of the page this load opens on, asked for at once, alongside the address and
 * sign-in checks instead of after them. `/` is a guess from what this address was last time.
 */
export function preloadOpeningPage() {
  const { pathname } = window.location;
  let pages = pagesAt(pathname);
  if (pathname === '/') {
    const host = cachedHostInfo();
    if (host?.kind === 'FIRM') pages = [BillingPage];
    else if (host?.kind === 'APEX' || host?.kind === 'WWW' || host?.kind === 'OFF') pages = [LandingPage];
  }
  pages.forEach((page) => void page.preload());
}

/** The pages someone signed in can open on this address. */
function pagesHere(platformAdmin: boolean): Preloadable[] {
  const kind = isMultiHost() ? hostInfo().kind : null;
  // The sign-in moves on to another address straight away (whose files are its own): nothing to open here.
  if (kind === 'APEX' || kind === 'WWW') return [];
  if (platformAdmin) return [];
  if (kind === 'APP') return ACCOUNT_PAGES;
  if (kind === 'FIRM') return FIRM_PAGES;
  return [...new Set([...FIRM_PAGES, ...ACCOUNT_PAGES])];
}

/** For someone signed in: the code of the other pages they can open here, in the background. */
export function prefetchSignedInPages(platformAdmin: boolean): () => void {
  return prefetchPages(pagesHere(platformAdmin));
}

/** The menu was opened (phones): the code of the pages it lists, now rather than a few seconds later. */
export function preloadMenuPages() {
  prefetchPages(pagesHere(false), 0);
}
