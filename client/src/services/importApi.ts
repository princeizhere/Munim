import { isAxiosError, type AxiosResponse } from 'axios';
import api, { SLOW_CALL_TIMEOUT_MS, forFirm } from './api';
import { IMPORT_WAIT_SECONDS, importResult, type ImportJob, type ImportKind } from '../lib/importJob';
import { shrinkPhoto } from '../lib/image';
import { roundQty } from '../lib/quantity';

/** Seconds the read's request waits before answering 202 (the server allows 25 at most). */
const READ_WAIT_SECONDS = 20;
/** How often a read that goes on is asked after. */
const READ_POLL_MS = 2_000;
/** `POST /imports/read` answered 202: the read goes on (server `ImportReads.Pending`). */
interface ReadPending {
  readId: string;
  status: 'RUNNING';
}

/**
 * Universal import (plan: docs/reports/universal-import-plan.md §4 Stage 5; contract:
 * docs/reports/universal-import-contract.md). Types mirror the server's
 * `com.server.importing` records one to one; Task E owns this file and fills in the screens.
 *
 * Flow: `read` uploads the file and answers its preview ("Check what we read"); Import calls
 * `start` with the preview's mapping as it came, which answers as the import buttons do today
 * (201 with the result, or 202 with an ImportJob to follow).
 */

/** What a file is imported into (server `ImportTarget`). */
export type ImportTarget = 'PRODUCTS' | 'CUSTOMERS' | 'SUPPLIERS' | 'PURCHASE_LINES' | 'SALE_LINES' | 'DUES';

/** How a field's cells are checked and read (server `TargetField.Test`). */
export type FieldTest =
  | 'TEXT' | 'NAME' | 'MOBILE' | 'GSTIN' | 'PIN' | 'MONEY' | 'QTY' | 'UNIT' | 'DATE' | 'DR_CR'
  | 'PERCENT' | 'HSN' | 'SERIAL' | 'BARCODE' | 'FLAG';

/** COLUMN: saved; HEADER: a purchase document's header (supplier, number, date, total); IGNORED: recognised, never saved (MRP, HSN, S.No). */
export type FieldRole = 'COLUMN' | 'HEADER' | 'IGNORED';

/** One field a target takes, a column of the review's table (server `TargetField`). */
export interface TargetField {
  /** The wire name ("sale_price"), unique within a target. */
  key: string;
  /** The column's heading ("Sale price"). */
  label: string;
  required: boolean;
  test: FieldTest;
  role: FieldRole;
}

/** What the bytes are (server `RawDocument.Format`). */
export type FileFormat = 'XLSX' | 'XLS' | 'CSV' | 'TALLY_XML' | 'PDF' | 'JPEG' | 'PNG' | 'WEBP';

/** TEXT: words in the file; SCANNED / IMAGE: read by the vision model. */
export type DocumentKind = 'TEXT' | 'SCANNED' | 'IMAGE';

/** What the document looks like (server `DocKind`). */
export type DocKind = 'INVOICE' | 'PRICE_LIST' | 'STOCK_LIST' | 'PARTY_LIST' | 'REGISTER' | 'OTHER';

/** OK ≥ 0.80 (green); CHECK 0.55–0.80 (amber); ASK below 0.55 for a required field (red: the owner picks). */
export type MappingLevel = 'OK' | 'CHECK' | 'ASK';

export type MappingSource = 'DICTIONARY' | 'SAVED' | 'LLM' | 'USER' | 'VISION';

/** One column's mapping (server `ColumnMapping.Column`). */
export interface MappedColumn {
  index: number;
  /** As shown in the file ("" with no heading row). */
  heading: string;
  /** A `TargetField.key` of the target; null = ignored. */
  field: string | null;
  /** 0..1, how sure the reading is. */
  score: number;
  /** Why: "heading 'Maal' = Item name", "values look like mobile numbers". */
  reason: string;
  /** A unit read from the heading ("Qty (Kg)" = KG). */
  unitHint: string | null;
}

