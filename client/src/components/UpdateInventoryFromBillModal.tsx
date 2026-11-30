import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { primaryBtn, savePrintLook, shownError } from './OrderShared';
import {
  Upload,
  X,
  Plus,
  ChevronLeft,
  Loader2,
  ImageIcon,
  Check,
  Search,
  Camera,
} from 'lucide-react';
import { billApi, type ParsedBillItem } from '../services/billApi';
import { categoryApi, productApi } from '../services/productApi';
import { purchaseApi, type NewPurchaseProduct } from '../services/inventoryApi';
import { SupplierSelect } from './SupplierPickerModal';
import { warehouseApi, type Warehouse } from '../services/warehouseApi';
import PaidByToggle, { type PaidBy } from './PaidByToggle';
import type { Product } from '../types';
import SelectMenu from './SelectMenu';
import SuggestInput from './SuggestInput';
import QtyInput from './QtyInput';
import { BOX_UNITS, cleanUnit, formatQty, lineAmount, roundQty } from '../lib/quantity';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { canTakePhoto } from '../lib/camera';
import { supplierApi } from '../services/supplierApi';
import { DOCUMENT_FILES, DOCUMENT_FILES_REFUSED, acceptsFile, billedAmount, type InvoicePrefill } from '../services/importApi';
import ReadingProgress, { USUAL_READ_SECONDS, readDonePause } from './ReadingProgress';
import {
  CELL_BAD, CELL_INPUT, CELL_NEEDS, CELL_OK, CELL_SUGGEST, CellText, MrpCellInput, PriceCellInput, PriceCellNotes, ReviewCell,
  ReviewTableShell, RowNote, RowTickCell,
  ROW_DANGER, ROW_PLAIN, ROW_WARN,
  type ReviewColumn,
} from './ReviewTable';
import { aboveMrpText, mrpLimit, packText, perUnitText } from '../lib/reviewNotes';
import { ownColumns, shownValue, useSavedColumns } from '../lib/columns';
import { OwnColumnCell } from './ListColumns';
import type { ColumnDef } from '../services/columnsApi';

const buttonLook = savePrintLook;

/**
 * The review reads like Products → Bulk Import's (ImportColumnsReview, owner 8 Nov 2026): counts,
 * "From the file", the choices for all products, then one compact table edited in place (owner, 10 Nov
 * 2026: no Edit pencil; each row's product, category, company and godown are picked in the row).
 */
type Step = 'upload' | 'review';

/** A box in the row dialog. */
const DIALOG_INPUT = 'w-full mt-1 px-3 py-2 bg-white rounded-lg text-sm text-on-surface outline-none border border-outline-variant/50 focus:ring-2 focus:ring-primary/20';
/** A control above the table. */
const BAR_INPUT = 'h-8 w-full px-3 rounded-lg bg-surface-container-low text-xs font-semibold text-on-surface outline-none focus:ring-2 focus:ring-primary/20 placeholder:font-normal placeholder:text-outline';
const LABEL = 'block text-[11px] font-semibold text-outline uppercase tracking-[0.05em]';

type ReviewLine = {
  parsedName: string;
  productId: number | null;
  /** The product's name, as matched from the photo or picked. */
  productName: string | null;
  quantity: number;
  /** 0 = no price yet. */
  costPrice: number;
  /**
   * Set while the price is only a suggestion: the photo had no price to read (or the
   * line was added by hand), so costPrice is the product's cost, or 0. Typing a price
   * or confirming the suggestion clears it.
   */
  priceToConfirm: boolean;
  /**
   * A line with no product picked is a new product made with the purchase (owner, 3 Nov 2026:
   * found on the bill, add stock; not found, make the product): its name from the bill, its unit
   * and an optional selling price. The cost is the line's.
   */
  newName: string;
  newUnit: string;
  /** Optional, as typed ('' = none yet). */
  newSelling: string;
  /** Optional, as on Products → Bulk Import ('' = none): a category name (the firm's, or added) and a company. */
  newCategory: string;
  newCompany: string;
  /** The line's MRP as read or typed ('' = none); sent only when above 0. */
  mrp: string;
  /** Left out (its tick): not bought, not made. */
  skipped: boolean;
  /**
   * The bill's own amount for the line, with the quantity and cost it was read with: the line's
   * amount while both are unchanged (its cost is amount ÷ qty to the paisa, so qty × cost can be a
   * few paise off the bill). Absent for a photo's line or one added by hand.
   */
  bill?: { quantity: number; costPrice: number; amount: number };
  /** The godown this line goes into (shops with 2+); starts as "Godown for all products". */
  warehouseId?: number;
  /**
   * An In Munim row's category and company as picked here (undefined = the product's own, unchanged);
   * set on the product when the purchase is saved. A new row's are newCategory and newCompany.
   */
  setCategory?: string;
  setCompany?: string;
  /** Pieces per billed unit when the bill shows a case size (1 CS = 24): the qty shows as "2 CS (48 pcs)". */
  pack?: number;
  /** The bill's name wasn't read with confidence: checked once the name is typed or a product picked. */
  unclearName?: boolean;
  /** The short name the server made from the bill's name (owner, 15 Nov 2026): a new row's name starts with it. */
  shortName?: string;
  /** Bought in a big unit (2 CART of 180, the qty in pieces): its product remembers "1 CART = 180" (15 Nov 2026). */
  caseUnit?: string;
  caseSize?: number;
  /** The loose pieces of a bill line that also had cases ("2 CS + 5 EA": the 5), a line of their own (22 Nov 2026). */
  loose?: boolean;
  /**
   * A bill line in a box unit that never says the pieces in one (owner, 22 Nov 2026: Radhey's "10 BOX"):
   * the bill's unit, its count and its cost for one. Asked once on the line ("BOX of ?"); the answer puts
   * the line in pieces and is saved on the product (caseUnit, caseSize), so later bills fill it themselves.
   */
  billBoxes?: { unit: string; count: number; cost: number };
  /** The pieces in its box came from the product (asked on an earlier bill): "BOX of 12 · saved". */
  boxSaved?: boolean;
  /** The firm's products the line could be (owner, 22 Nov 2026): it asks "Which one?" until one is picked or it's made new. */
  choices?: { id: number; name: string }[];
  /** Matched by part of its name only: it asks to check the product until "It's right" or another is picked. */
  checkMatch?: boolean;
  /** The firm's own Products columns' values read from the bill, by column key (owner, 22 Nov 2026): saved on the product. */
  extra?: Record<string, string>;
};

/** The name a new row starts with: the server's short name, else the bill's name. */
const startName = (l: Pick<ReviewLine, 'parsedName' | 'shortName'>) => (l.shortName?.trim() || l.parsedName.trim());

/**
 * A line whose unclear name is still as read: neither retyped nor matched to a product. The bill's
 * full name is what was unclear, so a short name shown from it still asks to be checked.
 */
const nameUnclear = (l: ReviewLine) => !!l.unclearName && l.productId == null && l.newName.trim() === startName(l);

/** A line two of the firm's products could be, neither picked nor its name retyped (owner, 22 Nov 2026). */
const needsChoice = (l: ReviewLine) => !!l.choices?.length && l.productId == null && l.newName.trim() === startName(l);
/** A line matched by part of its name only ("Maggi" for "MAGGI MASALA-AE-MAGIC"), not checked yet. */
const matchToCheck = (l: ReviewLine) => !!l.checkMatch && l.productId != null;

const round2 = (n: number) => Math.round(n * 100) / 100;

/** A bill line in a box unit whose pieces in one aren't known yet ("BOX of ?", 22 Nov 2026). */
const needsBoxSize = (l: ReviewLine) => !!l.billBoxes && !(l.caseSize && l.caseSize >= 2);

/**
 * The line in pieces once its box holds `n` (2 or more): 10 BOX at 1,800 with 12 in a box is 120 pieces
 * at 150, the box kept for its product (caseUnit, caseSize). None: back to the bill's boxes.
 */
const withBoxSize = (l: ReviewLine, n: number | null, saved = false): ReviewLine => {
  const b = l.billBoxes;
  if (!b) return l;
  const unit = b.unit;
  const amount = l.bill?.amount ?? round2(b.count * b.cost);
  if (n == null || !(n >= 2)) {
    const back = { ...l, quantity: b.count, costPrice: b.cost, caseUnit: undefined, caseSize: undefined, boxSaved: false };
    return {
      ...back,
      ...(l.productId == null && cleanUnit(l.newUnit).toUpperCase() === 'PC' ? { newUnit: unit } : {}),
      ...(l.bill ? { bill: { quantity: b.count, costPrice: b.cost, amount } } : {}),
    };
  }
  const quantity = roundQty(b.count * n);
  const costPrice = b.cost > 0 ? round2(b.cost / n) : l.costPrice;
  return {
    ...l, quantity, costPrice, caseUnit: unit, caseSize: n, boxSaved: saved,
    // A new product is counted in pieces from now on, its box remembered.
    ...(l.productId == null && cleanUnit(l.newUnit).toUpperCase() === unit ? { newUnit: 'PC' } : {}),
    ...(l.bill ? { bill: { quantity, costPrice, amount } } : {}),
  };
};

/**
 * A box line told by its product: one counted in that very unit ("Kit Kat", unit BOX) isn't asked; one
 * that holds "1 BOX = 12" from an earlier bill takes it, marked saved. Any other line is left as it is.
 */
const resolveBox = (l: ReviewLine, p: Product | undefined): ReviewLine => {
  const b = l.billBoxes;
  if (!b || !p || l.productId !== p.id || (l.caseSize && !l.boxSaved)) return l;
  if (cleanUnit(p.unit).toUpperCase() === b.unit) {
    const { billBoxes: _b, ...rest } = withBoxSize(l, null);
    void _b;
    return rest;
  }
  const size = Number(p.packSize ?? 0);
  if ((p.packUnit ?? '').trim().toUpperCase() === b.unit && size >= 2) return withBoxSize(l, size, true);
  return l;
};

/** A line still needs its price from the user: an unconfirmed suggestion, or none at all. */
const needsPrice = (l: ReviewLine) => l.priceToConfirm || l.costPrice <= 0;
/** The bill's amount for a line whose quantity and cost are still as read; null otherwise. */
const billedOf = (l: ReviewLine): number | null =>
  l.bill && l.bill.quantity === l.quantity && l.bill.costPrice === l.costPrice ? l.bill.amount : null;
/** A line's amount: the bill's own while its quantity and cost are as read, else qty × cost. */
const amountOf = (l: ReviewLine): number => billedOf(l) ?? lineAmount(l.quantity, l.costPrice);
/** A line making a new product: none picked, and not left out. */
/** A line bought: a product (picked, or new with a name), a quantity, not left out. */
const isReady = (l: ReviewLine) => !l.skipped && l.quantity > 0 && (l.productId != null || l.newName.trim() !== '')
  && !nameUnclear(l) && !needsChoice(l) && !matchToCheck(l) && !needsBoxSize(l);
