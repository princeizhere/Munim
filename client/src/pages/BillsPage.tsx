import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Download,
  X,
  ChevronLeft,
  ChevronRight,
  Eye,
  Pencil,
  Search,
  ImagePlus,
  Camera,
  Loader2,
  Trash2,
  ChevronDown,
  CreditCard,
  History as HistoryIcon,
  Columns3,
} from 'lucide-react';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import BillPanel, { DeleteBillDialog } from '../components/BillPanel';
import BillHistoryPanel from '../components/BillHistoryPanel';
import DeletedBills from '../components/DeletedBills';
import { errorMessage, LoadFailed, shownError } from '../components/OrderShared';
import CustomerPickerModal from '../components/CustomerPickerModal';
import { FilterButton, MultiFilterModal, type FilterOption } from '../components/MultiFilter';
import { searchCustomerOptions } from '../lib/filterOptions';
import RecordPaymentDialog from '../components/RecordPaymentDialog';
import { customerApi } from '../services/customerApi';
import { useToast } from '../context/ToastContext';
import SelectMenu from '../components/SelectMenu';
import { billApi, type BillRow as BillListRow, type BillSummary, type ParsedBillItem } from '../services/billApi';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import type { Customer, Product } from '../types';
import { useAuth } from '../context/AuthContext';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { canTakePhoto } from '../lib/camera';
import { ProductSearch } from '../components/UpdateInventoryFromBillModal';
import { DOCUMENT_FILES, DOCUMENT_FILES_REFUSED, acceptsFile } from '../services/importApi';
import { PERMISSIONS } from '../lib/permissions';
import { iconBtn } from '../lib/adminList';
import { fetchAllPages } from '../lib/allPages';
import { downloadCsv } from '../lib/csv';
import { toIsoDate } from '../lib/dateRange';
import { BILL_STATUS_STYLES, billStatus, type BillLinkState, type BillStatus } from '../lib/bills';
import QtyInput from '../components/QtyInput';
import { ColumnCell, ColumnHeading, ColumnsButton, OwnValuesDialog, usePageColumns } from '../components/ListColumns';
import { exportColumns, tableMinWidth, valuesChanged, type BuiltInColumn } from '../lib/columns';
import { lineAmount, roundQty } from '../lib/quantity';

/**
 * View-model used by the table. Built from the server's rows (BillListRow: no lines, payments or
 * returns) — no hardcoded sample rows. The row is kept on `apiBill` for the CSV export and the
 * row's actions; an opened bill is read whole by its panel (BillPanel).
 */
interface BillRow {
  id: number;
  billNumber: string;
  customer: string;
  customerId: number | null;
  date: string;
  time: string;
  amount: string;
  amountNum: number;
  status: BillStatus;
  apiBill: BillListRow;
}

// Made once, not for every row on every render (the same output as toLocale…String).
const rsFormat = new Intl.NumberFormat('en-IN', { minimumFractionDigits: 2 });
const dateFormat = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });
const timeFormat = new Intl.DateTimeFormat('en-IN', { hour: '2-digit', minute: '2-digit', hour12: false });

const formatRs = (n: number) => `Rs. ${rsFormat.format(n ?? 0)}`;
const formatDate = (iso: string) => dateFormat.format(new Date(iso));
const formatTime = (iso: string) => timeFormat.format(new Date(iso));

const toBillRow = (b: BillListRow): BillRow => ({
  id: b.id,
  billNumber: b.billNumber,
  customer: b.customerName ?? 'Walk-in Customer',
  customerId: b.customerId,
  date: formatDate(b.createdAt),
  time: formatTime(b.createdAt),
  amount: formatRs(b.totalAmount ?? 0),
  amountNum: b.totalAmount ?? 0,
  status: billStatus(b),
  apiBill: b,
});

/** Same outlined-peach button look used across Billing/Customers/Products. */
const savePrintLook: React.CSSProperties = {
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
  whiteSpace: 'nowrap' as const,
  fontFamily: 'inherit',
  outline: 'none',
};

/** The Bills table's own columns (renamed, hidden and moved per firm: components/ListColumns). */
const BILL_COLUMNS: BuiltInColumn<BillRow>[] = [
  { key: 'number', name: 'Bill Number', fixed: true, className: 'text-sm font-semibold text-primary truncate', cell: (b) => `#${b.billNumber}` },
  { key: 'customer', name: 'Customer Name', className: 'text-sm font-semibold text-on-surface truncate', cell: (b) => b.customer },
  {
    key: 'date', name: 'Date / Time',
    cell: (b) => (
      <>
        <div className="text-sm text-on-surface">{b.date}</div>
        <div className="text-[11px] text-outline truncate">
          {b.time}{b.apiBill.createdByName ? ` · by ${b.apiBill.createdByName}` : ''}
        </div>
      </>
    ),
  },
  { key: 'total', name: 'Total Amount', className: 'text-sm font-bold text-on-surface', cell: (b) => b.amount },
  {
    key: 'status', name: 'Status', className: 'flex items-center justify-center',
    cell: (b) => (
      <span className={`inline-flex items-center text-[10px] font-bold uppercase tracking-wider text-white px-2 py-0.5 rounded-md ${BILL_STATUS_STYLES[b.status]}`}>
        {b.status}
      </span>
    ),
  },
];