/** Stages 2–3's answer (server `ColumnMapping`). */
export interface ColumnMapping {
  target: ImportTarget;
  /** Index of the table used. */
  table: number;
  /** -1 when the file has no heading row. */
  headerRow: number;
  /** 1, or 2 when two heading rows were joined; 0 with no heading row. */
  headerRows: number;
  firstRow: number;
  endRow: number;
  columns: MappedColumn[];
  confidence: number;
  level: MappingLevel;
  source: MappingSource;
  signature: string | null;
  titles: string[];
  /** Required field keys no column holds: nothing can be imported until the owner picks one. */
  missing: string[];
}

export type RowStatus = 'OK' | 'CHECK' | 'UNREAD' | 'SKIPPED_TOTAL' | 'DUPLICATE';

/** The Munim record a row matched (a product for lines, a customer for dues, the record already there for a duplicate). */
export interface RowMatch {
  id: number;
  name: string;
  score: number;
}

/**
 * One row read (server `ImportRow`). `values` are by field key: text fields as strings, money,
 * qty and percent as numbers, dates as "yyyy-MM-dd", flags as booleans.
 */
export interface ImportRow {
  /** Its index in the table, used by `excludedRows` and `fixedRows`. */
  row: number;
  page: number;
  status: RowStatus;
  values: Record<string, string | number | boolean>;
  /** The cells as in the file, for an unread row's inline fix. */
  raw: string[];
  notes: string[];
  match: RowMatch | null;
}

/** A purchase or sale document's header (server `DocumentHeader`). */
export interface DocumentHeader {
  party: string | null;
  invoiceNumber: string | null;
  date: string | null;
  total: number | null;
  linesTotal: number | null;
  /** The seller's GSTIN and mobile as read, when the bill shows them. */
  gstin?: string | null;
  mobile?: string | null;
  /** On a purchase: the firm's supplier the bill is from (by GSTIN, mobile, then name), when exactly one matches. */
  supplier?: { id: number; name: string; matchedBy: 'GSTIN' | 'MOBILE' | 'NAME' } | null;
}

/** Over every row of the file: "212 products · 6 unread · 4 total rows skipped · 3 already in Munim". */
export interface ImportCounts {
  rows: number;
  ok: number;
  check: number;
  unread: number;
  skippedTotal: number;
  duplicate: number;
  /** Customers/suppliers with a balance above 0: show "Also add balances as opening dues" only when > 0. */
  withBalance: number;
}

/** The "Check the columns" preview (server `ReadResult`). */
export interface ImportPreview {
  target: ImportTarget;
  /** The target the file looks like when it isn't `target` (an invoice on Purchases: PURCHASE_LINES). */
  suggestedTarget: ImportTarget | null;
  fileName: string;
  format: FileFormat;
  kind: DocumentKind;
  docKind: DocKind;
  pages: number;
  pagesRead: number;
  /** The target's fields: the review table's columns. */
  fields: TargetField[];
  mapping: ColumnMapping;
  headingsSeen: string[];
  titles: string[];
  header: DocumentHeader | null;
  /** The first 20 rows, then every CHECK and UNREAD row (500 at most). */
  rows: ImportRow[];
  counts: ImportCounts;
  /** False while `mapping.missing` isn't empty. */
  canImport: boolean;
  notes: string[];
  /**
   * Products: new products in the whole file with no MRP (each must get one, owner 13 Nov 2026). They're
   * in `rows` up to the server's 500; past that the file needs an MRP column.
   */
  mrpMissing?: number;
}

/** `POST /imports/read` (server `ReadResponse`). */
/**
 * A file that looks already imported (server `AlreadyImported`, owner 3 Nov 2026): the same file, the
 * same bill number, or (not sure) the same supplier and total within 7 days, as an import or a purchase.
 */
export interface AlreadyImported {
  how: 'FILE' | 'BILL_NUMBER' | 'SAME_TOTAL';
  sure: boolean;
  where: 'IMPORT' | 'PURCHASE';
  /** ISO instant: when that import ran, or the purchase's date. */
  when: string | null;
  by: string | null;
  fileName: string | null;
  supplier: string | null;
  invoiceNumber: string | null;
  total: number | null;
  purchaseNumber: string | null;
}