/** A line added by hand (no bill text): its X takes it away rather than leaving it out. */
const byHand = (l: ReviewLine) => !l.parsedName;
/** The MRP sent with a line: a number above 0, else none. */
const mrpOf = (l: ReviewLine): number | undefined => {
  const n = Number(l.mrp);
  return Number.isFinite(n) && n > 0 ? n : undefined;
};
/** A line with an MRP (owner, 13 Nov 2026): one typed or read above 0, or its product's own in Munim.
 *  A product not looked up yet counts as none until it is. */
const hasMrp = (l: ReviewLine, known: Map<number, Product>): boolean => {
  if (mrpOf(l) != null) return true;
  if (l.productId == null) return false;
  const own = known.get(l.productId)?.mrp;
  return own != null && own > 0;
};
/** The MRP a line is held to: typed or read, else its product's own in Munim; 0 = none. */
const mrpFor = (l: ReviewLine, known: Map<number, Product>): number =>
  mrpOf(l) ?? (l.productId != null ? known.get(l.productId)?.mrp ?? 0 : 0);
/** The sale price a line ends with: typed, else its product's own in Munim; 0 = none. */
const saleFor = (l: ReviewLine, known: Map<number, Product>): number => {
  const typed = Number(l.newSelling);
  if (Number.isFinite(typed) && typed > 0) return typed;
  return l.productId != null ? known.get(l.productId)?.sellingPrice ?? 0 : 0;
};
/** Every product going in needs a sale price (owner, 14 Nov 2026): typed, or its own in Munim. */
const noSale = (l: ReviewLine, known: Map<number, Product>): boolean => !(saleFor(l, known) > 0);
/** The unit a line is billed in (its pack's "per CS"): the bill's, else its product's. */
const unitFor = (l: ReviewLine, known: Map<number, Product>): string =>
  l.newUnit.trim() || (l.productId != null ? known.get(l.productId)?.unit : '') || 'CS';
/**
 * A line's sale and cost price above its MRP, counted per piece (owner, 14 Nov 2026): a line billed in
 * cases of `pack` may go up to MRP × pack a case. Null when within it, or no MRP yet.
 */
const aboveOf = (l: ReviewLine, known: Map<number, Product>): { sale: string | null; cost: string | null } => {
  const mrp = mrpFor(l, known);
  const unit = unitFor(l, known);
  return {
    sale: aboveMrpText(saleFor(l, known), mrp, l.pack, unit),
    // A box line not told its pieces yet: its cost is a box's, held to the MRP once it's in pieces.
    cost: needsBoxSize(l) ? null : aboveMrpText(l.costPrice, mrp, l.pack, unit),
  };
};
const isAbove = (l: ReviewLine, known: Map<number, Product>): boolean => {
  const a = aboveOf(l, known);
  return !!a.sale || !!a.cost;
};
/** The new product a line makes. */
const newProductOf = (l: ReviewLine): NewPurchaseProduct => {
  const selling = Number(l.newSelling);
  return {
    name: l.newName.trim().replace(/\s+/g, ' '),
    unit: l.newUnit.trim() || undefined,
    sellingPrice: selling > 0 ? selling : undefined,
    category: l.newCategory.trim().replace(/\s+/g, ' ') || undefined,
    company: l.newCompany.trim().replace(/\s+/g, ' ') || undefined,
  };
};
/** A line read from a bill, matched or (no product) new: its name, unit, cost and MRP from the bill. */
const lineFromBill = (parsedName: string, productId: number | null, productName: string | null, quantity: number,
  costPrice: number, priceToConfirm: boolean, unit?: string | null, mrp?: number | null, amount?: number | null,
  pack?: number | null, shortName?: string | null, caseUnit?: string | null, caseSize?: number | null): ReviewLine => {
  const billed = priceToConfirm ? null : billedAmount(quantity, costPrice, amount);
  return {
    parsedName,
    productId,
    productName: productId != null ? productName : null,
    quantity,
    costPrice,
    priceToConfirm,
    // A new product's name starts with the server's short name, when it made one (owner, 15 Nov 2026).
    newName: shortName?.trim() || parsedName.trim(),
    newUnit: unit?.trim() || 'PC',
    newSelling: '',
    newCategory: '',
    newCompany: '',
    mrp: mrp != null && mrp > 0 ? String(mrp) : '',
    skipped: false,
    ...(billed != null ? { bill: { quantity, costPrice, amount: billed } } : {}),
    ...(pack != null && pack > 1 ? { pack } : {}),
    ...(shortName?.trim() ? { shortName: shortName.trim() } : {}),
    ...(caseUnit?.trim() && caseSize != null && caseSize >= 2 ? { caseUnit: caseUnit.trim(), caseSize } : {}),
  };
};
/** A product picked for a line: a price read or typed stays; one still to be settled follows the product's cost (never its selling price). */
const withProduct = (l: ReviewLine, prod: Product): ReviewLine => resolveBox(withProductOnly(l, prod), prod);
const withProductOnly = (l: ReviewLine, prod: Product): ReviewLine => (needsPrice(l)
  ? { ...l, productId: prod.id, productName: prod.name, costPrice: prod.costPrice && prod.costPrice > 0 ? prod.costPrice : 0, priceToConfirm: true,
    choices: undefined, checkMatch: false }
  : { ...l, productId: prod.id, productName: prod.name, choices: undefined, checkMatch: false });

/** A price in a table cell, or a dash for none. */
const priceText = (n: number | null | undefined) => (n != null && n > 0 ? n.toLocaleString('en-IN') : '—');

