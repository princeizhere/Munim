import api from './api';
import type { Product } from '../types';

/** A product one warehouse holds (or is short of): `id` is the product's. */
export interface GodownStockRow {
  id: number;
  name: string;
  unit: string | null;
  quantity: number;
}

export interface GodownStockSummary {
  lowStockCount: number;
  valuation: number;
}

export interface WarehouseStockRow {
  productId: number;
  warehouseId: number;
  quantity: number;
}

/** One product's stock as it is now: its total and each warehouse's share. */
export interface ProductStock {
  productId: number;
  stockQuantity: number;
  warehouses: WarehouseStockRow[];
}

export interface StockTransferRequest {
  fromWarehouseId: number;
  toWarehouseId: number;
  items: { productId: number; quantity: number }[];
  note?: string;
  /** Retry-safe save id: resending the same id moves the stock once. */
  clientRequestId?: string;
}

export interface StockAdjustRequest {
  productId: number;
  /** Positive adds, negative takes away. */
  quantityChange: number;
  reason?: string;
  /** Warehouse being adjusted; omitted = the shop's default. */
  warehouseId?: number;
  /**
   * The count the change was worked out from (what the user saw). If the stock has
   * moved since (a sale, a purchase), the server refuses with 409 instead of applying it.
   */
  expectedQuantity?: number;
}

export interface PageResponse<T> {
  content: T[];
  totalPages: number;
  totalElements: number;
  number: number;
  size: number;
}

/** GET /inventory/summary: the stock page's cards over every product. */
export interface StockSummary {
  totalProducts: number;
  /** At or under their low-stock level, out of stock included. */
  lowStockCount: number;
  /** Stock at cost price. */
  valuation: number;
}

/** The stock list's orders; ties go by name. */
export type StockSort = 'name' | 'stock' | 'value';

export interface StockListParams {
  /** Finds a name, barcode or category. */
  q?: string;
  /** Any of these categories (none: every category). */
  categoryIds?: number[];
  /** Stock is what these warehouses hold between them (each row's `warehouseQuantity`), not the product's total. */
  warehouseIds?: number[];
  /** Only those at or under their low-stock level. */
  lowStock?: boolean;
  sort?: StockSort;
  /** The other way round: Z to A, most stock or value first. */
  desc?: boolean;
  page?: number;
  size?: number;
}

export const inventoryApi = {
  /**
   * A page of the stock list, found, filtered and ordered on the server (it gives at most 100 a page);
   * each row has `lastPurchasedAt`, and `warehouseQuantity` when one warehouse is asked for.
   */
  getStock: (params: StockListParams, signal?: AbortSignal) =>
    api.get<PageResponse<Product>>('/inventory', {
      params: {
        ...params, q: params.q?.trim() || undefined, lowStock: params.lowStock || undefined, desc: params.desc || undefined,
        categoryIds: params.categoryIds?.join(',') || undefined, warehouseIds: params.warehouseIds?.join(',') || undefined,
      },
      signal,
    }),

  /** The stock page's cards over every product: how many, how many low on stock, the value at cost. */
  summary: (signal?: AbortSignal) =>
    api.get<StockSummary>('/inventory/summary', { signal }),

  /** One product's stock as it is now (Quick Adjust starts from it). */
  getProductStock: (productId: number) =>
    api.get<ProductStock>(`/inventory/stock/${productId}`),

  /** Adjust one warehouse's count (the default warehouse when none is given); answers with the product's stock after it. */
  adjustStock: (data: StockAdjustRequest) =>
    api.post<ProductStock>('/inventory/adjust', data),

  /** Quantity of these products (a page of the stock list, at most 100) in every warehouse. */
  getWarehouseStock: (productIds: number[], signal?: AbortSignal) =>
    api.get<WarehouseStockRow[]>('/inventory/warehouse-stock', { params: { productIds: productIds.join(',') }, signal }),

  /** One warehouse's stock list, a page at a time by product name (`inStock`: only what it holds). */
  getStockIn: (warehouseId: number, params: { q?: string; inStock?: boolean; page?: number; size?: number }, signal?: AbortSignal) =>
    api.get<PageResponse<GodownStockRow>>(`/inventory/warehouse-stock/${warehouseId}`, { params, signal }),

  /** One warehouse's stock page cards: products at or under their low-stock level there, and the value at cost. */
  getStockInSummary: (warehouseId: number, signal?: AbortSignal) =>
    api.get<GodownStockSummary>(`/inventory/warehouse-stock/${warehouseId}/summary`, { signal }),

  /** Several warehouses' cards together, over what they hold between them (the godown filter, several ticked). */
  getStockInSummaryOf: (warehouseIds: number[], signal?: AbortSignal) =>
    api.get<GodownStockSummary>('/inventory/warehouse-stock/summary', { params: { warehouseIds: warehouseIds.join(',') }, signal }),

  /** Move stock from one warehouse to another. */
  transfer: (data: StockTransferRequest) =>
    api.post('/inventory/transfer', data),

  getHistory: (productId: number) =>
    api.get(`/inventory/history/${productId}`),
};