export interface ImportReadResponse {
  /** Kept 30 minutes, this firm only. */
  uploadId: string;
  preview: ImportPreview;
  /** The import or purchase this file matches; null when it looks new. */
  alreadyImported?: AlreadyImported | null;
}

/** One column the owner set; `field` null ignores it (server `MappingChoice.Pick`). */
export interface MappingPick {
  index: number;
  field: string | null;
}

/** The mapping sent back at start, as the preview read it (server `MappingChoice`). */
export interface MappingChoice {
  table?: number | null;
  headerRow?: number | null;
  mapping: MappingPick[];
}

/** An unread row the owner fixed: field key → text typed (server `FixedRow`). */
export interface FixedRow {
  row: number;
  values: Record<string, string>;
}

/** `POST /imports/{uploadId}/start` body (server `StartRequest`). */
export interface StartImportRequest extends MappingChoice {
  excludedRows: number[];
  fixedRows: FixedRow[];
  /** CUSTOMERS only: also add each balance as an opening due. */
  alsoDues: boolean;
  /**
   * PRODUCTS only: what happens to the rows already in Munim (owner, 3 Nov 2026): UPDATE (the
   * server's default) adds the file's qty to stock and sets the cost (and sale price
   * when the file has them); SKIP leaves them as they are. Customers and suppliers always skip.
   */
  duplicates?: DuplicateAction;
  /** PRODUCTS only: a row's own action, overriding `duplicates` (key: ImportRow.row). */
  rowActions?: Record<number, DuplicateAction>;
  /**
   * PRODUCTS only: the godown picked in the review for all rows ("Godown for all rows"), over the
   * file's own godowns. Left out: a row's godown from the file, else the firm's main godown (owner, 3 Nov 2026).
   */
  godown?: string;
  /** PRODUCTS only: a row's own godown picked in the review (key: ImportRow.row → godown name), over `godown`. */
  rowGodowns?: Record<number, string>;
  /**
   * PRODUCTS only: the rows whose godown the owner picked (`rowGodowns` holds the rest as shown too),
   * so a Tally item's own godowns (10 in A, 20 in B) are kept for every other row.
   */
  pickedGodowns?: number[];
  /** PRODUCTS only: the company for all rows, over the file's; a row filled in with its own keeps it. */
  company?: string;
  /** PRODUCTS only: the category for all rows, as `company` (a new name is added as a category). */
  category?: string;
  /**
   * PRODUCTS only: the Products page's import (owner, 8 Nov 2026), details and prices only. The
   * server never reads or saves a qty or godown then; left out, stock is added as the Inventory page does.
   */
  detailsOnly?: boolean;
}

/** What an import does with a product already in Munim. */
export type DuplicateAction = 'UPDATE' | 'SKIP';

/**
 * The files every import button takes (Products, Customers, Suppliers, Purchases): spreadsheets,
 * CSV, Tally exports, PDFs and photos (HEIC too: turned into a JPG here when the browser can open
 * it). `.xml` stays in the list: the checks find the import input by it.
 */
export const UNIVERSAL_IMPORT_FILES =
  '.pdf,.csv,.tsv,.txt,.xml,.zip,.xlsx,.xls,.jpg,.jpeg,.png,.webp,.heic,.heif,application/pdf,text/csv,image/*';

/**
 * The files the three review screens take (Update Inventory, Import Dues, Add Bill): a photo as
 * before, or a PDF, Excel or CSV file of the same bill or list. The server reads any of them.
 */
export const DOCUMENT_FILES =
  '.pdf,.xlsx,.xls,.csv,.jpg,.jpeg,.png,.webp,.heic,.heif,application/pdf,text/csv,image/*';

/** Whether `file` is one of `accept`'s kinds: an extension (".csv"), a type ("text/csv") or a family ("image/*"). */
export function acceptsFile(file: File, accept: string): boolean {
  const name = file.name.toLowerCase();
  const type = file.type.toLowerCase();
  return accept.split(',').map((t) => t.trim().toLowerCase()).filter(Boolean).some((tok) =>
    tok.startsWith('.') ? name.endsWith(tok)
      : tok.endsWith('/*') ? type.startsWith(tok.slice(0, -1))
        : type === tok);
}

