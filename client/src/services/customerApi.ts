import api from './api';
import type { Customer, CustomerPayment, PaymentRequest } from '../types';
import type { RecordHistory } from './activityApi';
import type { ImportJob } from '../lib/importJob';
import type { PageResponse } from './billApi';

export interface CustomerBulkImportResponse {
  imported: number;
  skipped: number;
  skippedNames: string[];
  /** Rows not imported because something in them couldn't be read (e.g. a row too long to read). */
  errors?: string[];
  /** What was changed on the way in, a few words each ("phone left out (Ram Traders)"): the first 50. */
  notes?: string[];
  /** All the notes, listed or not. */
  noteCount?: number;
}

/** A customer as the form saves it. */
export interface CustomerSave {
  name: string;
  phone?: string;
  city?: string;
  /** The firm's own columns' values, by column key (16 Nov 2026): left out = unchanged, empty = cleared. */
  extra?: Record<string, string>;
}

/** The Customers page's figures over the customers a search finds (every customer with none). */
export interface CustomerSummary {
  customers: number;
  withDues: number;
  totalDue: number;
}

/** What a customer list asks for: `q` finds a name, city or phone (Hindi too), `cities` keeps any of those cities. */
export interface CustomerFilters {
  q?: string;
  cities?: string[];
}

export const customerApi = {
  /** One page of the firm's customers, A to Z (the server gives at most 100 a page). */
  list: (page = 0, size = 20, filters: CustomerFilters = {}, signal?: AbortSignal) =>
    api.get<PageResponse<Customer>>('/customers', {
      params: { page, size, q: filters.q?.trim() || undefined, cities: filters.cities?.length ? filters.cities : undefined },
      // Repeated (cities=A&cities=B), not cities[]=A.
      paramsSerializer: { indexes: null },
      signal,
    }),

  /** The page's figures over the customers `q` finds (the City filter doesn't narrow them). */
  summary: (q?: string, signal?: AbortSignal) =>
    api.get<CustomerSummary>('/customers/summary', { params: { q: q?.trim() || undefined }, signal }),

  /** The City filter's cities: those of the customers `q` finds. */
  cities: (q?: string, signal?: AbortSignal) =>
    api.get<string[]>('/customers/cities', { params: { q: q?.trim() || undefined }, signal }),

  /** A picker before anything is typed: the most recently billed customers, then A to Z. */
  recent: (size = 30, signal?: AbortSignal) =>
    api.get<Customer[]>('/customers/recent', { params: { size }, signal }),

  getById: (id: number) =>
    api.get<Customer>(`/customers/${id}`),

  /** Who added the customer, who changed their details last, and every change to them. */
  getHistory: (id: number) =>
    api.get<RecordHistory>(`/customers/${id}/history`),

  create: (data: CustomerSave) =>
    api.post<Customer>('/customers', data),

  update: (id: number, data: CustomerSave) =>
    api.put<Customer>(`/customers/${id}`, data),

  /** Bill History: the customer's bills counted and added up, and the same per month, newest first (needs BILLS_VIEW too). */
  getBillHistory: (id: number) =>
    api.get<CustomerBillHistory>(`/customers/${id}/bills`),

  /** Bill History: the customer's bills made in `month` (2026-10), newest first. */
  getBillsIn: (id: number, month: string) =>
    api.get<CustomerBill[]>(`/customers/${id}/bills/${month}`),

  /** Lump sum (oldest dues first, the default) or bill by bill (one bill or opening due). */
  recordPayment: (id: number, data: CustomerPaymentRequest) =>
    api.post<CustomerPayment>(`/customers/${id}/payments`, data),

  getPaymentHistory: (id: number, signal?: AbortSignal) =>
    api.get<CustomerPayment[]>(`/customers/${id}/payments`, { signal }),


  /** Import Dues: reads one photo of the dues register and matches its lines. Saves nothing. */
  readDuesPhoto: (photo: File) => {
    const formData = new FormData();
    formData.append('photos', photo);
    return api.post<DuesPhotoRead>('/customers/opening-dues/read', formData, {
      headers: { 'Content-Type': 'multipart/form-data' },
      timeout: 120000,
    });
  },

  /** Import Dues: saves the checked lines as opening dues (lines already there add nothing). */
  /** Import Dues' save: what was saved (201), or, after `wait` seconds, the save still going (202, lib/importJob). */
  saveOpeningDues: (lines: OpeningDueLine[], wait: number) =>
    api.post<OpeningDuesSaved | ImportJob>('/customers/opening-dues', { lines }, { params: { wait } }),

  /**
   * Add Due: one due the customer owed from before Munim, typed in. Saved as an opening due (Munim
   * numbers it) and their due goes up by it. A bill number already added for them is refused (400).
   */
  addOpeningDue: (id: number, data: { writtenRef: string | null; billDate: string | null; amount: number }) =>
    api.post<OpeningDue>(`/customers/${id}/opening-dues`, data),

  /** The customer's opening dues (paper bills from Import Dues), oldest first, cleared ones too. */
  getOpeningDues: (id: number) =>
    api.get<OpeningDue[]>(`/customers/${id}/opening-dues`),

  /** Owner and Manager: corrects an opening due's date and amount (not below what's paid on it). Its number never changes. */
  updateOpeningDue: (id: number, dueId: number, data: { billDate: string | null; amount: number }) =>
    api.put<OpeningDue>(`/customers/${id}/opening-dues/${dueId}`, data),

  /** Owner and Manager: deletes an opening due with nothing paid on it. */
  deleteOpeningDue: (id: number, dueId: number) =>
    api.delete<void>(`/customers/${id}/opening-dues/${dueId}`),

  /** What the customer still owes on, bills and opening dues, in the order a lump sum clears them. */
  getOpenDues: (id: number) =>
    api.get<OpenDue[]>(`/customers/${id}/open-dues`),
};

