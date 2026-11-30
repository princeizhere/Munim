/* The owner's own staff roles (16 Nov 2026): helpers shared by Staff and its role dialogs. */

/** The pages a role opens, in the menu's order. `edit`: the permission that makes it more than view-only. */
export const ROLE_MENU: { label: string; perm: string; edit?: string }[] = [
  { label: 'Billing', perm: 'BILLING_CREATE' },
  { label: 'Bills', perm: 'BILLS_VIEW', edit: 'BILLS_MANAGE' },
  { label: 'Products', perm: 'PRODUCTS_VIEW', edit: 'PRODUCTS_MANAGE' },
  { label: 'Inventory', perm: 'INVENTORY_VIEW', edit: 'INVENTORY_MANAGE' },
  { label: 'Customers', perm: 'CUSTOMERS_VIEW', edit: 'CUSTOMERS_MANAGE' },
  { label: 'Suppliers', perm: 'SUPPLIERS_VIEW', edit: 'SUPPLIERS_MANAGE' },
];

/** One line on what a role may do: its pages, the first few ("Billing, Bills, Customers +2 more"). */
export function roleSummary(permissions: string[]): string {
  const has = new Set(permissions);
  const pages = ROLE_MENU.filter((m) => has.has(m.perm)).map((m) => m.label)
    .filter((l, i, all) => all.indexOf(l) === i && l !== 'Pending Orders');
  if (pages.length === 0) return 'Nothing yet';
  return pages.length > 3 ? `${pages.slice(0, 3).join(', ')} +${pages.length - 3} more` : pages.join(', ');
}

/** The chip a role gets on Staff. */
export const roleChipClass = (role: string) => {
  switch (role) {
    case 'OWNER': return 'bg-amber-50 text-amber-700';
    case 'MANAGER': return 'bg-purple-50 text-purple-700';
    case 'CASHIER': return 'bg-blue-50 text-blue-700';
    case 'INVENTORY_MANAGER': return 'bg-emerald-50 text-emerald-700';
    case 'ACCOUNTANT': return 'bg-cyan-50 text-cyan-700';
    default: return 'bg-stone-100 text-stone-700';
  }
};