/** Says which files a review screen takes, when another kind is chosen. */
/** Photos read together at most (server RawDocument.MAX_PHOTOS). */
export const MAX_IMPORT_PHOTOS = 10;

export const DOCUMENT_FILES_REFUSED = 'Choose a photo (JPG, PNG, HEIC), a PDF, or an Excel or CSV file.';

const isImage = (file: File) => file.type.startsWith('image/') || /\.(jpe?g|png|webp|hei[cf])$/i.test(file.name);
const isHeic = (file: File) => /hei[cf]/i.test(file.type) || /\.hei[cf]$/i.test(file.name);

/** Long side of a photo sent for reading, as Import Dues and Add Bill send it. */
const PHOTO_SIZE = 2400;

/**
 * The file as it's uploaded: a photo is shrunk to a JPG (lib/image), so a 4 MB phone photo goes up
 * as a few hundred KB; a HEIC photo this browser can't open is refused here (the server can't read
 * HEIC either). Any other file goes as it is.
 */
export async function fileForImport(file: File): Promise<File> {
  if (!isImage(file)) return file;
  const shrunk = await shrinkPhoto(file, PHOTO_SIZE);
  if (shrunk) return shrunk;
  if (isHeic(file)) throw new Error("This HEIC photo can't be opened here. Save it as JPG and choose it again.");
  return file;
}

/** What each target's rows are called in the review: "212 products", "1 customer". */
export const TARGET_NOUN: Record<ImportTarget, [one: string, many: string]> = {
  PRODUCTS: ['product', 'products'],
  CUSTOMERS: ['customer', 'customers'],
  SUPPLIERS: ['supplier', 'suppliers'],
  PURCHASE_LINES: ['line', 'lines'],
  SALE_LINES: ['line', 'lines'],
  DUES: ['due', 'dues'],
};

/** "212 products", "1 customer". */
export function countOf(n: number, target: ImportTarget): string {
  const [one, many] = TARGET_NOUN[target];
  return `${n.toLocaleString('en-IN')} ${n === 1 ? one : many}`;
}

/**
 * The counts line: "212 products · 6 unread · 4 total rows skipped · 3 already in Munim" (the
 * parts that are 0 are left out, except the first).
 */
export function countsText(counts: ImportCounts, target: ImportTarget, skipping = 0): string {
  // Products: the rows already in Munim are updated unless switched to Skip ("8 new · 5 update · 2 unread").
  const updating = target === 'PRODUCTS';
  const fresh = counts.ok + counts.check;
  const parts = [updating && counts.duplicate > 0 ? `${fresh.toLocaleString('en-IN')} new` : countOf(fresh, target)];
  const n = (x: number) => x.toLocaleString('en-IN');
  if (updating && counts.duplicate - skipping > 0) parts.push(`${n(counts.duplicate - skipping)} update`);
  if (updating && skipping > 0) parts.push(`${n(skipping)} skip`);
  if (counts.check > 0) parts.push(`${n(counts.check)} to check`);
  if (counts.unread > 0) parts.push(`${n(counts.unread)} unread`);
  if (counts.skippedTotal > 0) parts.push(`${n(counts.skippedTotal)} total row${counts.skippedTotal === 1 ? '' : 's'} skipped`);
  if (!updating && counts.duplicate > 0) parts.push(`${n(counts.duplicate)} already in Munim`);
  return parts.join(' · ');
}

/**
 * The files as picked, before a photo is shrunk: SHA-256 in hex (several: of their fingerprints,
 * sorted, so the same photos in another order match). The server keeps it to tell the same bill
 * picked again (AlreadyImported). Undefined where the browser can't hash (not https).
 */
async function fingerprint(files: File[]): Promise<string | undefined> {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle || files.length === 0) return undefined;
  const hex = (buf: ArrayBuffer) => Array.from(new Uint8Array(buf), (b) => b.toString(16).padStart(2, '0')).join('');
  try {
    const each = await Promise.all(files.map(async (f) => hex(await subtle.digest('SHA-256', await f.arrayBuffer()))));
    if (each.length === 1) return each[0];
    return hex(await subtle.digest('SHA-256', new TextEncoder().encode([...each].sort().join(','))));
  } catch {
    return undefined;
  }
}

