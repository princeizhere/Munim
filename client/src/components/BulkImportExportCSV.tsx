import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { isCancel } from 'axios';
import { Check, CopyCheck, Download, Upload, Loader2, FileText, Camera, Image as ImageIcon, ImagePlus, ScanText, ShieldCheck, X } from 'lucide-react';
import { useToast } from '../context/ToastContext';
import { downloadCsv } from '../lib/csv';
import { selectedShopId } from '../lib/activeFirm';
import { canTakePhoto } from '../lib/camera';
import {
  ImportGone, followImport, importProgressText, rememberedImport,
  type ImportJob, type ImportKind,
} from '../lib/importJob';
import {
  MAX_IMPORT_PHOTOS, acceptsFile, importApi, withAddedLines,
  type AddedLine, type AlreadyImported, type ImportPreview, type ImportTarget, type StartImportRequest,
} from '../services/importApi';
import ImportColumnsReview from './ImportColumnsReview';
import { primaryBtn, shownError } from './OrderShared';
import ReadingProgress, { USUAL_READ_SECONDS, readDonePause } from './ReadingProgress';

/** The biggest file the server takes (spring.servlet.multipart.max-file-size). */
const MAX_IMPORT_BYTES = 10 * 1024 * 1024;

/**
 * Shared peach-outlined button look used across Customers / Products / Suppliers /
 * Inventory pages. Kept identical to the inlined `savePrintLook` constants so the
 * refactor is visually a no-op.
 */
const buttonLook: CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #e9bfa8',
  color: '#56523f',
  borderRadius: 12,
  padding: '10px 14px',
  fontSize: 13,
  fontWeight: 600,
  boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)',
  display: 'inline-flex',
  alignItems: 'center',
  gap: 8,
  cursor: 'pointer',
  transition: 'background 0.15s, border-color 0.15s, color 0.15s',
  whiteSpace: 'nowrap',
  fontFamily: 'inherit',
  outline: 'none',
};

export interface ImportConfig {
  /** Accept attribute on the file input (e.g. ".csv,.pdf"). Defaults to ".csv". */
  accept?: string;
  /** Button label (default: "Bulk Import"). */
  label?: string;
  /** Tooltip text. */
  title?: string;
  /** The list the file goes into: an import of it still going when the page was left is picked up again. */
  kind: ImportKind;
  /** What the file is read as ("Check the columns"); defaults to the list's own (`kind`). */
  target?: ImportTarget;
  /**
   * A file that reads as a purchase invoice (the server's `suggestedTarget` PURCHASE_LINES): the
   * page opens its Update Inventory review with these lines instead (Purchases, owner 3 Nov 2026).
   * Without it, the review says which page takes an invoice.
   */
  onPurchaseLines?: (preview: ImportPreview, readAgain: () => void) => void;
  /**
   * The same for a page that takes a list (Products, owner 3 Nov 2026): the review shows an "Add
   * as purchase" button for an invoice, which reads its lines (as `onPurchaseLines` does) and hands
   * them over for the Update Inventory review. Without it or `onPurchaseLines`, the review says
   * which page takes an invoice.
   */
  onAddAsPurchase?: (preview: ImportPreview, readAgain: () => void) => void;
  /**
   * The Products page (owner, 8 Nov 2026): product details and prices only. The review shows no qty
   * or godown, and the server saves none (stock is changed on the Inventory page alone).
   */
  detailsOnly?: boolean;
  /**
   * What was imported (the server's answer, as the page's API types it): refresh the page and
   * resolve with the success message. Reject (throw) with an Error whose `message` is shown.
   */
  onImported: (result: never) => Promise<string>;
  /**
   * Optional client-side validation of the chosen file. Return `null` if OK,
   * or a human-readable error string to abort the upload before it starts.
   * Defaults to "accept any file matching `accept`".
   */
  validate?: (file: File) => string | null;
}

type ExportRows = Array<Array<string | number | null | undefined>>;

export interface ExportConfig {
  /** Button label (default: "Export CSV"). */
  label?: string;
  /** Tooltip text. */
  title?: string;
  /** Ordered list of column headers written to row 1 of the CSV. */
  headers: string[];
  /**
   * Builds the data rows at click-time so the most recent state is always
   * exported. Length of each inner array should equal headers.length.
   * May return a promise (rows fetched from the server); the button waits.
   */
  rows: () => ExportRows | Promise<ExportRows>;
  /** Base filename without extension. The current date is appended. */
  fileName: string;
}

export interface TemplateConfig {
  /** Button label (default: "Download Template"). */
  label?: string;
  /** Tooltip text. */
  title?: string;
  /** Headers written to the template CSV. */
  headers: string[];
  /** Base filename without extension. */
  fileName: string;
}