export default function BillsPage() {
  const { hasPermission } = useAuth();
  const shopId = usePageFirmId();
  const canManage = hasPermission(PERMISSIONS.BILLS_MANAGE);
  // The firm's columns: renamed, hidden, moved, and its own (owner, 16 Nov 2026). A bill's values in its
  // own columns are filled from its row (the bill itself is changed on Billing).
  const cols = usePageColumns('bills', BILL_COLUMNS);
  const [fillingBill, setFillingBill] = useState<BillListRow | null>(null);
  // "Add Bill" parses a photo and creates a bill, so it needs billing rights —
  // not BILLS_MANAGE, which an Accountant holds purely to record payments.
  const canCreateBills = hasPermission(PERMISSIONS.BILLING_CREATE);
  const canChangePrice = hasPermission(PERMISSIONS.BILLING_PRICE_CHANGE);
  // Editing reopens the bill in Billing, so it needs billing rights too.
  const canEditBills = canManage && canCreateBills;
  // Deleting a bill is limited to the shop's Owner and Manager.
  const canDeleteBills = hasPermission(PERMISSIONS.BILLS_DELETE);
  // Record Payment is the customer's (the Customers page's window), so it needs CUSTOMERS_MANAGE.
  const canRecordPayment = hasPermission(PERMISSIONS.CUSTOMERS_MANAGE);
  const { showToast } = useToast();
  // The bill whose Record Payment is open, with its customer (read when it's pressed).
  const [paying, setPaying] = useState<{ customer: Customer; bill: { id: number; due: number } } | null>(null);
  const [payLoading, setPayLoading] = useState<number | null>(null);
  // Take photo, next to Add Bill on phones and tablets: the rear camera, then the same reading.
  const camera = canCreateBills && canTakePhoto();
  // The phone toolbar, a 6-column grid with `order` (owner, 16 Nov 2026): row 1 All Customers, Deleted
  // Bills and Columns; row 2 Add Bill, Take photo and Export to CSV; each row's buttons share it equally.
  // With only All Customers and Export, both on one row.
  const viewButtons = 1 + (canDeleteBills ? 1 : 0) + (cols.canEdit || cols.canEditOwn ? 1 : 0);
  const actionButtons = 1 + (canCreateBills ? 1 : 0) + (camera ? 1 : 0);
  const spanOf = (n: number) => (viewButtons === 1 && actionButtons === 1 ? 'col-span-3' : n === 3 ? 'col-span-2' : n === 2 ? 'col-span-3' : 'col-span-6');
  const viewSpan = `${spanOf(viewButtons)} max-sm:order-1`;
  const actionSpan = `${spanOf(actionButtons)} max-sm:order-2`;
  const navigate = useNavigate();
  const location = useLocation();
  // The open bill, in the side panel: /bills?bill=<id>, from its row or a link anywhere
  // (Customers' Bill History, Billing after Update Bill).
  const [params, setParams] = useSearchParams();
  const billParam = params.get('bill') ?? '';
  const openId = /^\d+$/.test(billParam) ? Number(billParam) : null;
  // A bill's history, in its own panel: /bills?history=<id>, from the row's History icon. One panel
  // at a time: an open bill wins over a history in the same address.
  const historyParam = params.get('history') ?? '';
  const historyId = openId === null && /^\d+$/.test(historyParam) ? Number(historyParam) : null;
  // A link from another page says which: the panel's "Back to …" returns there.
  const openedFrom = (location.state as BillLinkState | null)?.from ?? null;
  const [deleteTarget, setDeleteTarget] = useState<BillListRow | null>(null);
  // Deleted Bills: who deleted which bill, with the whole bill (Owner and Manager).
  const [showDeleted, setShowDeleted] = useState(false);
  const [itemsPerPage, setItemsPerPage] = useState(10);
  const [currentPage, setCurrentPage] = useState(1);
  const [searchQuery, setSearchQuery] = useState('');
  // The two customer pickers search the firm's customers on the server as you type (never the whole list).
  const [customerPickerOpen, setCustomerPickerOpen] = useState(false);
  // The customers ticked in the Customer filter (none: every customer; owner, 19 Nov 2026: several).
  const [customerFilter, setCustomerFilter] = useState<FilterOption[]>([]);

  // Image-upload bill creation
  const fileInputRef = useRef<HTMLInputElement>(null);
  const cameraInputRef = useRef<HTMLInputElement>(null);
  const [uploading, setUploading] = useState(false);
  const [uploadError, setUploadError] = useState<string | null>(null);
  const [reviewOpen, setReviewOpen] = useState(false);
  const [reviewItems, setReviewItems] = useState<ParsedBillItem[]>([]);
  const [reviewCustomer, setReviewCustomer] = useState<Customer | null>(null);
  const [reviewCustomerPickerOpen, setReviewCustomerPickerOpen] = useState(false);
  const [paymentMode, setPaymentMode] = useState<'CASH' | 'UPI' | 'CARD'>('CASH');
  const [paidAmount, setPaidAmount] = useState<string>('');
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [saveSuccess, setSaveSuccess] = useState<string | null>(null);

  // One page of bills at a time, searched and filtered on the server (it gives at most 100 a
  // page), so the page never downloads a firm's whole history. Each row is only what the table
  // shows (BillListRow), read in one query. The figures above the table are worked out on the
  // server over every bill.
  const [pageBills, setPageBills] = useState<BillListRow[]>([]);
  const [totalPages, setTotalPages] = useState(1);
  const [summary, setSummary] = useState<BillSummary | null>(null);
  const [billsLoading, setBillsLoading] = useState(true);
  // The newest read of the list, or of the figures, failed: the page says so (with Retry)
  // instead of showing an empty firm or zeros.
  const [listFailed, setListFailed] = useState(false);
  const [summaryFailed, setSummaryFailed] = useState(false);
  // The search box once typing pauses: one request per search, not per key ("#" before a bill number is dropped).
  const [searchTerm, setSearchTerm] = useState('');
  const loadSeq = useRef(0);
  // Cancels what's still on its way when the page closes, so nothing keeps downloading after you leave.
  const leaving = useRef<AbortController | null>(null);
  useEffect(() => {
    const ctrl = new AbortController();
    leaving.current = ctrl;
    return () => ctrl.abort();
  }, []);

  useEffect(() => {
    const t = setTimeout(() => setSearchTerm(searchQuery.trim().replace(/^#/, '')), 300);
    return () => clearTimeout(t);
  }, [searchQuery]);

  const reloadBills = useCallback(async (signal = leaving.current?.signal) => {
    const id = ++loadSeq.current;
    try {
      const res = await billApi.rows(currentPage - 1, itemsPerPage, { q: searchTerm, customerIds: customerFilter.map((o) => Number(o.value)) }, signal);
      if (id !== loadSeq.current) return; // a newer page or search has been asked for
      setPageBills(res.data.content);
      setTotalPages(Math.max(1, res.data.totalPages));
      setListFailed(false);
    } catch (err) {
      if (signal?.aborted) return;
      console.error('Failed to load bills:', err);
      if (id === loadSeq.current) setListFailed(true);
    } finally {
      if (id === loadSeq.current) setBillsLoading(false);
    }
  }, [currentPage, itemsPerPage, searchTerm, customerFilter]);

  const reloadSummary = useCallback(() => {
    const signal = leaving.current?.signal;
    billApi.summary(signal)
      .then((res) => {
        setSummary(res.data);
        setSummaryFailed(false);
      })
      .catch((err) => {
        if (signal?.aborted) return;
        console.error('Failed to load bill figures:', err);
        setSummaryFailed(true);
      });
  }, []);

  useEffect(() => {
    // A newer page or search, or leaving the page, cancels this one.
    const ctrl = new AbortController();
    void reloadBills(ctrl.signal);
    return () => ctrl.abort();
  }, [reloadBills]);

  useEffect(() => {
    reloadSummary();
  }, [reloadSummary]);

  /** Retry: the list again, and the figures if they failed too. */
  const retryLoad = () => {
    void reloadBills();
    if (summaryFailed) reloadSummary();
  };

  /** `note`: a short line under the figure, e.g. the period it covers. */
  const stats: { label: string; value: string; valuePrefix?: string; valueSuffix?: string; note?: string }[] = [
    { label: 'TOTAL RECEIVABLES', valuePrefix: 'Rs.', value: (summary?.totalReceivables ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2 }) },
    { label: 'OUTSTANDING BILLS', value: String(summary?.outstandingBills ?? 0) },
    { label: 'CANCELLED (MTD)', value: String(summary?.cancelledThisMonth ?? 0) },
    // Over bills made in the last 4 months (the server reads no older ones).
    { label: 'AVG. SETTLEMENT', value: (summary?.avgSettlementDays ?? 0).toFixed(1), valueSuffix: 'Days', note: 'Last 4 months' },
  ];

  // Rows of one product at one price are one line, as the server bills them (their quantities added
  // up, then rounded once), so the total shown is the one it charges.
  const reviewTotal = (() => {
    const lines = new Map<string, { qty: number; price: number }>();
    reviewItems.forEach((it, idx) => {
      const price = Number(it.unitPrice) || 0;
      const key = it.productId != null ? `${it.productId}@${price}` : `row${idx}`;
      const line = lines.get(key);
      const qty = roundQty(Number(it.quantity) || 0);
      if (line) line.qty = roundQty(line.qty + qty);
      else lines.set(key, { qty, price });
    });
    return [...lines.values()].reduce((sum, l) => sum + lineAmount(l.qty, l.price), 0);
  })();

  const handleUploadClick = () => {
    setUploadError(null);
    fileInputRef.current?.click();
  };

  const handleCameraClick = () => {
    setUploadError(null);
    cameraInputRef.current?.click();
  };

  // Either input can take the same photo again next time.
  const clearFileInputs = () => {
    if (fileInputRef.current) fileInputRef.current.value = '';
    if (cameraInputRef.current) cameraInputRef.current.value = '';
  };

  const handleFileSelected = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    // A photo, or a PDF, Excel or CSV file of the bill: the server reads any of them.
    if (!acceptsFile(file, DOCUMENT_FILES)) {
      setUploadError(DOCUMENT_FILES_REFUSED);
      clearFileInputs();
      return;
    }
    setUploading(true);
    setUploadError(null);
    try {
      const res = await billApi.parseImage(file);
      if (!res.data || res.data.length === 0) {
        setUploadError('We could not find any line items in that file. Try a clearer photo, or the bill as a PDF or Excel file.');
        return;
      }
      // A sale is billed at the selling price: it fills in a price the photo didn't have,
      // and replaces the photo's price for anyone who may not bill at a different price.
      setReviewItems(res.data.map((it) => (it.productId != null && it.sellingPrice != null
        && (it.unitPrice == null || !canChangePrice) ? { ...it, unitPrice: it.sellingPrice } : it)));
      setReviewCustomer(null);
      setPaidAmount('');
      setPaymentMode('CASH');
      setSaveError(null);
      setSaveSuccess(null);
      setReviewOpen(true);
    } catch (err) {
      console.error('parseImage failed:', err);
      setUploadError(shownError(err, "Couldn't read the bill."));
    } finally {
      setUploading(false);
      clearFileInputs();
    }
  };

  // While the bill is saving its draft is frozen: what's sent is what's shown (the review closes on success).
  const updateItem = (idx: number, patch: Partial<ParsedBillItem>) => {
    if (saving) return;
    setReviewItems((prev) => prev.map((it, i) => (i === idx ? { ...it, ...patch } : it)));
  };
  const removeItem = (idx: number) => {
    if (saving) return;
    setReviewItems((prev) => prev.filter((_, i) => i !== idx));
  };
  /**
   * A line with no catalog match, matched by hand: billed at the product's selling price unless the
   * file had a price and this user may bill at another one (as a line matched by the server).
   */
  const pickProduct = (idx: number, p: Product) => {
    if (saving) return;
    setReviewItems((prev) => prev.map((it, i) => (i === idx ? {
      ...it,
      productId: p.id,
      matchedName: p.name,
      sellingPrice: p.sellingPrice,
      unitPrice: it.unitPrice == null || !canChangePrice ? p.sellingPrice : it.unitPrice,
    } : it)));
  };

  const handleSaveBill = async () => {
    setSaveError(null);

    const itemsForApi = reviewItems
      .filter((it) => it.productId != null && it.quantity && it.quantity > 0)
      .map((it) => ({
        productId: it.productId as number,
        quantity: roundQty(Number(it.quantity)),
        unitPrice: it.unitPrice != null ? Number(it.unitPrice) : undefined,
      }));

    if (itemsForApi.length === 0) {
      setSaveError('Each item must be matched to a product in your catalogue (the row shows "No catalogue match" — open Products and add it, or remove the row).');
      return;
    }
    if (itemsForApi.length !== reviewItems.length) {
      setSaveError('Some rows are not matched to a product yet. Remove them or match them first.');
      return;
    }
    // A blank price would be billed at the catalogue price, not the Rs 0 the total counts it as.
    const unpriced = reviewItems.find((it) => it.unitPrice == null);
    if (unpriced) {
      setSaveError(`Enter a price for ${unpriced.matchedName || unpriced.parsedName}.`);
      return;
    }

    const paidNum = paidAmount ? Number(paidAmount) : 0;
    if (!reviewCustomer && paidNum < reviewTotal - 0.004) {
      setSaveError('Select a customer — the unpaid amount is kept as their due. Or enter the full amount as paid.');
      return;
    }

    setSaving(true);
    try {
      const body = {
        customerId: reviewCustomer?.id,
        items: itemsForApi,
        paidAmount: paidAmount ? Number(paidAmount) : undefined,
        paymentMode,
      };
      // Same bill retried (e.g. the reply was lost) → same id → no duplicate bill.
      await billApi.create({ ...body, clientRequestId: saveRequestId(shopId, 'bill-photo', body) });
      clearSaveRequestId(shopId, 'bill-photo');
      setSaveSuccess('Bill saved.');
      setReviewOpen(false);
      setReviewItems([]);
      void reloadBills();
      reloadSummary();
    } catch (err) {
      console.error('create bill failed:', err);
      setSaveError(shownError(err, "Couldn't save the bill."));
    } finally {
      setSaving(false);
    }
  };

  // Build the table view from the real backend bills (no hardcoded rows): once per page that
  // arrives, not on every key typed in the search box.
  const paginatedBills: BillRow[] = useMemo(() => pageBills.map(toBillRow), [pageBills]);
  // Never past the last page, as usePagination does: deleting the only bill on
  // the last page shows the page before it, not an empty table.
  const shownPage = Math.min(currentPage, totalPages);
  useEffect(() => {
    if (currentPage > totalPages) setCurrentPage(totalPages);
  }, [currentPage, totalPages]);

  // Opening another bill or closing the panel replaces the address, never adds to the
  // history: Back still leaves the Bills page for where it came from.
  // Each replaces the other: the bill's panel or its history, never both.
  const openBill = (id: number) => setParams({ bill: String(id) }, { replace: true });
  const openHistory = (id: number) => setParams({ history: String(id) }, { replace: true });

  /** Record Payment from a bill's row: its customer's window, started on this bill for what's due on it. */
  const openPayment = async (row: BillRow) => {
    if (row.customerId == null || payLoading !== null) return;
    setPayLoading(row.id);
    try {
      const { data } = await customerApi.getById(row.customerId);
      setPaying({ customer: data, bill: { id: row.id, due: row.apiBill.dueAmount ?? 0 } });
    } catch (err) {
      showToast(errorMessage(err, "Couldn't open Record Payment"), 'error');
    } finally {
      setPayLoading(null);
    }
  };
  const closeBill = () => setParams({}, { replace: true });

  const billDeleted = (deleted: { id: number }) => {
    setPageBills((prev) => prev.filter((b) => b.id !== deleted.id));
    void reloadBills();
    reloadSummary();
    if (openId === deleted.id || historyId === deleted.id) closeBill();
  };

  // The open bill, read whole by the panel; it's shown even when the list doesn't have it
  // (another page of the list, a filter, or still loading).
  const panel = openId !== null && (
    <BillPanel
      key={openId}
      billId={openId}
      listed={pageBills.find((b) => b.id === openId) ?? null}
      from={openedFrom}
      onBack={() => navigate(-1)}
      onClose={closeBill}
      onChanged={(updated) => {
        setPageBills((prev) => prev.map((b) => (b.id === updated.id ? updated : b)));
        reloadSummary();
      }}
      onDeleted={billDeleted}
    />
  );
  const historyPanel = historyId !== null && (
    <BillHistoryPanel
      key={historyId}
      billId={historyId}
      listed={pageBills.find((b) => b.id === historyId) ?? null}
      onOpenBill={() => openBill(historyId)}
      onClose={closeBill}
    />
  );

  // Date and time are the shop's own (IST, as on screen), not UTC. Every bill the search and
  // customer filter match, read a page at a time only when Export is pressed.
  const handleExportCsv = async () => {
    let rows: BillRow[];
    const signal = leaving.current?.signal;
    try {
      rows = (await fetchAllPages((page, size) =>
        billApi.rows(page, size, { q: searchTerm, customerIds: customerFilter.map((o) => Number(o.value)) }, signal))).map(toBillRow);
    } catch (err) {
      if (!signal?.aborted) console.error('Failed to export bills:', err);
      return;
    }
    downloadCsv(
      `bills-${toIsoDate(new Date())}`,
      ['billNumber', 'customer', 'date', 'time', 'totalAmount', 'paidAmount', 'dueAmount', 'status', ...exportColumns(cols.own).headers],
      rows.map((b) => [
        b.billNumber,
        b.customer,
        toIsoDate(new Date(b.apiBill.createdAt)),
        b.time,
        b.apiBill.totalAmount,
        b.apiBill.paidAmount,
        b.apiBill.dueAmount,
        b.status,
        ...exportColumns(cols.own).cells(b.apiBill.extra),
      ]),
    );
  };

  if (billsLoading) {
    // A div, as the loaded page is: a panel opened before the list arrives then stays
    // mounted (matched by its key), keeping what's typed in it.
    return <div><BillsPageSkeleton />{panel}{historyPanel}</div>;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {/* Header */}
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Bill Ledger</h1>
        <p className="text-sm text-outline mt-1 max-w-sm">Detailed history of all client transactions and settlements.</p>
      </div>

      {/* Stats. On phones (under 640px) the cards are tighter and the figures smaller, so the
          receivables stay on one line ("Rs." smaller still), as on Customers and Products. */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 sm:gap-4 mb-6">
        {stats.map((s, i) => (
          <div key={i} className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">{s.label}</div>
            <div className="flex items-baseline gap-1 whitespace-nowrap">
              {/* No figures (still coming, or they couldn't be read): a dash, never a made-up 0. */}
              <span className="text-lg sm:text-2xl font-extrabold text-on-surface">
                {summary && s.valuePrefix && <span className="text-xs sm:text-2xl">{s.valuePrefix} </span>}
                {summary ? s.value : '—'}
              </span>
              {summary && s.valueSuffix && <span className="text-sm sm:text-lg font-bold text-on-surface italic">{s.valueSuffix}</span>}
            </div>
            {s.note && <div className="text-[11px] text-outline mt-1">{s.note}</div>}
          </div>
        ))}
      </div>

      {/* Search + Filter + Export row (on a phone: the search, then two rows of up to three buttons) */}
      <div className="mobile-toolbar grid grid-cols-6 gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-4">
        <div className="relative col-span-full flex-1 min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => { setSearchQuery(e.target.value); setCurrentPage(1); }}
            placeholder="Search bills by bill # or customer name..."
            className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
          />
        </div>
        <FilterButton
          allLabel="All Customers"
          picked={customerFilter.map((o) => o.label)}
          onOpen={() => setCustomerPickerOpen(true)}
          onClear={() => { setCustomerFilter([]); setCurrentPage(1); }}
          style={savePrintLook}
          className={viewSpan}
          title="Filter by customer"
        />
        <input
          ref={fileInputRef}
          type="file"
          accept={DOCUMENT_FILES}
          onChange={handleFileSelected}
          style={{ display: 'none' }}
        />
        {camera && (
          <input
            ref={cameraInputRef}
            type="file"
            accept="image/*"
            capture="environment"
            onChange={handleFileSelected}
            style={{ display: 'none' }}
            data-testid="bill-photo-camera-input"
          />
        )}
        {canCreateBills && (
          <button
            type="button"
            onClick={handleUploadClick}
            disabled={uploading}
            style={{ ...savePrintLook, opacity: uploading ? 0.55 : 1, cursor: uploading ? 'not-allowed' : 'pointer' }}
            className={actionSpan}
            title="Upload a photo, PDF or Excel file of a paper bill"
          >
            {uploading ? <Loader2 size={14} className="animate-spin" /> : <ImagePlus size={14} />}
            {uploading ? 'Reading bill…' : 'Add Bill'}
          </button>
        )}
        {camera && (
          <button
            type="button"
            onClick={handleCameraClick}
            disabled={uploading}
            style={{ ...savePrintLook, opacity: uploading ? 0.55 : 1, cursor: uploading ? 'not-allowed' : 'pointer' }}
            className={actionSpan}
            title="Take a photo of a paper bill"
            data-testid="bill-photo-camera"
          >
            <Camera size={14} />
            Take photo
          </button>
        )}
        {canDeleteBills && (
          <button type="button" onClick={() => setShowDeleted(true)} style={savePrintLook} className={viewSpan} title="See deleted bills and who deleted them">
            <Trash2 size={14} />
            Deleted Bills
          </button>
        )}
        <button type="button" onClick={handleExportCsv} style={savePrintLook} className={actionSpan}>
          <Download size={14} />
          Export to CSV
        </button>
        <ColumnsButton cols={cols} style={savePrintLook} className={viewSpan} />
      </div>

      {uploadError && (
        <div
          className="mb-4 px-4 py-3 rounded-xl text-sm flex items-center justify-between"
          style={{ background: '#f3f1ec', border: '1px solid #e9bfa8', color: '#56523f' }}
        >
          <span>{uploadError}</span>
          <button type="button" onClick={() => setUploadError(null)} className="ml-3 text-on-surface-variant hover:text-on-surface" aria-label="Dismiss">×</button>
        </div>
      )}
      {saveSuccess && (
        <div
          className="mb-4 px-4 py-3 rounded-xl text-sm flex items-center justify-between"
          style={{ background: '#ecf6ee', border: '1px solid #b6d7be', color: '#2f6b3a' }}
        >
          <span>{saveSuccess}</span>
          <button type="button" onClick={() => setSaveSuccess(null)} className="ml-3 text-on-surface-variant hover:text-on-surface" aria-label="Dismiss">×</button>
        </div>
      )}

      <MultiFilterModal
        open={customerPickerOpen}
        title="Customer"
        allLabel="All Customers"
        search={searchCustomerOptions}
        searchPlaceholder="Search by name, city or phone…"
        selected={customerFilter}
        onApply={(picked) => { setCustomerPickerOpen(false); setCustomerFilter(picked); setCurrentPage(1); }}
        onClose={() => setCustomerPickerOpen(false)}
        emptyText="No customers yet"
      />

      {fillingBill && (
        <OwnValuesDialog
          title={`Bill #${fillingBill.billNumber}`}
          cols={cols.own}
          extra={fillingBill.extra}
          onClose={() => setFillingBill(null)}
          onSave={async (values) => {
            if (valuesChanged(values, fillingBill.extra)) {
              const { data } = await billApi.setColumns(fillingBill.id, values);
              setPageBills((list) => list.map((b) => (b.id === data.id ? { ...b, extra: data.extra ?? null } : b)));
              showToast(`Saved on bill #${fillingBill.billNumber}`, 'success');
            }
            setFillingBill(null);
          }}
        />
      )}

      {/* Table — structure mirrors Customers page exactly */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
       <div className="overflow-x-auto">
        <div style={{ minWidth: tableMinWidth(820, 6, cols.visible.length + 1) }}>
        <div
          className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40"
          style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
        >
          {cols.visible.map((c) => <ColumnHeading key={c.key} col={c} cols={cols} />)}
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center">Actions</span>
        </div>

        {listFailed ? (
          <LoadFailed text="Couldn't load the bills." onRetry={retryLoad} />
        ) : paginatedBills.length === 0 ? (
          <div className="px-6 py-12 text-center text-sm text-outline">No bills found</div>
        ) : (
          paginatedBills.map((bill) => (
            <div
              key={bill.id}
              // Tapping anywhere on the row opens the bill (owner, 22 Nov 2026: on a phone the eye icon is off to
              // the side), except its own buttons and links, and a drag that selected text.
              onClick={(e) => {
                if ((e.target as HTMLElement).closest('button, a, input, select, textarea, [role="button"]')) return;
                if (window.getSelection()?.toString()) return;
                openBill(bill.id);
              }}
              data-testid={`bill-row-${bill.billNumber}`}
              className="items-center px-4 sm:px-6 py-4 bg-white cursor-pointer hover:bg-surface-container-low/60 transition-colors"
              style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
            >
              {cols.visible.map((c) => <ColumnCell key={c.key} col={c} row={bill} extra={bill.apiBill.extra} />)}
              {/* Every icon keeps its slot: a row without one (nothing due, a cancelled bill) gets an empty
                  space the same size, so the same icons line up down the column. */}
              <div className="flex items-center justify-center gap-1">
                {/* Record Payment: an active bill with something still due (only a customer's can be). */}
                {canRecordPayment && (bill.customerId != null && bill.apiBill.status === 'ACTIVE' && (bill.apiBill.dueAmount ?? 0) > 0 ? (
                  <button
                    onClick={() => void openPayment(bill)}
                    disabled={payLoading !== null}
                    data-tooltip="Record Payment"
                    aria-label={`Record payment for ${bill.billNumber}`}
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors"
                  >
                    {payLoading === bill.id ? <Loader2 size={15} className="animate-spin" /> : <CreditCard size={15} />}
                  </button>
                ) : <span className="w-7 h-7 shrink-0" aria-hidden />)}
                <button
                  onClick={() => openBill(bill.id)}
                  data-tooltip="View Bill"
                  aria-label="View Bill"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors"
                >
                  <Eye size={15} />
                </button>
                {/* Everything done to the bill, and who did it: to everyone who can open the bill. */}
                <button
                  onClick={() => openHistory(bill.id)}
                  data-tooltip="History"
                  aria-label={`History of ${bill.billNumber}`}
                  className={iconBtn}
                >
                  <HistoryIcon size={15} />
                </button>
                {canEditBills && (bill.apiBill.status === 'ACTIVE' && !((bill.apiBill.returnedAmount ?? 0) > 0) ? (
                  <button
                    onClick={() => navigate('/billing', { state: { editBillId: bill.id } })}
                    data-tooltip="Edit Bill"
                    aria-label="Edit Bill"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                  >
                    <Pencil size={15} />
                  </button>
                ) : <span className="w-7 h-7 shrink-0" aria-hidden />)}
                {/* The bill's values in the firm's own columns (vehicle no., order by…). */}
                {canManage && cols.own.length > 0 && (
                  <button
                    onClick={() => setFillingBill(bill.apiBill)}
                    data-tooltip="Your columns"
                    aria-label={`Fill your columns on ${bill.billNumber}`}
                    className={iconBtn}
                  >
                    <Columns3 size={15} />
                  </button>
                )}
                {canDeleteBills && (
                  <button
                    onClick={() => setDeleteTarget(bill.apiBill)}
                    data-tooltip="Delete Bill"
                    aria-label="Delete Bill"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-red-500 hover:bg-red-50 transition-colors"
                  >
                    <Trash2 size={15} />
                  </button>
                )}
              </div>
            </div>
          ))
        )}
        </div>
       </div>

        {/* Footer — white background, hairline border-t separates from body */}
        <div className="table-pager px-4 sm:px-6 py-2 flex flex-wrap items-center justify-between gap-2 bg-white border-t border-outline-variant/40">
          <div className="flex items-center gap-2 text-sm text-outline">
            <span className="sm:hidden">Per page:</span><span className="max-sm:hidden">Items per page:</span>
            <SelectMenu
              value={String(itemsPerPage)}
              options={[
                { value: '10', label: '10' },
                { value: '15', label: '15' },
                { value: '20', label: '20' },
              ]}
              onChange={(v) => { setItemsPerPage(Number(v)); setCurrentPage(1); }}
              buttonClassName="px-2 py-1.5 bg-surface rounded-lg text-sm font-semibold text-on-surface outline-none cursor-pointer hover:bg-surface-container-high focus:ring-2 focus:ring-primary/20 transition-colors"
              ariaLabel="Items per page"
            />
          </div>
          <div className="flex items-center gap-2">
            <button
              onClick={() => setCurrentPage(Math.max(1, shownPage - 1))}
              disabled={shownPage === 1}
              style={{ ...savePrintLook, padding: '8px 14px' }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              <ChevronLeft size={14} />
              Previous
            </button>
            <button
              onClick={() => setCurrentPage(Math.min(totalPages, shownPage + 1))}
              disabled={shownPage === totalPages}
              style={{ ...savePrintLook, padding: '8px 14px' }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              Next
              <ChevronRight size={14} />
            </button>
          </div>
        </div>
      </div>

      {panel}
      {historyPanel}
      {paying && (
        <RecordPaymentDialog
          customer={paying.customer}
          bill={paying.bill}
          onClose={() => setPaying(null)}
          onRecorded={() => {
            setPaying(null);
            void reloadBills();
            reloadSummary();
          }}
        />
      )}
      {showDeleted && <DeletedBills onClose={() => setShowDeleted(false)} />}
      {deleteTarget && (
        <DeleteBillDialog
          key={deleteTarget.id}
          bill={deleteTarget}
          onCancel={() => setDeleteTarget(null)}
          onDeleted={(deleted) => { setDeleteTarget(null); billDeleted(deleted); }}
        />
      )}

      {/* Review-and-save modal for image-extracted bill items */}
      {reviewOpen && (
        <div
          role="dialog"
          aria-modal="true"
          onMouseDown={() => !saving && setReviewOpen(false)}
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 50,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 12,
            background: 'rgba(41, 38, 27, 0.35)',
            backdropFilter: 'blur(8px)',
            WebkitBackdropFilter: 'blur(8px)',
          }}
        >
          <div
            onMouseDown={(e) => e.stopPropagation()}
            className="bg-white w-full max-w-2xl flex flex-col"
            style={{
              borderRadius: 'var(--r-xl)',
              boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
              maxHeight: 'calc(100vh - 24px)',
            }}
          >
            <div className="flex items-center justify-between px-6 py-4 border-b border-outline-variant/40">
              <div>
                <h3 className="text-lg font-extrabold text-on-surface tracking-tight m-0">Review extracted bill</h3>
                <p className="text-xs text-outline mt-1 m-0">Edit quantities and prices, pick a customer, then save.</p>
              </div>
              <button onClick={() => !saving && setReviewOpen(false)} className="text-outline hover:text-on-surface transition-colors">
                <X size={20} />
              </button>
            </div>

            <div className="px-6 py-4 border-b border-outline-variant/40">
              <label className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Customer</label>
              <button
                type="button"
                onClick={() => setReviewCustomerPickerOpen(true)}
                disabled={saving}
                className="mt-1 w-full flex items-center justify-between px-4 py-2.5 rounded-xl bg-surface-container-low text-sm text-on-surface hover:bg-surface-container-high transition-colors"
              >
                <span className="truncate">{reviewCustomer ? reviewCustomer.name : 'Walk-in Customer'}</span>
                <ChevronDown size={14} className="text-outline shrink-0" />
              </button>
            </div>

            <div className="flex-1 overflow-y-auto px-6 py-4">
              <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-3">Line Items ({reviewItems.length})</div>
              {reviewItems.length === 0 ? (
                <div className="py-10 text-center text-sm text-outline">No items left.</div>
              ) : (
                <div className="space-y-3">
                  {reviewItems.map((it, idx) => (
                    <div key={idx} className="rounded-xl border border-outline-variant/40 p-3">
                      <div className="flex items-start gap-3">
                        <div className="flex-1 min-w-0">
                          <div className="text-sm font-semibold text-on-surface truncate">
                            {it.matchedName || it.parsedName}
                          </div>
                          {it.productId == null ? (
                            <>
                              <div className="text-[11px] text-red-600 mt-0.5">No catalogue match — extracted as "{it.parsedName}". Pick the product, or remove the row.</div>
                              {/* The product it is, found by name on the server (as Update Inventory's lines). */}
                              <div className="flex mt-2" data-testid="bill-photo-rematch">
                                <ProductSearch name={null} onPick={(p) => pickProduct(idx, p)} />
                              </div>
                            </>
                          ) : it.matchedName && it.matchedName !== it.parsedName ? (
                            <div className="text-[11px] text-outline mt-0.5">Matched from "{it.parsedName}"</div>
                          ) : null}
                        </div>
                        <button
                          onClick={() => removeItem(idx)}
                          disabled={saving}
                          aria-label="Remove item"
                          data-tooltip="Remove"
                          className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                        >
                          <Trash2 size={14} />
                        </button>
                      </div>
                      <div className="grid grid-cols-2 gap-3 mt-3">
                        <div>
                          <label className="text-[10px] font-semibold text-outline uppercase tracking-[0.05em]">Quantity</label>
                          <QtyInput
                            value={roundQty(Number(it.quantity) || 0)}
                            blankZero
                            onChange={(n) => updateItem(idx, { quantity: n })}
                            disabled={saving}
                            className="w-full mt-1 px-3 py-2 bg-surface-container-low rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                          />
                        </div>
                        <div>
                          <label className="text-[10px] font-semibold text-outline uppercase tracking-[0.05em]">Unit Price (Rs.)</label>
                          <input
                            type="number"
                            step="0.01"
                            min={0}
                            value={it.unitPrice ?? ''}
                            readOnly={!canChangePrice}
                            disabled={saving}
                            title={!canChangePrice ? 'Billed at the selling price. Only the Owner or a Manager can change it.' : undefined}
                            onChange={(e) => updateItem(idx, { unitPrice: e.target.value === '' ? null : Number(e.target.value) })}
                            className="w-full mt-1 px-3 py-2 bg-surface-container-low rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 read-only:opacity-70"
                          />
                        </div>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>

            <div className="px-6 py-4 border-t border-outline-variant/40 space-y-4">
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="text-[10px] font-semibold text-outline uppercase tracking-[0.05em]">Payment Mode</label>
                  <SelectMenu
                    value={paymentMode}
                    options={[
                      { value: 'CASH', label: 'Cash' },
                      { value: 'UPI', label: 'UPI' },
                      { value: 'CARD', label: 'Card' },
                    ]}
                    onChange={(v) => setPaymentMode(v as 'CASH' | 'UPI' | 'CARD')}
                    disabled={saving}
                    buttonClassName="w-full mt-1 px-3 py-2 bg-surface-container-low rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                    ariaLabel="Payment Mode"
                  />
                </div>
                <div>
                  <label className="text-[10px] font-semibold text-outline uppercase tracking-[0.05em]">Paid Amount (Rs.)</label>
                  <input
                    type="number"
                    step="0.01"
                    min={0}
                    value={paidAmount}
                    onChange={(e) => setPaidAmount(e.target.value)}
                    disabled={saving}
                    placeholder={`Total: ${reviewTotal.toFixed(2)}`}
                    className="w-full mt-1 px-3 py-2 bg-surface-container-low rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                  />
                </div>
              </div>

              <div className="flex items-center justify-between text-sm">
                <span className="text-outline">Estimated total</span>
                <span className="text-on-surface font-extrabold">Rs. {reviewTotal.toLocaleString('en-IN', { minimumFractionDigits: 2 })}</span>
              </div>

              {saveError && (
                <div className="px-3 py-2 rounded-lg text-xs" style={{ background: '#fbecec', border: '1px solid #e9b6b6', color: '#8a2a2a' }}>
                  {saveError}
                </div>
              )}

              <div className="flex gap-3">
                <button
                  type="button"
                  onClick={() => setReviewOpen(false)}
                  disabled={saving}
                  style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1' }}
                >
                  Cancel
                </button>
                <button
                  type="button"
                  onClick={handleSaveBill}
                  disabled={saving || reviewItems.length === 0}
                  style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', opacity: saving || reviewItems.length === 0 ? 0.55 : 1 }}
                >
                  {saving ? <Loader2 size={14} className="animate-spin" /> : null}
                  {saving ? 'Saving…' : 'Save Bill'}
                </button>
              </div>
            </div>
          </div>

          <CustomerPickerModal
            open={reviewCustomerPickerOpen}
            selectedId={reviewCustomer?.id ?? null}
            onSelect={(c) => { if (!saving) setReviewCustomer(c); }}
            onClose={() => setReviewCustomerPickerOpen(false)}
            allowAdd
          />
        </div>
      )}
    </div>
  );
}

/**
 * Skeleton for BillsPage — mirrors the whole page: title + subtitle, the FOUR
 * stat cards in their `lg:grid-cols-4` row, the search/action bar, and the
 * 6-column ledger table.
 */
function BillsPageSkeleton() {
  const gridStyle = {
    display: 'grid',
    gridTemplateColumns: 'repeat(6, minmax(0, 1fr))',
    gap: 16,
  } as const;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="mb-6">
        <div className="sk h-8 w-52" />
        <div className="sk h-4 w-80 mt-2" />
      </div>

      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 sm:gap-4 mb-6">
        {[0, 1, 2, 3].map((i) => (
          <div key={i} className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="sk h-3 w-28 mb-2" />
            <div className="flex items-baseline gap-1">
              <div className="sk h-8 w-32" />
            </div>
          </div>
        ))}
      </div>

      <div className="flex flex-wrap items-center gap-2 sm:gap-3 mb-4">
        <div className="relative flex-1 min-w-[200px]">
          <div className="sk h-[42px] w-full rounded-xl" />
        </div>
        <div className="sk h-[38px] w-[130px] rounded-xl" />
        <div className="sk h-[38px] w-[118px] rounded-xl" />
      </div>

      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        <div className="overflow-x-auto">
          <div className="min-w-[820px]">
            <div className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40" style={gridStyle}>
              {Array.from({ length: 6 }).map((_, i) => (
                <div key={i} className="sk h-3 w-20 mx-auto" />
              ))}
            </div>
            {Array.from({ length: 10 }).map((_, r) => (
              <div key={r} className="items-center px-4 sm:px-6 py-4 bg-white" style={gridStyle}>
                {Array.from({ length: 6 }).map((_, c) => (
                  <div key={c} className="sk h-4 w-24 mx-auto" />
                ))}
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}
