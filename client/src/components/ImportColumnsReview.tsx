import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { AlertTriangle, ChevronLeft, ChevronRight, Info, Plus, Search } from 'lucide-react';
import {
  CELL_NEEDS, CELL_OK, CELL_INPUT, CELL_SUGGEST, CellText, MrpCellInput, PriceCellInput, ReviewCell, ReviewTableShell, RowNote, RowTickCell,
  ROW_DANGER, ROW_PLAIN, ROW_WARN,
  type ReviewColumn, type RowStatus,
} from './ReviewTable';
import { aboveMrpText, mrpLimit, notesText, packOf, perUnitText, priceOf } from '../lib/reviewNotes';
import SelectMenu from './SelectMenu';
import { primaryBtn, savePrintLook } from './OrderShared';
import {
  countOf, countsText, ownValues,
  type AddedLine, type DuplicateAction, type FixedRow, type ImportPreview, type ImportRow, type ImportTarget,
  type MappedColumn, type StartImportRequest, type TargetField,
} from '../services/importApi';
import { warehouseApi, type Warehouse } from '../services/warehouseApi';
import { categoryApi, productApi } from '../services/productApi';
import SuggestInput from './SuggestInput';
import { OwnColumnCell } from './ListColumns';
import { ownColumns, shownValue, useSavedColumns } from '../lib/columns';

/**
 * "Check what we read" (universal import): what Bulk Import read from a file, shown inside the
 * import sheet before anything is saved (owner, 3 Nov 2026: always shown).
 *
 * - The first rows as a table of the target's fields (Item name, Company, Sale price…). Every
 *   file is read by the AI, so the table looks the same for a photo, a PDF, Excel or CSV
 *   (owner, 8 Nov 2026); a Tally export shows each row's fields in one cell.
 * - The counts over the whole file ("212 products · 6 unread · 4 total rows skipped · 3 already in
 *   Munim"), the title lines above the table, and the reader's notes.
 * - Rows it couldn't read, fixable here; rows to check, each can be left out.
 * - Customers: "Also add balances as opening dues".
 * - Import stays off while a required field wasn't read, saying which.
 *
 * It renders the sheet's scrolling body and its footer; the sheet itself (BulkImportExportCSV)
 * owns the frame, the title and Esc.
 */

/** The first rows were the table before it had pages: a godown is still sent for each of them (see start). */
const TABLE_ROWS = 20;
/** Rows a page: as on the Products table (owner, 16 Nov 2026). */
const PAGE_SIZES = [10, 20, 30];
/** Fields offered when fixing an unread row. */
const FIX_FIELDS = 4;
/** Row numbers for products added by hand, past any file's rows (sent as fixed rows the file doesn't have). */
const ADDED_FROM = 1_000_000;

const cellText = (v: unknown) => (v == null ? '' : typeof v === 'number' ? v.toLocaleString('en-IN') : String(v));

/** What happens to suggested-target files when this page can't take them itself. */
const ELSEWHERE: Partial<Record<ImportTarget, string>> = {
  PURCHASE_LINES: 'This looks like a purchase invoice. To add its stock as a purchase (with the supplier\'s due), use Update Inventory on the Inventory page.',
  PRODUCTS: 'This looks like a list of products: import it on the Products page.',
  CUSTOMERS: 'This looks like a list of customers: import it on the Customers page.',
  SUPPLIERS: 'This looks like a list of suppliers: import it on the Suppliers page.',
  DUES: 'This looks like a list of dues: use Import Dues on the Customers page.',
};
/** A supplier's bill on the Products page: its lines become products, never a purchase. */
const BILL_ON_PRODUCTS = 'This looks like a supplier\'s bill. Its items are imported as products, with their prices. To add its stock, use Update Inventory on the Inventory page.';

export interface ImportColumnsReviewProps {
  /** What was read (from `/imports/read`). */
  preview: ImportPreview;
  onCancel: () => void;
  /** Import pressed: the start request as the owner left it. */
  onImport: (request: StartImportRequest) => void;
  /**
   * A purchase invoice on Products: ticking "Add as a purchase" makes the footer's button (its label
   * unchanged) open the Update Inventory review with its lines and the products added by hand
   * (owner, 3 Nov 2026). Unticked, the invoice's lines are imported as products.
   */
  onAddAsPurchase?: (added: AddedLine[]) => void;
  /**
   * The Products page (owner, 8 Nov 2026): details and prices only. No qty or godown column, no
   * godown picks; the server saves no stock either (StartRequest.detailsOnly).
   */
  detailsOnly?: boolean;
  /**
   * Read again: the AI reads the file anew. A file's reading is kept and shown again on Products and
   * Update Inventory alike (owner, 15 Nov 2026); this asks for a new one. Shown for an AI read only.
   */
  onReadAgain?: () => void;
}

/** The fields the Products page never imports: stock is set on the Inventory page alone. */
const STOCK_FIELDS = new Set(['qty', 'godown']);

