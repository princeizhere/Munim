import api, { SLOW_CALL_TIMEOUT_MS } from './api';
import { API_BASE_URL } from '../lib/apiOrigin';
import { shrinkPhoto } from '../lib/image';
import type { Bill, BillCharge, PaymentRequest } from '../types';
import type { ActivityEntry } from './activityApi';

/** Why a bill is deleted: required, this many characters at least and at most (as the server checks). */
export const DELETE_REASON_MIN = 3;
export const DELETE_REASON_MAX = 300;

/** A payment on a bill (Record Payment in its panel). */
export interface BillPaymentRequest extends PaymentRequest {
  /** The day it was paid, `yyyy-MM-dd`: today or earlier, not before the bill (the server checks). Today when left out. */
  paidOn?: string;
}

export interface BillItemRequest {
  productId?: number | null; // omit/null for a custom line item; then customName + unitPrice are required
  customName?: string;       // display name for a custom / free-text line (product not in the catalog)
  quantity: number;
  unitPrice?: number;
  unit?: string;             // a custom line's unit (optional); a catalogue line is billed in its product's unit
  /** Packed at the shop: out of the firm's Shop and loaded at once. Ignored on a custom line. */
  fromShop?: boolean;
  /** Billed by the box: quantity in boxes at the box price; stock goes down in pieces. */
  inPacks?: boolean;
}

export interface CreateBillRequest {
  customerId?: number;
  items: BillItemRequest[];
  discountAmount?: number;
  discountType?: string;
  paidAmount?: number;
  paymentMode?: string;
  /** Billing's "Partial": this much of paidAmount came by UPI, the rest by cash. */
  upiAmount?: number;
  notes?: string;
  /** Pending Take Order being billed — marked BILLED with this bill. */
  orderId?: number;
  /**
   * Older apps only ("Dispatch from"): every line from this godown. Since 30 Oct 2026 the app sends
   * none, and the server picks each line's godown (the default when it has enough).
   */
  warehouseId?: number;
  /** Extra charges (labour, freight…), up to 5, added before the round-off; none: no charge. */
  charges?: BillCharge[];
  /** Retry-safe save id: resending the same id returns the bill already saved. */
  clientRequestId?: string;
}

/** Goods returned from a bill. */
export interface CreateSaleReturnRequest {
  items: { billItemId: number; quantity: number }[];
  /** CASH / UPI — needed only when part of the value is refunded. */
  refundMode?: string;
  /** Put the goods back in stock (default true); false = damaged, written off. */
  restock?: boolean;
  reason?: string;
  /** Retry-safe save id: resending the same id records the return once. */
  clientRequestId?: string;
}

/** Edit a saved bill: replaces customer + items; recorded payments are kept. */
export interface UpdateBillRequest {
  customerId?: number;
  items: BillItemRequest[];
  /** Extra amount collected now towards the new balance (optional). */
  paidAmount?: number;
  paymentMode?: string;
  /** Billing's "Partial": this much of paidAmount came by UPI, the rest by cash. */
  upiAmount?: number;
  /** Extra charges, replacing the bill's (empty takes them off), added before the round-off. */
  charges?: BillCharge[];
  /** Retry-safe save id: resending the same id takes the amount collected once. */
  clientRequestId?: string;
}

export interface PageResponse<T> {
  content: T[];
  totalPages: number;
  totalElements: number;
  number: number;
  size: number;
}

/**
 * One row of the Bill Ledger (GET /bills?view=rows): read in one query, with no lines, payments or
 * returns. A bill opens whole in its panel (GET /bills/{id}).
 */
export type BillRow = Pick<Bill, 'id' | 'billNumber' | 'customerId' | 'customerName' | 'createdAt' | 'createdByName'
  | 'totalAmount' | 'paidAmount' | 'dueAmount' | 'returnedAmount' | 'status' | 'extra'>;

/** GET /bills/summary: worked out on the server over all bills, so the Bill Ledger loads one page at a time. */
export interface BillSummary {
  /** What active bills still have due. */
  totalReceivables: number;
  /** Active bills with something due. */
  outstandingBills: number;
  /** Bills made this month that are cancelled. */
  cancelledThisMonth: number;
  /** Average days from a fully paid bill to its last payment. */
  avgSettlementDays: number;
}