const rs = (n: number) => `Rs. ${n.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

interface Props {
  open: boolean;
  onClose: () => void;
  /** Called after a successful Purchase is created so the parent can refresh stock. */
  onSuccess: () => void;
  /**
   * An invoice already read (Purchases → Bulk Import, owner 3 Nov 2026): the dialog opens on the
   * review with its lines, the invoice number filled in and its supplier picked when Munim has one
   * by that name.
   */
  prefill?: InvoicePrefill | null;
  /**
   * Inventory's import (owner, 7 Nov 2026): a supplier the invoice names that Munim doesn't have yet
   * is added when the purchase is saved, so it needn't be picked by hand. Off on Purchases.
   */
  addNewSupplier?: boolean;
  /**
   * Read again: the same file read anew by the AI, back to this review. A file's reading is kept and
   * shown again here and on Products alike (owner, 15 Nov 2026); this asks for a new one.
   */
  onReadAgain?: () => void;
}

/** The server's words for a failed call (`message` first when `messageFirst`), else the app's own (shownError), else `fallback`. */
function failure(err: unknown, fallback: string, messageFirst = false): string {
  const data = (err as { response?: { data?: { error?: string; message?: string } } } | null)?.response?.data;
  return (messageFirst ? data?.message || data?.error : data?.error || data?.message) || shownError(err, fallback);
}

/** Names compared as written: case, spaces and dots aside. */
const sameName = (a: string, b: string) => {
  const norm = (x: string) => x.toLowerCase().replace(/[.\s]+/g, ' ').trim();
  return norm(a) === norm(b);
};

export default function UpdateInventoryFromBillModal({ open, onClose, onSuccess, prefill = null, addNewSupplier = false, onReadAgain }: Props) {
  const shopId = usePageFirmId();
  const [step, setStep] = useState<Step>('upload');
  const [parsing, setParsing] = useState(false);
  // The bill read: its bar shown full for a moment before the review.
  const [parsed, setParsed] = useState(false);
  const [parseError, setParseError] = useState<string | null>(null);

  const [lines, setLines] = useState<ReviewLine[]>([]);
  // The firm's own Products columns (owner, 22 Nov 2026): read from each bill, shown in the review to check.
  const savedColumns = useSavedColumns();
  const ownCols = ownColumns(savedColumns?.products);
  /** The row dialog (a row's pencil, or Add product): the line's index (null = a new line) and its draft. */
  const [dialog, setDialog] = useState<{ idx: number | null; line: ReviewLine } | null>(null);

  const [supplierId, setSupplierId] = useState<number | undefined>();
  // The invoice's supplier when Munim has none by that name (addNewSupplier): added on save.
  const [newSupplier, setNewSupplier] = useState<string | null>(null);
  const [paidAmount, setPaidAmount] = useState<string>('');
  // The bill's grand total, as read or typed: what the purchase and the supplier's due come to
  // (owner, 15 Nov 2026: only the bill's total matters; empty is the items' total).
  const [billTotalText, setBillTotalText] = useState<string>('');
  const [paidBy, setPaidBy] = useState<PaidBy>('CASH');
  const [supplierReference, setSupplierReference] = useState('');
  // Which warehouse the goods go into — asked every time when the shop has 2+.
  const [warehouses, setWarehouses] = useState<Warehouse[]>([]);
  const [warehouseId, setWarehouseId] = useState<number | undefined>();
  const needsWarehouse = warehouses.length > 1;
  // The firm's companies and categories, offered as a new product's are typed (as on Products).
  const [companies, setCompanies] = useState<string[]>([]);
  const [categories, setCategories] = useState<string[]>([]);
  // "Company for all rows": what's typed, and what was applied to the new rows (null = none).
  const [allCompany, setAllCompany] = useState('');
  const [companyForAll, setCompanyForAll] = useState<string | null>(null);
  // The In Munim rows' products (category, company, sale price shown read only), by id; the ids asked for.
  const [known, setKnown] = useState<Map<number, Product>>(() => new Map());
  const asked = useRef<Set<number>>(new Set());

  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);

  const fileInputRef = useRef<HTMLInputElement | null>(null);
  // Take photo (phones and tablets): the rear camera, then the same reading as a chosen photo.
  const cameraInputRef = useRef<HTMLInputElement | null>(null);
  const camera = canTakePhoto();

  // Reset when the modal closes; load lookups when it opens.
  useEffect(() => {
    if (!open) {
      setStep('upload');
      setParseError(null);
      setLines([]);
      setDialog(null);
      setSupplierId(undefined);
      setNewSupplier(null);
      setPaidAmount('');
      setBillTotalText('');
      setPaidBy('CASH');
      setSupplierReference('');
      setWarehouseId(undefined);
      setSubmitError(null);
      setAllCompany('');
      setCompanyForAll(null);
      setKnown(new Map());
      asked.current = new Set();
      return;
    }
    // Products are searched for on each line (ProductSearch), suppliers in the supplier picker;
    // what's still loading stops when it closes.
    const controller = new AbortController();
    const { signal } = controller;
    // Goods arrive at a godown; loose stock is moved into the Shop with a transfer.
    warehouseApi.getAll(signal)
      .then((res) => setWarehouses(res.data.filter((w) => w.active && (!w.isShop || w.isDefault))))
      .catch(() => { /* optional — falls back to the default warehouse */ });
    productApi.companies().then((res) => { if (!signal.aborted) setCompanies(res.data); }).catch(() => { /* typed only */ });
    categoryApi.getAll().then((res) => { if (!signal.aborted) setCategories(res.data.map((c) => c.name)); }).catch(() => { /* typed only */ });
    return () => controller.abort();
  }, [open]);

  // The products of the In Munim rows, looked up by id (100 at a time), each once.
  useEffect(() => {
    if (!open) return;
    const ids = [...new Set(lines.map((l) => l.productId))]
      .filter((id): id is number => id != null && !asked.current.has(id));
    for (let at = 0; at < ids.length; at += 100) {
      const some = ids.slice(at, at + 100);
      some.forEach((id) => asked.current.add(id));
      productApi.getAll(0, some.length, { ids: some })
        .then((res) => {
          setKnown((m) => {
            const next = new Map(m);
            res.data.content.forEach((prod) => next.set(prod.id, prod));
            return next;
          });
          // A box line whose product knows its box ("1 BOX = 12"), or is counted in boxes: not asked.
          const byId = new Map(res.data.content.map((prod) => [prod.id, prod]));
          setLines((ls) => ls.map((l) => (l.productId != null && byId.has(l.productId) ? resolveBox(l, byId.get(l.productId)) : l)));
        })
        .catch(() => { /* shown as a dash */ });
    }
  }, [open, lines]);

  // An invoice already read: straight to its review. Its supplier is the one the server matched by
  // GSTIN, mobile or name (12 Nov 2026); else looked up by name here (one exact match is picked;
  // otherwise the owner picks, with the invoice's name shown).
  useEffect(() => {
    if (!open || !prefill) return;
    const read = prefill.lines.map((l) => ({
      ...lineFromBill(l.parsedName, l.productId, l.productName,
        roundQty(l.quantity), l.costPrice, l.costPrice <= 0, l.unit, l.mrp, l.amount, l.pack, l.shortName, l.caseUnit, l.caseSize),
      ...(l.unclearName ? { unclearName: true } : {}),
      ...(l.choices?.length ? { choices: l.choices } : {}),
      ...(l.loose ? { loose: true } : {}),
      // A box line with no pieces in one (Radhey's "10 BOX"): asked once on the line (22 Nov 2026).
      ...(!l.loose && !l.caseUnit && l.quantity > 0 && BOX_UNITS.has(cleanUnit(l.unit).toUpperCase())
        ? { billBoxes: { unit: cleanUnit(l.unit).toUpperCase(), count: roundQty(l.quantity), cost: l.costPrice } } : {}),
      ...(l.checkMatch ? { checkMatch: true } : {}),
      ...(l.extra && Object.keys(l.extra).length ? { extra: l.extra } : {}),
    }));
    setLines(read);
    setBillTotalText(prefill.total != null && prefill.total > 0 ? prefill.total.toFixed(2) : '');
    setSupplierReference(prefill.invoiceNumber ?? '');
    setStep('review');
    if (prefill.supplierMatch) {
      const matched = prefill.supplierMatch.id;
      setSupplierId((id) => id ?? matched);
      return;
    }
    const name = prefill.supplier?.trim();
    if (!name) return;
    const controller = new AbortController();
    supplierApi.list(0, 10, name, controller.signal)
      .then((res) => {
        const found = res.data.content.filter((sup) => sameName(sup.name, name));
        if (found.length === 1) setSupplierId((id) => id ?? found[0].id);
        else if (found.length === 0 && addNewSupplier) setNewSupplier(name);
      })
      .catch(() => { /* the owner picks the supplier */ });
    return () => controller.abort();
  }, [open, prefill, addNewSupplier]);

  // Body scroll lock + Esc to close (the row dialog takes Esc while it's open).
  const dialogOpen = dialog != null;
  useEffect(() => {
    if (!open) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !submitting && !parsing && !dialogOpen) onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => {
      document.body.style.overflow = prev;
      window.removeEventListener('keydown', onKey);
    };
  }, [open, submitting, parsing, dialogOpen, onClose]);

  if (!open) return null;

  // Every line not left out is bought: its product (matched or picked), or a new one made from
  // the bill's name. It needs a quantity and a price the user has seen: read from the photo,
  // typed, or a suggested product cost they confirmed. So the total and due count real prices only.
  const keptLines = lines.filter((l) => !l.skipped);
  const wantedLines = keptLines.filter(isReady);
  const unreadyLines = keptLines.filter((l) => !isReady(l));
  const unclearLines = keptLines.filter(nameUnclear);
  const choiceLines = keptLines.filter(needsChoice);
  const boxLines = keptLines.filter(needsBoxSize);
  const checkLines = keptLines.filter(matchToCheck);
  // A cost isn't needed (owner, 19 Nov 2026): a line with none comes in at Rs 0, and its product keeps
  // no cost price (never Rs 0).
  const validReviewLines = wantedLines;
  // Every product going in needs an MRP: read, typed, or its own in Munim (owner, 13 Nov 2026).
  const noMrpLines = wantedLines.filter((l) => !hasMrp(l, known));
  // And a sale price, and neither price above the MRP (per piece) (owner, 14 Nov 2026).
  const noSaleLines = wantedLines.filter((l) => noSale(l, known));
  const aboveLines = wantedLines.filter((l) => isAbove(l, known));
  const linesOk = validReviewLines.length > 0 && unreadyLines.length === 0
    && noMrpLines.length === 0 && noSaleLines.length === 0 && aboveLines.length === 0;
  const skippedCount = lines.length - keptLines.length;
  // New products, each once: a bill line's cases and its loose pieces are one product (22 Nov 2026).
  const newCount = new Set(keptLines.filter((l) => l.productId == null).map((l) => `${l.newName.trim().toLowerCase()}|${l.mrp}`)).size;
  const existingCount = new Set(keptLines.filter((l) => l.productId != null).map((l) => l.productId)).size;
  // Every ticked row needs its godown when the shop has 2+.
  const ungodowned = needsWarehouse ? wantedLines.filter((l) => l.warehouseId == null).length : 0;
  const canSave = linesOk && (!!supplierId || !!newSupplier) && ungodowned === 0;

  // Each line's bill amount while it's as read (13 paise off on DDS 2289 as qty × cost), added up
  // in paise so the sum carries no float noise.
  const totalCost = validReviewLines.reduce((s, l) => s + Math.round(amountOf(l) * 100), 0) / 100;
  // The bill's total; the gap to the items' (its discounts, tax, carting, round-off) goes with the
  // purchase as its other charges, so the purchase and the due are the bill's total.
  const typedTotal = Math.round((parseFloat(billTotalText) || 0) * 100) / 100;
  const billTotal = typedTotal > 0 ? typedTotal : totalCost;
  const charges = Math.round((billTotal - totalCost) * 100) / 100;
  const paid = parseFloat(paidAmount) || 0;
  const due = Math.max(0, billTotal - paid);

  // What still stops the save, first thing first.
  const footerNote = step !== 'review' || lines.length === 0 ? null
    : noMrpLines.length > 0 ? `Type the MRP for ${noMrpLines.length} item${noMrpLines.length === 1 ? '' : 's'} to save.`
      : noSaleLines.length > 0 ? `Type the sale price for ${noSaleLines.length} item${noSaleLines.length === 1 ? '' : 's'} to save.`
      : aboveLines.length > 0 ? `Sale or cost price is above the MRP on ${aboveLines.length} item${aboveLines.length === 1 ? '' : 's'}.`
      : boxLines.length > 0 ? (boxLines.length === 1
        ? `Type the pieces in 1 ${boxLines[0].billBoxes!.unit} of ${boxLines[0].productName ?? boxLines[0].newName}: tap "${boxLines[0].billBoxes!.unit} of ?".`
        : `Type the pieces in a box on ${boxLines.length} lines: tap their "… of ?".`)
      : choiceLines.length > 0 ? `Pick the product on ${choiceLines.length} line${choiceLines.length === 1 ? '' : 's'}: more than one in Munim could be it.`
      : checkLines.length > 0 ? `Check the product on ${checkLines.length} line${checkLines.length === 1 ? '' : 's'}: matched by part of the name.`
      : unclearLines.length > 0 ? `Check the name on ${unclearLines.length} line${unclearLines.length === 1 ? '' : 's'}: it wasn't clear on the bill.`
      : unreadyLines.length > 0 ? `${unreadyLines.length} line${unreadyLines.length === 1 ? ' needs' : 's need'} a product name and a quantity.`
        : validReviewLines.length === 0 ? 'Nothing left to save.'
          : !supplierId && !newSupplier ? 'Pick a supplier to save.'
            : ungodowned > 0 ? `Pick the godown for ${ungodowned} row${ungodowned === 1 ? '' : 's'} (or Godown for all products).` : null;

  const headerBits = prefill ? [
    prefill.supplier, prefill.invoiceNumber && `No. ${prefill.invoiceNumber}`, prefill.date,
    prefill.total != null && `Total Rs. ${prefill.total.toLocaleString('en-IN', { minimumFractionDigits: 2 })}`,
  ].filter(Boolean) as string[] : [];

  const handleFile = async (file: File) => {
    // A photo, or a PDF, Excel or CSV file of the bill: the server reads any of them.
    if (!acceptsFile(file, DOCUMENT_FILES)) {
      setParseError(DOCUMENT_FILES_REFUSED);
      if (fileInputRef.current) fileInputRef.current.value = '';
      return;
    }
    setParsing(true);
    setParsed(false);
    setParseError(null);
    try {
      const res = await billApi.parseImage(file);
      const items: ParsedBillItem[] = res.data ?? [];
      if (items.length === 0) {
        setParseError('No line items detected. Try a clearer photo, or the bill as a PDF or Excel file.');
        return;
      }
      setParsed(true);
      await readDonePause();
      setLines(
        items.map((p) => {
          // No price on the photo: start from the product's cost (the server's suggestion),
          // marked as such, never as if it had been read. No product matched: a new one.
          const read = Number(p.unitPrice) || 0;
          const line = lineFromBill(p.parsedName ?? '', p.productId ?? null, p.matchedName,
            roundQty(Number(p.quantity) || 0) || 1, read > 0 ? read : Number(p.suggestedUnitPrice) || 0, read <= 0);
          // A company and godown already picked for all products stay on a bill read again (Back, then another photo).
          return { ...line, newCompany: companyForAll ?? '', warehouseId };
        }),
      );
      setStep('review');
    } catch (err) {
      console.error('parseImage failed:', err);
      setParseError(failure(err, "Couldn't read the bill."));
    } finally {
      setParsing(false);
      setParsed(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
      if (cameraInputRef.current) cameraInputRef.current.value = '';
    }
  };

  const updateLine = (idx: number, patch: Partial<ReviewLine>) =>
    setLines((prev) => prev.map((l, i) => (i === idx ? { ...l, ...patch } : l)));

  // The tick leaves a bill's line out (ticking it again brings it back); a line added by hand just goes.
  const removeLine = (idx: number) =>
    setLines((prev) => prev.flatMap((l, i) => (i !== idx ? [l] : byHand(l) ? [] : [{ ...l, skipped: !l.skipped }])));

  /** A product picked for a row (its item name, or Add product): its details shown on the row. */
  const rememberProduct = (prod: Product) => {
    asked.current.add(prod.id);
    setKnown((m) => new Map(m).set(prod.id, prod));
  };
  /**
   * "Company for all products": set on every row, a row's own company giving way (an In Munim row's
   * product takes it when saved; cleared, it goes back to its own). A row can then be changed on its
   * own. Applied when picked, on Enter or on leaving the box.
   */
  const applyCompanyForAll = (value: string) => {
    const v = value.trim().replace(/\s+/g, ' ').slice(0, 100) || null;
    if (v === companyForAll) return;
    setCompanyForAll(v);
    setLines((prev) => prev.map((l) => ({ ...l, newCompany: v ?? '', setCompany: v ?? undefined })));
  };
  /** "Godown for all products": set on every row; a row can then be changed on its own. */
  const applyGodownForAll = (id: number | undefined) => {
    setWarehouseId(id);
    setLines((prev) => prev.map((l) => ({ ...l, warehouseId: id })));
  };

  const openAdd = () => setDialog({ idx: null, line: { ...lineFromBill('', null, null, 1, 0, true), newCompany: companyForAll ?? '', warehouseId } });
  const saveDialog = (line: ReviewLine) => {
    if (!dialog) return;
    const at = dialog.idx;
    setLines((prev) => (at == null ? [...prev, line] : prev.map((l, i) => (i === at ? line : l))));
    setDialog(null);
  };

  const handleSubmit = async () => {
    if (noMrpLines.length > 0) {
      setSubmitError(`Type the MRP for ${noMrpLines.length} item${noMrpLines.length === 1 ? '' : 's'} to save.`);
      return;
    }
    if (noSaleLines.length > 0) {
      setSubmitError(`Type the sale price for ${noSaleLines.length} item${noSaleLines.length === 1 ? '' : 's'} to save.`);
      return;
    }
    if (aboveLines.length > 0) {
      setSubmitError(`Sale or cost price is above the MRP on ${aboveLines.length} item${aboveLines.length === 1 ? '' : 's'}.`);
      return;
    }
    if (unreadyLines.length > 0) {
      setSubmitError('Give every line a product (or a new product\'s name) and a quantity, or leave it out.');
      return;
    }
    if (!supplierId && !newSupplier) {
      setSubmitError('Pick a supplier to proceed.');
      return;
    }
    if (ungodowned > 0) {
      setSubmitError('Pick the godown for every ticked row.');
      return;
    }
    setSubmitting(true);
    setSubmitError(null);
    try {
      // A new supplier from the invoice is added first; kept picked, so a retry doesn't add it twice.
      let sellerId = supplierId;
      if (!sellerId && newSupplier) {
        // With the bill's GSTIN and mobile, so its next bill finds this supplier by them.
        sellerId = (await supplierApi.create({
          name: newSupplier,
          gstin: prefill?.supplierGstin ?? undefined,
          phone: prefill?.supplierMobile ?? undefined,
        })).data.id;
        setSupplierId(sellerId);
        setNewSupplier(null);
      }
      if (!sellerId) return;
      const body = {
        supplierId: sellerId,
        // Each line's MRP goes with it when it's above 0 (set on the product).
        // Each line's godown goes with it; an In Munim row's category and company when changed here.
        items: validReviewLines.map((l) => {
          const mrp = mrpOf(l);
          const godown = needsWarehouse && l.warehouseId != null ? { warehouseId: l.warehouseId } : {};
          // The bill's line amount, so the purchase's total is the bill's to the paisa.
          const billed = billedOf(l);
          const amount = billed != null ? { amount: billed } : {};
          // Pieces per billed unit (2+), so the server checks the prices against the MRP per piece.
          const pack = l.pack != null && l.pack >= 2 ? { pack: l.pack } : {};
          // The big unit it was bought in: kept on its product when it has none ("1 CART = 180").
          const big = l.caseUnit && l.caseSize ? { caseUnit: l.caseUnit, caseSize: l.caseSize } : {};
          // The firm's own columns' values from the bill (owner, 22 Nov 2026): the product keeps the rest.
          const own = l.extra && Object.values(l.extra).some((x) => x.trim()) ? { extra: l.extra } : {};
          if (l.productId == null) {
            return { newProduct: newProductOf(l), quantity: l.quantity, ...(l.costPrice > 0 ? { costPrice: l.costPrice } : {}), ...(mrp ? { mrp } : {}), ...godown, ...amount,
              ...pack, ...big, ...own };
          }
          const prod = known.get(l.productId);
          const category = l.setCategory?.trim().replace(/\s+/g, ' ');
          const company = l.setCompany?.trim().replace(/\s+/g, ' ');
          return {
            productId: l.productId, quantity: l.quantity, ...(l.costPrice > 0 ? { costPrice: l.costPrice } : {}), ...(mrp ? { mrp } : {}),
            ...(Number(l.newSelling) > 0 ? { sellingPrice: Number(l.newSelling) } : {}),
            ...(category && category !== (prod?.categoryName ?? '') ? { category } : {}),
            ...(company && company !== (prod?.company ?? '') ? { company } : {}),
            ...godown,
            ...amount,
            ...pack,
            ...big,
            ...own,
          };
        }),
        paidAmount: paid > 0 ? paid : undefined,
        otherCharges: charges !== 0 ? charges : undefined,
        paymentMode: paid > 0 ? paidBy : undefined,
        supplierReference: supplierReference.trim() || undefined,
        warehouseId: needsWarehouse ? warehouseId ?? validReviewLines[0]?.warehouseId : undefined,
      };
      // Same purchase retried (e.g. the reply was lost) → same id → no duplicate purchase.
      await purchaseApi.create({ ...body, clientRequestId: saveRequestId(shopId, 'purchase-photo', body) });
      clearSaveRequestId(shopId, 'purchase-photo');
      onSuccess();
      onClose();
    } catch (err) {
      console.error('Failed to create purchase:', err);
      setSubmitError(failure(err, "Couldn't update inventory. Please try again.", true));
    } finally {
      setSubmitting(false);
    }
  };

  const review = step === 'review';
  return (
    <div
      role="dialog"
      aria-modal="true"
      onMouseDown={() => !submitting && !parsing && !review && onClose()}
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 60,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 12,
        background: 'rgba(41, 38, 27, 0.35)',
        backdropFilter: 'blur(8px)',
        WebkitBackdropFilter: 'blur(8px)',
        animation: 'fadeIn 0.18s ease-out',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className={`bg-white rounded-2xl w-full min-w-0 flex flex-col overflow-hidden ${review ? 'max-w-6xl' : 'max-w-2xl'}`}
        style={{
          maxHeight: 'calc(100dvh - 24px)',
          boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
        }}
        data-testid="inventory-bill-sheet"
      >
        {/* Header and its two steps, as Bulk Import's */}
        <div className="px-5 sm:px-7 pt-5 sm:pt-6 pb-4 border-b border-outline-variant/40">
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0">
              <h3 className="text-xl font-extrabold text-on-surface tracking-tight m-0">Update Inventory from Bill</h3>
              <p className="text-sm text-on-surface-variant mt-1 m-0">
                {review ? `Review ${lines.length} item${lines.length === 1 ? '' : 's'}: check each line, pick the supplier, then save the purchase.`
                  : 'A photo or file of the supplier\'s bill: its lines are read for you.'}
              </p>
            </div>
            <button
              type="button"
              onClick={() => !submitting && !parsing && onClose()}
              className="text-outline hover:text-on-surface shrink-0"
              aria-label="Close"
            >
              <X size={20} />
            </button>
          </div>
          <ol className="flex flex-wrap items-center gap-2 mt-4 text-sm m-0 p-0 list-none">
            {['Choose a photo or file', 'Check and save'].map((label, i) => {
              const at = review ? 1 : 0;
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

        {/* Body: the upload, or the review */}
        <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain px-5 sm:px-7 py-5 space-y-4">
          {step === 'upload' && (
            <UploadStep
              parsing={parsing}
              parsed={parsed}
              parseError={parseError}
              onPick={() => fileInputRef.current?.click()}
              onTakePhoto={camera ? () => cameraInputRef.current?.click() : undefined}
              onDrop={handleFile}
            />
          )}

          {review && (
            <>
              {/* Counts, and what the file is */}
              <div>
                <div className="text-base font-extrabold text-on-surface">
                  {newCount} new · {existingCount} in Munim{skippedCount > 0 ? ` · ${skippedCount} left out` : ''}
                </div>
                {prefill && <div className="text-xs text-outline mt-1 break-words">{prefill.fileName}</div>}
              </div>
              {headerBits.length > 0 && (
                <div className="text-xs text-on-surface-variant break-words" data-testid="inventory-invoice-from">
                  <span className="font-semibold">From the file: </span>
                  {headerBits.join(' · ')}
                </div>
              )}
              {prefill && prefill.more > 0 && (
                <div className="text-xs text-amber-800 -mt-2">
                  {prefill.more} more line{prefill.more === 1 ? '' : 's'} on the invoice {prefill.more === 1 ? 'isn\'t' : 'aren\'t'} here: add {prefill.more === 1 ? 'it' : 'them'} with Add product.
                </div>
              )}

              {/* For the whole purchase: the supplier, godown, paid now and invoice number; Add product at the end */}
              <div className="grid grid-cols-2 sm:flex sm:flex-wrap sm:items-end gap-2 sm:gap-3">
                <div className="col-span-2 flex flex-col gap-1 min-w-0 sm:w-56">
                  <span className="text-xs font-semibold text-outline">Supplier</span>
                  <SupplierSelect
                    value={supplierId}
                    onChange={setSupplierId}
                    placeholder={newSupplier && supplierId == null ? `${newSupplier} (new)` : 'Select supplier…'}
                    ariaLabel="Select supplier"
                    buttonClassName="h-8 w-full px-3 rounded-lg bg-surface-container-low text-xs font-semibold text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                  />
                </div>
                {/* Phones: godown and company side by side (owner, 16 Nov 2026); company alone takes the row. */}
                {needsWarehouse && (
                  <div className="flex flex-col gap-1 min-w-0 sm:w-44">
                    <span className="text-xs font-semibold text-outline">Godown for all products</span>
                    <div className="min-w-0 [&>button]:w-full" data-testid="inventory-bill-godown">
                      <SelectMenu
                        value={warehouseId != null ? String(warehouseId) : ''}
                        options={[
                          { value: '', label: 'Select godown…' },
                          ...warehouses.map((w) => ({ value: String(w.id), label: w.isDefault ? `${w.name} (main)` : w.name })),
                        ]}
                        onChange={(v) => applyGodownForAll(v ? Number(v) : undefined)}
                        compact
                        ariaLabel="Godown for all products"
                        buttonClassName="h-8 px-3 rounded-lg bg-surface-container-low text-xs font-semibold text-on-surface"
                      />
                    </div>
                  </div>
                )}
                {/* Company only, as on Products: a bill's products are one company's, their categories differ. */}
                <div className={`${needsWarehouse ? '' : 'col-span-2 '}sm:col-span-1 flex flex-col gap-1 min-w-0 sm:w-44`}>
                  <span className="text-xs font-semibold text-outline">Company for all products</span>
                  <SuggestInput
                    value={allCompany}
                    onChange={setAllCompany}
                    onPick={applyCompanyForAll}
                    options={companies}
                    placeholder="Pick or add a company"
                    ariaLabel="Company for all products"
                    testId="inventory-bill-all-company"
                    className={BAR_INPUT}
                  />
                </div>
                <label className="flex flex-col gap-1 min-w-0 sm:w-32">
                  <span className="text-xs font-semibold text-outline">Bill total (Rs.)</span>
                  <input type="number" min={0} step={0.01} inputMode="decimal" value={billTotalText}
                    onChange={(e) => setBillTotalText(e.target.value)} placeholder={totalCost > 0 ? totalCost.toFixed(2) : '0'}
                    aria-label="Bill total" title="The bill's final total: the purchase and the supplier's due"
                    data-testid="inventory-bill-total" className={BAR_INPUT} />
                </label>
                <label className="flex flex-col gap-1 min-w-0 sm:w-32">
                  <span className="text-xs font-semibold text-outline">Paid now (Rs.)</span>
                  <input type="number" min={0} step={0.01} inputMode="decimal" value={paidAmount}
                    onChange={(e) => setPaidAmount(e.target.value)} placeholder="0" aria-label="Paid now" className={BAR_INPUT} />
                </label>
                <label className="flex flex-col gap-1 min-w-0 sm:w-36">
                  <span className="text-xs font-semibold text-outline">Supplier invoice #</span>
                  <input type="text" value={supplierReference} onChange={(e) => setSupplierReference(e.target.value)}
                    placeholder="Optional" aria-label="Supplier invoice number" className={BAR_INPUT} />
                </label>
                <button type="button" onClick={openAdd} disabled={submitting} data-testid="inventory-bill-add-row"
                  className="col-span-2 sm:col-span-1 self-end sm:ml-auto h-8 inline-flex items-center justify-center gap-1.5 px-3 rounded-lg border border-outline-variant/50 text-xs font-semibold text-primary hover:bg-primary/5 disabled:opacity-50">
                  <Plus size={14} />Add product
                </button>
              </div>
              {paid > 0 && (
                <div className="flex flex-wrap items-center gap-2 -mt-1">
                  <span className="text-xs font-semibold text-outline">Paid by</span>
                  <PaidByToggle value={paidBy} onChange={setPaidBy} />
                </div>
              )}
              {prefill?.supplierMatch && prefill.supplierMatch.matchedBy !== 'NAME' && supplierId === prefill.supplierMatch.id && (
                <div className="text-[11px] text-on-surface-variant -mt-2">Found by the bill’s {prefill.supplierMatch.matchedBy === 'GSTIN' ? 'GSTIN' : 'mobile number'}.</div>
              )}
              {newSupplier && supplierId == null && (
                <div className="text-[11px] text-on-surface-variant -mt-2">“{newSupplier}” from the invoice is new: it’s added as a supplier when you save, or pick another.</div>
              )}
              {prefill?.supplier && supplierId == null && !newSupplier && (
                <div className="text-[11px] text-amber-800 -mt-2">The invoice says “{prefill.supplier}”: pick that supplier, or add them on the Suppliers page.</div>
              )}
              <div className="text-[11px] text-outline -mt-2">Wrong match? Tap the item name to pick another product, or make it a new one. Category and company: pick one, or type a new one.</div>

              <ReviewTable
                lines={lines}
                known={known}
                disabled={submitting}
                onUpdate={updateLine}
                onRemove={removeLine}
                onPicked={rememberProduct}
                categories={categories}
                companies={companies}
                godowns={needsWarehouse ? warehouses : null}
                companyForAll={companyForAll}
                own={ownCols}
              />

              {submitError && <div role="alert" className="rounded-xl bg-red-50 px-3 py-2 text-sm text-red-700">{submitError}</div>}
            </>
          )}
        </div>

        {/* Footer: what still stops the save, the counts and totals, then the buttons */}
        <div className="px-5 sm:px-7 py-4 border-t border-outline-variant/40 bg-surface-container-low/60 flex flex-wrap items-center justify-end gap-x-3 gap-y-2">
          {review && lines.length > 0 && (
            <div className="w-full sm:w-auto sm:flex-1 text-xs text-outline space-y-0.5">
              {footerNote && <div className="text-amber-700 font-semibold">{footerNote}</div>}
              <div>
                <span data-testid="inventory-review-counts">
                  {newCount} new product{newCount === 1 ? '' : 's'} · {existingCount} existing · {skippedCount} skipped
                </span>
                {' · '}Total <b className="text-on-surface">{rs(billTotal)}</b>
                {paid > 0 && <> · Due <b className="text-on-surface">{rs(due)}</b></>}
              </div>
            </div>
          )}
          <div className="flex items-center gap-2">
            {review && !prefill && (
              <button type="button" onClick={() => setStep('upload')} disabled={submitting}
                style={{ ...buttonLook, borderColor: '#c9c4b1' }}>
                <ChevronLeft size={14} />
                Back
              </button>
            )}
            {review && prefill && onReadAgain && (
              <button type="button" onClick={onReadAgain} disabled={submitting} title="Have the bill read again"
                style={{ ...buttonLook, borderColor: '#c9c4b1' }} data-testid="inventory-read-again">
                Read again
              </button>
            )}
            <button type="button" onClick={onClose} disabled={submitting || parsing}
              style={{ ...buttonLook, borderColor: '#c9c4b1' }}>
              Cancel
            </button>
            {review && (
              <button type="button" onClick={handleSubmit} disabled={submitting || !canSave}
                className={primaryBtn} data-testid="inventory-bill-save">
                {submitting ? <><Loader2 size={14} className="animate-spin" />Saving…</> : 'Save purchase'}
              </button>
            )}
          </div>
        </div>

        <input
          ref={fileInputRef}
          type="file"
          accept={DOCUMENT_FILES}
          className="hidden"
          onChange={(e) => {
            const f = e.target.files?.[0];
            if (f) handleFile(f);
          }}
        />
        {camera && (
          <input
            ref={cameraInputRef}
            type="file"
            accept="image/*"
            capture="environment"
            className="hidden"
            data-testid="inventory-photo-camera-input"
            onChange={(e) => {
              const f = e.target.files?.[0];
              if (f) handleFile(f);
            }}
          />
        )}
      </div>
      {dialog && (
        <LineDialog
          title={dialog.idx == null ? 'Add product' : `Row ${dialog.idx + 1}`}
          line={dialog.line}
          productOf={(id) => known.get(id)}
          onPicked={rememberProduct}
          categories={categories}
          companies={companies}
          onSave={saveDialog}
          onCancel={() => setDialog(null)}
        />
      )}
    </div>
  );
}

function UploadStep({
  parsing,
  parsed,
  parseError,
  onPick,
  onTakePhoto,
  onDrop,
}: {
  parsing: boolean;
  /** The read is done: the bar runs to 100% before the review. */
  parsed: boolean;
  parseError: string | null;
  onPick: () => void;
  /** Phones and tablets only: Take photo, next to Choose from gallery. */
  onTakePhoto?: () => void;
  onDrop: (file: File) => void;
}) {
  const [dragOver, setDragOver] = useState(false);
  return (
    <div
      onDragOver={(e) => {
        e.preventDefault();
        setDragOver(true);
      }}
      onDragLeave={() => setDragOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setDragOver(false);
        const f = e.dataTransfer.files?.[0];
        if (f) onDrop(f);
      }}
      className={`rounded-2xl border-2 border-dashed transition-colors flex flex-col items-center justify-center text-center px-8 py-14 ${
        dragOver ? 'border-primary bg-primary-container/20' : 'border-outline-variant/60 bg-surface-container-low/30'
      }`}
    >
      {parsing ? (
        <ReadingProgress what="your bill" usualSeconds={USUAL_READ_SECONDS.billPhoto} done={parsed}
          testId="inventory-reading-progress" />
      ) : (
        <>
          <div className="w-14 h-14 rounded-full bg-white shadow-[0_1px_8px_rgba(25,28,30,0.06)] flex items-center justify-center mb-4">
            <ImageIcon size={26} className="text-primary" />
          </div>
          <div className="text-sm font-semibold text-on-surface">
            {onTakePhoto ? 'Take a photo of the bill, or choose one' : 'Drop a bill photo or file here, or click to browse'}
          </div>
          <div className="text-xs text-outline mt-1">A photo (JPG, PNG, WEBP), a PDF, or an Excel or CSV file · one page per photo works best.</div>
          {onTakePhoto ? (
            <div className="flex flex-wrap items-center justify-center gap-2" style={{ marginTop: 16 }}>
              <button type="button" onClick={onTakePhoto} style={buttonLook} data-testid="inventory-photo-camera">
                <Camera size={14} />
                Take photo
              </button>
              <button type="button" onClick={onPick} style={buttonLook} data-testid="inventory-photo-gallery">
                <Upload size={14} />
                Choose from gallery
              </button>
            </div>
          ) : (
            <button type="button" onClick={onPick} style={{ ...buttonLook, marginTop: 16 }}>
              <Upload size={14} />
              Choose image or file
            </button>
          )}
          {parseError && (
            <div className="mt-4 text-xs text-red-600 bg-red-50 rounded-lg px-3 py-2">{parseError}</div>
          )}
        </>
      )}
    </div>
  );
}

/** The most matches listed for one search; typing more of the name narrows it down. */
const MAX_RESULTS = 30;

/**
 * A line's product, found by name on the server as it's typed (2 letters or more), so the
 * whole catalogue is never downloaded. A search still on its way is stopped when the text
 * changes or the dialog closes.
 */
export function ProductSearch({ name, onPick, label, compact = false, autoOpen = false, onClose }: {
  name: string | null;
  onPick: (product: Product) => void;
  /** Shown instead of "Pick a product…" while none is picked (a new product, on a bill's review). */
  label?: string;
  /** Smaller boxes, for a table cell. */
  compact?: boolean;
  /** Opens on the search box. */
  autoOpen?: boolean;
  /** The search left (a product picked, or stopped). */
  onClose?: () => void;
}) {
  const [editing, setEditing] = useState(autoOpen);
  const pad = compact ? 'py-1' : 'py-2';
  const [query, setQuery] = useState('');
  // The answer, with the text it's for: one for older text isn't shown. Null products: it failed.
  const [found, setFound] = useState<{ q: string; products: Product[] | null } | null>(null);
  const q = query.trim();

  useEffect(() => {
    if (q.length < 2) return;
    const controller = new AbortController();
    const t = setTimeout(() => {
      // One more than is listed, to know there are more.
      productApi.search(q, controller.signal, MAX_RESULTS + 1)
        .then((res) => setFound({ q, products: res.data }))
        .catch(() => { if (!controller.signal.aborted) setFound({ q, products: null }); });
    }, 250);
    return () => {
      clearTimeout(t);
      controller.abort();
    };
  }, [q]);

  const close = () => {
    setEditing(false);
    setQuery('');
    onClose?.();
  };

  if (!editing) {
    return (
      <button
        type="button"
        onClick={() => setEditing(true)}
        aria-label={name ? `Product: ${name}. Change it` : label ? `${label}. Pick an existing product instead` : 'Pick a product'}
        className={`flex-1 min-w-0 flex items-center gap-2 ${compact ? 'px-2' : 'px-3'} ${pad} bg-surface-container-low rounded-lg text-sm text-left outline-none focus:ring-2 focus:ring-primary/20`}
      >
        <span className={`flex-1 truncate ${name || label ? 'text-on-surface' : 'text-outline'}`}>{name ?? label ?? 'Pick a product…'}</span>
        {!name && label && <span className="shrink-0 text-[11px] text-outline">Pick existing</span>}
        <Search size={14} className="text-outline shrink-0" />
      </button>
    );
  }

  const answered = found !== null && found.q === q;
  const results = answered ? found.products : null;
  return (
    <div className="flex-1 min-w-0">
      <div className="relative">
        <Search size={14} className="absolute left-3 top-1/2 -translate-y-1/2 text-outline" />
        <input
          type="text"
          autoFocus
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => {
            // Esc leaves the search, not the whole dialog.
            if (e.key === 'Escape') {
              e.stopPropagation();
              close();
            }
          }}
          placeholder={name ? `Change ${name}…` : 'Type a product name…'}
          aria-label="Search products"
          className={`w-full pl-9 pr-9 ${pad} bg-surface-container-low rounded-lg text-sm outline-none focus:ring-2 focus:ring-primary/20`}
        />
        <button
          type="button"
          onClick={close}
          aria-label="Stop searching"
          className="absolute right-2 top-1/2 -translate-y-1/2 text-outline hover:text-on-surface"
        >
          <X size={14} />
        </button>
      </div>
      <div className="mt-1 rounded-lg border border-outline-variant/40 bg-white max-h-48 overflow-y-auto">
        {q.length < 2 ? (
          <div className="px-3 py-2 text-xs text-outline">Type 2 letters or more.</div>
        ) : !answered ? (
          <div className="px-3 py-2 text-xs text-outline flex items-center gap-2"><Loader2 size={12} className="animate-spin" /> Searching…</div>
        ) : results === null ? (
          <div className="px-3 py-2 text-xs text-red-600">Couldn't search the products. Check the connection and type again.</div>
        ) : results.length === 0 ? (
          <div className="px-3 py-2 text-xs text-outline">No product matches “{q}”.</div>
        ) : (
          <>
            {results.slice(0, MAX_RESULTS).map((p) => (
              <button
                key={p.id}
                type="button"
                onClick={() => {
                  onPick(p);
                  close();
                }}
                className="w-full text-left px-3 py-2 text-sm text-on-surface hover:bg-surface-container-low"
              >
                {p.name}
                {p.company && <span className="text-xs text-outline"> · {p.company}</span>}
              </button>
            ))}
            {results.length > MAX_RESULTS && (
              <div className="px-3 py-2 text-xs text-outline">More match: type more of the name.</div>
            )}
          </>
        )}
      </div>
    </div>
  );
}

/**
 * The bill's lines as one compact table, with Products → Bulk Import's columns (owner, 9 Nov 2026):
 * Row (its tick, In Munim or New), Item name, Category, Company, Unit, Qty, MRP, Sale price, Cost
 * price, and Godown (shops with 2+). All edited in the row (owner, 10 Nov 2026: no Edit pencil): the
 * item name is a product search (a wrong match fixed, or made a new product); a new row's name and unit
 * are typed; category and company are picked or added, an In Munim row's set on its product when saved.
 */
function ReviewTable({ lines, known, disabled, onUpdate, onRemove, onPicked, categories, companies, godowns, companyForAll, own }: {
  lines: ReviewLine[];
  /** The In Munim rows' products, by id. */
  known: Map<number, Product>;
  disabled: boolean;
  onUpdate: (idx: number, patch: Partial<ReviewLine>) => void;
  onRemove: (idx: number) => void;
  /** A product picked for a row, for the row to show its details. */
  onPicked: (product: Product) => void;
  /** The firm's category and company names, offered in the rows' boxes. */
  categories: string[];
  companies: string[];
  /** The godowns a row picks from; null when the shop has one (no Godown column). */
  godowns: Warehouse[] | null;
  /** "Company for all products", given to a row whose product is changed. */
  companyForAll: string | null;
  /** The firm's own Products columns: what the bill has is saved on the product, an empty cell keeps the product's. */
  own: ColumnDef[];
}) {
  // The shared review table (owner, 14 Nov 2026: the same as Products → Bulk Import's review).
  const columns: ReviewColumn[] = [
    { key: 'name', label: 'Item name', width: 200, sticky: true },
    { key: 'category', label: 'Category', width: 110 },
    { key: 'company', label: 'Company', width: 110 },
    { key: 'unit', label: 'Unit', width: 64 },
    // Every line is in pieces (a case's are worked out): "Pieces" says so (owner, 15 Nov 2026).
    { key: 'qty', label: 'Pieces', width: 88 },
    // Cartons or boxes, for an item that has a big unit (owner, 15 Nov 2026); "—" otherwise.
    { key: 'boxes', label: 'Boxes', width: 92 },
    { key: 'mrp', label: 'MRP', width: 92 },
    { key: 'sale', label: 'Sale price', width: 92 },
    { key: 'cost', label: 'Cost price', width: 100 },
    ...own.map((c) => ({ key: `own-${c.key}`, label: c.name ?? '', width: 120 })),
    ...(godowns ? [{ key: 'godown', label: 'Godown', width: 120 }] : []),
  ];
  const godownOptions = godowns ? [
    { value: '', label: 'Select…' },
    ...godowns.map((w) => ({ value: String(w.id), label: w.isDefault ? `${w.name} (main)` : w.name })),
  ] : [];
  return (
    <ReviewTableShell columns={columns} testId="inventory-bill-table">
          {lines.map((line, idx) => {
            const matched = line.productId != null;
            const off = line.skipped;
            // No cost (optional since 19 Nov 2026): the cell is left empty, nothing asks for it.
            const unpriced = !off && line.costPrice <= 0;
            const noMrp = !off && isReady(line) && !hasMrp(line, known);
            const saleNeeded = !off && isReady(line) && noSale(line, known);
            const above = off ? { sale: null, cost: null } : aboveOf(line, known);
            // A line billed in packs: its prices are typed per case ("per CS"), held to MRP × pack.
            const perUnit = perUnitText(unitFor(line, known), line.pack);
            // A box line not told its pieces yet: its cost is a box's (22 Nov 2026).
            const costPer = needsBoxSize(line) ? `per ${line.billBoxes!.unit}` : perUnit;
            const limit = mrpLimit(mrpFor(line, known), line.pack);
            const name = matched ? line.productName ?? 'Matched product' : line.newName.trim();
            const muted = off ? 'text-outline line-through' : 'text-on-surface';
            const prod = matched ? known.get(line.productId as number) : undefined;
            const category = matched ? line.setCategory ?? prod?.categoryName ?? '' : line.newCategory;
            const company = matched ? line.setCompany ?? prod?.company ?? '' : line.newCompany;
            // A detail cell: the product's (In Munim, read only and muted) or the new one's, a dash for none.
            const detail = (text: string, mine: boolean) => (
              <ReviewCell className={off ? 'line-through' : ''}>
                <CellText text={text === '—' ? '' : text} muted={!mine || off} />
              </ReviewCell>
            );
            // Category or company: picked from the firm's, or a new one typed (left-out rows show it only).
            const pickCell = (value: string, options: string[], what: 'Category' | 'Company', patch: (v: string) => Partial<ReviewLine>) => (off
              ? detail(value.trim() || '—', !matched)
              : (
                <ReviewCell>
                  <SuggestInput value={value} onChange={(v) => onUpdate(idx, patch(v.slice(0, 100)))} options={options}
                    placeholder="—" ariaLabel={`${what}, row ${idx + 1}`} testId={`inventory-line-${what.toLowerCase()}-${idx}`}
                    floating disabled={disabled} className={`${CELL_SUGGEST} w-full`} />
                </ReviewCell>
              ));
            return (
              <tr key={idx} data-testid={off ? 'inventory-line-skipped' : matched ? 'inventory-line-existing' : 'inventory-line-new'}
                className={`border-t border-outline-variant/30 align-top ${above.sale || above.cost ? ROW_DANGER
                  : !off && !isReady(line) ? ROW_WARN : ROW_PLAIN}`}>
                {byHand(line) ? (
                  <RowTickCell n={idx + 1} status="new" onRemove={() => onRemove(idx)} disabled={disabled} label="Remove this line"
                    statusTitle="Added as a new product when you save" />
                ) : (
                  <RowTickCell n={idx + 1} status={off ? 'off' : matched ? 'munim' : 'new'} checked={!off} onToggle={() => onRemove(idx)}
                    disabled={disabled} label={`Buy row ${idx + 1}`}
                    statusTitle={matched ? `In Munim as ${name}` : 'Added as a new product when you save'} />
                )}
                <ReviewCell sticky title={line.parsedName ? `On the bill: ${line.parsedName}` : undefined}>
                  {off ? (
                    name ? <div className={`truncate py-0.5 ${muted}`}>{name}</div> : <div className="text-outline">—</div>
                  ) : (
                    <ItemNameCell line={line} idx={idx} disabled={disabled}
                      onPick={(p) => {
                        onPicked(p);
                        // Another product: its own category and company show (the company for all products, if set).
                        onUpdate(idx, { ...withProduct(line, p), setCategory: undefined, setCompany: companyForAll ?? undefined });
                      }}
                      onChoose={(c) => onUpdate(idx, {
                        productId: c.id, productName: c.name, choices: undefined, checkMatch: false,
                        setCategory: undefined, setCompany: companyForAll ?? undefined,
                      })}
                      onMakeNew={() => onUpdate(idx, {
                        productId: null, productName: null, choices: undefined, checkMatch: false,
                        newName: startName(line) || line.productName || '',
                        newCategory: line.setCategory ?? prod?.categoryName ?? '',
                        newCompany: line.setCompany ?? prod?.company ?? '',
                        newUnit: prod?.unit || line.newUnit,
                      })}
                      onUpdate={(patch) => onUpdate(idx, patch)} />
                  )}
                  {matched && line.parsedName && !sameName(line.parsedName, name) && (
                    <RowNote text={`Bill: ${line.parsedName}`} tone="info" />
                  )}
                </ReviewCell>
                {pickCell(category, categories, 'Category', (v) => (matched ? { setCategory: v } : { newCategory: v }))}
                {pickCell(company, companies, 'Company', (v) => (matched ? { setCompany: v } : { newCompany: v }))}
                {matched || off ? detail((matched ? prod?.unit : line.newUnit.trim() || 'PC') || '—', !matched) : (
                  <ReviewCell>
                    <input type="text" value={line.newUnit} maxLength={20} disabled={disabled}
                      onChange={(e) => onUpdate(idx, { newUnit: e.target.value })} placeholder="PC"
                      aria-label={`Unit, row ${idx + 1}`} data-testid={`inventory-line-unit-${idx}`}
                      className={`${CELL_INPUT} ${CELL_OK}`} />
                  </ReviewCell>
                )}
                <ReviewCell>
                  {needsBoxSize(line) && !off ? (
                    <span className="block px-2 py-1 text-sm text-outline" aria-label={`Pieces, row ${idx + 1}`}
                      data-testid={`inventory-line-pieces-unknown-${idx}`}>?</span>
                  ) : (
                  <QtyInput value={line.quantity} onChange={(n) => onUpdate(idx, { quantity: n })} disabled={disabled || off}
                    aria-label={`Pieces, row ${idx + 1}`}
                    className={`${CELL_INPUT} ${!off && line.quantity <= 0 ? CELL_NEEDS : CELL_OK}`} />
                  )}
                  {/* A case size from the bill: the qty stays the billed one (2 CS), its pieces shown. */}
                  {packText(line.quantity, (matched ? prod?.unit : line.newUnit.trim()) || 'CS', line.pack) && (
                    <div className="mt-0.5 text-[11px] text-outline truncate" data-testid={`inventory-line-pack-${idx}`}
                      title={packText(line.quantity, (matched ? prod?.unit : line.newUnit.trim()) || 'CS', line.pack) ?? undefined}>
                      {packText(line.quantity, (matched ? prod?.unit : line.newUnit.trim()) || 'CS', line.pack)}
                    </div>
                  )}
                </ReviewCell>
                {/* Boxes: the bill's big unit (2 CS of 24), else the product's own ("1 CART = 180"); typing it sets the qty. */}
                {(() => {
                  // The loose pieces of a line that also had cases: no boxes, as the bill prints them (22 Nov 2026).
                  if (line.loose) {
                    return <ReviewCell><span className="block px-2 py-1 text-sm text-outline" data-testid={`inventory-line-boxes-${idx}`}>Loose</span></ReviewCell>;
                  }
                  // A box line with no pieces in one: "BOX of ?", a tap opens the one field (22 Nov 2026).
                  if (line.billBoxes) {
                    return (
                      <BoxSizeCell line={line} idx={idx} disabled={disabled || off}
                        onSize={(n) => onUpdate(idx, withBoxSize(line, n))} />
                    );
                  }
                  const size = line.caseSize ?? (matched ? prod?.packSize ?? null : null);
                  const unit = line.caseUnit ?? (matched ? prod?.packUnit ?? null : null);
                  if (!size || size < 2 || !unit) {
                    return <ReviewCell><span className="block px-2 py-1 text-sm text-outline" data-testid={`inventory-line-boxes-${idx}`}>—</span></ReviewCell>;
                  }
                  return (
                    <ReviewCell>
                      <QtyInput value={+(line.quantity / size).toFixed(3)} disabled={disabled || off}
                        onChange={(n) => onUpdate(idx, { quantity: roundQty(n * size) })}
                        aria-label={`${unit}, row ${idx + 1}`} data-testid={`inventory-line-boxes-${idx}`}
                        className={`${CELL_INPUT} ${CELL_OK}`} />
                      <div className="mt-0.5 text-[11px] text-outline truncate" title={`1 ${unit} = ${size} pieces`}>{`${unit} of ${size}`}</div>
                    </ReviewCell>
                  );
                })()}
                <ReviewCell>
                  <MrpCellInput value={line.mrp} onChange={(v) => onUpdate(idx, { mrp: v })} needed={noMrp} disabled={disabled || off}
                    placeholder={matched && prod?.mrp ? priceText(prod.mrp) : '—'} label={`MRP, row ${idx + 1}`}
                    testId={`inventory-line-mrp-${idx}`} />
                </ReviewCell>
                {off ? detail(priceText(matched ? prod?.sellingPrice : Number(line.newSelling)), !matched) : (
                  // The sale price, always open: a new product's (or set later on Products), or a new price
                  // for one already in Munim, whose current price shows until another is typed.
                  // Needed while the product would have none; red above the MRP (per piece).
                  <ReviewCell>
                    <PriceCellInput value={line.newSelling} onChange={(v) => onUpdate(idx, { newSelling: v })} disabled={disabled}
                      needed={saleNeeded} above={above.sale} perUnit={perUnit} max={limit}
                      placeholder={matched ? priceText(prod?.sellingPrice) : '—'}
                      title={matched ? 'Type a new sale price for this product, or leave it as it is' : undefined}
                      label={`Sale price, row ${idx + 1}`} testId={`inventory-line-sale-${idx}`} />
                  </ReviewCell>
                )}
                <ReviewCell>
                  <input type="number" min={0} step={0.01} inputMode="decimal" disabled={disabled || off}
                    value={line.costPrice > 0 ? line.costPrice : ''}
                    onChange={(e) => onUpdate(idx, { costPrice: Math.max(0, Number(e.target.value)), priceToConfirm: false })}
                    placeholder={unpriced ? 'Optional' : undefined} aria-label={`Cost price, row ${idx + 1}`}
                    data-testid={`inventory-line-cost-${idx}`} aria-invalid={above.cost ? true : undefined}
                    className={`${CELL_INPUT} ${above.cost ? CELL_BAD : CELL_OK}`} />
                  {!off && <PriceCellNotes above={above.cost} perUnit={costPer} testId={`inventory-line-cost-${idx}-above`} />}
                </ReviewCell>
                {own.map((c) => {
                  const key = c.key as string;
                  // Empty: the product keeps its own value, shown faint (owner, 22 Nov 2026).
                  const had = prod?.extra?.[key];
                  return (
                    <ReviewCell key={key} testId={`inventory-line-own-${key}-${idx}`}>
                      {/* By its kind (owner, 22 Nov 2026): a date picker, Yes/No, its choices, a number. */}
                      <OwnColumnCell def={c} value={line.extra?.[key] ?? ''} disabled={disabled || off}
                        onChange={(v) => onUpdate(idx, { extra: { ...(line.extra ?? {}), [key]: v } })}
                        placeholder={had ? shownValue(c, had) : ''} ariaLabel={`${c.name ?? ''}, row ${idx + 1}`}
                        className={`${CELL_INPUT} ${CELL_OK}`} />
                    </ReviewCell>
                  );
                })}
                {godowns && (
                  <ReviewCell testId={`inventory-line-godown-${idx}`}>
                    <div className="w-full [&>button]:w-full">
                      <SelectMenu
                        value={line.warehouseId != null ? String(line.warehouseId) : ''}
                        options={godownOptions}
                        onChange={(v) => onUpdate(idx, { warehouseId: v ? Number(v) : undefined })}
                        compact
                        disabled={disabled || off}
                        ariaLabel={`Godown, row ${idx + 1}`}
                        buttonClassName={`h-7 px-2 rounded-lg text-xs font-semibold text-on-surface disabled:opacity-60 ${
                          !off && line.warehouseId == null ? 'bg-amber-50 ring-1 ring-amber-300' : 'bg-surface-container-low'}`}
                      />
                    </div>
                  </ReviewCell>
                )}
              </tr>
            );
          })}
          {lines.length === 0 && (
            <tr><td colSpan={columns.length + 1} className="px-3 py-6 text-center text-sm text-outline">No items yet: add one with Add product.</td></tr>
          )}
    </ReviewTableShell>
  );
}

/**
 * The Boxes cell of a bill line in a box unit with no pieces in one (owner, 22 Nov 2026): the bill's
 * box count, and "BOX of ?" that opens one small field. What's typed puts the line in pieces as it's
 * typed; the tag then says "BOX of 12" ("· saved" when it came from the product).
 */
function BoxSizeCell({ line, idx, disabled, onSize }: {
  line: ReviewLine;
  idx: number;
  disabled: boolean;
  onSize: (n: number | null) => void;
}) {
  const b = line.billBoxes!;
  const size = line.caseSize && line.caseSize >= 2 ? line.caseSize : null;
  const [open, setOpen] = useState(false);
  const [text, setText] = useState('');
  return (
    <ReviewCell>
      <span className="block px-2 py-1 text-sm text-on-surface" data-testid={`inventory-line-boxes-${idx}`}>{formatQty(b.count)}</span>
      <button type="button" disabled={disabled} data-testid={`inventory-line-box-size-${idx}`}
        onClick={() => { setText(size ? String(size) : ''); setOpen((o) => !o); }}
        className={size
          ? 'mt-0.5 block text-left text-[11px] leading-snug text-outline hover:text-primary'
          : 'mt-1 inline-flex items-center px-2 py-0.5 rounded-full text-[11px] font-bold bg-amber-50 text-amber-800 ring-1 ring-amber-300 hover:bg-amber-100'}>
        {size ? `${b.unit} of ${formatQty(size)}${line.boxSaved ? ' · saved' : ''}` : `${b.unit} of ?`}
      </button>
      {open && (
        <div className="mt-1.5 rounded-xl bg-white p-1.5 shadow-lg ring-1 ring-outline-variant/40">
          <input type="text" inputMode="numeric" autoFocus value={text} disabled={disabled}
            onChange={(e) => {
              const v = e.target.value.replace(/[^0-9]/g, '').slice(0, 5);
              setText(v);
              const n = Number(v);
              onSize(v && n >= 2 ? n : null);
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); setOpen(false); }
            }}
            onBlur={() => setOpen(false)}
            placeholder="Pieces" aria-label={`Pieces in 1 ${b.unit}, row ${idx + 1}`}
            data-testid={`inventory-line-box-size-input-${idx}`}
            className="w-full min-w-0 rounded-lg border-[1.5px] border-primary px-2 py-1 text-sm font-semibold text-on-surface outline-none" />
        </div>
      )}
    </ReviewCell>
  );
}