/** The firm a request is for: the tab's when the file was chosen (a switch meanwhile doesn't move the import). */
const firm = (shopId?: number | null) => (shopId != null ? forFirm(shopId) : {});

export const importApi = {
  /**
   * Uploads a file (a photo shrunk first, see fileForImport) and answers its first preview. Several
   * photos (up to 10) go together and are read as one file, a page each (owner, 3 Nov 2026).
   * A file's AI reading is kept and shown again (Products and Update Inventory alike); `fresh`
   * (the review's Read again) has the AI read it anew.
   */
  read: async (file: File | File[], target: ImportTarget, shopId?: number | null, fresh = false, section?: ImportTarget) => {
    const files = Array.isArray(file) ? file : [file];
    const formData = new FormData();
    for (const f of await Promise.all(files.map(fileForImport))) formData.append('file', f);
    const fileHash = await fingerprint(files);
    const firmHeaders = shopId != null ? forFirm(shopId).headers : {};
    // A read of minutes (a big file by the AI) goes on as a job (13 Nov 2026): the request waits
    // READ_WAIT_SECONDS, then answers 202 with readId, asked after here until it's done, so no
    // single request outlasts CloudFront's 60 s. Its answer, or its error, is the read's own.
    const first = await api.post<ImportReadResponse | ReadPending>('/imports/read', formData, {
      // section: the page's (PRODUCTS on Products, PURCHASE_LINES on Inventory): "imported before" is per page.
      params: { target, wait: READ_WAIT_SECONDS, ...(fileHash ? { fileHash } : {}), ...(fresh ? { fresh: true } : {}),
        ...(section ? { section } : {}) },
      headers: { 'Content-Type': 'multipart/form-data', ...firmHeaders },
      timeout: SLOW_CALL_TIMEOUT_MS,
    });
    if (first.status !== 202) return first as AxiosResponse<ImportReadResponse>;
    const readId = (first.data as ReadPending).readId;
    const until = Date.now() + SLOW_CALL_TIMEOUT_MS;
    let missed = 0;
    for (;;) {
      await new Promise((done) => setTimeout(done, READ_POLL_MS));
      try {
        const next = await api.get<ImportReadResponse | ReadPending>(`/imports/reads/${encodeURIComponent(readId)}`,
          { headers: firmHeaders });
        if (next.status !== 202) return next as AxiosResponse<ImportReadResponse>;
        missed = 0;
      } catch (err) {
        // No answer at all (the connection dropped for a moment): ask again, a few times.
        if (!isAxiosError(err) || err.response || ++missed > 5) throw err;
      }
      if (Date.now() > until) throw new Error('Reading the file took too long. Please try again.');
    }
  },

  /** Starts the import: 201 with the result when done within `wait` seconds, else 202 with its job. */
  start: (uploadId: string, request: StartImportRequest, wait: number, shopId?: number | null) =>
    api.post<unknown | ImportJob>(`/imports/${encodeURIComponent(uploadId)}/start`, request, {
      ...firm(shopId),
      params: { wait },
      timeout: SLOW_CALL_TIMEOUT_MS,
    }),

  /**
   * Starts the import and follows it to the end (lib/importJob): resolves with what was imported,
   * as the page's own import answers it. The job is remembered for `kind` while it runs, so the
   * page picks it up again after a reload; `onProgress` hears each step for the progress bar.
   */
  run: async (uploadId: string, request: StartImportRequest, kind: ImportKind,
    onProgress: (job: ImportJob) => void, { signal, shopId }: { signal?: AbortSignal; shopId: number | null }) =>
    importResult(await importApi.start(uploadId, request, IMPORT_WAIT_SECONDS, shopId), kind, onProgress, { signal, shopId }),
};

