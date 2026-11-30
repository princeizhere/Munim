import api from './api';
import type { PaymentRequest, Supplier, SupplierPayment } from '../types';
import type { PageResponse } from './billApi';
import { companiesParam } from './productApi';

export interface SupplierBulkImportResponse {
  imported: number;
  skipped: number;
  skippedNames: string[];
  /** Rows not imported because something in them couldn't be read (e.g. a row too long to read). */
  errors?: string[];
  /** What was changed on the way in, a few words each ("advance of Rs 500 left out (Ram Traders)"): the first 50. */
  notes?: string[];
  /** All the notes, listed or not. */
  noteCount?: number;
}

/** A payment to a supplier (Record Payment on the Suppliers page). */
export interface SupplierPaymentRequest extends PaymentRequest {
  /** The day it was paid, `yyyy-MM-dd`: today or earlier (the server checks). Today when left out. */
  paidOn?: string;
}

/** The Suppliers page's figures over every supplier of the firm. */
export interface SupplierSummary {
  suppliers: number;
  withDues: number;
  totalDue: number;
}

export const supplierApi = {
  /**
   * One page of the firm's suppliers, A to Z (at most 100); `q` finds a name, company, GSTIN or phone;
   * `companies` keeps it to suppliers of any of them (what was bought from them, or typed).
   */
  list: (page = 0, size = 20, q?: string, signal?: AbortSignal, companies?: string[]) =>
    api.get<PageResponse<Supplier>>('/suppliers', {
      params: { page, size, q: q?.trim() || undefined, companies: companiesParam(companies) },
      // Repeated (companies=A&companies=B), not companies[]=A.
      paramsSerializer: { indexes: null },
      signal,
    }),

  /** Every company the firm's suppliers have: the Suppliers page's Company filter. */
  companies: (signal?: AbortSignal) =>
    api.get<string[]>('/suppliers/companies', { signal }),

  summary: (signal?: AbortSignal) =>
    api.get<SupplierSummary>('/suppliers/summary', { signal }),

  getById: (id: number) =>
    api.get<Supplier>(`/suppliers/${id}`),

  create: (data: { name: string; phone?: string; gstin?: string; company?: string; extra?: Record<string, string> }) =>
    api.post<Supplier>('/suppliers', data),

  update: (id: number, data: { name: string; phone?: string; gstin?: string; company?: string; extra?: Record<string, string> }) =>
    api.put<Supplier>(`/suppliers/${id}`, data),

  /** Owner only: a supplier never bought from, paid or planned for, with no balance (else 409 with why). */
  remove: (id: number) => api.delete<void>(`/suppliers/${id}`),

  /** Answers the supplier with their new due and last payment. */
  recordPayment: (id: number, data: SupplierPaymentRequest) =>
    api.post<Supplier>(`/suppliers/${id}/payments`, data),

  getPaymentHistory: (id: number, signal?: AbortSignal) =>
    api.get<SupplierPayment[]>(`/suppliers/${id}/payments`, { signal }),

};