export interface ParsedBillItem {
  parsedName: string;
  quantity: number;
  /** The price read from the photo; null when there was none to read. */
  unitPrice: number | null;
  /**
   * Only when `unitPrice` is null: the matched product's cost price, as a suggestion
   * for the user to confirm (null when there's nothing to suggest).
   */
  suggestedUnitPrice?: number | null;
  /** The matched product's selling price (for a sale bill made from the photo). */
  sellingPrice?: number | null;
  productId: number | null;
  matchedName: string | null;
}

/** Long side of a bill photo sent for reading: printed text stays sharp, the upload small. */
const BILL_PHOTO_SIZE = 2400;

export const billApi = {
  create: (data: CreateBillRequest) =>
    api.post<Bill>('/bills', data),

  /**
   * Reads a photo of a bill. The photo is shrunk first (lib/image: long side 2400 px, as Import
   * Dues sends), so a phone uploads a few hundred KB instead of a 4 MB camera photo.
   */
  parseImage: async (file: File) => {
    const formData = new FormData();
    formData.append('file', (await shrinkPhoto(file, BILL_PHOTO_SIZE)) ?? file);
    return api.post<ParsedBillItem[]>('/bills/parse-image', formData, {
      headers: { 'Content-Type': 'multipart/form-data' },
      timeout: SLOW_CALL_TIMEOUT_MS,
    });
  },

  /** Newest first, a page at a time (the server gives at most 100); `q` finds a bill number or customer name. */
  getAll: (page = 0, size = 20, filters: { q?: string; customerId?: number | null } = {}) =>
    api.get<PageResponse<Bill>>('/bills', {
      params: { page, size, q: filters.q?.trim() || undefined, customerId: filters.customerId ?? undefined },
    }),

  /** Sets the bill's values in the firm's own Bills columns (16 Nov 2026); empty clears one. */
  setColumns: (id: number, values: Record<string, string>) => api.patch<Bill>(`/bills/${id}/columns`, values),

  /** The same pages as the Bill Ledger's rows (BillRow); `signal` cancels it. */
  rows: (page = 0, size = 20, filters: { q?: string; customerIds?: number[] } = {}, signal?: AbortSignal) =>
    api.get<PageResponse<BillRow>>('/bills', {
      params: { page, size, q: filters.q?.trim() || undefined, customerIds: filters.customerIds?.join(',') || undefined, view: 'rows' },
      signal,
    }),

  /** The Bill Ledger's figures over every bill of the firm. */
  summary: (signal?: AbortSignal) =>
    api.get<BillSummary>('/bills/summary', { signal }),

  /** The whole bill; `history: false` leaves out its history (the bill's panel doesn't show it). */
  getById: (id: number, opts: { history?: boolean; signal?: AbortSignal } = {}) =>
    api.get<Bill>(`/bills/${id}`, { params: opts.history === false ? { history: false } : undefined, signal: opts.signal }),

  update: (id: number, data: UpdateBillRequest) =>
    api.put<Bill>(`/bills/${id}`, data),

  /** Record a sale return; returns the updated bill. */
  createReturn: (id: number, data: CreateSaleReturnRequest) =>
    api.post<Bill>(`/bills/${id}/returns`, data),

  /**
   * Permanently delete a bill (stock is restored). `reason` is required and kept with the deleted
   * bill: DELETE_REASON_MIN to DELETE_REASON_MAX characters once trimmed (the server refuses others).
   */
  delete: (id: number, reason: string) =>
    api.delete(`/bills/${id}`, { data: { reason: reason.trim() } }),

  /** Deleted bills, newest first, a page at a time (Owner and Manager); `q` finds a bill number or customer. */
  deleted: (page = 0, size = 20, q = '') =>
    api.get<DeletedBillList>('/bills/deleted', { params: { page, size, q: q.trim() || undefined } }),

  /** One deleted bill, read-only, by its `id` in that list. */
  deletedBill: (id: number) =>
    api.get<DeletedBill>(`/bills/deleted/${id}`),

  /** Cancel the bill; answers with the whole bill as it now stands (without its history). */
  cancel: (id: number) =>
    api.patch<Bill>(`/bills/${id}/cancel`),

  /** Record a payment; answers with the whole bill as it now stands (without its history). */
  addPayment: (id: number, data: BillPaymentRequest) =>
    api.post<Bill>(`/bills/${id}/payments`, data),

  /**
   * Share on WhatsApp (also noted in the activity log). `link` (default true) makes a link to
   * the bill for the customer; false only notes a PDF shared from the phone.
   */
  share: (id: number, body: { phone?: string; link?: boolean } = {}) =>
    api.post<BillShare>(`/bills/${id}/whatsapp/send`, body),

  /** The bill as a PDF file. */
  pdf: (id: number) =>
    api.get<Blob>(`/bills/${id}/pdf`, { responseType: 'blob' }),
};