/** One line of a purchase invoice, as the Update Inventory review starts it. */
export interface InvoiceLine {
  parsedName: string;
  productId: number | null;
  productName: string | null;
  quantity: number;
  /** 0 when the invoice has no price to read for it. */
  costPrice: number;
  /** The unit the invoice gives for it, if any (a new product made from the line takes it). */
  unit?: string | null;
  /** The line's MRP as the server read it (an MRP column, or a rate with a discount); null when none. */
  mrp?: number | null;
  /**
   * The line's amount as printed on the bill, when `costPrice` is that amount ÷ the quantity to the
   * paisa (so quantity × cost can be a few paise off it); null otherwise. See {@link billedAmount}.
   */
  amount?: number | null;
  /** Pieces per billed unit (a case of 24), when the bill's amount shows it; the qty stays the billed one. */
  pack?: number | null;
  /** The name wasn't read with confidence: the review asks to check it before saving. */
  unclearName?: boolean;
  /**
   * Bought in a big unit (2 CART of 180): the line is in pieces, and its product remembers the unit
   * ("1 CART = 180 PC", owner 15 Nov 2026). Absent when bought in pieces.
   */
  caseUnit?: string | null;
  caseSize?: number | null;
  /**
   * The short product name the server made from the bill's name ("KIT KAT 2F 24F 18(1+2X22.5g) Festive IN"
   * → "Kit Kat", owner 15 Nov 2026): a new product's name starts with it. Absent when none.
   */
  shortName?: string | null;
  /**
   * The firm's own Products columns' values read from the bill for this line, by column key (owner,
   * 22 Nov 2026): shown in the review to check, and saved on the product. Absent when the bill has none.
   */
  extra?: Record<string, string> | null;
  /**
   * Two or more of the firm's products the line could be, by their names (owner, 22 Nov 2026: neither
   * name covers the other): the review asks which one. Absent when none.
   */
  choices?: { id: number; name: string }[];
  /** Matched by only part of its name ("Maggi" for "MAGGI MASALA-AE-MAGIC"): the review asks to check it. */
  checkMatch?: boolean;
  /**
   * The loose pieces of a bill line that also had cases ("2 CS + 5 EA": this line is the 5), shown as
   * a line of its own after the cases' line, as the company's bill prints them (owner, 22 Nov 2026).
   */
  loose?: boolean;
}

/** A purchase invoice read on the Purchases import: the Update Inventory review opens with it (owner, 3 Nov 2026). */
export interface InvoicePrefill {
  fileName: string;
  lines: InvoiceLine[];
  supplier: string | null;
  /** The firm's supplier the server matched the bill to (GSTIN, mobile, then name), if any. */
  supplierMatch: { id: number; name: string; matchedBy: 'GSTIN' | 'MOBILE' | 'NAME' } | null;
  /** The seller's GSTIN and mobile as read: a new supplier made from the bill gets them. */
  supplierGstin: string | null;
  supplierMobile: string | null;
  invoiceNumber: string | null;
  date: string | null;
  total: number | null;
  /** Lines the file has beyond those sent (the preview's row cap). */
  more: number;
}

/** The firm's own columns' values on a read line (column key → value), or null when none. */
export const ownValues = (v: unknown): Record<string, string> | null => {
  if (v == null || typeof v !== 'object' || Array.isArray(v)) return null;
  const out: Record<string, string> = {};
  for (const [k, x] of Object.entries(v as Record<string, unknown>)) if (typeof x === 'string' && x.trim()) out[k] = x.trim();
  return Object.keys(out).length ? out : null;
};

const num = (v: unknown) => (typeof v === 'number' ? v : typeof v === 'string' ? Number(v.replace(/,/g, '')) : NaN);
const round2 = (n: number) => Math.round(n * 100) / 100;

/**
 * A bill line's printed amount, when a cost worked out from it to the paisa (amount ÷ qty, rounded)
 * gives it back within that rounding: at most half a paisa a unit, and half a paisa more for
 * rounding the product (13 paise on DDS 2289's 13 lines when qty × cost was added up instead).
 * Null when it doesn't, or there's no amount: the line is then qty × cost. The server checks the same.
 */
export function billedAmount(quantity: number, costPrice: number, amount: number | null | undefined): number | null {
  if (amount == null || !(amount > 0) || !(quantity > 0) || !(costPrice > 0)) return null;
  return Math.abs(quantity * costPrice - amount) <= 0.005 * quantity + 0.005 + 1e-9 ? round2(amount) : null;
}

