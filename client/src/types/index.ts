import type { ActivityEntry } from '../services/activityApi';

export type Role =
  | 'SUPER_ADMIN'
  | 'OWNER'
  | 'MANAGER'
  | 'CASHIER'
  | 'INVENTORY_MANAGER'
  | 'ACCOUNTANT'
  /** One of the owner's own roles (named in `roleName`). */
  | 'CUSTOM';

/** What the owner / person sees for a firm in the switcher. */
/** ACTIVE: running, on Demo or a paid plan. UNPAID: a new firm added to pay online, waiting for its first payment (for a day). */
/** PLAN_EXPIRED: its Demo or paid plan has ended; everything in it is blocked until the owner renews it. */
export type FirmStatus = 'ACTIVE' | 'PENDING' | 'UNPAID' | 'REJECTED' | 'NOT_STARTED' | 'SUSPENDED' | 'PLAN_EXPIRED';

/** A firm the signed-in person can reach. */
export interface FirmAccess {
  id: number;
  name: string;
  logoUrl: string | null;
  /** OWNER, or the person's role in this firm. */
  role: Role;
  /** An own role's name ("Delivery Boy"); null for the built-in roles. */
  roleName?: string | null;
  /**
   * With OWNER: true for the owner who made the firm , false for
   * another owner of it. Missing from an older server: the main owner.
   */
  mainOwner?: boolean | null;
  status: FirmStatus;
  /** Whether it can be opened and used right now. */
  open: boolean;
  permissions: string[];
  /** The firm's web address label (`giriraj-agency`); null while it has none. */
  subdomain: string | null;
}

/** The firm this tab is working in, with its details. */
export interface SelectedFirm {
  id: number;
  name: string;
  address: string | null;
  phone: string | null;
  gstNumber: string | null;
  logoUrl: string | null;
  /** Printed at the foot of the firm's bills ("Goods once sold will not be taken back."). */
  billTerms?: string | null;
  /** Bills round to the nearest rupee (Settings; on by default). Missing from an older server: on. */
  roundOffBills?: boolean;
  /** Bills don't check stock: 0 or less can be billed and stock may go below 0 (Settings; off by default). */
  billWithoutStock?: boolean;
  role: Role;
  /** An own role's name (role CUSTOM); null otherwise. */
  roleName?: string | null;
  /** With OWNER: whether they made the firm; false for another owner. */
  mainOwner?: boolean | null;
  permissions: string[];
  subdomain: string | null;
}

export interface User {
  id: number;
  name: string;
  email: string;
  phone: string | null;
  /** Profile photo URL (Supabase Storage), or null for initials. */
  avatarUrl: string | null;
  /** PLATFORM_ADMIN for the platform admin; FIRMS_MANAGE for anyone who owns a firm. */
  accountPermissions: string[];
  isOwner: boolean;
  /**
   * whatsapp: bills from the firm's own WhatsApp number are set up on Munim's server; off, nothing about it shows
   * (Settings, bill panel) or is fetched, and bills are shared from the trader's own WhatsApp.
   */
  features: { whatsapp?: boolean };
  /** Every firm the person can reach (removed ones left out). */
  firms: FirmAccess[];
  /** The firm this answer was made for (null = none can be opened). */
  selectedFirm: SelectedFirm | null;
  /** The requested firm couldn't be opened, so selectedFirm is the default instead. */
  selectionRejected: boolean;
  /** The firm this person last opened (any device), or null. */
  lastShopId: number | null;
}

/** Personal details. Firm details are saved per firm with `PUT /shop`. */
export interface UpdateProfileRequest {
  name: string;
  email: string;
  phone: string;
  /** Needed only when the email or phone changes. */
  currentPassword?: string;
}

/** The selected firm's own details (Owner only). */
export interface UpdateShopRequest {
  name: string;
  address: string;
  phone: string;
  gstNumber: string;
  /** Blank clears it; at most 500 characters. */
  billTerms: string;
  /** Round bills to the nearest rupee. */
  roundOffBills: boolean;
  /** Bill without checking stock (it may go below 0). */
  billWithoutStock: boolean;
}

export interface LoginRequest {
  email: string;
  password: string;
  /** Two-step sign-in's code (authenticator or recovery code): sent once the server asks for it. */
  code?: string;
}

export interface SupplierMini {
  id: number;
  name: string;
}

