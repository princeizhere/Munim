import api from './api';
import type { Product, Category, SupplierMini } from '../types';
import type { RecordHistory } from './activityApi';
import { UNIVERSAL_IMPORT_FILES } from './importApi';

export interface ProductRequest {
  name: string;
  barcode?: string;
  company?: string;
  sellingPrice: number;
  wholesalePrice?: number;
  costPrice?: number;
  /** The MRP printed on the pack (shown on bills); the bill itself is at the selling price. */
  mrp?: number;
  /** Its big unit ("BOX") and the pieces in one (24): both or neither. */
  packUnit?: string | null;
  packSize?: number | null;
  /** One box's own price; null: pieces × the selling price. */
  packPrice?: number | null;
  categoryId?: number;
  stockQuantity?: number;
  lowStockThreshold?: number;
  unit?: string;
  /** Optional list of supplier ids this product is sourced from. */
  supplierIds?: number[];
  /** The firm's own columns' values, by column key (16 Nov 2026). */
  extra?: Record<string, string>;
}

/**
 * Edit a product. Send only the fields the form shows: a field left out keeps
 * its saved value, and null clears company, barcode, wholesale price, cost
 * price, MRP or category. Stock isn't edited here (the server refuses a changed
 * stockQuantity); it moves through Quick Adjust, purchases and bills.
 */
export interface ProductUpdateRequest {
  name: string;
  sellingPrice: number;
  /** Always sent by the edit forms (left out would keep the saved one). */
  costPrice: number;
  barcode?: string | null;
  company?: string | null;
  wholesalePrice?: number | null;
  mrp?: number | null;
  /** Its big unit and the pieces in one; null clears them. */
  packUnit?: string | null;
  packSize?: number | null;
  /** One box's own price; null: pieces × the selling price. */
  packPrice?: number | null;
  categoryId?: number | null;
  lowStockThreshold?: number;
  unit?: string;
  /** Replaces the product's suppliers; left out = unchanged. */
  supplierIds?: number[];
  /** The firm's own columns' values, by column key: left out = unchanged, empty = cleared. */
  extra?: Record<string, string>;
}

export interface PageResponse<T> {
  content: T[];
  totalPages: number;
  totalElements: number;
  number: number;
  size: number;
}

export interface ProductStats {
  totalInventoryValue: number;
  lowStockCount: number;
  totalProducts: number;
}

export interface BulkImportResponse {
  imported: number;
  /** Products already in Munim whose stock and cost the import updated (Bulk Import's review; 0 from the old button). */
  updated?: number;
  updatedNames?: string[];
  skipped: number;
  skippedNames: string[];
  /** Rows not imported because something in them couldn't be read (e.g. a quantity that isn't a number). */
  errors?: string[];
  /** What was changed on the way in, a few words each ("6 loose Nos left out (Parle-G)"): the first 50. */
  notes?: string[];
  /** All the notes, listed or not. */
  noteCount?: number;
}

/**
 * The files the Customers, Suppliers, Products and Purchases import buttons take: a PDF or a
 * CSV as before, Tally or Busy exports (Tally's Master.xml or a .zip of it, Busy or Tally reports
 * as Excel or CSV), and photos of a list or bill (3 Nov 2026). The server tells them apart.
 */
export const IMPORT_FILES = UNIVERSAL_IMPORT_FILES;

/**
 * An import's toast: how many came in, and how many didn't (14 Nov 2026, owner: "just the number
 * imported", never the names or the reader's notes; those stay in the review).
 */
export function importToast(imported: number, noun: string, { updated = 0, notImported = 0 }: { updated?: number; notImported?: number } = {}): string {
  return `Imported ${imported} ${noun}${imported === 1 ? '' : 's'}`
    + (updated > 0 ? ` · ${updated} updated` : '')
    + (notImported > 0 ? ` · ${notImported} not imported` : '');
}