/**
 * The lines of a PURCHASE_LINES preview for the Update Inventory review: each line's product
 * (as the server matched it), quantity (0 when unread, for the owner to type), and cost (the
 * server's cost_price; else amount ÷ qty when the invoice has the amount, else the rate less its
 * discount). Totals and other left-out rows are dropped; an unread line is
 * kept with its text, so the owner sees it (with no product it's skipped unless one is picked).
 */
/** A product the owner added by hand in the import review (one the reading missed), as typed. */
export interface AddedLine {
  name: string;
  qty: string;
  unit: string;
  cost: string;
}

/** A purchase's preview with the review's added lines after its own, as {@link invoiceOf} reads them. */
export function withAddedLines(preview: ImportPreview, added: AddedLine[]): ImportPreview {
  if (added.length === 0) return preview;
  const last = preview.rows.reduce((m, r) => Math.max(m, r.row), -1);
  const rows: ImportRow[] = added.map((a, i) => ({
    row: last + 1 + i, page: 0, status: 'OK', values: { name: a.name, qty: a.qty, unit: a.unit, rate: a.cost },
    raw: [], notes: [], match: null,
  }));
  return { ...preview, rows: [...preview.rows, ...rows], counts: { ...preview.counts, ok: preview.counts.ok + added.length } };
}

/**
 * Lines of the same product joined into one, their quantities added (owner, 15 Nov 2026: a product is
 * its name and MRP, so "Lactogen Pro 1" at 460 on two lines is one row): the same product in Munim,
 * else the same short name (or name), at the same MRP, in the same unit. Its cost is the lines'
 * amounts ÷ the pieces, so the bill's total stays. A line with no cost read stays on its own.
 */
function joinSameProduct(lines: InvoiceLine[]): InvoiceLine[] {
  const out: InvoiceLine[] = [];
  const at = new Map<string, number>();
  const total = (l: InvoiceLine) => l.amount ?? round2(l.quantity * l.costPrice);
  for (const l of lines) {
    const name = (l.shortName ?? l.parsedName).trim().replace(/\s+/g, ' ').toLowerCase();
    // A case line and a loose-pieces line stay apart, as the bill prints them (owner, 22 Nov 2026).
    const kind = l.caseUnit ? `case:${l.caseUnit.toUpperCase()}:${l.caseSize ?? ''}` : l.loose ? 'loose' : '';
    const key = !(l.quantity > 0) || !(l.costPrice > 0) || (!l.productId && !name) ? null
      : `${l.productId != null ? `id:${l.productId}` : `n:${name}`}|${l.mrp ?? ''}|${(l.unit ?? '').toUpperCase()}|${kind}`;
    const i = key == null ? undefined : at.get(key);
    if (key == null || i === undefined) {
      if (key != null) at.set(key, out.length);
      out.push(l);
      continue;
    }
    const first = out[i];
    const quantity = first.quantity + l.quantity;
    const sum = round2(total(first) + total(l));
    const costPrice = round2(sum / quantity);
    out[i] = {
      ...first,
      quantity,
      costPrice,
      amount: billedAmount(quantity, costPrice, sum),
      pack: null,
      unclearName: !!(first.unclearName || l.unclearName),
      checkMatch: !!(first.checkMatch || l.checkMatch),
    };
  }
  return out;
}

/** The server's `values.choices` for a line ({@link InvoiceLine.choices}): each with its id and name. */
function choicesOf(v: unknown): { id: number; name: string }[] {
  if (!Array.isArray(v)) return [];
  return v.flatMap((c) => (c && typeof c === 'object' && typeof (c as { id?: unknown }).id === 'number'
    && typeof (c as { name?: unknown }).name === 'string'
    ? [{ id: (c as { id: number }).id, name: (c as { name: string }).name }] : []));
}