export interface Product {
  id: number;
  name: string;
  barcode: string | null;
  company: string | null;
  sellingPrice: number;
  wholesalePrice: number | null;
  costPrice: number | null;
  /** The MRP printed on the pack; null when not set. */
  mrp: number | null;
  /** Its big unit ("BOX") and the pieces in one (24); null when it has none (owner, 15 Nov 2026). */
  packUnit?: string | null;
  packSize?: number | null;
  /** One box's own price (16 Nov 2026); null: pieces × the selling price. */
  packPrice?: number | null;
  /** The firm's own columns' values, by column key (16 Nov 2026); null when none. */
  extra?: Record<string, string> | null;
  categoryId: number | null;
  categoryName: string | null;
  shopId: number;
  stockQuantity: number;
  lowStockThreshold: number;
  unit: string;
  isActive: boolean;
  incomplete: boolean;
  /** Suppliers this product is sourced from. May be missing on older payloads. */
  suppliers?: SupplierMini[];
  /** When it was last bought (cancelled purchases don't count): only on the Inventory list. */
  lastPurchasedAt?: string;
  /** Its stock in the one warehouse the Inventory list was asked for. */
  warehouseQuantity?: number;
}

export interface Category {
  id: number;
  name: string;
  shopId: number;
}

export interface Customer {
  id: number;
  name: string;
  phone: string | null;
  city: string | null;
  shopId: number;
  /** What they owe; below zero, the advance they hold (money of a bill moved to someone else, deleted or cancelled). */
  totalDue: number;
  notes: string | null;
  /** The firm's own columns' values, by column key (16 Nov 2026); null when none. */
  extra?: Record<string, string> | null;
  lastPaymentDate: string | null;
  lastPaymentAmount: number | null;
}

export interface Supplier {
  id: number;
  name: string;
  phone: string | null;
  gstin: string | null;
  company: string | null;
  /**
   * The companies bought from them, names only, the most bought first; then the typed `company` when
   * it isn't one of them (22 Nov 2026).
   */
  companies?: string[];
  /** The firm's own columns' values, by column key (16 Nov 2026); null when none. */
  extra?: Record<string, string> | null;
  shopId: number;
  totalDue: number;
  lastPaymentDate: string | null;
  lastPaymentAmount: number | null;
}

export interface CustomerPayment {
  id: number;
  amount: number;
  paymentMode: string;
  receivedByName: string;
  notes: string | null;
  paidAt: string;
  /** How it was entered: a lump sum (oldest dues first) or bill by bill (one bill or opening due). */
  allocation?: 'LUMP_SUM' | 'BILL_BY_BILL';
  /**
   * The bills and opening dues it paid, oldest first; BALANCE is an old balance no bill carries,
   * ADVANCE what it still keeps as the customer's advance.
   */
  paidTo?: PaidTo[];
  /** The customer's total due once it's taken: only on the answer to recording it. */
  customerDue?: number;
}

export interface PaidTo {
  kind: 'BILL' | 'OPENING_DUE' | 'BALANCE' | 'ADVANCE';
  id: number | null;
  reference: string | null;
  date: string | null;
  amount: number;
  /** Whether this payment cleared it (null for BALANCE and ADVANCE). */
  cleared: boolean | null;
}

export interface SupplierPayment {
  id: number;
  amount: number;
  paymentMode: string;
  paidByName: string;
  notes: string | null;
  paidAt: string;
}

/** A payment against a bill, or on a customer's or supplier's account. */
export interface PaymentRequest {
  amount: number;
  paymentMode: string;
  notes?: string;
  /** Retry-safe save id: resending the same id returns the payment already recorded. */
  clientRequestId?: string;
}

export interface BillItem {
  id?: number;
  productId: number | null; // null for custom / free-text line items (no catalog product)
  productName: string;
  quantity: number;
  /** The unit the line was billed in ("bag", "kg"): kept from when it was billed; null when none. */
  unit?: string | null;
  unitPrice: number;
  /** The product's MRP as it is now (none: no MRP, or a typed-in line): shown after its name, "Kit Kat 10/-". */
  mrp?: number | null;
  totalPrice: number;
  /** Packed at the shop: its stock came out of the firm's Shop (inside the app only; never printed). */
  fromShop?: boolean;
  /** Units already returned by the customer. */
  returnedQuantity?: number;
  /** Billed by the box: the pieces in one ("2 BOX" of 24); null for a line by the piece. */
  packSize?: number | null;
}

/** Goods returned against a bill. */
export interface SaleReturn {
  id: number;
  returnNumber: string;
  /** Value of the returned goods. */
  totalAmount: number;
  /** Part settled by reducing the bill's due. */
  dueAdjusted: number;
  /** Part paid back to the customer. */
  refundAmount: number;
  refundMode: string | null;
  /** False when written off (damaged/expired) instead of put back in stock. */
  restocked: boolean;
  reason: string | null;
  createdByName: string | null;
  createdAt: string;
  items: { productName: string; quantity: number; unit?: string | null; unitPrice: number; totalPrice: number }[];
}