/**
 * The `companies` list param, sent repeated. One company is sent twice: the server splits a single
 * value at commas ("Cadbury,ITC"), and a repeated one it takes as it is, so "Hindustan Unilever, Ltd"
 * stays one company.
 */
export function companiesParam(companies?: string[]): string[] | undefined {
  const picked = (companies ?? []).filter((c) => c.trim());
  if (!picked.length) return undefined;
  return picked.length === 1 ? [picked[0], picked[0]] : picked;
}

export const productApi = {
  /**
   * A page of products by name (the server gives at most 100): of any of these categories (`categoryIds`),
   * found by name, barcode or category (`q`), of any of these companies (`companies`), or these ones
   * (`ids`, at most 100: a lookup by id).
   */
  getAll: (
    page = 0,
    size = 50,
    filters: { categoryIds?: number[]; q?: string; ids?: number[]; companies?: string[] } = {},
    signal?: AbortSignal,
  ) =>
    api.get<PageResponse<Product>>('/products', {
      params: {
        page, size, categoryIds: filters.categoryIds?.join(',') || undefined, q: filters.q?.trim() || undefined,
        ids: filters.ids?.join(',') || undefined, companies: companiesParam(filters.companies),
      },
      // Repeated (companies=A&companies=B), not companies[]=A.
      paramsSerializer: { indexes: null },
      signal,
    }),

  /** The firm's company names (its products'), each once, by name: the company filter's choices. */
  companies: () =>
    api.get<string[]>('/products/companies'),

  /** Every unit the firm's products use (their own and their big unit), each once, the most used first. */
  units: () =>
    api.get<string[]>('/products/units'),

  /** Products whose name has `q`, by name: the first `limit` (50 unless given, at most 100). */
  search: (q: string, signal?: AbortSignal, limit?: number) =>
    api.get<Product[]>('/products/search', { params: { q, limit }, signal }),

  getById: (id: number) =>
    api.get<Product>(`/products/${id}`),

  /** Who added the product, who changed it last, and every change to it. */
  getHistory: (id: number) =>
    api.get<RecordHistory>(`/products/${id}/history`),

  create: (data: ProductRequest) =>
    api.post<Product>('/products', data),

  update: (id: number, data: ProductUpdateRequest) =>
    api.put<Product>(`/products/${id}`, data),

  /**
   * "Also sold as piece" (19 Nov 2026): a product sold by the box becomes pieces with the box as its big
   * unit; its stock, cost and low-stock level become pieces' on the server, in one go.
   */
  openBox: (id: number, data: { pieceUnit?: string; piecesPerBox: number; piecePrice?: number }) =>
    api.post<Product>(`/products/${id}/open-box`, data),

  delete: (id: number) =>
    api.delete(`/products/${id}`),

  /** Header-card counters as SQL aggregates — replaces downloading the whole
      catalogue twice just to derive an inventory sum and a low-stock count. */
  getStats: () =>
    api.get<ProductStats>('/products/stats'),

  getPriceHistory: (id: number) =>
    api.get(`/products/${id}/price-history`),


  // --- Product ↔ Supplier (many-to-many) ---
  getSuppliers: (id: number) =>
    api.get<SupplierMini[]>(`/products/${id}/suppliers`),

  /** Replace the full supplier list for a product (idempotent set assignment). */
  setSuppliers: (id: number, supplierIds: number[]) =>
    api.post<Product>(`/products/${id}/suppliers`, { supplierIds }),

  removeSupplier: (id: number, supplierId: number) =>
    api.delete(`/products/${id}/suppliers/${supplierId}`),
};

export const categoryApi = {
  getAll: () =>
    api.get<Category[]>('/categories'),

  create: (name: string) =>
    api.post<Category>('/categories', { name }),

  update: (id: number, name: string) =>
    api.put<Category>(`/categories/${id}`, { name }),

  delete: (id: number) =>
    api.delete(`/categories/${id}`),
};