export interface ExtraButtonConfig {
  label: string;
  /** Tooltip text. */
  title?: string;
  icon?: ReactNode;
  onClick: () => void;
}

export interface BulkImportExportCSVProps {
  /** Configuration for the import button. Omit to hide it. */
  importConfig?: ImportConfig;
  /** Another button right after the import button, in the same look (e.g. Import Dues on Customers). */
  extraButton?: ExtraButtonConfig;
  /** Configuration for the export button. Omit to hide it. */
  exportConfig?: ExportConfig;
  /** Optional blank-template download button. */
  templateConfig?: TemplateConfig;
  /**
   * Used in error/success banners ("Imported 5 customers" etc.) when the
   * upload handler doesn't supply its own wording. Defaults to "record".
   */
  entityLabel?: string;
  /**
   * Classes for the wrapper around the buttons. Pass "contents" to let the
   * buttons join the parent's flex/grid layout directly.
   */
  className?: string;
}

/**
 * Default file-type validator: accepts any file whose extension or MIME type
 * matches one of the comma-separated tokens in the `accept` attribute.
 *
 * Tokens may be extensions (".csv") or full MIME types ("text/csv").
 */
function defaultValidate(file: File, accept: string): string | null {
  if (!accept.trim() || acceptsFile(file, accept)) return null;
  return "Can't import this kind of file";
}

/** The list's own target, when the page doesn't name one. */
const TARGET_OF: Record<ImportKind, ImportTarget> = {
  PRODUCTS: 'PRODUCTS', CUSTOMERS: 'CUSTOMERS', SUPPLIERS: 'SUPPLIERS', DUES: 'DUES',
};

/**
 * The import sheet: on a phone it opens on Take photo / Choose a file; then the file is read
 * ("Reading…"), and what was read is checked (ImportColumnsReview) before anything is saved.
 */
type Sheet =
  | { step: 'choose'; photos: File[] }
  | { step: 'reading'; fileName: string; slow: boolean; usual: number; done?: boolean }
  | { step: 'review'; uploadId: string; preview: ImportPreview; shopId: number | null; files: File[]; already?: AlreadyImported | null }
  /** A file for the Update Inventory review (Purchases) that looks already imported: asked first. */
  | { step: 'already'; already: AlreadyImported; next: () => void };

const isPhoto = (f: File) => f.type.startsWith('image/') || /\.(jpe?g|png|webp|heic|heif)$/i.test(f.name);

/**
 * Reusable bulk-import / CSV-export trio of buttons.
 *
 * Renders any combination of: a Bulk Import button (file picker → caller's
 * upload handler), an Export CSV button (client-side blob download), and an
 * optional blank-template download button — followed by an inline status
 * banner that surfaces success / error messages from the import flow.
 *
 * The component is data-agnostic: pages pass an `onUpload` callback for
 * import and `headers` + `rows()` for export, so this works for every entity
 * (Customers, Products, Suppliers, Inventory, …) without modification.
 */
/**
 * The sheet while a file is read: a photo or a PDF (perhaps scanned) is read by the AI, which takes
 * a few seconds, so it shows a bar filling over the usual time (ReadingProgress); a spreadsheet or
 * CSV is read at once.
 */
function readingStep(files: File[], target: string): Extract<Sheet, { step: 'reading' }> {
  const file = files[0];
  const pdf = file.type === 'application/pdf' || file.name.toLowerCase().endsWith('.pdf');
  const one = target === 'PURCHASE_LINES' || target === 'SALE_LINES' ? USUAL_READ_SECONDS.importBill : USUAL_READ_SECONDS.importList;
  // Photos are read five at a time (the server's pages-at-once).
  const usual = one * Math.ceil(files.length / 5);
  return { step: 'reading', fileName: files.length > 1 ? `${files.length} photos` : file.name, slow: isPhoto(file) || pdf, usual };
}