/** A customer's Bill History. Cancelled bills are counted (and apart), never added to a total. */
export interface CustomerBillHistory {
  count: number;
  cancelled: number;
  totalBilled: number;
  /** What's still due on their opening dues (paper bills from Import Dues, never listed as bills). */
  openingDue: number;
  /** Newest first; `month` as 2026-10. */
  months: { month: string; count: number; cancelled: number; total: number }[];
}

/** One bill in a customer's Bill History (the full bill is on its page). */
export interface CustomerBill {
  id: number;
  billNumber: string;
  createdAt: string;
  createdByName: string | null;
  totalAmount: number;
  paidAmount: number;
  dueAmount: number;
  returnedAmount: number | null;
  status: 'ACTIVE' | 'CANCELLED' | 'VOID';
}

export interface CustomerPaymentRequest extends PaymentRequest {
  allocation?: 'LUMP_SUM' | 'BILL_BY_BILL';
  billId?: number;
  openingDueId?: number;
  /** The day it was paid, `yyyy-MM-dd`: today or earlier, not before a bill it pays (the server checks). Today when left out. */
  paidOn?: string;
}

/** One line read from a dues photo: `photo` from 0, `line` from 1. */
export interface DuesPhotoLine {
  photo: number;
  line: number;
  name: string | null;
  nameInEnglish: string | null;
  mobile: string | null;
  /** The bill number written on the paper: a note only (Munim numbers each opening due itself). */
  writtenRef: string | null;
  /** yyyy-mm-dd, or null when there was none (dateText keeps what was written). */
  date: string | null;
  dateText: string | null;
  amount: number | null;
  readable: boolean;
  text: string | null;
  customerId: number | null;
  customerName: string | null;
  customerPhone: string | null;
  matchedBy: 'MOBILE' | 'NAME' | null;
  /**
   * An earlier import saved this bill already, as opening due `alreadyAs` (its number), for
   * `alreadyAmount`: another amount than this line's when the same written bill was read another way.
   */
  alreadyThere: boolean;
  alreadyAs: string | null;
  alreadyAmount?: number | null;
  suggestions: { id: number; name: string; phone: string | null; city: string | null }[];
  /** The paper shows it paid (a tick, "जमा"), in full or in part: never ready to save until the owner checks it. */
  markedPaid: boolean;
  /** The firm's own Customers columns written on the line, by column key (owner, 22 Nov 2026). */
  own?: Record<string, string>;
}

export interface DuesPhotoRead {
  photos: { index: number; name: string; lines: number; error: string | null }[];
  lines: DuesPhotoLine[];
}

/** A line to save. Munim numbers it; `writtenRef` is sent back as the photo read it. */
export interface OpeningDueLine {
  customerId: number;
  writtenRef: string | null;
  billDate: string | null;
  amount: number;
  source: 'PHOTO' | 'TYPED';
  /** The firm's own Customers columns' values for the customer, by column key: saved on it (a later line's wins). */
  own?: Record<string, string>;
}

export interface OpeningDuesSaved {
  added: number;
  amount: number;
  /** `numbers`: what Munim numbered the new opening dues (OD-02-09-26-0001). */
  customers: { id: number; name: string; bills: number; amount: number; numbers: string[] }[];
  /** `reference`: the opening due already in Munim; `writtenRef`: the line's number on the paper. */
  alreadyThere: {
    customerId: number; customerName: string; reference: string | null; writtenRef: string | null; billDate: string | null; amount: number;
  }[];
}

export interface OpeningDue {
  id: number;
  /** Munim's number (OD-02-09-26-0001); one saved before 28 Oct 2026 keeps the number written on the paper. */
  reference: string | null;
  /** The bill number written on the paper: a note, never edited. */
  writtenRef: string | null;
  billDate: string | null;
  amount: number;
  /** What's still owed on it (0: cleared). */
  due: number;
  source: 'PHOTO' | 'TYPED';
  addedBy: string | null;
  addedAt: string;
}

export interface OpenDue {
  kind: 'BILL' | 'OPENING_DUE';
  id: number;
  reference: string | null;
  date: string | null;
  amount: number;
  due: number;
}