export default function ImportColumnsReview({ preview, onCancel, onImport, onAddAsPurchase, detailsOnly = false, onReadAgain }: ImportColumnsReviewProps) {
  const [excluded, setExcluded] = useState<Set<number>>(() => new Set());
  /** Products already in Munim switched to Skip (the rest are updated), by row. */
  const [skipping, setSkipping] = useState<Set<number>>(() => new Set());
  /** Unread rows' typed fields, by row then field key. */
  const [fixes, setFixes] = useState<Map<number, Record<string, string>>>(() => new Map());
  const [alsoDues, setAlsoDues] = useState(false);
  /** A supplier's invoice on Products: added as a purchase (ticked) rather than imported as products. */
  const [addPurchase, setAddPurchase] = useState(false);
  /** Products: rows added by hand (one the reading missed), by row number from ADDED_FROM. */
  const [added, setAdded] = useState<{ row: number; values: Record<string, string> }[]>([]);
  const nextAdded = useRef(ADDED_FROM);
  /** Products: a file row's fields filled in by the owner (its pencil), by row then field key. */
  const [edits, setEdits] = useState<Map<number, Record<string, string>>>(() => new Map());
  /** Customers and Suppliers: a row's own columns typed in place (own.<key>), by row (owner, 22 Nov 2026). */
  const [ownEdits, setOwnEdits] = useState<Map<number, Record<string, string>>>(() => new Map());
  const [allNotes, setAllNotes] = useState(false);
  /**
   * Products: the firm's godowns; the one picked for all rows (null = none picked: a row's godown
   * from the file, else the main one); and a row's own pick, by row (owner, 3 Nov 2026).
   */
  const [godowns, setGodowns] = useState<Warehouse[]>([]);
  const [allGodown, setAllGodown] = useState<string | null>(null);
  const [rowGodown, setRowGodown] = useState<Map<number, string>>(() => new Map());
  const [companies, setCompanies] = useState<string[]>([]);
  /** Products: an MRP typed in the table for a row that has none (owner, 13 Nov 2026), by row. */
  const [mrps, setMrps] = useState<Map<number, string>>(() => new Map());
  /** Products: the MRP of each product already in Munim a row matched, by id (0 = none). */
  const [munimMrps, setMunimMrps] = useState<Map<number, number>>(() => new Map());
  /** Products: the sale price of each product already in Munim a row matched, by id (0 = none). */
  const [munimSales, setMunimSales] = useState<Map<number, number>>(() => new Map());
  const [categories, setCategories] = useState<string[]>([]);
  // The table in pages (owner, 16 Nov 2026): a search over the file's rows, All / To import / Left out /
  // To fix, and 10, 20 or 30 rows a page with Previous and Next, as on the Products and Suppliers tables.
  const [page, setPage] = useState(0);
  const [perPage, setPerPage] = useState(PAGE_SIZES[0]);
  const [findText, setFindText] = useState('');
  const [show, setShow] = useState<'all' | 'in' | 'out' | 'fix'>('all');
  useEffect(() => {
    if (preview.target !== 'PRODUCTS') return;
    const ctl = new AbortController();
    warehouseApi.getAll(ctl.signal)
      .then((res) => setGodowns(res.data.filter((w) => w.active)))
      .catch(() => { /* No list: rows go to the main godown, as before. */ });
    // The firm's companies and categories, offered as the owner types one.
    productApi.companies().then((res) => { if (!ctl.signal.aborted) setCompanies(res.data); }).catch(() => { /* typed only */ });
    categoryApi.getAll().then((res) => { if (!ctl.signal.aborted) setCategories(res.data.map((c) => c.name)); }).catch(() => { /* typed only */ });
    // The MRP of each product already in Munim: one that has its own needs none typed.
    const ids = [...new Set(preview.rows.filter((r) => r.status === 'DUPLICATE' && r.match).map((r) => r.match!.id))];
    for (let at = 0; at < ids.length; at += 100) {
      const some = ids.slice(at, at + 100);
      productApi.getAll(0, some.length, { ids: some })
        .then((res) => {
          if (ctl.signal.aborted) return;
          setMunimMrps((m) => {
            const next = new Map(m);
            some.forEach((id) => next.set(id, 0));
            res.data.content.forEach((p) => next.set(p.id, p.mrp ?? 0));
            return next;
          });
          setMunimSales((m) => {
            const next = new Map(m);
            some.forEach((id) => next.set(id, 0));
            res.data.content.forEach((p) => next.set(p.id, p.sellingPrice ?? 0));
            return next;
          });
        })
        .catch(() => { /* the MRP is asked for */ });
    }
    return () => ctl.abort();
  }, [preview.target, preview.rows]);
  /**
   * Products: the company for all rows (owner, 3 Nov 2026: a bill's products are nearly always one
   * company's; categories differ, so category isn't offered for all rows though the server takes
   * it), null = as read; a row's own value (its pencil) wins.
   */
  const [forAll, setForAll] = useState<{ company: string | null; category: string | null }>({ company: null, category: null });
  /** What's typed in "Company for all rows", applied when picked, on Enter or on leaving the box. */
  const [allCompany, setAllCompany] = useState('');
  const mainGodown = godowns.find((w) => w.isDefault) ?? null;
  const godownByName = useMemo(() => new Map(godowns.map((w) => [w.name.toLowerCase(), w.name])), [godowns]);
  const godownChoices = useMemo(() => godowns.map((w) => ({ value: w.name, label: w.isDefault ? `${w.name} (main)` : w.name })), [godowns]);
  /** The file's own godown on a row, as written. */
  const fileGodown = (r: ImportRow) => cellText(r.values.godown).trim();
  /** The godown a row's stock goes into: its own pick, the one for all rows, the file's (matched by name), the main one. */
  const godownOf = (r: ImportRow): string => {
    const own = rowGodown.get(r.row);
    if (own != null) return own;
    if (allGodown != null) return allGodown;
    const file = fileGodown(r);
    if (file) return godownByName.get(file.toLowerCase()) ?? file;
    return mainGodown?.name ?? '';
  };
  /** A row's choices: the firm's godowns, and the file's name when no godown has it (kept as the server takes it). */
  const godownOptionsOf = (r: ImportRow) => {
    const file = fileGodown(r);
    return file && !godownByName.has(file.toLowerCase()) ? [...godownChoices, { value: file, label: `${file} (from file)` }] : godownChoices;
  };
  const pickAllGodowns = (name: string) => {
    setAllGodown(name);
    setRowGodown(new Map());
  };
  const pickRowGodown = (r: ImportRow, name: string) => setRowGodown((m) => new Map(m).set(r.row, name));

  const { target, mapping, counts } = preview;
  // Products page: no qty or godown, as a field or a column shown.
  const hidden = (key: string | null | undefined) => detailsOnly && !!key && STOCK_FIELDS.has(key);
  const fields = useMemo(() => preview.fields.filter((f) => !(detailsOnly && STOCK_FIELDS.has(f.key))), [preview.fields, detailsOnly]);
  const fieldByKey = useMemo(() => new Map(fields.map((f) => [f.key, f])), [fields]);
  const labelOf = (key: string) => fieldByKey.get(key)?.label ?? key;
  // A Tally or Busy export comes as each row's fields, with no table: it gets the target's fields as
  // its columns, the same fixed ones in the same order as any other file (owner, 9 Nov 2026).
  const fromRows = mapping.columns.length === 0;
  // The firm's own columns the file filled (owner, 22 Nov 2026): shown to check before saving; a file
  // column under one's name shows as that column.
  const savedCols = useSavedColumns();
  const ownPage = target === 'PRODUCTS' ? 'products' : target === 'CUSTOMERS' ? 'customers' : target === 'SUPPLIERS' ? 'suppliers' : null;
  const extraOf = (r: ImportRow): Record<string, string> => ownValues((r.values as Record<string, unknown>).extra) ?? {};
  const ownCols = (ownPage ? ownColumns(savedCols?.[ownPage]) : [])
    .filter((c) => !!c.key && preview.rows.some((r) => !!extraOf(r)[c.key as string]));
  const ownNameKey = (s: string) => s.replace(/[^\p{L}\p{N}]+/gu, ' ').trim().toLowerCase();
  const ownNames = new Set(ownCols.map((c) => ownNameKey(c.name ?? '')));
  const ownDefOf = (key: string) => ownCols.find((c) => `own.${c.key}` === key);
  const columns = useMemo(() => {
    const shown: MappedColumn[] = !fromRows ? [...mapping.columns]
      : fields.filter((f) => f.role === 'COLUMN')
        .map((f, i) => ({ index: i, heading: f.label, field: f.key, score: 1, reason: '', unitHint: null }));
    return shown.filter((c) => !(detailsOnly && c.field && STOCK_FIELDS.has(c.field))).sort((a, b) => a.index - b.index);
  }, [fromRows, mapping.columns, fields, detailsOnly]);
  const columnOf = (key: string) => columns.find((c) => c.field === key);

  // ── Rows
  // Every product imported needs an MRP (owner, 13 Nov 2026): read, typed here, or its own in Munim.
  // A Tally/Busy list (no table) carries none, so it isn't held to it.
  const mrpRule = preview.target === 'PRODUCTS' && !fromRows;
  const above0 = (v: unknown) => { const n = Number(v); return Number.isFinite(n) && n > 0; };
  const readMrp = (r: ImportRow) => above0(r.values.mrp) || above0(fixes.get(r.row)?.mrp) || above0(edits.get(r.row)?.mrp)
    || (r.status === 'DUPLICATE' && !!r.match && above0(munimMrps.get(r.match.id)));
  // The Sale price and Cost price fields (owner, 14 Nov 2026: a sale price needed, neither above the MRP).
  const saleKey = fields.find((f) => f.role === 'COLUMN' && /sell|sale/.test(f.key))?.key;
  const costKey = fields.find((f) => f.role === 'COLUMN' && /cost|purchase/.test(f.key))?.key;
  // Products: each row's godown, a dropdown in the file's Godown column, or in a column of its own.
  const showGodowns = target === 'PRODUCTS' && godowns.length > 0 && !detailsOnly;
  const godownColumn = showGodowns ? columns.find((c) => c.field === 'godown') : undefined;
  const extraGodown = showGodowns && !godownColumn;
  // A product already in Munim too: its stock is added in the godown picked (owner, 4 Nov 2026).
  const takesGodown = (r: ImportRow) => r.status !== 'SKIPPED_TOTAL';
  const unread = preview.rows.filter((r) => r.status === 'UNREAD');
  const importable = (r: ImportRow) => r.status === 'OK' || r.status === 'CHECK';
  // Products already in Munim are updated (stock added, cost set) unless switched to Skip.
  const updates = target === 'PRODUCTS';
  const updating = (r: ImportRow) => updates && r.status === 'DUPLICATE' && !skipping.has(r.row);
  const setAction = (row: number, action: DuplicateAction) => setSkipping((s) => {
    const next = new Set(s);
    if (action === 'SKIP') next.add(row); else next.delete(row);
    return next;
  });
  const skippedNow = updates ? preview.rows.filter((r) => r.status === 'DUPLICATE' && skipping.has(r.row)).length : 0;
  const updatesNow = updates ? counts.duplicate - skippedNow : 0;
  const toggle = (row: number, on: boolean) => setExcluded((s) => {
    const next = new Set(s);
    if (on) next.delete(row); else next.add(row);
    return next;
  });

  // Short product names (owner, 15 Nov 2026): the server sends a new product's short name made from
  // the bill's ("KIT KAT 2F 24F 18(1+2X22.5g) Festive IN" → "Kit Kat"); its name box starts with it and the
  // bill's full name shows on hover only (never saved: a product is its short name and MRP). One in Munim keeps its own.
  const shortOf = (r: ImportRow): string => (target === 'PRODUCTS' && r.status !== 'DUPLICATE' && r.status !== 'SKIPPED_TOTAL'
    && typeof r.values.short_name === 'string' ? r.values.short_name.trim() : '');
  const billNameOf = (r: ImportRow): string => (typeof r.values.name === 'string' ? r.values.name.trim().replace(/\s+/g, ' ') : '');

  // An unread row is fixed by typing its required fields; the other fields offered are the ones
  // the file has a column for.
  const fixFields = useMemo(() => {
    const req = fields.filter((f) => f.required);
    const mapped = columns.map((c) => c.field).filter((k): k is string => !!k)
      .map((k) => fieldByKey.get(k)).filter((f): f is TargetField => !!f && !f.required && f.role !== 'IGNORED');
    return [...req, ...mapped].filter((f, i, all) => all.findIndex((g) => g.key === f.key) === i).slice(0, Math.max(FIX_FIELDS, req.length));
  }, [fields, columns, fieldByKey]);
  const typed = (r: ImportRow, key: string): string => {
    const fixed = fixes.get(r.row)?.[key];
    if (fixed !== undefined) return fixed;
    if (key === 'name' && shortOf(r)) return shortOf(r);
    if (r.values[key] != null) return String(r.values[key]);
    const col = columnOf(key);
    return col && !fromRows ? (r.raw[col.index] ?? '').trim() : '';
  };
  const isFixed = (r: ImportRow) => fixes.has(r.row) && fields.filter((f) => f.required).every((f) => typed(r, f.key).trim() !== '');
  const setFix = (r: ImportRow, key: string, value: string) => setFixes((m) => {
    const next = new Map(m);
    const prev = next.get(r.row) ?? Object.fromEntries(fixFields.map((f) => [f.key, typed(r, f.key)]));
    next.set(r.row, { ...prev, [key]: value });
    return next;
  });

  const fixedRows: FixedRow[] = unread.filter(isFixed).map((r) => ({
    row: r.row,
    values: Object.fromEntries(Object.entries(fixes.get(r.row) ?? {}).map(([k, v]) => [k, v.trim()]).filter(([, v]) => v !== '')),
  }));

  // Products added by hand, and file rows filled in (a row's pencil), both in one dialog with every
  // field the products import takes (owner, 3 Nov 2026).
  const canAdd = target === 'PRODUCTS' && !fromRows && columns.some((c) => c.field === 'name');
  const dialogFields = useMemo(() => fields.filter((f) => f.role === 'COLUMN' && f.key !== 'godown'), [fields]);
  /** An added product as a table row, for its godown cell. */
  const addedRowOf = (row: number): ImportRow => ({ row, page: 0, status: 'OK', values: {}, raw: [], notes: [], match: null });
  const editable = (r: ImportRow) => canAdd && (importable(r) || r.status === 'DUPLICATE');
  /** A field's value as the dialog shows it: the owner's, else as read (plain, not formatted). */
  const valueOf = (r: ImportRow, key: string): string => {
    const own = edits.get(r.row)?.[key];
    if (own !== undefined) return own;
    if (key.startsWith('own.')) return extraOf(r)[key.slice(4)] ?? '';
    const all = allOf(key);
    if (all != null) return all;
    if (key === 'name' && shortOf(r)) return shortOf(r);
    const v = r.values[key];
    return v == null ? '' : String(v);
  };
  /** The value set for all rows of this field (company, category), or null. */
  const allOf = (key: string): string | null => (key === 'company' || key === 'category' ? forAll[key] : null);
  /** Sets a field for all rows: the rows' own values of it give way, as "Godown for all rows" does. */
  const setAll = (key: 'company' | 'category', value: string) => {
    const v = value.trim() || null;
    if (v === forAll[key]) return;
    setForAll((f) => ({ ...f, [key]: v }));
    setEdits((m) => new Map([...m].map(([row, values]) => [row, Object.fromEntries(Object.entries(values).filter(([k]) => k !== key))])));
    setAdded((a) => a.map((x) => ({ ...x, values: Object.fromEntries(Object.entries(x.values).filter(([k]) => k !== key)) })));
  };
  // Add product: a row of its own at the end, typed in place (owner, 14 Nov 2026: no dialog).
  const openAdd = () => {
    const row = nextAdded.current++;
    setAdded((a) => [...a, { row, values: { company: forAll.company ?? '', category: forAll.category ?? '' } }]);
  };
  /** A file row's field typed in place: the row goes with every field, as read unless typed. */
  const setEdit = (r: ImportRow, key: string, value: string) => setEdits((m) => {
    const prev = m.get(r.row) ?? Object.fromEntries(dialogFields.map((f) => [f.key, valueOf(r, f.key)]));
    return new Map(m).set(r.row, { ...prev, [key]: value });
  });
  const setAddedField = (row: number, key: string, value: string) =>
    setAdded((a) => a.map((x) => (x.row === row ? { ...x, values: { ...x.values, [key]: value } } : x)));
  const removeAdded = (row: number) => setAdded((a) => a.filter((x) => x.row !== row));
  const trimmed = (values: Record<string, string>) => Object.fromEntries(Object.entries(values).map(([k, v]) => [k, v.trim()]));
  const addedReady = canAdd ? added.filter((a) => (a.values.name ?? '').trim() !== '') : [];
  const addedRows: FixedRow[] = addedReady.map((a) => ({
    row: a.row,
    values: Object.fromEntries(Object.entries(trimmed(a.values)).filter(([, v]) => v !== '')),
  }));
  // A filled-in row goes with every field, so a field cleared in the dialog is cleared in the import.
  const editedRows: FixedRow[] = canAdd ? [...edits].filter(([row]) => preview.rows.some((r) => r.row === row && editable(r)))
    .map(([row, values]) => ({ row, values: trimmed(values) })) : [];
  // Customers and Suppliers: a row whose own columns were typed goes with those only; the server reads the
  // rest of the row as the file has it.
  const ownEditedRows: FixedRow[] = canAdd ? [] : [...ownEdits]
    .filter(([row]) => preview.rows.some((r) => r.row === row && r.status !== 'UNREAD' && r.status !== 'SKIPPED_TOTAL'))
    .map(([row, values]) => ({ row, values: trimmed(values) }));
  const setOwnEdit = (r: ImportRow, key: string, value: string) =>
    setOwnEdits((m) => new Map(m).set(r.row, { ...(m.get(r.row) ?? {}), [key]: value }));
  const addedLines: AddedLine[] = addedReady.map((a) => ({
    name: a.values.name.trim(), qty: (a.values.qty ?? '').trim(), unit: (a.values.unit ?? '').trim(), cost: (a.values.cost_price ?? '').trim(),
  }));

  const goesIn = (r: ImportRow) => (importable(r) && !excluded.has(r.row)) || updating(r) || (r.status === 'UNREAD' && isFixed(r));
  const noMrp = (r: ImportRow) => mrpRule && goesIn(r) && !readMrp(r) && !above0(mrps.get(r.row));
  const noMrpCount = preview.rows.filter(noMrp).length + (mrpRule ? addedReady.filter((a) => !above0(a.values.mrp)).length : 0);
  // Every product imported needs a sale price too (owner, 14 Nov 2026): read, typed here, or its own in Munim.
  const saleRule = mrpRule && !!saleKey;
  /** A row's field as it goes in: an unread row's fix, else as typed or read. */
  const fieldOf = (r: ImportRow, key: string | undefined): string => (!key ? '' : r.status === 'UNREAD' ? typed(r, key) : valueOf(r, key));
  /** The sale price a row ends with: typed or read, else its product's own in Munim; 0 = none. */
  const saleNum = (r: ImportRow): number => {
    const own = priceOf(fieldOf(r, saleKey));
    if (own > 0) return own;
    return r.status === 'DUPLICATE' && r.match ? munimSales.get(r.match.id) ?? 0 : 0;
  };
  /** The MRP a row is held to: typed in the MRP cell, read, or its product's own in Munim; 0 = none. */
  const mrpNum = (r: ImportRow): number => {
    const own = priceOf(mrps.get(r.row));
    if (own > 0) return own;
    const read = priceOf(fieldOf(r, 'mrp'));
    if (read > 0) return read;
    return r.status === 'DUPLICATE' && r.match ? munimMrps.get(r.match.id) ?? 0 : 0;
  };
  const unitOf = (r: ImportRow) => fieldOf(r, 'unit').trim() || cellText(r.values.unit).trim();
  /** A row's sale and cost price above its MRP, per piece (MRP × pack a case); null when within it. */
  const aboveOf = (r: ImportRow): { sale: string | null; cost: string | null } => ({
    sale: aboveMrpText(saleNum(r), mrpNum(r), r.values.pack, unitOf(r)),
    cost: aboveMrpText(fieldOf(r, costKey), mrpNum(r), r.values.pack, unitOf(r)),
  });
  const isAbove = (r: ImportRow) => { const a = aboveOf(r); return !!a.sale || !!a.cost; };
  const noSale = (r: ImportRow) => saleRule && goesIn(r) && !(saleNum(r) > 0);
  const addedSale = (a: { values: Record<string, string> }) => priceOf(saleKey ? a.values[saleKey] : '');
  const addedAbove = (a: { values: Record<string, string> }) => ({
    sale: aboveMrpText(addedSale(a), a.values.mrp, 1, a.values.unit ?? ''),
    cost: aboveMrpText(costKey ? a.values[costKey] : '', a.values.mrp, 1, a.values.unit ?? ''),
  });
  const noSaleCount = preview.rows.filter(noSale).length + (saleRule ? addedReady.filter((a) => !(addedSale(a) > 0)).length : 0);
  const aboveCount = mrpRule ? preview.rows.filter((r) => goesIn(r) && isAbove(r)).length
    + addedReady.filter((a) => { const x = addedAbove(a); return !!x.sale || !!x.cost; }).length : 0;
  // Rows without an MRP or a sale price, or with a price above the MRP, are listed in the table, past
  // its first rows too, so it can be typed. Unread rows and rows to check too: their problem shows in
  // the row (owner, 14 Nov 2026).
  const needsLook = (r: ImportRow) => r.status === 'UNREAD' || r.status === 'CHECK'
    || (mrpRule && (r.status === 'OK' || r.status === 'DUPLICATE') && (!readMrp(r) || noSale(r) || (goesIn(r) && isAbove(r))));
  const tableRows = preview.rows.filter((r, i) => i < TABLE_ROWS || needsLook(r));
  // The rows that need a look, as read (typing a price doesn't move a row away while it's typed in):
  // first in the table, and the To fix list.
  const attention = useMemo(() => new Set(preview.rows.filter(needsLook).map((r) => r.row)),
    // Worked out once per read: the rows as the file gave them.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [preview.rows]);
  const findKey = findText.trim().toLowerCase();
  const found = (r: ImportRow) => !findKey
    || [...Object.values(r.values).map((v) => cellText(v)), ...r.raw].some((v) => String(v ?? '').toLowerCase().includes(findKey));
  const kept = (r: ImportRow) => (show === 'all' ? true : show === 'fix' ? attention.has(r.row) : show === 'in' ? goesIn(r) : !goesIn(r));
  const viewRows = [...preview.rows.filter((r) => attention.has(r.row)), ...preview.rows.filter((r) => !attention.has(r.row))]
    .filter((r) => kept(r) && found(r));
  const pageCount = Math.max(1, Math.ceil(viewRows.length / perPage));
  const pageNo = Math.min(page, pageCount - 1);
  const pageRows = viewRows.slice(pageNo * perPage, pageNo * perPage + perPage);
  const pageTickable = pageRows.filter(importable);
  const showView = (v: typeof show) => { setShow(v); setPage(0); };
  /** Fixed rows with each MRP typed in the table added (a row filled in or fixed keeps its other fields). */
  /** Each row with a short name not typed in goes as a fixed row of its short name (owner, 15 Nov 2026). */
  const withShortNames = (rows: FixedRow[]): FixedRow[] => {
    const out = [...rows];
    preview.rows.forEach((r) => {
      const short = shortOf(r);
      if (!short || !importable(r) || excluded.has(r.row) || out.some((f) => f.row === r.row)) return;
      out.push({ row: r.row, values: { name: short } });
    });
    return out;
  };
  const withMrps = (rows: FixedRow[]): FixedRow[] => {
    const typedMrps = [...mrps].filter(([, v]) => above0(v));
    const out = rows.map((f) => (mrps.has(f.row) && above0(mrps.get(f.row)) ? { ...f, values: { ...f.values, mrp: mrps.get(f.row)!.trim() } } : f));
    // An unread row goes only once fixed (then it is in `rows`): its MRP alone is no row to import.
    const unreadRow = (row: number) => preview.rows.some((r) => r.row === row && r.status === 'UNREAD');
    typedMrps.forEach(([row, v]) => { if (!out.some((f) => f.row === row) && !unreadRow(row)) out.push({ row, values: { mrp: v.trim() } }); });
    // A row billed in packs keeps its pack (pieces per unit): the server holds its prices to MRP × pack.
    return out.map((f) => {
      const pack = packOf(preview.rows.find((r) => r.row === f.row)?.values.pack);
      return pack > 1 && f.values.pack == null ? { ...f, values: { ...f.values, pack: String(pack) } } : f;
    });
  };
  const excludedNow = preview.rows.filter((r) => importable(r) && excluded.has(r.row)).length;
  const toImport = counts.ok + counts.check - excludedNow + fixedRows.length + addedRows.length;
  const missing = mapping.missing.map(labelOf);
  // New products without an MRP the table can't list (past the server's 500): the file needs an MRP column.
  const listedNoMrp = mrpRule ? preview.rows.filter((r) => (r.status === 'OK' || r.status === 'CHECK') && !above0(r.values.mrp)).length : 0;
  const mrpNotListed = mrpRule ? Math.max(0, (preview.mrpMissing ?? 0) - listedNoMrp) : 0;
  const canImport = preview.canImport && missing.length === 0 && toImport + updatesNow > 0 && noMrpCount === 0
    && mrpNotListed === 0 && noSaleCount === 0 && aboveCount === 0;

  const start = () => {
    if (!canImport) return;
    onImport({
      table: mapping.table,
      headerRow: mapping.headerRow,
      // Every column as shown, so the import is exactly what was checked (a hidden qty or godown as ignored).
      mapping: [...mapping.columns].sort((a, b) => a.index - b.index).map((c) => ({ index: c.index, field: hidden(c.field) ? null : c.field })),
      excludedRows: [...excluded].filter((row) => preview.rows.some((r) => r.row === row && importable(r))),
      // Rows filled in, and products added by hand (rows the file doesn't have), go as fixed rows.
      fixedRows: withShortNames(withMrps([...fixedRows, ...editedRows, ...addedRows, ...ownEditedRows])),
      alsoDues: target === 'CUSTOMERS' && alsoDues,
      // The godowns as shown: each row in the table, and the one for all rows for the rest.
      ...(canAdd && forAll.company ? { company: forAll.company } : {}),
      ...(canAdd && forAll.category ? { category: forAll.category } : {}),
      ...(showGodowns ? {
        ...(allGodown ? { godown: allGodown } : {}),
        rowGodowns: Object.fromEntries([...preview.rows.filter((r) => takesGodown(r) && (tableRows.includes(r) || rowGodown.has(r.row))),
          ...addedRows.map((a) => addedRowOf(a.row))]
          .map((r) => [r.row, godownOf(r)]).filter(([, g]) => g !== '')),
        // The rows whose godown the owner picked: a Tally item's own godowns (10 in A, 20 in B) stay for the rest.
        pickedGodowns: [...rowGodown.keys()],
      } : {}),
      ...(target === 'PRODUCTS' && detailsOnly ? { detailsOnly: true } : {}),
      ...(updates ? {
        duplicates: 'UPDATE' as const,
        rowActions: Object.fromEntries([...skipping].filter((row) => preview.rows.some((r) => r.row === row && r.status === 'DUPLICATE'))
          .map((row) => [row, 'SKIP' as const])),
      } : {}),
    });
  };

  /** A row's godown dropdown, a product already in Munim's too. */
  const godownCell = (r: ImportRow) => {
    if (!takesGodown(r)) return null;
    return (
      <div data-testid={`import-godown-${r.row}`}>
        <SelectMenu
          value={godownOf(r)}
          options={godownOptionsOf(r)}
          onChange={(v) => pickRowGodown(r, v)}
          compact
          ariaLabel={`Godown, row ${r.row + 1}`}
          buttonClassName="w-full px-2.5 py-1 rounded-full text-xs font-semibold border border-outline-variant/40 bg-surface-container-low text-on-surface"
        />
      </div>
    );
  };

  const suggested = preview.suggestedTarget && preview.suggestedTarget !== target ? preview.suggestedTarget : null;
  // An invoice on Products: a tick that makes the footer's button open the Update Inventory review, not a hint.
  const asPurchase = suggested === 'PURCHASE_LINES' && !!onAddAsPurchase;
  const purchaseNow = asPurchase && addPurchase;
  const elsewhere = suggested && !asPurchase
    ? (detailsOnly && suggested === 'PURCHASE_LINES' ? BILL_ON_PRODUCTS : ELSEWHERE[suggested]) : undefined;
  const header = preview.header;
  const headerBits = header ? [
    header.party, header.invoiceNumber && `No. ${header.invoiceNumber}`, header.date,
    header.total != null && `Total Rs. ${header.total.toLocaleString('en-IN', { minimumFractionDigits: 2 })}`,
  ].filter(Boolean) as string[] : [];
  const notes = preview.notes;
  const leftOut = unread.length - fixedRows.length;
  const footerNote = purchaseNow ? null : missing.length > 0 ? `No ${missing.join(', ')} was read, so nothing can be imported.`
    : toImport + updatesNow <= 0 ? 'Nothing left to import.'
      : mrpNotListed > 0 ? `${preview.mrpMissing} products in this file have no MRP. Add an MRP column to the file and choose it again.`
      : noMrpCount > 0 ? `Type the MRP for ${noMrpCount} item${noMrpCount === 1 ? '' : 's'} to import.`
      : noSaleCount > 0 ? `Type the sale price for ${noSaleCount} item${noSaleCount === 1 ? '' : 's'} to import.`
      : aboveCount > 0 ? `Sale or cost price is above the MRP on ${aboveCount} item${aboveCount === 1 ? '' : 's'}.`
      : leftOut > 0 ? `${leftOut} unread row${leftOut === 1 ? '' : 's'} will be left out.` : null;

  // ── The table: the same look as Update Inventory's (owner, 14 Nov 2026), edited in place.
  // Products: its product fields only (qty and godown on the Inventory page's stock list).
  const productTable = canAdd;
  const keyOf = (pattern: RegExp) => fields.find((f) => f.role === 'COLUMN' && pattern.test(f.key))?.key;
  const productKeys: { key: string | undefined; width: number }[] = [
    { key: keyOf(/^name$/), width: 200 },
    { key: keyOf(/^category$/), width: 110 },
    { key: keyOf(/^company$/), width: 110 },
    { key: keyOf(/^unit$/), width: 64 },
    { key: detailsOnly ? undefined : keyOf(/^qty$/), width: 84 },
    { key: showGodowns ? 'godown' : undefined, width: 120 },
    { key: keyOf(/^mrp$/), width: 92 },
    { key: keyOf(/sell|sale/), width: 92 },
    { key: keyOf(/cost|purchase/), width: 92 },
  ];
  const tableColumns: ReviewColumn[] = productTable
    ? productKeys.filter((c): c is { key: string; width: number } => !!c.key).map((c) => ({
      key: c.key, field: c.key, width: c.width, sticky: c.key === 'name', testId: `import-col-${c.key}`,
      label: c.key === 'godown' ? 'Godown' : labelOf(c.key),
    }))
    : columns.length === 0
      ? [{ key: 'all', label: 'What was read', width: 360 }]
      : columns.filter((col) => col.field || !ownNames.has(ownNameKey(col.heading ?? ''))).map((col, i) => ({
        key: String(col.index), field: col.field ?? '', label: col.field ? labelOf(col.field) : col.heading,
        width: col.field === 'name' || col.field === 'customer_name' ? 200 : 140, sticky: i === 0, testId: `import-col-${col.index}`,
      }));
  for (const c of ownCols) tableColumns.push({ key: `own.${c.key}`, label: c.name ?? '', width: 120, testId: `import-col-own-${c.key}` });
  if (!productTable && extraGodown) tableColumns.push({ key: 'godown', label: 'Godown', width: 140, testId: 'import-col-godown' });
  const statusOf = (r: ImportRow): RowStatus => (r.status === 'UNREAD' ? 'unread' : r.status === 'SKIPPED_TOTAL' ? 'total'
    : r.status === 'DUPLICATE' ? (updating(r) ? 'munim' : 'off') : importable(r) && excluded.has(r.row) ? 'off'
      : r.status === 'CHECK' ? 'check' : 'new');
  /** A row's problem in plain words, under its name. */
  const noteOf = (r: ImportRow): { text: string; tone: 'warn' | 'danger' | 'info' } | null => {
    if (r.status === 'UNREAD') {
      return isFixed(r) ? { text: 'Fixed: it will be imported', tone: 'info' }
        : { text: `Couldn't read this row: type its ${fields.filter((f) => f.required).map((f) => f.label.toLowerCase()).join(', ') || 'details'}`, tone: 'danger' };
    }
    // A case size the server worked out (1 CS = 24 pieces) comes as a note; else from values.pack.
    const pack = Number(r.values.pack);
    const text = notesText(r.notes)
      || (pack > 1 ? `1 ${cellText(r.values.unit).trim() || 'CS'} = ${pack.toLocaleString('en-IN')} pieces` : '');
    if (!text) return null;
    return { text, tone: r.status === 'CHECK' ? 'warn' : 'info' };
  };
  const moneyKey = (key: string) => /mrp|sell|sale|cost|purchase|price|qty|balance|amount|due/.test(key);
  /** A typed cell: a file row's (editable), an unread row's fix, or a product added by hand. */
  const inputCell = (r: ImportRow, key: string, value: string, onChange: (v: string) => void, testId: string, opts?: { required?: boolean; sticky?: boolean; note?: ReactNode; disabled?: boolean; title?: string }) => {
    const label = `${labelOf(key)}, row ${r.row + 1}`;
    const needs = !!opts?.required && value.trim() === '';
    const box = key === 'category' || key === 'company' ? (
      <SuggestInput value={value} onChange={(v) => onChange(v.slice(0, 100))} options={key === 'category' ? categories : companies}
        placeholder="—" ariaLabel={label} testId={testId} floating disabled={opts?.disabled} className={`${CELL_SUGGEST} w-full`} />
    ) : (
      <input type="text" value={value} onChange={(e) => onChange(e.target.value)} disabled={opts?.disabled}
        inputMode={moneyKey(key) ? 'decimal' : undefined} placeholder={opts?.required ? 'Type it' : '—'}
        aria-label={label} data-testid={testId} title={opts?.title ?? (value || undefined)}
        className={`${CELL_INPUT} ${needs ? CELL_NEEDS : CELL_OK}`} />
    );
    return (
      <ReviewCell key={key} sticky={opts?.sticky}>
        {box}
        {opts?.note}
      </ReviewCell>
    );
  };
  const noteLine = (r: ImportRow) => {
    const n = noteOf(r);
    return n ? <RowNote text={n.text} tone={n.tone} testId={`import-row-note-${r.row}`} /> : null;
  };
  /** A product row (from the file): every product field typed in place. */
  const productRow = (r: ImportRow) => {
    const unreadRow = r.status === 'UNREAD';
    const canType = unreadRow || editable(r);
    const off = statusOf(r) === 'off' || r.status === 'SKIPPED_TOTAL';
    return tableColumns.map((c) => {
      const key = c.key;
      const sticky = c.sticky;
      const note = key === 'name' ? noteLine(r) : null;
      // A short name's box: the bill's full name on hover.
      const title = key === 'name' && shortOf(r) && billNameOf(r) ? `On the bill: ${billNameOf(r)}` : undefined;
      if (key === 'godown') return <ReviewCell key={key}>{godownCell(r)}</ReviewCell>;
      const def = ownDefOf(key);
      if (def) {
        // An own column's value as the file has it, typed over by its kind (a date picker, Yes/No, its choices).
        const v = unreadRow ? (fixes.get(r.row)?.[key] ?? extraOf(r)[key.slice(4)] ?? '') : valueOf(r, key);
        if (!canType || off) {
          return (
            <ReviewCell key={key} className={off ? 'line-through' : ''}>
              <CellText text={shownValue(def, v)} muted={off} />
            </ReviewCell>
          );
        }
        return (
          <ReviewCell key={key}>
            <OwnColumnCell def={def} value={v} onChange={(x) => (unreadRow ? setFix(r, key, x) : setEdit(r, key, x))}
              ariaLabel={`${def.name ?? ''}, row ${r.row + 1}`} testId={`import-row-${key}-${r.row}`} className={`${CELL_INPUT} ${CELL_OK}`} />
          </ReviewCell>
        );
      }
      if (key === 'mrp' && mrpRule && r.status !== 'SKIPPED_TOTAL') {
        // An unread row's MRP too, once its name is typed (it is then imported, so it needs one).
        const munim = r.status === 'DUPLICATE' && r.match ? munimMrps.get(r.match.id) : undefined;
        const shown = mrps.get(r.row) ?? (unreadRow ? typed(r, 'mrp') : valueOf(r, 'mrp') || (munim && munim > 0 ? String(munim) : ''));
        return (
          <ReviewCell key={key}>
            <MrpCellInput value={shown} onChange={(v) => setMrps((m) => new Map(m).set(r.row, v))} needed={noMrp(r)}
              disabled={off} label={`MRP, row ${r.row + 1}`} testId={`import-row-mrp-${r.row}`} />
          </ReviewCell>
        );
      }
      if (mrpRule && (key === saleKey || key === costKey) && !off && canType) {
        // Sale and cost price: "Sale price needed", red above the MRP (per piece), "per CS" on a line in packs.
        const isSale = key === saleKey;
        const munim = isSale && r.status === 'DUPLICATE' && r.match ? munimSales.get(r.match.id) ?? 0 : 0;
        const above = goesIn(r) ? aboveOf(r)[isSale ? 'sale' : 'cost'] : null;
        return (
          <ReviewCell key={key}>
            <PriceCellInput numeric={false} value={fieldOf(r, key)}
              onChange={(v) => (unreadRow ? setFix(r, key, v) : setEdit(r, key, v))}
              needed={isSale && noSale(r)} above={above} perUnit={perUnitText(unitOf(r), r.values.pack)}
              max={mrpLimit(mrpNum(r), r.values.pack)} placeholder={munim > 0 ? munim.toLocaleString('en-IN') : '—'}
              label={`${labelOf(key)}, row ${r.row + 1}`} testId={unreadRow ? `import-fix-${r.row}-${key}` : `import-row-${key}-${r.row}`} />
          </ReviewCell>
        );
      }
      if (unreadRow) {
        return inputCell(r, key, typed(r, key), (v) => setFix(r, key, v), `import-fix-${r.row}-${key}`,
          { required: fieldByKey.get(key)?.required, sticky, note, title });
      }
      const value = valueOf(r, key);
      if (!canType || off) {
        return (
          <ReviewCell key={key} sticky={sticky} className={off ? 'line-through' : ''}>
            <CellText text={value} muted={off} />
            {note}
          </ReviewCell>
        );
      }
      return inputCell(r, key, value, (v) => setEdit(r, key, v), `import-row-${key}-${r.row}`, { required: key === 'name', sticky, note, title });
    });
  };
  /** Any other list (customers, suppliers, dues): the file's columns, read; an unread row's typed in place. */
  const plainRow = (r: ImportRow) => tableColumns.map((c, i) => {
    const note = i === 0 ? noteLine(r) : null;
    if (c.key === 'godown') return <ReviewCell key={c.key}>{godownCell(r)}</ReviewCell>;
    const def = ownDefOf(c.key);
    if (def) {
      // Typed over by its kind, as on the Products review (owner, 22 Nov 2026); what's typed is what's saved.
      const off = statusOf(r) === 'off' || r.status === 'SKIPPED_TOTAL';
      const unreadRow = r.status === 'UNREAD';
      const read = extraOf(r)[c.key.slice(4)] ?? '';
      const v = (unreadRow ? fixes.get(r.row)?.[c.key] : ownEdits.get(r.row)?.[c.key]) ?? read;
      if (off) {
        return (
          <ReviewCell key={c.key} className="line-through">
            <CellText text={shownValue(def, v)} muted />
          </ReviewCell>
        );
      }
      return (
        <ReviewCell key={c.key}>
          <OwnColumnCell def={def} value={v} onChange={(x) => (unreadRow ? setFix(r, c.key, x) : setOwnEdit(r, c.key, x))}
            ariaLabel={`${def.name ?? ''}, row ${r.row + 1}`} testId={`import-row-${c.key}-${r.row}`} className={`${CELL_INPUT} ${CELL_OK}`} />
        </ReviewCell>
      );
    }
    if (c.key === 'all') {
      return (
        <ReviewCell key={c.key}>
          <CellText text={Object.entries(r.values).map(([k, v]) => `${labelOf(k)}: ${cellText(v)}`).join(' · ') || r.raw.join(' | ')} />
          {note}
        </ReviewCell>
      );
    }
    const col = columns.find((x) => String(x.index) === c.key);
    if (col && col === godownColumn) return <ReviewCell key={c.key}>{godownCell(r)}</ReviewCell>;
    if (r.status === 'UNREAD' && col?.field) {
      return inputCell(r, col.field, typed(r, col.field), (v) => setFix(r, col.field!, v), `import-fix-${r.row}-${col.field}`,
        { required: fieldByKey.get(col.field)?.required, sticky: c.sticky, note });
    }
    const off = statusOf(r) === 'off' || r.status === 'SKIPPED_TOTAL';
    const text = !col ? '' : col.field && allOf(col.field) != null && r.status !== 'SKIPPED_TOTAL' ? allOf(col.field)!
      : fromRows ? cellText(col.field ? r.values[col.field] : null) : r.raw[col.index] ?? (col.field ? cellText(r.values[col.field]) : '');
    return (
      <ReviewCell key={c.key} sticky={c.sticky} className={off ? 'line-through' : ''}>
        <CellText text={text} muted={off || !col?.field} />
        {note}
      </ReviewCell>
    );
  });
  const pager = (
    <div className="table-pager px-4 sm:px-6 py-2 flex flex-wrap items-center justify-between gap-2 bg-white border-t border-outline-variant/40"
      data-testid="import-review-pager">
      <div className="flex items-center gap-2 text-sm text-outline">
        <span className="sm:hidden">Per page:</span><span className="max-sm:hidden">Items per page:</span>
        <SelectMenu
          value={String(perPage)}
          options={PAGE_SIZES.map((n) => ({ value: String(n), label: String(n) }))}
          onChange={(v) => { setPerPage(Number(v)); setPage(0); }}
          ariaLabel="Items per page"
          buttonClassName="pl-3 pr-3 py-1.5 bg-surface-container-low rounded-lg text-sm font-semibold text-on-surface outline-none cursor-pointer hover:bg-surface-container-high transition-colors"
        />
      </div>
      <div className="flex items-center gap-2">
        <button type="button" onClick={() => setPage(Math.max(0, pageNo - 1))} disabled={pageNo === 0}
          style={{ ...savePrintLook, padding: '8px 14px' }} className="disabled:opacity-40 disabled:cursor-not-allowed" data-testid="import-review-prev">
          <ChevronLeft size={14} />
          Previous
        </button>
        <button type="button" onClick={() => setPage(Math.min(pageCount - 1, pageNo + 1))} disabled={pageNo >= pageCount - 1}
          style={{ ...savePrintLook, padding: '8px 14px' }} className="disabled:opacity-40 disabled:cursor-not-allowed" data-testid="import-review-next">
          Next
          <ChevronRight size={14} />
        </button>
      </div>
    </div>
  );
  // The page's tick box: ticks or unticks the rows on this page that can be imported.
  const rowHead = pageTickable.length > 0 ? (
    <input
      type="checkbox"
      checked={pageTickable.every((r) => !excluded.has(r.row))}
      onChange={(e) => setExcluded((cur) => {
        const next = new Set(cur);
        pageTickable.forEach((r) => (e.target.checked ? next.delete(r.row) : next.add(r.row)));
        return next;
      })}
      aria-label="Tick or untick this page"
      title="Tick or untick this page"
      data-testid="import-review-page-tick"
      className="w-4 h-4 accent-[var(--color-primary)] cursor-pointer align-middle"
    />
  ) : undefined;
  const table = (
    <ReviewTableShell columns={tableColumns} testId="import-review-table" rowHead={rowHead} footer={viewRows.length > 0 ? pager : undefined}>
      {pageRows.map((r) => {
        const status = statusOf(r);
        return (
          <tr key={r.row} data-testid="import-review-row" data-row={r.row} data-status={r.status}
            className={`border-t border-outline-variant/30 align-top ${r.status === 'UNREAD' && !isFixed(r) ? ROW_DANGER : r.status === 'CHECK' ? ROW_WARN : ROW_PLAIN}`}>
            <RowTickCell n={r.row + 1} status={status}
              checked={importable(r) ? !excluded.has(r.row) : r.status === 'DUPLICATE' && updates ? updating(r) : undefined}
              onToggle={(on) => (importable(r) ? toggle(r.row, on) : setAction(r.row, on ? 'UPDATE' : 'SKIP'))}
              label={r.status === 'DUPLICATE' ? `Update row ${r.row + 1}, already in Munim` : `Import row ${r.row + 1}`}
              statusTitle={r.status === 'DUPLICATE' && r.match ? `Already in Munim as ${r.match.name}` : undefined}
              tickTestId={r.status === 'DUPLICATE' ? `import-row-action-${r.row}` : `import-row-tick-${r.row}`} />
            {productTable ? productRow(r) : plainRow(r)}
          </tr>
        );
      })}
      {productTable && added.map((a, i) => {
        const ar = addedRowOf(a.row);
        const value = (key: string) => a.values[key] ?? allOf(key) ?? '';
        return (
          <tr key={a.row} data-testid="import-added-row" data-row={a.row} className={`border-t border-outline-variant/30 align-top ${ROW_PLAIN}`}>
            <RowTickCell n={preview.rows.length + i + 1} status="new" onRemove={() => removeAdded(a.row)} label="Remove this product"
              tickTestId={`import-added-remove-${a.row}`} />
            {tableColumns.map((c) => {
              if (c.key === 'godown') return <ReviewCell key={c.key}>{godownCell(ar)}</ReviewCell>;
              const def = ownDefOf(c.key);
              if (def) {
                return (
                  <ReviewCell key={c.key}>
                    <OwnColumnCell def={def} value={a.values[c.key] ?? ''} onChange={(v) => setAddedField(a.row, c.key, v)}
                      ariaLabel={`${def.name ?? ''}, new product`} testId={`import-added-${c.key}-${a.row}`} className={`${CELL_INPUT} ${CELL_OK}`} />
                  </ReviewCell>
                );
              }
              if (c.key === 'mrp' && mrpRule) {
                return (
                  <ReviewCell key={c.key}>
                    <MrpCellInput value={value('mrp')} onChange={(v) => setAddedField(a.row, 'mrp', v)} needed={(a.values.name ?? '').trim() !== '' && !above0(a.values.mrp)}
                      label="MRP, new product" testId={`import-row-mrp-${a.row}`} />
                  </ReviewCell>
                );
              }
              if (mrpRule && (c.key === saleKey || c.key === costKey)) {
                const isSale = c.key === saleKey;
                const named = (a.values.name ?? '').trim() !== '';
                return (
                  <ReviewCell key={c.key}>
                    <PriceCellInput numeric={false} value={value(c.key)} onChange={(v) => setAddedField(a.row, c.key, v)}
                      needed={isSale && named && !(addedSale(a) > 0)} above={named ? addedAbove(a)[isSale ? 'sale' : 'cost'] : null}
                      max={mrpLimit(a.values.mrp, 1)} label={`${labelOf(c.key)}, new product`} testId={`import-added-${c.key}-${a.row}`} />
                  </ReviewCell>
                );
              }
              return inputCell(ar, c.key, value(c.key), (v) => setAddedField(a.row, c.key, v), `import-added-${c.key}-${a.row}`,
                { required: c.key === 'name', sticky: c.sticky });
            })}
          </tr>
        );
      })}
      {pageRows.length === 0 && added.length === 0 && (
        <tr><td colSpan={tableColumns.length + 1} className="px-3 py-6 text-center text-sm text-outline">
          {preview.rows.length === 0 ? 'No rows were read from this file.' : 'No rows match.'}
        </td></tr>
      )}
    </ReviewTableShell>
  );

  return (
    <>
      <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain px-5 sm:px-7 py-5 space-y-4" data-testid="import-review">
        {/* Counts, and what the file is */}
        <div className="text-base font-extrabold text-on-surface" data-testid="import-review-counts">{countsText(counts, target, skippedNow)}</div>
        <div className="text-xs text-outline -mt-3 break-words">
          {preview.fileName}
          {preview.pages > 1 && ` · ${preview.pages} ${preview.format === 'XLSX' || preview.format === 'XLS' ? 'sheets' : 'pages'}`}
        </div>

        {asPurchase && (
          <label className="flex items-start gap-2.5 rounded-xl border border-outline-variant/40 px-3 py-2.5 text-sm text-on-surface cursor-pointer"
            data-testid="import-review-purchase">
            <input type="checkbox" checked={addPurchase} onChange={(e) => setAddPurchase(e.target.checked)}
              data-testid="import-review-add-purchase" className="mt-0.5 accent-[var(--color-primary)]" />
            <span>
              <b>Add as a purchase</b>
              <span className="block text-xs text-outline">Records the stock and the supplier's due. Unticked, the lines are imported as products.</span>
            </span>
          </label>
        )}
        {elsewhere && (
          <div className="flex items-start gap-2 rounded-xl bg-[var(--warn-soft)] px-3 py-2 text-xs text-on-surface" data-testid="import-review-suggested">
            <Info size={14} className="shrink-0 mt-0.5" />
            <span>{elsewhere}</span>
          </div>
        )}
        {(preview.titles.length > 0 || headerBits.length > 0) && (
          <div className="text-xs text-on-surface-variant break-words" data-testid="import-review-titles">
            <span className="font-semibold">From the file: </span>
            {[...preview.titles.slice(0, 3), ...headerBits].join(' · ')}
          </div>
        )}

        {/* The godown for all rows and Add product, above the table; then what's missing */}
        {(showGodowns || canAdd) && (
          // For all rows: the godown, company and category, each labelled above its box; two to a
          // line on phones, one line on wider screens; Add product at the end.
          <div className="grid grid-cols-2 sm:flex sm:flex-wrap sm:items-end gap-2 sm:gap-3">
            {showGodowns && (
              <div className="flex flex-col gap-1 min-w-0 sm:w-44">
                <span className="text-xs font-semibold text-outline">Godown for all rows</span>
                <div data-testid="import-review-godown" className="min-w-0 [&>button]:w-full">
                  <SelectMenu
                    value={allGodown ?? mainGodown?.name ?? ''}
                    options={godownChoices}
                    onChange={pickAllGodowns}
                    compact
                    ariaLabel="Godown for all rows"
                    buttonClassName="h-8 px-3 rounded-lg bg-surface-container-low text-xs font-semibold text-on-surface"
                  />
                </div>
              </div>
            )}
            {/* Company only: a bill's products are one company's, their categories differ (owner, 3 Nov 2026). */}
            {canAdd && (
              <div className="flex flex-col gap-1 min-w-0 sm:w-44">
                <span className="text-xs font-semibold text-outline">Company for all rows</span>
                <SuggestInput
                  value={allCompany}
                  onChange={setAllCompany}
                  onPick={(v) => setAll('company', v)}
                  options={companies}
                  placeholder="e.g. Plasto"
                  ariaLabel="Company for all rows"
                  testId="import-review-all-company"
                  className="h-8 px-3 rounded-lg bg-surface-container-low text-xs font-semibold text-on-surface outline-none focus:ring-2 focus:ring-primary/20 placeholder:font-normal placeholder:text-outline"
                />
              </div>
            )}
            {canAdd && (
              <button type="button" onClick={openAdd} data-testid="import-review-add-row"
                className="self-end sm:ml-auto h-8 inline-flex items-center justify-center gap-1.5 px-3 rounded-lg border border-outline-variant/50 text-xs font-semibold text-primary hover:bg-primary/5">
                <Plus size={14} />Add product
              </button>
            )}
          </div>
        )}
        {missing.length > 0 && (
          <div role="alert" className="flex items-start gap-2 rounded-xl bg-[var(--danger-soft)] px-3 py-2 text-sm text-on-surface" data-testid="import-review-missing">
            <AlertTriangle size={15} className="shrink-0 mt-0.5 text-[var(--danger)]" />
            <span>
              We couldn't read the {missing.map((m, i) => <span key={m}>{i > 0 && ', the '}<b>{m}</b></span>)} in this file: nothing
              can be imported without {missing.length === 1 ? 'it' : 'them'}. Try a clearer file or photo.
            </span>
          </div>
        )}

        {/* Find a row, and keep the table to one kind (owner, 16 Nov 2026). Rows that need a look come first. */}
        {preview.rows.length > PAGE_SIZES[0] && (
          <div className="flex flex-wrap items-center gap-2" data-testid="import-review-find">
            <label className="relative flex-1 min-w-[200px] sm:max-w-sm">
              <Search size={15} className="absolute left-3 top-1/2 -translate-y-1/2 text-outline" />
              <input
                value={findText}
                onChange={(e) => { setFindText(e.target.value); setPage(0); }}
                placeholder="Find a row in the file…"
                aria-label="Find a row in the file"
                className="w-full h-9 pl-9 pr-3 rounded-xl bg-surface-container-low text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
              />
            </label>
            {([
              ['all', `All ${preview.rows.length}`],
              ['in', `To import ${preview.rows.filter(goesIn).length}`],
              ['out', `Left out ${preview.rows.filter((r) => !goesIn(r)).length}`],
              ...(attention.size > 0 ? [['fix', `To fix ${attention.size}`]] : []),
            ] as [typeof show, string][]).map(([key, text]) => (
              <button
                key={key}
                type="button"
                onClick={() => showView(key)}
                data-testid={`import-review-show-${key}`}
                className={`h-8 px-3 rounded-full text-xs font-semibold border-[1.5px] transition-colors ${show === key
                  ? 'border-primary bg-primary-container text-primary'
                  : 'border-outline-variant/70 bg-white text-on-surface-variant hover:bg-surface-container-low'}`}
              >
                {text}
              </button>
            ))}
          </div>
        )}
        {table}
        {/* A file longer than the review gets (500 rows): the rest are imported as read. */}
        {counts.rows > preview.rows.length && (
          <div className="text-[11px] text-outline -mt-2">
            {preview.rows.length.toLocaleString('en-IN')} of {counts.rows.toLocaleString('en-IN')} rows are shown here; the rest are imported as read.
          </div>
        )}

        {target === 'CUSTOMERS' && counts.withBalance > 0 && (
          <label className="flex items-start gap-2.5 rounded-xl border border-outline-variant/40 px-3 py-2.5 text-sm text-on-surface cursor-pointer">
            <input type="checkbox" checked={alsoDues} onChange={(e) => setAlsoDues(e.target.checked)}
              data-testid="import-review-also-dues" className="mt-0.5 accent-[var(--color-primary)]" />
            <span>
              <b>Also add balances as opening dues</b>
              <span className="block text-xs text-outline">{countOf(counts.withBalance, 'CUSTOMERS')} in this file {counts.withBalance === 1 ? 'has' : 'have'} a balance. Unticked, only their details are imported.</span>
            </span>
          </label>
        )}

        {notes.length > 0 && (
          <div className="text-xs text-outline space-y-0.5" data-testid="import-review-notes">
            {(allNotes ? notes : notes.slice(0, 3)).map((n, i) => <div key={i} className="break-words">· {n}</div>)}
            {notes.length > 3 && (
              <button type="button" onClick={() => setAllNotes((v) => !v)} className="font-semibold underline text-on-surface-variant">
                {allNotes ? 'Fewer notes' : `${notes.length - 3} more note${notes.length - 3 === 1 ? '' : 's'}`}
              </button>
            )}
          </div>
        )}
      </div>

      <div className="px-5 sm:px-7 py-4 border-t border-outline-variant/40 bg-surface-container-low/60 flex flex-wrap items-center justify-end gap-x-3 gap-y-2">
        {footerNote && (
          <div className={`w-full sm:w-auto sm:flex-1 text-xs ${missing.length > 0 ? 'text-[var(--danger)] font-semibold' : 'text-outline'}`}>
            {footerNote}
          </div>
        )}
        <div className="flex items-center gap-2">
          {onReadAgain && preview.mapping.source === 'VISION' && (
            <button type="button" onClick={onReadAgain} style={{ ...savePrintLook, borderColor: '#c9c4b1' }}
              title="Have the file read again" data-testid="import-review-read-again">
              Read again
            </button>
          )}
          <button type="button" onClick={onCancel} style={{ ...savePrintLook, borderColor: '#c9c4b1' }} data-testid="import-review-cancel">
            Cancel
          </button>
          {/* One label either way; ticked "Add as a purchase", it opens the purchase's review instead. */}
          <button type="button" onClick={purchaseNow ? () => onAddAsPurchase?.(addedLines) : start}
            disabled={!purchaseNow && !canImport} className={primaryBtn} data-testid="import-review-import">
            {updatesNow <= 0 ? `Import ${toImport > 0 ? countOf(toImport, target) : ''}`
              : toImport > 0 ? `Import ${toImport.toLocaleString('en-IN')} new · update ${updatesNow.toLocaleString('en-IN')}`
                : `Update ${countOf(updatesNow, target)}`}
          </button>
        </div>
      </div>
    </>
  );
}