export function invoiceOf(preview: ImportPreview): InvoicePrefill {
  const lines: InvoiceLine[] = [];
  for (const r of preview.rows) {
    if (r.status === 'SKIPPED_TOTAL' || r.status === 'DUPLICATE') continue;
    const v = r.values;
    // A quantity the reader gave is kept, on an unread line too: often only the name was unclear
    // (14 Nov 2026: "MAGGI 2 MIN NDLs Masala Gha?", 20 CS read fine). None, 0 or less stays 0: the
    // review asks for it, never takes 1.
    const qty = num(v.qty) > 0 ? num(v.qty) : 0;
    const name = typeof v.name === 'string' ? v.name : '';
    const amount = num(v.amount);
    const rate = num(v.rate);
    const disc = num(v.discount_percent);
    // The server's cost when it worked one out (it knows a discount in rupees off the line).
    const read = num(v.cost_price);
    const cost = read > 0 ? read
      : amount > 0 && qty > 0 ? amount / qty
      : rate > 0 ? rate * (1 - (disc > 0 && disc < 100 ? disc : 0) / 100) : 0;
    const line: InvoiceLine = {
      parsedName: typeof v.name === 'string' && v.name.trim() ? v.name.trim() : r.raw.filter((c) => c.trim()).join(' '),
      productId: r.match?.id ?? null,
      productName: r.match?.name ?? null,
      quantity: qty,
      costPrice: cost > 0 ? round2(cost) : 0,
      unit: typeof v.unit === 'string' && v.unit.trim() ? v.unit.trim() : null,
      mrp: num(v.mrp) > 0 ? round2(num(v.mrp)) : null,
      amount: cost > 0 ? billedAmount(qty, round2(cost), amount) : null,
      pack: num(v.pack) > 1 ? num(v.pack) : null,
      // The reader wasn't sure of the line (unread), or its name has a "?" for an unclear letter.
      unclearName: r.status === 'UNREAD' || name.includes('?'),
      shortName: typeof v.short_name === 'string' && v.short_name.trim() ? v.short_name.trim() : null,
      ...(r.match == null && choicesOf(v.choices).length >= 2 ? { choices: choicesOf(v.choices) } : {}),
      ...(r.match != null && v.check_match === true ? { checkMatch: true } : {}),
      caseUnit: typeof v.case_unit === 'string' && v.case_unit.trim() && num(v.case_size) >= 2 ? v.case_unit.trim() : null,
      caseSize: typeof v.case_unit === 'string' && v.case_unit.trim() && num(v.case_size) >= 2 ? num(v.case_size) : null,
      extra: ownValues(v.extra),
    };
    // Cases and loose pieces on one bill line ("2 CS + 5 EA"): the cases' line, then the loose pieces'
    // (owner, 22 Nov 2026: "piece in one line and box in one line, as the company's bill prints it").
    const loose = num(v.loose);
    if (loose > 0 && line.caseUnit && line.caseSize && loose < qty) {
      const inCases = roundQty(qty - loose);
      const casesAmount = amount > 0 ? round2(amount * inCases / qty) : 0;
      lines.push({ ...line, quantity: inCases, amount: line.costPrice > 0 && casesAmount > 0 ? billedAmount(inCases, line.costPrice, casesAmount) : null });
      lines.push({
        ...line, quantity: loose, caseUnit: null, caseSize: null, loose: true,
        amount: line.costPrice > 0 && amount > 0 ? billedAmount(loose, line.costPrice, round2(amount - casesAmount)) : null,
      });
    } else if (loose > 0 && !line.caseUnit) {
      // The pieces in a case weren't known: the cases as read, the loose pieces apart, their cost to type.
      lines.push(line);
      lines.push({ ...line, quantity: loose, unit: 'PC', costPrice: 0, amount: null, pack: null, caseUnit: null, caseSize: null, loose: true });
    } else {
      lines.push(line);
    }
  }
  const sent = preview.rows.filter((r) => r.status !== 'SKIPPED_TOTAL' && r.status !== 'DUPLICATE').length;
  const inFile = preview.counts.ok + preview.counts.check + preview.counts.unread;
  return {
    fileName: preview.fileName,
    lines: joinSameProduct(lines),
    supplier: preview.header?.party ?? null,
    supplierMatch: preview.header?.supplier ?? null,
    supplierGstin: preview.header?.gstin ?? null,
    supplierMobile: preview.header?.mobile ?? null,
    invoiceNumber: preview.header?.invoiceNumber ?? null,
    date: preview.header?.date ?? null,
    total: preview.header?.total ?? null,
    more: Math.max(0, inFile - sent),
  };
}