export default function BulkImportExportCSV({
  importConfig,
  extraButton,
  exportConfig,
  templateConfig,
  entityLabel = 'record',
  className = 'flex flex-wrap items-center gap-2 sm:gap-3',
}: BulkImportExportCSVProps) {
  const fileInputRef = useRef<HTMLInputElement>(null);
  // Take photo (phones, tablets and Munim's phone apps): the rear camera, offered in the sheet.
  const cameraInputRef = useRef<HTMLInputElement>(null);
  const camera = canTakePhoto();
  const [sheet, setSheet] = useState<Sheet | null>(null);
  // The file being read: closing the sheet meanwhile drops its answer.
  const reading = useRef(0);
  const [importing, setImporting] = useState(false);
  /** How far the import has got (its job), once the server says it's still going. */
  const [job, setJob] = useState<ImportJob | null>(null);
  const [exporting, setExporting] = useState(false);
  const { showToast } = useToast();
  // The import being followed: leaving the page stops following it (it goes on on the server, and
  // is picked up again when the page opens).
  const following = useRef<AbortController | null>(null);
  useEffect(() => () => following.current?.abort(), []);

  /** The server's words for a failed call, or the app's own, or `fallback` (shownError). */
  const errorText = shownError;

  /** Runs an import to its end (`work`: its answer), then lets the page refresh and shows the message. */
  const runImport = async (work: (signal: AbortSignal) => Promise<unknown>, pickedUp = false) => {
    if (!importConfig) return;
    const ctl = new AbortController();
    following.current = ctl;
    setImporting(true);
    setJob(null);
    try {
      const result = await work(ctl.signal);
      showToast(await importConfig.onImported(result as never), 'success');
    } catch (err: unknown) {
      // Left the page, or (opened again) an import the server no longer knows: nothing to say.
      if (ctl.signal.aborted || isCancel(err) || (pickedUp && err instanceof ImportGone)) return;
      showToast(shownError(err, `Couldn't import the ${entityLabel}`), 'error');
    } finally {
      if (!ctl.signal.aborted) {
        setImporting(false);
        setJob(null);
      }
    }
  };

  // An import of this list still going when the page was left (a refresh): followed again.
  const kind = importConfig?.kind;
  useEffect(() => {
    if (!kind) return;
    const id = rememberedImport(kind);
    if (!id) return;
    const shopId = selectedShopId();
    void runImport((signal) => followImport(id, kind, shopId, setJob, signal), true);
    // Once per page and list: runImport is a fresh function each render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [kind]);

  // The sheet: Esc closes it (a file being read is then dropped), and the page behind doesn't scroll.
  const sheetOpen = sheet != null;
  useEffect(() => {
    if (!sheetOpen) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => {
      // Esc with a godown menu or the review's row dialog open closes only that (SelectMenu, RowDialog).
      if (e.key !== 'Escape' || document.querySelector('[role="listbox"], [data-import-row-dialog]')) return;
      reading.current += 1;
      setSheet(null);
    };
    window.addEventListener('keydown', onKey);
    return () => {
      document.body.style.overflow = prev;
      window.removeEventListener('keydown', onKey);
    };
  }, [sheetOpen]);

  const closeSheet = () => {
    reading.current += 1;
    setSheet(null);
  };

  // The sheet opens on a drop zone, as Update Inventory's does (owner, 3 Nov 2026); a phone also gets Take photo.
  const handleImportClick = () => setSheet({ step: 'choose', photos: [] });

  const handleFileSelected = (e: React.ChangeEvent<HTMLInputElement>) => {
    const files = Array.from(e.target.files ?? []);
    if (fileInputRef.current) fileInputRef.current.value = '';
    if (cameraInputRef.current) cameraInputRef.current.value = '';
    pick(files);
  };

  /**
   * Files chosen, photographed or dropped on the sheet: photos are gathered, up to 10, to be read
   * together (Read photos); an Excel, CSV, PDF or Tally file is read at once, on its own.
   */
  const pick = (files: File[]) => {
    if (files.length === 0 || sheet?.step !== 'choose') return;
    const photos = sheet.photos;
    if (!files.every(isPhoto)) {
      if (files.length === 1 && photos.length === 0) void handleFiles(files);
      else showToast('Choose one file at a time. Only photos can go together', 'error');
      return;
    }
    const fresh = files.filter((f) => !photos.some((p) => p.name === f.name && p.size === f.size && p.lastModified === f.lastModified));
    const room = MAX_IMPORT_PHOTOS - photos.length;
    if (fresh.length > room) showToast(`Up to ${MAX_IMPORT_PHOTOS} photos at a time`, 'error');
    setSheet({ step: 'choose', photos: [...photos, ...fresh.slice(0, Math.max(0, room))] });
  };

  const removePhoto = (i: number) => setSheet((s) => (s?.step === 'choose' ? { step: 'choose', photos: s.photos.filter((_, j) => j !== i) } : s));

  /** The photos gathered on the sheet, read together. */
  const readPhotos = () => {
    if (sheet?.step !== 'choose' || sheet.photos.length === 0) return;
    void handleFiles(sheet.photos);
  };

  /** One file, or photos read together: checked here, then read; `fresh` (Read again): read anew by the AI. */
  const handleFiles = async (files: File[], fresh = false) => {
    if (!importConfig || files.length === 0) return;
    const file = files[0];

    // Refused here, not after uploading it all on mobile data: the server takes files up to 10 MB.
    const big = files.find((f) => f.size > MAX_IMPORT_BYTES);
    if (big) {
      const mb = (big.size / (1024 * 1024)).toFixed(1);
      showToast(`${files.length > 1 ? big.name : 'This file'} is ${mb} MB${big.name.toLowerCase().endsWith('.xml') ? ' (max 10 MB). Zip it and import the .zip.' : '. Import files up to 10 MB.'}`, 'error');
      return;
    }
    const accept = importConfig.accept ?? '.csv';
    const validate = importConfig.validate ?? ((f: File) => defaultValidate(f, accept));
    const validationError = files.map(validate).find((e) => e != null);
    if (validationError) {
      showToast(validationError, 'error');
      return;
    }

    // The firm the file goes to: the tab's as it's sent (a switch meanwhile doesn't move the import).
    const shopId = selectedShopId();
    const target = importConfig.target ?? TARGET_OF[importConfig.kind];
    const mine = ++reading.current;
    const step = readingStep(files, target);
    setSheet(step);
    let read;
    try {
      // "Imported before" counts this page's imports only (owner, 15 Nov 2026): the Inventory page's
      // products import is a stock list or a bill, as its purchases are (PURCHASE_LINES).
      const section = target === 'PRODUCTS' && !importConfig.detailsOnly ? 'PURCHASE_LINES' : target;
      read = (await importApi.read(files.length === 1 ? file : files, target, shopId, fresh, section)).data;
    } catch (err) {
      if (mine !== reading.current) return;
      setSheet(null);
      showToast(errorText(err, files.length > 1 ? `Couldn't read these photos` : `Couldn't read this file`), 'error');
      return;
    }
    if (mine !== reading.current) return;
    if (step.slow && !(await barFilled(mine))) return;
    const { preview } = read;
    const already = read.alreadyImported ?? null;
    // An invoice on Purchases: its lines go to the Update Inventory review, saved as a purchase
    // (asked first when it looks already imported).
    if (preview.suggestedTarget === 'PURCHASE_LINES' && importConfig.onPurchaseLines) {
      const onPurchaseLines = importConfig.onPurchaseLines;
      const next = () => void asPurchase(files, preview, shopId, mine, onPurchaseLines);
      if (already) setSheet({ step: 'already', already, next });
      else next();
      return;
    }
    setSheet({ step: 'review', uploadId: read.uploadId, preview, shopId, files, already });
  };

  /**
   * A read done: the bar shown full for a moment before the review replaces it. False when the
   * sheet was closed (or another file chosen) meanwhile.
   */
  const barFilled = async (mine: number) => {
    setSheet((s) => (s?.step === 'reading' ? { ...s, done: true } : s));
    await readDonePause();
    return mine === reading.current;
  };

  /**
   * An invoice's lines handed to the page's Update Inventory review (`open`): the file read again
   * as a purchase's lines when it was read as a list, then the sheet closes.
   */
  const asPurchase = async (files: File[], read: ImportPreview, shopId: number | null, mine: number,
    open: (preview: ImportPreview, readAgain: () => void) => void) => {
    let preview = read;
    if (preview.target !== 'PURCHASE_LINES') {
      const step = readingStep(files, 'PURCHASE_LINES');
      setSheet(step);
      try {
        preview = (await importApi.read(files.length === 1 ? files[0] : files, 'PURCHASE_LINES', shopId)).data.preview;
      } catch (err) {
        if (mine !== reading.current) return;
        setSheet(null);
        showToast(errorText(err, `Couldn't read this invoice`), 'error');
        return;
      }
      if (mine !== reading.current) return;
      if (step.slow && !(await barFilled(mine))) return;
    }
    setSheet(null);
    // Read again in the Update Inventory review: the same file read anew, back to the same review.
    open(preview, () => void handleFiles(files, true));
  };

  /** "Add as purchase" pressed in the review (Products): the invoice's lines go to the Update Inventory review. */
  const handleAddAsPurchase = (added: AddedLine[]) => {
    const open = importConfig?.onAddAsPurchase;
    if (!open || sheet?.step !== 'review') return;
    // Products added by hand in the review go along as lines of their own.
    void asPurchase(sheet.files, sheet.preview, sheet.shopId, reading.current,
      (preview, readAgain) => open(withAddedLines(preview, added), readAgain));
  };

  /** Import pressed in the review: the sheet closes, and the button follows the import to its end. */
  const handleStart = (request: StartImportRequest) => {
    if (!importConfig || sheet?.step !== 'review') return;
    const { uploadId, shopId } = sheet;
    setSheet(null);
    void runImport((signal) => importApi.run(uploadId, request, importConfig.kind, setJob, { signal, shopId }));
  };

  const handleExport = async () => {
    if (!exportConfig || exporting) return;
    setExporting(true);
    // The firm this export is for. Rows can take several requests; if the firm is
    // switched meanwhile, some would come from the other firm, so nothing is saved.
    const shopId = selectedShopId();
    try {
      const rows = await exportConfig.rows();
      if (selectedShopId() !== shopId) {
        showToast('The firm changed during the export. Export again.', 'error');
        return;
      }
      const stamp = new Date().toISOString().slice(0, 10);
      downloadCsv(`${exportConfig.fileName}-${stamp}.csv`, exportConfig.headers, rows);
    } catch (err) {
      // Cancelled because the page was left: nothing to say.
      if (isCancel(err)) return;
      showToast(shownError(err, "Couldn't export the file"), 'error');
    } finally {
      setExporting(false);
    }
  };

  const handleTemplate = () => {
    if (!templateConfig) return;
    downloadCsv(templateConfig.fileName, templateConfig.headers, []);
  };

  if (!importConfig && !extraButton && !exportConfig && !templateConfig) return null;

  // Looks already imported: only the question shows, with no import box under it; Go back closes
  // everything, Continue anyway opens the import (owner, 4 Nov 2026).
  const asking = sheet?.step === 'already'
    ? { already: sheet.already, stock: true, onContinue: sheet.next }
    : sheet?.step === 'review' && sheet.already
      ? {
          already: sheet.already,
          stock: importConfig?.kind === 'PRODUCTS',
          onContinue: () => setSheet((s) => (s?.step === 'review' ? { ...s, already: null } : s)),
        }
      : null;

  return (
    <>
      <div className={className}>
        {importConfig && (
          <>
            <input
              ref={fileInputRef}
              type="file"
              multiple
              accept={importConfig.accept ?? '.csv'}
              onChange={handleFileSelected}
              style={{ display: 'none' }}
            />
            <button
              type="button"
              onClick={handleImportClick}
              disabled={importing || sheet != null}
              style={{
                ...buttonLook,
                opacity: importing ? 0.8 : 1,
                cursor: importing ? 'not-allowed' : 'pointer',
                position: 'relative',
                overflow: 'hidden',
              }}
              title={importing ? 'Importing in the background: you can leave this page and come back to it.'
                : importConfig.title ?? 'Import from a file'}
              aria-live="polite"
            >
              {importing ? <Loader2 size={14} className="animate-spin" /> : <Upload size={14} />}
              {importing ? importProgressText(job) : importConfig.label ?? 'Bulk Import'}
              {importing && job && job.total > 0 && (
                <span
                  role="progressbar"
                  aria-label="Import progress"
                  aria-valuemin={0}
                  aria-valuemax={job.total}
                  aria-valuenow={job.done}
                  style={{
                    position: 'absolute', left: 0, bottom: 0, height: 3,
                    width: `${Math.min(100, (job.done / job.total) * 100)}%`,
                    background: 'var(--color-primary)', transition: 'width 0.4s ease',
                  }}
                />
              )}
            </button>
          </>
        )}

        {extraButton && (
          <button type="button" onClick={extraButton.onClick} style={buttonLook} title={extraButton.title}>
            {extraButton.icon}
            {extraButton.label}
          </button>
        )}

        {exportConfig && (
          <button
            type="button"
            onClick={handleExport}
            disabled={exporting}
            style={{
              ...buttonLook,
              opacity: exporting ? 0.55 : 1,
              cursor: exporting ? 'not-allowed' : 'pointer',
            }}
            title={exportConfig.title ?? 'Export as CSV'}
          >
            {exporting ? <Loader2 size={14} className="animate-spin" /> : <Download size={14} />}
            {exporting ? 'Exporting…' : exportConfig.label ?? 'Export CSV'}
          </button>
        )}

        {templateConfig && (
          <button
            type="button"
            onClick={handleTemplate}
            style={buttonLook}
            title={templateConfig.title ?? 'Download a blank CSV template'}
          >
            <FileText size={14} />
            {templateConfig.label ?? 'Download Template'}
          </button>
        )}
      </div>

      {sheet && importConfig && asking && createPortal(
        <div
          style={{
            position: 'fixed', inset: 0, zIndex: 50, display: 'flex', alignItems: 'center', justifyContent: 'center',
            padding: 16, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
            animation: 'fadeIn 0.18s ease-out',
          }}
        >
          <AlreadyImportedCard already={asking.already} stock={asking.stock} onBack={closeSheet} onContinue={asking.onContinue} />
        </div>,
        document.body,
      )}

      {sheet && importConfig && !asking && createPortal(
        <div
          role="dialog"
          aria-modal="true"
          aria-label={sheet.step === 'review' ? 'Check the columns' : importConfig.label ?? 'Bulk Import'}
          onMouseDown={() => sheet.step !== 'review' && closeSheet()}
          style={{
            position: 'fixed', inset: 0, zIndex: 50, display: 'flex', alignItems: 'center', justifyContent: 'center',
            padding: 12, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
            animation: 'fadeIn 0.18s ease-out',
          }}
        >
          <div
            onMouseDown={(e) => e.stopPropagation()}
            className={`bg-white rounded-2xl w-full min-w-0 flex flex-col overflow-hidden ${sheet.step === 'review' ? 'max-w-6xl' : 'max-w-2xl'}`}
            style={{ maxHeight: 'calc(100dvh - 24px)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
            data-testid="bulk-import-sheet"
          >
            {/* Header and its two steps, as Import Dues' (owner, 3 Nov 2026) */}
            <div className="px-5 sm:px-7 pt-5 sm:pt-6 pb-4 border-b border-outline-variant/40">
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0">
                  <h3 className="text-xl font-extrabold text-on-surface tracking-tight m-0">{importConfig.label ?? 'Bulk Import'}</h3>
                  <p className="text-sm text-on-surface-variant mt-1 m-0">
                    {sheet.step === 'choose' && 'Photos of a list or bill, or a file: Excel, CSV, PDF, or a Tally or Busy export.'}
                    {sheet.step === 'reading' && `Reading ${sheet.fileName}…`}
                    {sheet.step === 'review' && 'Check what we read, fix any row, then import.'}
                  </p>
                </div>
                <button type="button" onClick={closeSheet} className="text-outline hover:text-on-surface shrink-0" aria-label="Close">
                  <X size={20} />
                </button>
              </div>
              <ol className="flex flex-wrap items-center gap-2 mt-4 text-sm m-0 p-0 list-none">
                {['Choose photos or a file', 'Check and import'].map((label, i) => {
                  const at = sheet.step === 'review' ? 1 : 0;
                  return (
                    <li key={label} className="flex items-center gap-2">
                      {i > 0 && <span className="w-8 h-px bg-outline-variant hidden sm:block" />}
                      <span className={`w-5 h-5 rounded-full flex items-center justify-center text-[11px] font-bold ${
                        i <= at ? 'bg-primary text-white' : 'bg-surface-container-high text-on-surface-variant'
                      }`}>
                        {i < at ? <Check size={12} /> : i + 1}
                      </span>
                      <span className={i === at ? 'font-semibold text-primary' : 'text-on-surface-variant'}>{label}</span>
                    </li>
                  );
                })}
              </ol>
            </div>

            {sheet.step === 'choose' && (
              <>
                <div className="flex-1 overflow-y-auto px-5 sm:px-7 py-5">
                  <ImportDropZone camera={camera} photos={sheet.photos} onTakePhoto={() => cameraInputRef.current?.click()}
                    onPick={() => fileInputRef.current?.click()} onDrop={pick} onRemove={removePhoto} />
                  {/* Phones only, like Take photo: a computer has no camera input at all.
                      accept is image/* here: the app opens the camera only for that (MunimPlugin.kt). */}
                  {camera && (
                    <input
                      ref={cameraInputRef}
                      type="file"
                      accept="image/*"
                      capture="environment"
                      onChange={handleFileSelected}
                      style={{ display: 'none' }}
                      data-testid="bulk-import-camera-input"
                    />
                  )}
                </div>
                <div className="px-5 sm:px-7 py-4 border-t border-outline-variant/40 bg-surface-container-low/60 flex flex-wrap items-center justify-between gap-3">
                  <span className="flex items-center gap-2 text-sm text-on-surface-variant"><ShieldCheck size={16} />Nothing is saved until you check it.</span>
                  <div className="flex items-center gap-2 ml-auto">
                    <button type="button" onClick={closeSheet} style={{ ...buttonLook, borderColor: '#c9c4b1' }}>Cancel</button>
                    <button type="button" onClick={readPhotos} disabled={sheet.photos.length === 0} className={primaryBtn} data-testid="bulk-import-read">
                      <ScanText size={15} />
                      {sheet.photos.length === 0 ? 'Read photos' : `Read ${sheet.photos.length} photo${sheet.photos.length === 1 ? '' : 's'}`}
                    </button>
                  </div>
                </div>
              </>
            )}

            {sheet.step === 'reading' && (
              <div className="px-5 sm:px-7 py-10 flex flex-col items-center text-center" data-testid="bulk-import-reading">
                {sheet.slow ? (
                  <ReadingProgress what={sheet.fileName} usualSeconds={sheet.usual} done={sheet.done}
                    testId="bulk-import-reading-progress" />
                ) : (
                  <>
                    <Loader2 size={32} className="text-primary animate-spin mb-3" />
                    <div className="text-sm font-semibold text-on-surface break-all">Reading {sheet.fileName}…</div>
                  </>
                )}
                <button type="button" onClick={closeSheet} style={{ ...buttonLook, marginTop: 16, borderColor: '#c9c4b1' }}>
                  Cancel
                </button>
              </div>
            )}

            {sheet.step === 'review' && (
              <div className="flex-1 min-h-0 flex flex-col">
                <ImportColumnsReview
                  preview={sheet.preview}
                  onCancel={closeSheet}
                  onImport={handleStart}
                  onAddAsPurchase={importConfig.onAddAsPurchase ? handleAddAsPurchase : undefined}
                  detailsOnly={importConfig.detailsOnly}
                  onReadAgain={() => void handleFiles(sheet.files, true)}
                />
              </div>
            )}
          </div>
        </div>,
        document.body,
      )}
    </>
  );
}

/**
 * The import sheet's first step, as Import Dues' (owner, 3 Nov 2026): a box to drop or choose
 * photos or a file (and on a phone, Take photo), then a small tag for each photo picked ("Photo 1",
 * not the picture itself), each with its remove.
 */
function ImportDropZone({ camera, photos, onTakePhoto, onPick, onDrop, onRemove }: {
  camera: boolean;
  photos: File[];
  onTakePhoto: () => void;
  onPick: () => void;
  onDrop: (files: File[]) => void;
  onRemove: (i: number) => void;
}) {
  const [dragOver, setDragOver] = useState(false);
  const full = photos.length >= MAX_IMPORT_PHOTOS;
  return (
    <div className="space-y-4">
      <div
        onDragOver={(e) => { e.preventDefault(); setDragOver(true); }}
        onDragLeave={() => setDragOver(false)}
        onDrop={(e) => {
          e.preventDefault();
          setDragOver(false);
          onDrop(Array.from(e.dataTransfer.files ?? []));
        }}
        className={`rounded-2xl border-2 border-dashed px-5 py-8 text-center transition-colors ${
          dragOver ? 'border-primary bg-primary-container/20' : 'border-[#e9bfa8] bg-surface-container-low/60'
        }`}
        data-testid="bulk-import-drop"
      >
        <div className="w-12 h-12 rounded-full bg-primary-container/40 text-primary flex items-center justify-center mx-auto mb-3"><Camera size={20} /></div>
        <div className="text-base font-bold text-on-surface">{camera ? 'Take photos or choose them' : 'Drop photos or a file here, or choose them'}</div>
        <div className="text-sm text-on-surface-variant mt-1">
          Photos (JPG, PNG, HEIC), PDF, Excel, CSV, or a Tally or Busy export · up to {MAX_IMPORT_PHOTOS} photos, 10 MB each · one page per photo works best
        </div>
        <div className="flex flex-wrap items-center justify-center gap-2" style={{ marginTop: 16 }}>
          {camera && (
            <button type="button" onClick={onTakePhoto} disabled={full} style={buttonLook} className="disabled:opacity-50" data-testid="bulk-import-camera">
              <Camera size={15} />
              Take photo
            </button>
          )}
          <button type="button" onClick={onPick} disabled={full} style={buttonLook} className="disabled:opacity-50" data-testid="bulk-import-choose">
            <ImagePlus size={15} />
            {camera ? 'Choose from gallery' : 'Choose photos or files'}
          </button>
        </div>
      </div>
      {photos.length > 0 && (
        <div className="flex flex-wrap items-center gap-2" data-testid="bulk-import-photos">
          <span className="text-sm font-semibold text-on-surface mr-1">
            {photos.length} photo{photos.length === 1 ? '' : 's'} added
          </span>
          {photos.map((f, i) => (
            <span key={`${i}-${f.name}-${f.lastModified}`} title={f.name}
              className="inline-flex items-center gap-1.5 pl-2.5 pr-1.5 py-1 rounded-lg border border-outline-variant/50 bg-white text-xs font-semibold text-on-surface">
              <ImageIcon size={13} className="text-primary" />
              Photo {i + 1}
              <button type="button" onClick={() => onRemove(i)} aria-label={`Remove photo ${i + 1}`}
                className="grid place-items-center w-5 h-5 rounded text-outline hover:text-on-surface hover:bg-surface-container-low">
                <X size={12} />
              </button>
            </span>
          ))}
        </div>
      )}
    </div>
  );
}

/** "3 Nov, 12:41 pm" (an import) or "3 Nov" (a purchase's date). */
function whenText(iso: string | null, withTime: boolean): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const day = d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: d.getFullYear() === new Date().getFullYear() ? undefined : 'numeric' });
  return withTime ? `${day}, ${d.toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' })}` : day;
}

/**
 * Asked before a file that looks already imported is imported again (owner, 3 Nov 2026): what it
 * matched and when; Go back closes the import, Continue anyway goes on.
 */
function AlreadyImportedCard({ already: a, stock, onBack, onContinue }: {
  already: AlreadyImported;
  /** A products import: importing again adds the stock again. */
  stock: boolean;
  onBack: () => void;
  onContinue: () => void;
}) {
  const purchase = a.where === 'PURCHASE';
  const title = a.how === 'FILE' ? 'This file was imported before'
    : a.how === 'BILL_NUMBER' ? 'This bill is already in Munim' : 'This bill may already be added';
  const text = a.how === 'FILE'
    ? ''
    : a.how === 'BILL_NUMBER'
      ? purchase ? 'This bill is already saved as a purchase.' : 'A bill with this number was imported before.'
      : 'A bill from this supplier with the same total was added in the last 7 days. Is this the same bill?';
  // What it matched, as label and value rows; only what is known.
  const rows: [string, string][] = [
    ['Supplier', a.supplier ?? ''],
    ['Bill No.', a.invoiceNumber ?? ''],
    ['Total', a.total != null ? `Rs. ${a.total.toLocaleString('en-IN', { maximumFractionDigits: 2 })}` : ''],
    ['Purchase', a.purchaseNumber ?? ''],
    [purchase ? 'Added on' : 'Imported on', whenText(a.when, !purchase)],
    ['By', a.by ?? ''],
  ].filter((r): r is [string, string] => r[1] !== '');
  const FileIcon = a.fileName && /\.(jpe?g|png|webp|heic|heif|gif)$/i.test(a.fileName) ? ImageIcon : FileText;
  return (
    <div role="alertdialog" aria-modal="true" aria-label={title}
      className="w-full max-w-md bg-white"
      style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
      data-testid="bulk-import-already" data-how={a.how}>
      <div className={`flex gap-4 px-6 pt-6 ${text ? 'items-start' : 'items-center'}`}>
        <div className="shrink-0 grid place-items-center"
          style={{ width: 44, height: 44, borderRadius: 12, background: 'var(--accent-soft)', color: 'var(--accent-2)' }}>
          <CopyCheck size={20} />
        </div>
        <div className="flex-1 min-w-0">
          <h3 className="text-lg font-bold text-on-surface m-0">{title}</h3>
          {text && <p className="text-sm text-on-surface-variant mt-1 mb-0">{text}</p>}
        </div>
      </div>
      <div className="mx-6 mt-4 rounded-xl overflow-hidden" style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}>
        {a.fileName && (
          <div className="flex items-center gap-2.5 px-4 py-3" style={{ borderBottom: '1px solid var(--line)' }}>
            <FileIcon size={16} className="shrink-0 text-primary" />
            <span className="min-w-0 truncate text-sm font-semibold text-on-surface" title={a.fileName}>{a.fileName}</span>
          </div>
        )}
        <dl className="m-0 px-4 py-3 grid grid-cols-[auto_1fr] gap-x-6 gap-y-1.5 text-sm">
          {rows.map(([label, value]) => (
            <div key={label} className="contents">
              <dt className="text-on-surface-variant">{label}</dt>
              <dd className="m-0 min-w-0 truncate text-right font-medium text-on-surface tabular-nums" title={value}>{value}</dd>
            </div>
          ))}
        </dl>
      </div>
      {stock && <p className="px-6 mt-3 mb-0 text-xs text-on-surface-variant">Importing it again adds its stock again.</p>}
      <div className="flex gap-3 px-6 py-5">
        <button type="button" onClick={onBack} style={{ ...buttonLook, borderColor: '#c9c4b1', flex: 1, justifyContent: 'center', padding: '12px 16px' }}
          data-testid="bulk-import-already-back">Go back</button>
        <button type="button" onClick={onContinue} className={`${primaryBtn} flex-1 py-3`} data-testid="bulk-import-already-continue">
          Continue anyway
        </button>
      </div>
    </div>
  );
}