export interface PurchaseItem {
  id: number;
  productId: number;
  productName: string;
  quantity: number;
  /** The unit the goods were bought in ("bag", "kg"); null when none. */
  unit?: string | null;
  costPrice: number;
  totalPrice: number;
}

export type PurchaseStatus = 'RECEIVED' | 'CANCELLED';

export interface Purchase {
  id: number;
  purchaseNumber: string | null;
  supplierReference: string | null;
  status: PurchaseStatus;
  supplierId: number;
  supplierName: string;
  /** Warehouse the goods were received into (null on older purchases). */
  warehouseName: string | null;
  totalAmount: number;
  /** The bill's carting, tax and round-off, in totalAmount (null when none). */
  otherCharges?: number | null;
  paidAmount: number;
  dueAmount: number;
  notes: string | null;
  items: PurchaseItem[];
  /** ISO timestamp string from the backend. */
  purchasedAt: string;
  /** Who recorded it. */
  createdByName?: string | null;
  /** Who cancelled it, and when (null unless cancelled). */
  cancelledByName?: string | null;
  cancelledAt?: string | null;
}

/** A product made with a purchase, from a bill line the firm has no product for (Owner and Manager only). */
export interface NewPurchaseProduct {
  name: string;
  /** Blank is PC. */
  unit?: string;
  /** Optional: without it the product needs its selling price before it's sold. */
  sellingPrice?: number;
  /** Optional: a category name, the firm's in any capitals or added (at most 100 characters). */
  category?: string;
  /** Optional, at most 100 characters. */
  company?: string;
}

export interface CreatePurchaseRequest {
  supplierId: number;
  /** Each line: a product the firm has (productId), or a new one made with the purchase (newProduct). */
  /** `mrp`, when given, is set on the product (a new one, or an existing one whose MRP differs). */
  /**
   * `warehouseId`, when given, is the godown that line goes into (else the purchase's). `category`
   * and `company` on a product the firm has are set on it when they differ (blank leaves them).
   * `amount`, when given, is the line's amount as printed on the bill its cost was worked out from
   * (the server keeps it as the line's total when qty × cost is within the cost's rounding of it).
   * `pack`, when given (2+), is the pieces per billed unit (1 CS = 24): the server holds the line's
   * cost and sale price to MRP × pack (owner, 14 Nov 2026: never above the MRP, per piece).
   * `costPrice` is optional (owner, 19 Nov 2026): a line without one comes in at Rs 0.
   */
  items: ({ productId: number; quantity: number; costPrice?: number; mrp?: number; sellingPrice?: number;
    category?: string; company?: string; warehouseId?: number; amount?: number; pack?: number; caseUnit?: string; caseSize?: number }
    | { newProduct: NewPurchaseProduct; quantity: number; costPrice?: number; mrp?: number; warehouseId?: number; amount?: number;
      pack?: number; caseUnit?: string; caseSize?: number })[];
  paidAmount?: number;
  /**
   * The bill's charges beyond its lines (carting, tax, round-off; negative for a discount on the
   * whole bill): the purchase's total and the supplier's due become the bill's grand total.
   */
  otherCharges?: number;
  /** How the paid amount was paid. */
  paymentMode?: 'CASH' | 'UPI' | 'BANK';
  notes?: string;
  supplierReference?: string;
  /** Warehouse to receive into; omitted = the shop's default. */
  warehouseId?: number;
  /** Retry-safe save id: resending the same id returns the purchase already saved. */
  clientRequestId?: string;
}

export const purchaseApi = {
  create: (data: CreatePurchaseRequest) =>
    api.post<Purchase>('/purchases', data),

  /**
   * Newest first, a page at a time (the server gives at most 100); `q` finds a purchase number,
   * supplier invoice, supplier or product, `supplierId` one supplier's, `status` those of that status,
   * `productId` those with that product.
   */
  getAll: (page = 0, size = 20, filters: { q?: string; supplierId?: number; productId?: number; status?: PurchaseStatus } = {}, signal?: AbortSignal) =>
    api.get<PageResponse<Purchase>>('/purchases', {
      params: { page, size, q: filters.q?.trim() || undefined, supplierId: filters.supplierId, productId: filters.productId, status: filters.status },
      signal,
    }),
};