export interface Bill {
  id: number;
  billNumber: string;
  /** The firm's own Bills columns' values, by column key (16 Nov 2026); null when none. */
  extra?: Record<string, string> | null;
  customerId: number | null;
  customerName: string | null;
  customerPhone: string | null;
  shopId: number;
  /** Shop details for the printed bill header. */
  shopName: string | null;
  shopAddress: string | null;
  shopPhone: string | null;
  shopLogoUrl?: string | null;
  /** The firm's terms, printed at the foot of the bill; null when it has none. */
  billTerms?: string | null;
  /** The customer's area or city, under their name on the bill. */
  customerArea?: string | null;
  createdBy: number;
  subtotal: number;
  discountAmount: number;
  discountType: 'FLAT' | 'PERCENT';
  taxAmount: number;
  /** What rounding to the nearest rupee added (negative: took off), already in totalAmount; 0 or missing when none. */
  roundOff?: number;
  /** The bill's extra charges (labour, freight…) in order, already in totalAmount; empty or missing: none. */
  charges?: BillCharge[];
  /** Warehouse the goods were dispatched from (null on older bills). */
  warehouseId?: number | null;
  warehouseName?: string | null;
  totalAmount: number;
  paidAmount: number;
  dueAmount: number;
  status: 'ACTIVE' | 'CANCELLED' | 'VOID';
  notes: string | null;
  items: BillItem[];
  payments: PaymentInfo[];
  createdAt: string;
  /** Null unless the bill's items/customer were edited after saving. */
  editedAt: string | null;
  /** Who made the bill. */
  createdByName?: string | null;
  /** Who edited it last (null if never edited). */
  editedByName?: string | null;
  /** Who cancelled it, and when (null unless cancelled). */
  cancelledByName?: string | null;
  cancelledAt?: string | null;
  /** One bill only (GET /bills/{id}, its panel): everything done to the bill, oldest first. */
  history?: ActivityEntry[];
  /** Value of goods returned (net sale = totalAmount − returnedAmount). */
  returnedAmount?: number;
  /** Money paid back to the customer for returns. */
  refundedAmount?: number;
  returns?: SaleReturn[];
}

export interface PaymentInfo {
  id: number;
  amount: number;
  paymentMode: string;
  receivedByName: string;
  notes: string | null;
  paidAt: string;
}

/* ─────────────────────────── Platform admin (SUPER_ADMIN) ─────────────────── */

/** PENDING = waiting for its first approval; CLOSED = removed (before it started, or by the Munim team: `removedAt`). */
export type ShopStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED' | 'CLOSED';

export interface Plan {
  id: number;
  name: string;
  code: string;
  /** A month's price: what firms are charged. */
  price: number;
  currency: string;
  billingCycle: 'MONTHLY' | 'QUARTERLY' | 'YEARLY' | 'NONE';
  active: boolean;
  subscriberCount: number;
}

/* ───────────────────────────── Multiple firms ───────────────────────────── */

export interface PaymentInfo {
  upiId: string | null;
  payeeName: string | null;
  bankDetails: string | null;
}


/** Someone who works for the owner, with the firms they may open. */
export interface Person {
  id: number;
  name: string;
  email: string;
  phone: string | null;
  avatarUrl: string | null;
  isActive: boolean;
  createdAt: string | null;
  firms: { shopId: number; shopName: string; role: Role; customRoleId?: number | null; roleName?: string | null }[];
  /**
   * To a Manager: they also work in a firm the Manager doesn't manage (not in `firms`), so
   * switching them off, a new password and their photo are the Owner's to change.
   */
  worksElsewhere?: boolean;
}

export interface FirmAssignment {
  shopId: number;
  role: Role;
  /** With CUSTOM: which of the owner's own roles. */
  customRoleId?: number | null;
}

/** One of the owner's own roles: a name and the permissions ticked, shared by all their firms. */
export interface StaffRoleInfo {
  id: number;
  name: string;
  permissions: string[];
  /** The owner whose firms use it. */
  ownerId: number;
  /** How many people have it. */
  people: number;
  /** The caller may change and delete it (an owner of those firms). */
  editable: boolean;
}

/** What Staff needs to give and keep roles (GET /people/roles). */
export interface StaffRoles {
  roles: StaffRoleInfo[];
  /** What each built-in role may do, to start a new role from. */
  builtIn: { role: Role; permissions: string[] }[];
  /** The firms the caller gives roles in: whose they are, and whether the caller may make someone their owner. */
  firms: { shopId: number; ownerId: number; canGiveOwner: boolean }[];
  /** The owners whose roles the caller may make and change. */
  editableOwners: number[];
}

/* ─────────────────────────── Access requests (Contact us) ─────────────────── */

export interface LinkCheck {
  valid: boolean;
  name: string | null;
  email: string | null;
  purpose: 'INVITE' | 'RESET' | null;
}

/** One extra charge on a bill (labour, hamali, freight…); a null or empty note prints as "Extra charge". */
export interface BillCharge {
  note: string | null;
  amount: number;
}
