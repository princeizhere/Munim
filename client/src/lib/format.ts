const INR = new Intl.NumberFormat('en-IN', {
  style: 'currency',
  currency: 'INR',
  maximumFractionDigits: 0,
});

export function fmtINR(n: number | null | undefined): string {
  if (n == null || isNaN(n)) return '—';
  return INR.format(n).replace('₹', 'Rs. ');
}

export function shortINR(n: number | null | undefined): string {
  if (n == null || isNaN(n)) return '—';
  if (n >= 1e7) return `Rs. ${(n / 1e7).toFixed(2)} Cr`;
  if (n >= 1e5) return `Rs. ${(n / 1e5).toFixed(2)} L`;
  if (n >= 1e3) return `Rs. ${(n / 1e3).toFixed(1)}K`;
  return `Rs. ${n}`;
}

const AVATAR_COLORS = [
  'oklch(65% 0.14 30)',
  'oklch(60% 0.13 200)',
  'oklch(60% 0.13 155)',
  'oklch(60% 0.14 290)',
  'oklch(65% 0.13 70)',
  'oklch(60% 0.14 350)',
];

export function avatarColor(name: string): string {
  if (!name) return AVATAR_COLORS[0];
  let hash = 0;
  for (let i = 0; i < name.length; i++) {
    hash = (hash * 31 + name.charCodeAt(i)) >>> 0;
  }
  return AVATAR_COLORS[hash % AVATAR_COLORS.length];
}

export function initialsOf(name: string): string {
  if (!name) return '?';
  const parts = name.trim().split(/\s+/);
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}

/** An order that can't be opened for billing or editing any more: "Order #12 is already billed". */
export const orderNotPendingText = (id: number, status: string) =>
  status === 'BILLED' ? `Order #${id} is already billed`
    : status === 'CANCELLED' ? `Order #${id} is already cancelled`
      : `Order #${id} is no longer pending`;

/** An order opened with products that were deleted since: they're left out, counted (never listed). */
export const leftOutText = (id: number, count: number) =>
  `Order #${id} loaded · ${count} product${count === 1 ? '' : 's'} left out (no longer in Munim)`;