/**
 * A row's item name, edited in place (in place of the pencil's dialog): an In Munim row's product,
 * tapped to search for another (a wrong match fixed), or "Make new" to add it as a new product; a
 * new row's name typed, with a search to pick a product already in Munim instead.
 */
function ItemNameCell({ line, idx, disabled, onPick, onChoose, onMakeNew, onUpdate }: {
  line: ReviewLine;
  idx: number;
  disabled: boolean;
  onPick: (product: Product) => void;
  onChoose: (choice: { id: number; name: string }) => void;
  onMakeNew: () => void;
  onUpdate: (patch: Partial<ReviewLine>) => void;
}) {
  const [searching, setSearching] = useState(false);
  const link = 'text-[11px] font-semibold text-primary hover:underline disabled:opacity-50';
  if (line.productId != null) {
    return (
      <div className="min-w-0">
        <div className="flex min-w-0">
          <ProductSearch name={line.productName ?? 'Matched product'} onPick={onPick} compact />
        </div>
        {matchToCheck(line) && (
          // Matched by part of its name only (owner, 22 Nov 2026): the bill's name shown, one tap if it's right.
          <div className="text-[11px] font-semibold text-amber-800" data-testid={`inventory-line-match-check-${idx}`}>
            Bill says {line.parsedName}: is it this?
            <button type="button" onClick={() => onUpdate({ checkMatch: false })} disabled={disabled}
              className="ml-1.5 underline font-semibold text-primary" data-testid={`inventory-line-match-ok-${idx}`}>
              It's right
            </button>
          </div>
        )}
        <button type="button" onClick={onMakeNew} disabled={disabled} className={link} data-testid={`inventory-line-make-new-${idx}`}>
          Make it a new product
        </button>
      </div>
    );
  }
  if (searching) {
    return (
      <div className="flex min-w-0">
        <ProductSearch name={null} onPick={onPick} compact autoOpen onClose={() => setSearching(false)} />
      </div>
    );
  }
  return (
    <div className="min-w-0">
      <input type="text" value={line.newName} maxLength={200} disabled={disabled}
        onChange={(e) => onUpdate({ newName: e.target.value })} placeholder="Product name"
        aria-label={`Item name, row ${idx + 1}`} data-testid={`inventory-line-name-${idx}`}
        title={nameUnclear(line) ? `Name not clear on the bill: type it as it should be, or pick it from Munim. On the bill: ${line.parsedName}` : undefined}
        className={`${CELL_INPUT} ${line.newName.trim() && !nameUnclear(line) ? CELL_OK : CELL_NEEDS}`} />
      {needsChoice(line) && (
        // More than one of the firm's products could be it (owner, 22 Nov 2026): one tap picks it.
        <div className="text-[11px] font-semibold text-amber-800" data-testid={`inventory-line-choices-${idx}`}>
          Which one?
          {line.choices!.map((c, n) => (
            <button key={c.id} type="button" onClick={() => onChoose(c)} disabled={disabled}
              className="ml-1.5 underline font-semibold text-primary" data-testid={`inventory-line-choice-${idx}-${n}`}>
              {c.name}
            </button>
          ))}
          <button type="button" onClick={() => onUpdate({ choices: undefined })} disabled={disabled}
            className="ml-1.5 underline font-semibold text-primary" data-testid={`inventory-line-choice-new-${idx}`}>
            New product
          </button>
        </div>
      )}
      {nameUnclear(line) && (
        <div className="text-[11px] font-semibold text-amber-800" data-testid={`inventory-line-name-unclear-${idx}`}>
          Name not clear: check it
          {/* The name is right as read: one tap clears the check, nothing to retype (owner, 15 Nov 2026). */}
          <button type="button" onClick={() => onUpdate({ unclearName: false })} disabled={disabled}
            className="ml-1.5 underline font-semibold text-primary" data-testid={`inventory-line-name-ok-${idx}`}>
            It's right
          </button>
        </div>
      )}
      <button type="button" onClick={() => setSearching(true)} disabled={disabled} className={`${link} inline-flex items-center gap-1`}
        data-testid={`inventory-line-pick-existing-${idx}`}>
        <Search size={11} />Pick from Munim
      </button>
    </div>
  );
}

