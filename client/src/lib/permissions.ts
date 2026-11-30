import type { Role, User } from '../types';

/**
 * Permission keys — these mirror the backend `Permission` enum exactly.
 * The authoritative list of permissions a user holds comes from the backend
 * (`user.accountPermissions` plus `user.selectedFirm.permissions`, from `/auth/me`); these constants are only used
 * to reference permission names safely on the client.
 */
export const PERMISSIONS = {
  BILLING_CREATE: 'BILLING_CREATE',
  BILLS_VIEW: 'BILLS_VIEW',
  BILLS_MANAGE: 'BILLS_MANAGE',
  /** Permanently delete bills — Owner and Manager only. */
  BILLS_DELETE: 'BILLS_DELETE',
  /**
   * Set a price on a bill: another price for a catalogue product, a discount, or an item that
   * isn't in the catalogue — Owner and Manager only.
   */
  BILLING_PRICE_CHANGE: 'BILLING_PRICE_CHANGE',
  PRODUCTS_VIEW: 'PRODUCTS_VIEW',
  PRODUCTS_MANAGE: 'PRODUCTS_MANAGE',
  INVENTORY_VIEW: 'INVENTORY_VIEW',
  INVENTORY_MANAGE: 'INVENTORY_MANAGE',
  /** Loading & Delivery: load bills' goods into vehicles and mark them delivered — Owner, Manager, Inventory Manager. */
  PURCHASES_VIEW: 'PURCHASES_VIEW',
  PURCHASES_MANAGE: 'PURCHASES_MANAGE',
  CUSTOMERS_VIEW: 'CUSTOMERS_VIEW',
  CUSTOMERS_MANAGE: 'CUSTOMERS_MANAGE',
  /** Edit or delete a customer's opening due (a paper bill from Import Dues) — Owner and Manager only. */
  DUES_CORRECT: 'DUES_CORRECT',
  SUPPLIERS_VIEW: 'SUPPLIERS_VIEW',
  SUPPLIERS_MANAGE: 'SUPPLIERS_MANAGE',
  SETTINGS_MANAGE: 'SETTINGS_MANAGE',
  /** Platform-level admin console (SUPER_ADMIN only). */
  PLATFORM_ADMIN: 'PLATFORM_ADMIN',
  /** Staff: the Owner across all their firms, a Manager in the firms where they're Manager. */
  STAFF_MANAGE: 'STAFF_MANAGE',
} as const;

export type Permission = (typeof PERMISSIONS)[keyof typeof PERMISSIONS];

export interface RoleMeta {
  value: Role;
  label: string;
  description: string;
}

/** Display labels for every shop role the backend can return. */
const ROLE_LABELS: Record<string, string> = {
  OWNER: 'Owner',
  MANAGER: 'Manager',
  CASHIER: 'Cashier',
  INVENTORY_MANAGER: 'Inventory Manager',
  ACCOUNTANT: 'Accountant',
};

/**
 * The built-in roles that can be given in a firm, with friendly labels. Owner (16 Nov 2026): a firm can
 * have more owners; only an owner may give it. The owner's own roles come from the server (StaffRoles).
 */
export const ROLES: RoleMeta[] = [
  { value: 'OWNER', label: 'Owner', description: 'Everything in this firm, like you' },
  { value: 'MANAGER', label: 'Manager', description: 'Everything except settings' },
  { value: 'CASHIER', label: 'Cashier', description: 'Billing, bills & read-only stock' },
  { value: 'ACCOUNTANT', label: 'Accountant', description: 'Bills & customers — collect and record payments' },
  { value: 'INVENTORY_MANAGER', label: 'Inventory Manager', description: 'Stock, purchases and Loading & Delivery; products and suppliers read-only' },
];

/**
 * A role's label. A code with none (a role no longer given, as Viewer was until 31 Oct 2026,
 * on an old activity entry) reads as words: "SOME_ROLE" → "Some role".
 */
export const roleLabel = (role: string): string =>
  ROLE_LABELS[role]
  // An own role's name as the activity log keeps it ("Delivery Boy") reads as it is.
  ?? (/[a-z ]/.test(role) ? role : role.charAt(0) + role.slice(1).toLowerCase().replace(/_/g, ' '));

/** The role someone has in a firm, as people read it: an own role's name, else the role's label. */
export const accessRoleLabel = (f: { role: string; roleName?: string | null }): string =>
  f.roleName || (f.role === 'CUSTOM' ? 'Own role' : roleLabel(f.role));

/**
 * The owner who made the firm, not another owner of it.
 * An older server doesn't say: every owner was the main one then.
 */
export const isMainOwner = (f: { role: string; mainOwner?: boolean | null } | null | undefined): boolean =>
  !!f && f.role === 'OWNER' && f.mainOwner !== false;

/** Permission required to view each protected route. */
export const ROUTE_PERMISSIONS: Record<string, Permission> = {
  '/billing': PERMISSIONS.BILLING_CREATE,
  '/products': PERMISSIONS.PRODUCTS_VIEW,
  '/bills': PERMISSIONS.BILLS_VIEW,
  '/customers': PERMISSIONS.CUSTOMERS_VIEW,
  '/suppliers': PERMISSIONS.SUPPLIERS_VIEW,
  '/inventory': PERMISSIONS.INVENTORY_VIEW,
  '/staff': PERMISSIONS.STAFF_MANAGE,
};

/** Pages about the person or the owner's account, not one firm: they work with no firm open. */
export const ACCOUNT_PAGES = ['/settings', '/staff'];

/** With a web address per firm, these account pages live on the app's own address, not a firm's. */
export const APP_HOST_PAGES = ['/staff'];

/**
 * Preferred order for picking a user's landing page — the first route they have
 * access to wins. `/settings` is always accessible, so it's the final fallback.
 */
export const LANDING_ORDER: string[] = [
  '/billing',
  '/bills',
  '/products',
  '/inventory',
  '/customers',
  '/suppliers',
  '/staff',
];

/** First route the user can access, given a permission predicate. */
export function firstAccessiblePath(can: (permission: string) => boolean): string {
  // Platform super admin has no shop — send them straight to the admin console.
  if (can(PERMISSIONS.PLATFORM_ADMIN)) return '/admin';
  for (const path of LANDING_ORDER) {
    const required = ROUTE_PERMISSIONS[path];
    if (!required || can(required)) return path;
  }
  return '/settings';
}

/**
 * First page the person can open on a firm's own web address. Like
 * firstAccessiblePath, but Staff and the admin console are left out:
 * they live on the app's and the admin's own addresses.
 */
export function firmLandingPath(can: (permission: string) => boolean): string {
  for (const path of LANDING_ORDER) {
    if (APP_HOST_PAGES.includes(path)) continue;
    const required = ROUTE_PERMISSIONS[path];
    if (!required || can(required)) return path;
  }
  return '/settings';
}

/** Everything the person may do in this tab: account permissions plus the selected firm's. */
export function permissionsOf(user: User | null): Set<string> {
  return new Set([...(user?.accountPermissions ?? []), ...(user?.selectedFirm?.permissions ?? [])]);
}

/**
 * Where to stay after switching firms: the same section if the new role may open
 * it (its list only: a record open in it, like the bill in /bills?bill=12, belonged
 * to the other firm), otherwise null.
 */
export function safePathAfterSwitch(path: string, can: (permission: string) => boolean): string | null {
  const section = '/' + (path.split('/')[1] ?? '');
  if (section === '/settings') return section;
  const required = ROUTE_PERMISSIONS[section];
  if (!required) return null;
  return can(required) ? section : null;
}