/** One deleted bill in the Deleted Bills list. `id` is its activity entry's; `billId` the id the bill had. */
export interface DeletedBillRow {
  id: number;
  billId: number | null;
  billNumber: string | null;
  customerName: string | null;
  totalAmount: number | null;
  createdByName: string | null;
  createdAt: string | null;
  deletedByName: string | null;
  deletedByRole: string | null;
  deletedAt: string;
}

export interface DeletedBillList {
  content: DeletedBillRow[];
  totalElements: number;
  page: number;
  size: number;
}

/**
 * A deleted bill as it was when deleted. One deleted before 29 Oct 2026 kept less: no units, line
 * totals as billed, subtotal or returns (null or empty).
 */
export interface DeletedBillCopy {
  billNumber: string | null;
  /** ACTIVE or CANCELLED when it was deleted. */
  status: string | null;
  customerName: string | null;
  customerPhone: string | null;
  warehouseName: string | null;
  createdByName: string | null;
  createdAt: string | null;
  editedByName: string | null;
  editedAt: string | null;
  cancelledByName: string | null;
  cancelledAt: string | null;
  subtotal: number | null;
  discountAmount: number | null;
  discountType: string | null;
  taxAmount: number | null;
  /** Rounding to the nearest rupee; null on copies from before 5 Nov 2026. */
  roundOff?: number | null;
  /** The extra charges; null on copies from before 9 Nov 2026. */
  charges?: BillCharge[] | null;
  totalAmount: number | null;
  paidAmount: number | null;
  dueAmount: number | null;
  returnedAmount: number | null;
  refundedAmount: number | null;
  notes: string | null;
  items: {
    productName: string;
    quantity: number | null;
    unit: string | null;
    unitPrice: number | null;
    totalPrice: number | null;
    returnedQuantity: number | null;
  }[];
  payments: { amount: number | null; paymentMode: string | null; paidAt: string | null; receivedByName: string | null; notes: string | null }[];
  returns: {
    returnNumber: string | null;
    createdAt: string | null;
    createdByName: string | null;
    totalAmount: number | null;
    dueAdjusted: number | null;
    refundAmount: number | null;
    refundMode: string | null;
    restocked: boolean | null;
    reason: string | null;
    items: { productName: string; quantity: number; unitPrice: number; totalPrice: number }[];
  }[];
}

/** One deleted bill, opened: who deleted it, when and why, the bill as it was, and its history. */
export interface DeletedBill {
  id: number;
  billId: number | null;
  deletedByName: string | null;
  deletedByRole: string | null;
  deletedAt: string;
  reason: string | null;
  /** False for a bill deleted before 29 Oct 2026, whose record kept less. */
  fullCopy: boolean;
  bill: DeletedBillCopy;
  history: ActivityEntry[];
}

/** What the server gives for a WhatsApp share. */
export interface BillShare {
  /** The bill link's token (`/b/<token>` on this address); null when only the PDF is shared. */
  token: string | null;
  /** The short message: bill number, firm, total and due. */
  text: string;
  /** The customer's number as wa.me wants it ("919876543210"), or null. */
  phone: string | null;
  /** A wa.me link with the message and the bill link. */
  url: string;
}

/** A shared bill, as its customer sees it through the link (no sign-in). */
export interface PublicBill {
  firmName: string;
  firmAddress: string | null;
  firmPhone: string | null;
  firmLogoUrl: string | null;
  billNumber: string;
  createdAt: string | null;
  status: 'ACTIVE' | 'CANCELLED' | string;
  customerName: string | null;
  items: { name: string; quantity: number; unit?: string | null; unitPrice: number; totalPrice: number; returnedQuantity: number }[];
  subtotal: number;
  discount: number;
  /** What rounding to the nearest rupee added (negative: took off); 0 when none. */
  roundOff?: number;
  /** The extra charges (labour, freight…), already in total; each note is its name. */
  charges?: BillCharge[];
  total: number;
  returned: number;
  paid: number;
  due: number;
  pdfFileName: string;
}

/** The customer's view of a shared bill (no sign-in). */
export const publicBillApi = {
  get: (token: string) => api.get<PublicBill>(`/public/bills/${encodeURIComponent(token)}`),
  /** Where the bill's PDF downloads from. */
  pdfUrl: (token: string) => `${API_BASE_URL}/public/bills/${encodeURIComponent(token)}/pdf`,
};