/**
 * Add product: the line's product (one already in Munim, its details shown read
 * only; or a new one with its name, category, company, unit and optional sale price, as on Products),
 * its quantity, MRP and cost price, and the line's amount. Esc closes only this.
 */
function LineDialog({ title, line, productOf, onPicked, categories, companies, onSave, onCancel }: {
  title: string;
  line: ReviewLine;
  /** A product in Munim, once looked up. */
  productOf: (id: number) => Product | undefined;
  /** A product picked here, for the row to show its details. */
  onPicked: (product: Product) => void;
  /** The firm's category and company names, offered as they're typed. */
  categories: string[];
  companies: string[];
  onSave: (line: ReviewLine) => void;
  onCancel: () => void;
}) {
  const [draft, setDraft] = useState<ReviewLine>(line);
  // In Munim until another product is picked, or New; switching to New lets go of the product.
  const [kind, setKind] = useState<'existing' | 'new'>(line.productId != null ? 'existing' : 'new');
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      // Esc in the product search or an open list closes that, not the dialog.
      if (e.key === 'Escape' && !document.querySelector('[role="listbox"]')
        && document.activeElement?.getAttribute('aria-label') !== 'Search products') onCancel();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onCancel]);
  const set = (patch: Partial<ReviewLine>) => setDraft((d) => ({ ...d, ...patch }));
  const ok = draft.quantity > 0 && (kind === 'existing' ? draft.productId != null : draft.newName.trim() !== '');
  const save = () => { if (ok) onSave(kind === 'new' ? { ...draft, productId: null, productName: null } : draft); };
  const unpriced = draft.costPrice <= 0;
  const picked = kind === 'existing' && draft.productId != null ? productOf(draft.productId) : undefined;
  const chip = (on: boolean) => `px-3 py-1.5 rounded-full text-xs font-semibold border ${on
    ? 'border-primary bg-primary/10 text-primary' : 'border-outline-variant/50 text-on-surface-variant hover:bg-surface-container-low'}`;

  return createPortal(
    <div role="dialog" aria-modal="true" aria-label={title} onMouseDown={onCancel}
      style={{
        position: 'fixed', inset: 0, zIndex: 70, display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 16, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
        animation: 'fadeIn 0.18s ease-out',
      }}>
      <form onMouseDown={(e) => e.stopPropagation()} onSubmit={(e) => { e.preventDefault(); save(); }}
        className="bg-white w-full max-w-lg my-auto max-h-[calc(100dvh-2rem)] overflow-y-auto"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
        data-testid="inventory-line-dialog">
        <div className="flex items-center justify-between gap-3 px-5 pt-5 pb-1">
          <h3 className="text-lg font-bold text-on-surface m-0">{title}</h3>
          <button type="button" onClick={onCancel} className="text-outline hover:text-on-surface" aria-label="Close"><X size={20} /></button>
        </div>
        {draft.parsedName && <div className="px-5 text-xs text-outline italic break-words">On the bill: “{draft.parsedName}”</div>}
        <div className="px-5 mt-3 flex flex-wrap gap-2" role="radiogroup" aria-label="Product">
          <button type="button" role="radio" aria-checked={kind === 'existing'} onClick={() => setKind('existing')} className={chip(kind === 'existing')}
            data-testid="inventory-line-dialog-existing">
            Pick existing
          </button>
          <button type="button" role="radio" aria-checked={kind === 'new'} onClick={() => setKind('new')} className={chip(kind === 'new')}
            data-testid="inventory-line-dialog-new">
            New product
          </button>
        </div>
        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 px-5 mt-3">
          {kind === 'existing' ? (
            <div className="sm:col-span-2 min-w-0">
              <span className={LABEL}>Product *</span>
              <div className="mt-1 flex">
                <ProductSearch name={draft.productName}
                  onPick={(prod) => { onPicked(prod); setDraft((d) => withProduct(d, prod)); }} />
              </div>
              {picked && (
                <div className="mt-1 text-[11px] text-outline break-words" data-testid="inventory-line-dialog-product-details">
                  {[picked.categoryName, picked.company, picked.unit,
                    picked.sellingPrice > 0 ? `Sale price Rs. ${picked.sellingPrice.toLocaleString('en-IN')}` : 'No sale price yet']
                    .filter(Boolean).join(' · ')}
                </div>
              )}
            </div>
          ) : (
            <>
              <label className="sm:col-span-2 min-w-0">
                <span className={LABEL}>New product name *</span>
                <input type="text" value={draft.newName} maxLength={200} onChange={(e) => set({ newName: e.target.value })}
                  placeholder="Product name" autoFocus={!draft.newName} className={DIALOG_INPUT} data-testid="inventory-line-dialog-name" />
              </label>
              <div className="min-w-0">
                <span className={LABEL}>Category</span>
                <div className="mt-1">
                  <SuggestInput value={draft.newCategory} onChange={(v) => set({ newCategory: v.slice(0, 100) })}
                    options={categories} placeholder="Search or add a category" ariaLabel="Category"
                    testId="inventory-line-dialog-category"
                    className="px-3 py-2 bg-white rounded-lg text-sm text-on-surface outline-none border border-outline-variant/50 focus:ring-2 focus:ring-primary/20" />
                </div>
              </div>
              <div className="min-w-0">
                <span className={LABEL}>Company</span>
                <div className="mt-1">
                  <SuggestInput value={draft.newCompany} onChange={(v) => set({ newCompany: v.slice(0, 100) })}
                    options={companies} placeholder="Search or add a company" ariaLabel="Company"
                    testId="inventory-line-dialog-company"
                    className="px-3 py-2 bg-white rounded-lg text-sm text-on-surface outline-none border border-outline-variant/50 focus:ring-2 focus:ring-primary/20" />
                </div>
              </div>
              <label className="min-w-0">
                <span className={LABEL}>Unit</span>
                <input type="text" value={draft.newUnit} maxLength={20} onChange={(e) => set({ newUnit: e.target.value })}
                  placeholder="PC" className={DIALOG_INPUT} />
              </label>
              <label className="min-w-0">
                <span className={LABEL}>Sale price (optional)</span>
                <input type="number" min={0} step={0.01} inputMode="decimal" value={draft.newSelling}
                  onChange={(e) => set({ newSelling: e.target.value })} placeholder="Later" className={DIALOG_INPUT} />
              </label>
            </>
          )}
          <label className="min-w-0">
            <span className={LABEL}>Quantity *</span>
            <QtyInput value={draft.quantity} onChange={(n) => set({ quantity: n })} className={DIALOG_INPUT} />
          </label>
          <label className="min-w-0">
            <span className={LABEL}>MRP</span>
            <input type="number" min={0} step={0.01} inputMode="decimal" value={draft.mrp}
              onChange={(e) => set({ mrp: e.target.value })} placeholder="Optional" className={DIALOG_INPUT} />
          </label>
          <label className="min-w-0">
            <span className={LABEL}>Cost price (Rs.)</span>
            <input type="number" min={0} step={0.01} inputMode="decimal"
              value={draft.costPrice > 0 ? draft.costPrice : ''}
              onChange={(e) => set({ costPrice: Math.max(0, Number(e.target.value)), priceToConfirm: false })}
              placeholder="Optional"
              className={DIALOG_INPUT} />
          </label>
          <div className="min-w-0" data-testid="inventory-line-dialog-amount">
            <span className={LABEL}>Amount</span>
            <div className="mt-1 py-2 text-sm font-semibold text-on-surface">
              {unpriced || draft.quantity <= 0 ? <span className="text-outline font-normal">—</span> : rs(amountOf(draft))}
            </div>
          </div>
        </div>
        <div className="flex justify-end gap-2 px-5 py-4">
          <button type="button" onClick={onCancel} style={{ ...savePrintLook, borderColor: '#c9c4b1' }}>Cancel</button>
          <button type="submit" disabled={!ok} className={primaryBtn} data-testid="inventory-line-dialog-save">Save</button>
        </div>
      </form>
    </div>,
    document.body,
  );
}
