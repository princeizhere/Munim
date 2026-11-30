import { useCallback, useEffect, useRef, useState } from 'react';
import { isAxiosError } from 'axios';
import {
  Plus,
  Minus,
  ChevronLeft,
  ChevronRight,
  SlidersHorizontal,
  Search,
  Edit2,
  Trash2,
  X,
  ArrowRightLeft,
  Warehouse as WarehouseIcon,
  ArrowUp,
  ArrowDown,
} from 'lucide-react';
import TransferStockDialog from '../components/TransferStockDialog';
import { warehouseApi, type Warehouse } from '../services/warehouseApi';
import { useToast } from '../context/ToastContext';
import BulkImportExportCSV from '../components/BulkImportExportCSV';
import ConfirmDialog from '../components/ConfirmDialog';
import SelectMenu from '../components/SelectMenu';
import UpdateInventoryFromBillModal from '../components/UpdateInventoryFromBillModal';
import { productApi, categoryApi, importToast, IMPORT_FILES } from '../services/productApi';
import type { BulkImportResponse } from '../services/productApi';
import { invoiceOf, type InvoicePrefill } from '../services/importApi';
import {
  inventoryApi, purchaseApi, type GodownStockSummary, type ProductStock, type Purchase, type StockListParams, type StockSort,
  type StockSummary,
} from '../services/inventoryApi';
import { useLatestRequest } from '../hooks/useLatestRequest';
import type { Product, Category } from '../types';
import { useAuth } from '../context/AuthContext';
import { PERMISSIONS } from '../lib/permissions';
import { fetchAllPages } from '../lib/allPages';
import { errorMessage } from '../components/OrderShared';
import QtyInput from '../components/QtyInput';
import { formatQty, inBigUnits, roundQty, stepQty } from '../lib/quantity';
import ProductFormModal from '../components/ProductFormModal';
import { FilterButton, MultiFilterModal } from '../components/MultiFilter';
import { ColumnCell, ColumnHeading, ColumnsButton, usePageColumns } from '../components/ListColumns';
import { exportColumns, tableMinWidth, type BuiltInColumn } from '../lib/columns';

/** Same outlined-peach button look used across Customers/Products/Bills tables. */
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

type StockStatus = 'OUT OF STOCK' | 'LOW STOCK' | 'HEALTHY' | 'OVERSUPPLY';

const statusColor: Record<StockStatus, string> = {
  'OUT OF STOCK': 'text-red-600 bg-red-50',
  'LOW STOCK': 'text-amber-600 bg-amber-50',
  HEALTHY: 'text-green-700 bg-green-50',
  OVERSUPPLY: 'text-blue-600 bg-blue-50',
};

const computeStatus = (stock: number, threshold: number): StockStatus => {
  if (stock <= 0) return 'OUT OF STOCK';
  if (stock <= threshold) return 'LOW STOCK';
  if (threshold > 0 && stock > threshold * 5) return 'OVERSUPPLY';
  return 'HEALTHY';
};

const formatDate = (iso: string) =>
  new Date(iso).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });

/** The drawer's purchases read at a time; "Show more" reads the next ones. */
const HISTORY_PAGE = 20;

/** Each order's first direction: A to Z, least stock first, most value first. */
const FIRST_DESC: Record<StockSort, boolean> = { name: false, stock: false, value: true };

export default function InventoryPage() {
  const { hasPermission } = useAuth();
  const canManage = hasPermission(PERMISSIONS.INVENTORY_MANAGE);
  const canManageProducts = hasPermission(PERMISSIONS.PRODUCTS_MANAGE);
  // One page of the stock list at a time, searched, filtered and ordered on the server (it gives at
  // most 100 a page), so the page never downloads the whole catalogue. The cards come from the server too.
  const [products, setProducts] = useState<Product[]>([]);
  const [total, setTotal] = useState(0);
  const [summary, setSummary] = useState<StockSummary | null>(null);
  const [categories, setCategories] = useState<Category[]>([]);
  // The first page, and the categories and warehouses the toolbar needs: the skeleton shows until they're in.
  const [listLoaded, setListLoaded] = useState(false);
  const [setupLoaded, setSetupLoaded] = useState(false);
  const [itemsPerPage, setItemsPerPage] = useState(10);
  const [currentPage, setCurrentPage] = useState(1);
  const [searchQuery, setSearchQuery] = useState('');
  // The search box once typing pauses: one request per search, not per key.
  const [searchTerm, setSearchTerm] = useState('');
  // Category and godown filters: several can be ticked in each (owner, 19 Nov 2026).
  const [selectedCategories, setSelectedCategories] = useState<number[]>([]);
  // Only the products at or under their low-stock level (the Low Stock Items card). On at first when
  // opened as /inventory?low=1: the low-stock notification's tap (StockReminders, 15 Nov 2026).
  const [lowStockOnly, setLowStockOnly] = useState(() => new URLSearchParams(window.location.search).get('low') === '1');
  const [sortBy, setSortBy] = useState<StockSort>('name');
  const [sortDesc, setSortDesc] = useState(false);
  // Bumped to read the page (list) or the cards (summary) again after a change.
  const [listVersion, setListVersion] = useState(0);
  const [summaryVersion, setSummaryVersion] = useState(0);

  // Quick Adjust modal
  const [adjustItem, setAdjustItem] = useState<Product | null>(null);
  const [adjustValue, setAdjustValue] = useState<number>(0);
  /** Set while the dialog reads the product's current count (the row can be out of date). */
  const [adjustChecking, setAdjustChecking] = useState(false);
  /** Set when a save was refused because the stock moved while the dialog was open. */
  const [adjustMoved, setAdjustMoved] = useState(false);
  /** Bumped on every open, so a late count for an earlier opening is ignored. */
  const adjustSeq = useRef(0);
  // The filter window open now (components/MultiFilter).
  const [filterOpen, setFilterOpen] = useState<'category' | 'godown' | null>(null);
  const [savingAdjust, setSavingAdjust] = useState(false);

  // The Edit Product form (components/ProductFormModal, shared with Products).
  const [formFor, setFormFor] = useState<Product | null>(null);

  // Delete confirmation
  const [confirmDelete, setConfirmDelete] = useState<Product | null>(null);
  const [deleting, setDeleting] = useState(false);

  // Purchase History drawer (Bills page slide-over pattern): its purchases are read a page at a time
  // when it opens (null while the first page loads), with how many there are.
  const [historyProduct, setHistoryProduct] = useState<Product | null>(null);
  const [historyPurchases, setHistoryPurchases] = useState<{ rows: Purchase[]; total: number; offset: number } | null>(null);
  const [historyLoadingMore, setHistoryLoadingMore] = useState(false);
  const nextHistoryMore = useLatestRequest();

  // Update Inventory: the same import as Products' Bulk Import (owner, 3 Nov 2026); a bill added
  // as a purchase goes on to the Update Inventory review with its lines.
  const [invoice, setInvoice] = useState<InvoicePrefill | null>(null);
  // The invoice's Read again: its file read anew by the AI, back to the review.
  const [readInvoiceAgain, setReadInvoiceAgain] = useState<(() => void) | null>(null);
  const canPurchase = hasPermission(PERMISSIONS.PURCHASES_MANAGE);

  // Warehouses: per-warehouse quantities, the "All / one warehouse" filter,
  // the product whose stock per warehouse is open in a popup, and the transfer popup.
  const { showToast } = useToast();
  const [warehouses, setWarehouses] = useState<Warehouse[]>([]);
  const [whStock, setWhStock] = useState<Record<number, Record<number, number>>>({});
  // How new each product's kept counts are: a read takes a number when it is sent, a change of stock
  // when it is done. A reply older than the counts kept for a product leaves them as they are.
  const stockSeq = useRef(0);
  const whStockAt = useRef<Record<number, number>>({});
  // The same for each product's total, kept apart: a warehouses read brings no total, so it never
  // makes the list's newer total look old.
  const totalAt = useRef<Record<number, number>>({});
  const stockStamp = (ids: number[], totals = true) => {
    const at = ++stockSeq.current;
    for (const id of ids) {
      whStockAt.current[id] = at;
      if (totals) totalAt.current[id] = at;
    }
  };
  // The godowns ticked (none: every godown, the products' totals); with one, its own quantities.
  const [warehouseFilter, setWarehouseFilter] = useState<number[]>([]);
  const godownPicked = warehouseFilter.length > 0;
  const oneGodown = warehouseFilter.length === 1 ? warehouseFilter[0] : null;
  const godownKey = warehouseFilter.join(',');
  const [stockProduct, setStockProduct] = useState<Product | null>(null);
  const [showTransfer, setShowTransfer] = useState(false);
  const [adjustWarehouseId, setAdjustWarehouseId] = useState<number | null>(null);
  // Bumped when stock moves: the page's per-warehouse quantities and a godown's cards are read again.
  const [stockTick, setStockTick] = useState(0);
  const stockMoved = () => setStockTick((n) => n + 1);
  // A godown's cards (low stock, value at cost) when one is chosen: counted on the server.
  const [godownCards, setGodownCards] = useState<GodownStockSummary | null>(null);
  const nextStockRead = useLatestRequest();
  const nextCardsRead = useLatestRequest();
  const nextSummaryRead = useLatestRequest();
  // An export's pages: stopped when the page closes.
  const nextExport = useLatestRequest();

  // The warehouses; their quantities are read for the products on the page only, below.
  const loadWarehouses = async () => {
    try {
      setWarehouses((await warehouseApi.getAll()).data);
    } catch (err) {
      console.error('Failed to load warehouses:', err);
    }
    stockMoved();
  };

  /** Quantity of a product in one warehouse. */
  const stockIn = useCallback(
    (productId: number, warehouseId: number) => whStock[productId]?.[warehouseId] ?? 0,
    [whStock],
  );
  /** A bill or list imported from Update Inventory: the stock, totals and godowns read again. */
  const handleStockImported = async (data: BulkImportResponse): Promise<string> => {
    const { imported, updated = 0, skipped, errors = [] } = data;
    setListVersion((v) => v + 1);
    setSummaryVersion((v) => v + 1);
    await loadWarehouses();
    return importToast(imported, 'product', { updated, notImported: skipped + errors.length });
  };
  const multiWarehouse = warehouses.length > 1;
  const activeWarehouses = warehouses.filter((w) => w.active);
  const canTransfer = canManage && activeWarehouses.length > 1;
  // The phone toolbar's actions (Transfer, Update Inventory, Export CSV): see the spans after `cols`.
  const actionCount = 1 + (canManage ? 1 : 0) + (canTransfer ? 1 : 0);
  /**
   * Quantity shown for a product: the total, or what the ticked godowns hold between them (the row's own
   * until the page's per-warehouse quantities are in; those follow Quick Adjust and transfers).
   */
  const qtyOf = (p: Product) =>
    !godownPicked ? (p.stockQuantity ?? 0)
      : whStock[p.id] ? warehouseFilter.reduce((sum, id) => sum + stockIn(p.id, id), 0) : (p.warehouseQuantity ?? 0);

  /** What the list asks the server for, page aside: the search, the filters and the order. */
  const listParams: StockListParams = {
    q: searchTerm,
    categoryIds: selectedCategories,
    warehouseIds: warehouseFilter,
    lowStock: lowStockOnly,
    sort: sortBy,
    desc: sortDesc,
  };

  // A new search starts at its first page.
  useEffect(() => {
    const t = setTimeout(() => {
      setSearchTerm(searchQuery.trim());
      setCurrentPage(1);
    }, 300);
    return () => clearTimeout(t);
  }, [searchQuery]);

  // The page asked for, each row saying when its product was last bought (the "Purchase History"
  // column): a newer page, search, filter or order (or leaving) cancels the one on its way.
  useEffect(() => {
    const ctrl = new AbortController();
    const at = ++stockSeq.current;
    inventoryApi.getStock({ ...listParams, page: currentPage - 1, size: itemsPerPage }, ctrl.signal)
      .then((res) => {
        // A product whose stock changed here (Quick Adjust, a transfer) after this was sent keeps that count.
        const changed = new Set(res.data.content.filter((p) => (whStockAt.current[p.id] ?? 0) > at).map((p) => p.id));
        const totalKept = new Set(res.data.content.filter((p) => (totalAt.current[p.id] ?? 0) > at).map((p) => p.id));
        setProducts((prev) => res.data.content.map((p) => {
          const kept = totalKept.has(p.id) ? prev.find((x) => x.id === p.id) : undefined;
          return kept ? { ...p, stockQuantity: kept.stockQuantity } : p;
        }));
        setTotal(res.data.totalElements);
        // The list's own counts for the one godown ticked are newer than the kept ones read before it
        // (another counter may have sold since): they replace them. Several ticked: a row's count is
        // their sum, which says nothing about each, so the kept ones stay.
        if (oneGodown != null) {
          const fresh = res.data.content.filter((p) => !changed.has(p.id) && p.warehouseQuantity != null);
          for (const p of fresh) whStockAt.current[p.id] = Math.max(whStockAt.current[p.id] ?? 0, at);
          setWhStock((prev) => {
            const next = { ...prev };
            for (const p of fresh) {
              if (next[p.id]) next[p.id] = { ...next[p.id], [oneGodown]: p.warehouseQuantity! };
            }
            return next;
          });
        }
        // The last product on the last page went (deleted, or the filter finds fewer): show the page before it.
        if (currentPage > 1 && res.data.content.length === 0) setCurrentPage(Math.max(1, res.data.totalPages));
      })
      .catch((err) => { if (!ctrl.signal.aborted) console.error('Failed to load inventory:', err); })
      .finally(() => { if (!ctrl.signal.aborted) setListLoaded(true); });
    return () => ctrl.abort();
    // listParams is made of the values listed.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentPage, itemsPerPage, searchTerm, selectedCategories, godownKey, lowStockOnly, sortBy, sortDesc, listVersion]);

  // The cards over every product: read again after a change that moves stock or changes a cost.
  useEffect(() => {
    const signal = nextSummaryRead();
    inventoryApi.summary(signal)
      .then((res) => { if (!signal.aborted) setSummary(res.data); })
      .catch((err) => { if (!signal.aborted) console.error('Failed to load the stock figures:', err); });
  }, [summaryVersion, nextSummaryRead]);

  const loadCategories = async () => {
    try {
      const res = await categoryApi.getAll();
      setCategories(res.data);
    } catch (err) {
      console.error('Failed to load categories:', err);
    }
  };

  useEffect(() => {
    Promise.all([loadCategories(), loadWarehouses()]).finally(() => setSetupLoaded(true));
    // eslint-disable-next-line react-hooks/exhaustive-deps -- once, when the page opens
  }, []);

  // The drawer's purchases: the received ones with a line for this product, newest first, a page at
  // a time. A cancelled purchase brought nothing in, so it isn't listed. Stopped if the drawer closes first.
  useEffect(() => {
    // A further page still on its way for the drawer before is dropped.
    nextHistoryMore();
    if (!historyProduct) return;
    const ctrl = new AbortController();
    setHistoryPurchases(null);
    purchaseApi.getAll(0, HISTORY_PAGE, { productId: historyProduct.id, status: 'RECEIVED' }, ctrl.signal)
      .then((res) => { if (!ctrl.signal.aborted) setHistoryPurchases({ rows: res.data.content, total: res.data.totalElements, offset: res.data.content.length }); })
      .catch((err) => {
        if (ctrl.signal.aborted) return;
        setHistoryPurchases({ rows: [], total: 0, offset: 0 });
        showToast(errorMessage(err, "Couldn't load the purchase history"), 'error');
      });
    return () => ctrl.abort();
  }, [historyProduct, showToast, nextHistoryMore]);

  /** The drawer's next page of purchases, added under the ones shown. */
  const showMoreHistory = () => {
    if (!historyProduct || !historyPurchases || historyLoadingMore) return;
    const signal = nextHistoryMore();
    setHistoryLoadingMore(true);
    // From the page holding the end of the last page read: purchases shown already that come back
    // (new ones pushed them down) are left out, and the end of this page is where the next one starts.
    const page = Math.floor(historyPurchases.offset / HISTORY_PAGE);
    purchaseApi.getAll(page, HISTORY_PAGE,
      { productId: historyProduct.id, status: 'RECEIVED' }, signal)
      .then((res) => {
        if (signal.aborted) return;
        setHistoryPurchases((h) => {
          if (!h) return h;
          const fresh = res.data.content.filter((x) => !h.rows.some((y) => y.id === x.id));
          return { rows: [...h.rows, ...fresh], total: res.data.totalElements, offset: page * HISTORY_PAGE + res.data.content.length };
        });
      })
      .catch((err) => { if (!signal.aborted) showToast(errorMessage(err, "Couldn't load the purchase history"), 'error'); })
      // Also when the drawer moved on: its button is free again.
      .finally(() => setHistoryLoadingMore(false));
  };

  useEffect(() => {
    if (!stockProduct) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setStockProduct(null); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [stockProduct]);


  // --- the cards, counted on the server over every product ---
  const totalSkuCount = summary?.totalProducts ?? 0;
  // All warehouses: the products' totals; godowns ticked: their own cards, over what they hold between them.
  const lowStockCount = !godownPicked ? (summary?.lowStockCount ?? 0) : (godownCards?.lowStockCount ?? 0);
  const valuation = !godownPicked ? (summary?.valuation ?? 0) : (godownCards?.valuation ?? 0);
  const totalPages = Math.max(1, Math.ceil(total / itemsPerPage));

  /** The list ordered by this column: again on the same one goes the other way. */
  const sortOn = (by: StockSort) => {
    setSortDesc(by === sortBy ? !sortDesc : FIRST_DESC[by]);
    setSortBy(by);
    setCurrentPage(1);
  };
  const sortArrow = (by: StockSort) =>
    sortBy !== by ? null : sortDesc ? <ArrowDown size={11} className="inline ml-0.5" /> : <ArrowUp size={11} className="inline ml-0.5" />;

  // Each warehouse's quantities of the products on this page only (never every product's), read
  // again when the page, its products or the stock change.
  const pageIds = products.map((p) => p.id).join(',');
  useEffect(() => {
    if (!pageIds || warehouses.length === 0) return;
    const ids = pageIds.split(',').map(Number);
    const signal = nextStockRead();
    const at = ++stockSeq.current;
    inventoryApi.getWarehouseStock(ids, signal)
      .then((res) => {
        if (signal.aborted) return;
        // Not over counts kept from a newer read or a change made since this was sent.
        const fresh = ids.filter((id) => (whStockAt.current[id] ?? 0) <= at);
        for (const id of fresh) whStockAt.current[id] = at;
        setWhStock((prev) => {
          const next = { ...prev };
          for (const id of fresh) next[id] = {};
          for (const row of res.data) if (fresh.includes(row.productId)) next[row.productId][row.warehouseId] = row.quantity;
          return next;
        });
      })
      .catch((err) => { if (!signal.aborted) console.error("Failed to load the warehouses' stock:", err); });
  }, [pageIds, warehouses.length, stockTick, nextStockRead]);

  useEffect(() => {
    if (!godownKey) return;
    const ids = godownKey.split(',').map(Number);
    const signal = nextCardsRead();
    (ids.length === 1 ? inventoryApi.getStockInSummary(ids[0], signal) : inventoryApi.getStockInSummaryOf(ids, signal))
      .then((res) => { if (!signal.aborted) setGodownCards(res.data); })
      .catch((err) => { if (!signal.aborted) console.error("Failed to load the godown's figures:", err); });
  }, [godownKey, stockTick, nextCardsRead]);

  const openEditModal = (p: Product) => setFormFor(p);

  const handleConfirmDelete = async () => {
    if (!confirmDelete) return;
    setDeleting(true);
    try {
      const id = confirmDelete.id;
      await productApi.delete(id);
      setConfirmDelete(null);
      // The page is read again (the next product moves up into it), and the cards.
      setListVersion((v) => v + 1);
      setSummaryVersion((v) => v + 1);
      setWhStock((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      stockMoved();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't delete the product"), 'error');
    } finally {
      setDeleting(false);
    }
  };

  /** Puts a product's stock as it is now in its row and its per-warehouse quantities. */
  const applyStock = (stock: ProductStock) => {
    const counts: Record<number, number> = {};
    for (const row of stock.warehouses) counts[row.warehouseId] = row.quantity;
    setProducts((prev) => prev.map((p) => (p.id === stock.productId ? { ...p, stockQuantity: stock.stockQuantity } : p)));
    stockStamp([stock.productId]);
    setWhStock((prev) => ({ ...prev, [stock.productId]: counts }));
    // Only the dialog for this product takes the fresh count (it may have been closed meanwhile).
    setAdjustItem((cur) => (cur?.id === stock.productId ? { ...cur, stockQuantity: stock.stockQuantity } : cur));
    return counts;
  };

  /**
   * Reads one product's counts as they are now and puts them in its row (and its
   * per-warehouse quantities): it may have been sold or bought since the page loaded.
   */
  const refreshStockOf = async (productId: number) => {
    const res = await inventoryApi.getProductStock(productId);
    return { stock: res.data, counts: applyStock(res.data) };
  };

  /** Adjust sets the count in ONE warehouse (the one ticked, else the default). */
  const openAdjust = (p: Product) => {
    const whId = oneGodown ?? (warehouses.find((w) => w.isDefault)?.id ?? null);
    const seq = ++adjustSeq.current;
    setAdjustItem(p);
    setAdjustWarehouseId(whId);
    setAdjustValue(whId != null ? stockIn(p.id, whId) : (p.stockQuantity ?? 0));
    setAdjustMoved(false);
    // The row can be out of date: start from the count as it is now. The controls wait
    // for it (the warehouse can't change meanwhile, so whId still holds).
    setAdjustChecking(true);
    refreshStockOf(p.id)
      .then(({ stock, counts }) => {
        if (seq === adjustSeq.current) setAdjustValue(whId != null ? (counts[whId] ?? 0) : (stock.stockQuantity ?? 0));
      })
      // Keep the row's count: the server still refuses a save if it was stale.
      .catch((err) => console.error('Failed to read the current stock:', err))
      .finally(() => {
        if (seq === adjustSeq.current) setAdjustChecking(false);
      });
  };

  const adjustCurrent = adjustItem
    ? (adjustWarehouseId != null ? stockIn(adjustItem.id, adjustWarehouseId) : (adjustItem.stockQuantity ?? 0))
    : 0;

  const handleSaveAdjust = async () => {
    if (!adjustItem || adjustChecking) return;
    const delta = roundQty(adjustValue - adjustCurrent);
    if (delta === 0) { setAdjustItem(null); return; }
    setSavingAdjust(true);
    try {
      const res = await inventoryApi.adjustStock({
        productId: adjustItem.id,
        quantityChange: delta,
        reason: 'Quick Adjust',
        warehouseId: adjustWarehouseId ?? undefined,
        // The count the change was worked out from: if the stock moved since (a sale
        // meanwhile), the server refuses instead of landing on a different count.
        expectedQuantity: adjustCurrent,
      });
      // The answer is the product's stock after the change: no reload of the list (the cards are read again).
      applyStock(res.data);
      setSummaryVersion((v) => v + 1);
      if (godownPicked) stockMoved();
      setAdjustItem(null);
    } catch (err) {
      console.error('Failed to adjust stock:', err);
      if (isAxiosError(err) && err.response?.status === 409) {
        showToast(errorMessage(err, 'The stock changed while you were counting. Check it and save again.'), 'error');
        // Show the count as it is now and keep what was entered: Save again sets exactly that.
        setAdjustMoved(true);
        await refreshStockOf(adjustItem.id).catch((e) => console.error('Failed to read the current stock:', e));
      } else {
        showToast(errorMessage(err, "Couldn't adjust the stock"), 'error');
      }
    } finally {
      setSavingAdjust(false);
    }
  };

  // The firm's columns (owner, 16 Nov 2026): Inventory's own renamed, hidden or moved, then the Products'
  // own columns. Product, Stock and Overall Amount order the list (again: the other way).
  const canExpand = multiWarehouse && !godownPicked;
  const inventoryColumns: BuiltInColumn<Product>[] = [
    {
      key: 'name', name: 'Product Detail', fixed: true, onHeadClick: () => sortOn('name'), headTitle: 'Order by name', headSuffix: sortArrow('name'),
      cell: (p) => (
        <>
          <div className="text-sm font-semibold text-on-surface truncate">{p.name}</div>
          {p.barcode && <div className="text-[11px] text-outline">{p.barcode}</div>}
        </>
      ),
    },
    { key: 'category', name: 'Category', className: 'text-sm text-on-surface truncate', cell: (p) => p.categoryName ?? '—' },
    {
      key: 'stock', name: !godownPicked ? 'Stock' : 'Stock here', onHeadClick: () => sortOn('stock'), headTitle: 'Order by stock', headSuffix: sortArrow('stock'),
      cell: (p) => {
        const qty = qtyOf(p);
        // In the product's big unit too, "5 CART + 20 PC", its pieces under it (owner, 22 Nov 2026).
        const big = inBigUnits(qty, p);
        const shown = big ?? formatQty(qty);
        return (
          <>
            {canExpand ? (
              <button
                type="button"
                onClick={() => setStockProduct(p)}
                aria-haspopup="dialog"
                className="inline-flex items-center gap-1 text-sm font-semibold text-on-surface hover:text-primary"
                title="Show stock per warehouse"
                data-testid="inventory-stock"
              >
                {shown}
                <WarehouseIcon size={13} className="text-outline" />
              </button>
            ) : (
              <span className="text-sm font-semibold text-on-surface" data-testid="inventory-stock">{shown}</span>
            )}
            <div className="text-[11px] text-outline" data-testid="inventory-stock-unit">{big ? `${formatQty(qty)} ${p.unit || 'PC'}` : p.unit || 'PC'}</div>
          </>
        );
      },
    },
    // MRP in place of Purchase History (owner, 16 Nov 2026).
    {
      key: 'mrp', name: 'MRP', className: 'text-sm text-on-surface',
      cell: (p) => (p.mrp != null && p.mrp > 0 ? `Rs. ${p.mrp.toFixed(2)}` : <span className="text-outline">—</span>),
    },
    // No cost price yet: a dash, never Rs. 0.00, here and in the amount worked out from it (owner, 19 Nov 2026).
    {
      key: 'cost', name: 'Cost Price', className: 'text-sm font-medium text-on-surface',
      cell: (p) => (p.costPrice != null && p.costPrice > 0 ? `Rs. ${p.costPrice.toFixed(2)}` : <span className="text-outline font-normal">—</span>),
    },
    {
      key: 'value', name: 'Overall Amount', className: 'text-sm font-bold text-on-surface', onHeadClick: () => sortOn('value'), headTitle: 'Order by value at cost', headSuffix: sortArrow('value'),
      cell: (p) => (p.costPrice != null && p.costPrice > 0
        ? `Rs. ${(qtyOf(p) * p.costPrice).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
        : <span className="text-outline font-normal">—</span>),
    },
    {
      key: 'status', name: 'Status', className: 'flex items-center justify-center',
      cell: (p) => {
        const status = computeStatus(qtyOf(p), p.lowStockThreshold ?? 0);
        return (
          <span className={`inline-block text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md ${statusColor[status]}`}>
            {status}
          </span>
        );
      },
    },
  ];
  const cols = usePageColumns('inventory', inventoryColumns);
  // Phone toolbar: a 12-column grid with `order` (owner, 16 Nov 2026). Row 1: All Categories, All
  // Warehouses and Columns (each there is shares it equally). Row 2: the actions, each as wide as its
  // label needs (owner, 15 Nov 2026): Transfer 3, Update Inventory 5, Export CSV 4; two actions half each.
  // With one filter and one action (no Columns, one godown, no rights to change stock): both on one row.
  const filterCount = 1 + (multiWarehouse ? 1 : 0) + (cols.canEdit || cols.canEditOwn ? 1 : 0);
  const oneRow = filterCount === 1 && actionCount === 1;
  const filterSpan = oneRow ? 'col-span-6' : filterCount === 3 ? 'col-span-4' : filterCount === 2 ? 'col-span-6' : 'col-span-12';
  const actionSpan = actionCount === 3 ? 'col-span-3' : actionCount === 2 ? 'col-span-6' : 'col-span-12';
  const exportSpan = oneRow ? '[&>button]:col-span-6'
    : actionCount === 3 ? '[&>button:first-of-type]:col-span-5 [&>button:last-of-type]:col-span-4'
      : actionCount === 2 ? '[&>button]:col-span-6' : '[&>button]:col-span-12';

  if (!listLoaded || !setupLoaded) {
    return <InventoryPageSkeleton />;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {/* Header */}
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Stock & Warehousing</h1>
        <p className="text-sm text-outline mt-1">Real-time oversight across your shop's catalogue.</p>
      </div>

      {/* Stats — counted on the server over every product (one godown's own when it's chosen).
          Low Stock Items also filters the list to them. */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">Total SKU Count</div>
          <div className="text-2xl font-extrabold text-on-surface">
            {totalSkuCount.toLocaleString('en-IN')}
          </div>
        </div>
        <button
          type="button"
          onClick={() => { setLowStockOnly((v) => !v); setCurrentPage(1); }}
          aria-pressed={lowStockOnly}
          title={lowStockOnly ? 'Show every product' : 'Show only the low-stock items'}
          className={`text-left bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)] transition-shadow ${lowStockOnly ? 'ring-2 ring-primary/40' : 'hover:ring-1 hover:ring-outline-variant'}`}
        >
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">
            Low Stock Items{lowStockOnly && <span className="normal-case tracking-normal text-primary"> · shown</span>}
          </div>
          <div className="text-2xl font-extrabold text-on-surface">
            {lowStockCount}
          </div>
        </button>
        <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">Valuation</div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface max-sm:whitespace-nowrap">
            Rs. {valuation.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
          </div>
        </div>
      </div>

      {/* Search + Category filter + import/export + Add Product */}
      <div className="mobile-toolbar mobile-toolbar-tight grid grid-cols-12 gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-4">
        <div className="relative col-span-full flex-1 min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search inventory by name, SKU, or category..."
            className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
          />
        </div>

        {/* Category and Godown: several can be ticked in each (components/MultiFilter). */}
        <FilterButton
          allLabel="All Categories"
          picked={selectedCategories.map((id) => categories.find((c) => c.id === id)?.name ?? 'Category')}
          onOpen={() => setFilterOpen('category')}
          onClear={() => { setSelectedCategories([]); setCurrentPage(1); }}
          style={savePrintLook}
          className={`${filterSpan} max-sm:order-1`}
          title="Filter by category"
        />
        {multiWarehouse && (
          <FilterButton
            allLabel="All Godowns"
            picked={warehouseFilter.map((id) => warehouses.find((w) => w.id === id)?.name ?? 'Godown')}
            onOpen={() => setFilterOpen('godown')}
            onClear={() => { setWarehouseFilter([]); setCurrentPage(1); }}
            style={savePrintLook}
            className={`${filterSpan} max-sm:order-1`}
            title="Filter by godown"
          />
        )}
        {canTransfer && (
          <button type="button" onClick={() => setShowTransfer(true)} style={savePrintLook} className={`${actionSpan} max-sm:order-2`}>
            <ArrowRightLeft size={14} />
            <span className="sm:hidden">Transfer</span>
            <span className="hidden sm:inline">Transfer Stock</span>
          </button>
        )}

        <BulkImportExportCSV
          className={`contents sm:flex sm:flex-wrap sm:items-center sm:gap-3 [&>button]:order-2 sm:[&>button]:order-none ${exportSpan}`}
          entityLabel="inventory"
          importConfig={canManage ? {
            label: 'Update Inventory',
            title: 'Upload a supplier bill photo or file to update stock',
            accept: IMPORT_FILES,
            kind: 'PRODUCTS',
            onImported: handleStockImported,
            // A supplier's bill goes straight to the purchase review: its stock comes in as a purchase
            // from the supplier it names (owner, 7 Nov 2026); a stock list is imported as before.
            onPurchaseLines: canPurchase ? (preview, readAgain) => {
              setInvoice(invoiceOf(preview));
              setReadInvoiceAgain(() => readAgain);
            } : undefined,
            onAddAsPurchase: canPurchase ? (preview, readAgain) => {
              setInvoice(invoiceOf(preview));
              setReadInvoiceAgain(() => readAgain);
            } : undefined,
          } : undefined}
          exportConfig={{
            title: 'Export inventory as CSV',
            fileName: 'inventory',
            headers: ['name', 'category', 'stock', 'mrp', 'costPrice', 'overallAmount', 'lastPurchase', 'status', ...exportColumns(cols.own).headers],
            // Every product the search and filters find, in the list's order, read page by page only
            // when Export is pressed (one godown: its quantities, which each row then carries).
            rows: async () => {
              const signal = nextExport();
              const all = await fetchAllPages((page, size) => inventoryApi.getStock({ ...listParams, page, size }, signal));
              return all.map((p) => {
                const qty = !godownPicked ? (p.stockQuantity ?? 0) : (p.warehouseQuantity ?? 0);
                const cost = p.costPrice ?? 0;
                return [
                  p.name,
                  p.categoryName ?? '',
                  qty,
                  p.mrp != null && p.mrp > 0 ? p.mrp : '',
                  cost,
                  +(qty * cost).toFixed(2),
                  p.lastPurchasedAt ? formatDate(p.lastPurchasedAt) : '',
                  computeStatus(qty, p.lowStockThreshold ?? 0),
                  ...exportColumns(cols.own).cells(p.extra),
                ];
              });
            },
          }}
        />
        <ColumnsButton cols={cols} style={savePrintLook} className={`${filterSpan} max-sm:order-1`} />
      </div>

      {/* Stock Master List — styled to match Customers / Products tables */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden mb-6">
       <div className="overflow-x-auto">
        <div style={{ minWidth: tableMinWidth(1080, 8, cols.visible.length + 1) }}>
        <div
          className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40"
          style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
        >
          {cols.visible.map((c) => <ColumnHeading key={c.key} col={c} cols={cols} />)}
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center">Actions</span>
        </div>

        {products.length === 0 ? (
          <div className="px-6 py-12 text-center text-sm text-outline">No inventory items found</div>
        ) : (
          products.map((p) => {
            return (
              <div key={p.id}>
              <div
                className="items-center px-4 sm:px-6 py-4 bg-white"
                style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
              >
                {cols.visible.map((c) => <ColumnCell key={c.key} col={c} row={p} extra={p.extra} />)}
                <div className="flex items-center justify-center gap-1">
                  {canManageProducts && (
                    <button
                      onClick={() => openEditModal(p)}
                      data-tooltip="Edit Product"
                      aria-label={`Edit ${p.name}`}
                      className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-high hover:text-primary transition-colors"
                    >
                      <Edit2 size={14} />
                    </button>
                  )}
                  {canManage && (
                    <button
                      onClick={() => openAdjust(p)}
                      data-tooltip="Quick Adjust"
                      aria-label={`Quick adjust ${p.name}`}
                      className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-high hover:text-primary transition-colors"
                    >
                      <SlidersHorizontal size={14} />
                    </button>
                  )}
                  {canManageProducts && (
                    <button
                      onClick={() => setConfirmDelete(p)}
                      data-tooltip="Delete Product"
                      aria-label={`Delete ${p.name}`}
                      className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-red-50 hover:text-red-600 transition-colors"
                    >
                      <Trash2 size={14} />
                    </button>
                  )}
                </div>
              </div>
              </div>
            );
          })
        )}
        </div>
       </div>

        {/* Footer — same hairline divider + layout as Customers/Products */}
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
              ariaLabel="Items per page"
              buttonClassName="px-2 py-1.5 bg-surface rounded-lg text-sm font-semibold text-on-surface outline-none cursor-pointer hover:bg-surface-container-high focus:ring-2 focus:ring-primary/20 transition-colors"
            />
          </div>
          <div className="flex items-center gap-2">
            <button
              onClick={() => setCurrentPage(p => Math.max(1, p - 1))}
              disabled={currentPage === 1}
              style={{ ...savePrintLook, padding: '8px 14px' }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              <ChevronLeft size={14} />
              Previous
            </button>
            <button
              onClick={() => setCurrentPage(p => Math.min(totalPages, p + 1))}
              disabled={currentPage === totalPages || totalPages === 0}
              style={{ ...savePrintLook, padding: '8px 14px' }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              Next
              <ChevronRight size={14} />
            </button>
          </div>
        </div>
      </div>

      {/* Edit Product: the same form as on Products */}
      {formFor && (
        <ProductFormModal
          product={formFor}
          categories={categories}
          onCategoryCreated={(c) => setCategories((cs) => [...cs, c])}
          ownColumns={cols.own}
          onClose={() => setFormFor(null)}
          onSaved={(saved, stock, isNew) => {
            if (isNew) {
              setListVersion((v) => v + 1);
              setSummaryVersion((v) => v + 1);
              void loadWarehouses();
              return;
            }
            // The saved product in its row, and its cost in the value cards; its stock when the form changed it.
            setProducts((prev) => prev.map((p) => (p.id === saved.id
              ? { ...saved, lastPurchasedAt: p.lastPurchasedAt, warehouseQuantity: p.warehouseQuantity }
              : p)));
            setSummaryVersion((v) => v + 1);
            if (stock) applyStock(stock);
            if (stock || godownPicked) stockMoved();
          }}
        />
      )}

      {/* Delete confirmation modal */}
      <ConfirmDialog
        open={confirmDelete !== null}
        busy={deleting}
        title="Delete product?"
        message={
          <>
            This will permanently remove{' '}
            <span className="font-semibold text-on-surface">{confirmDelete?.name}</span>{' '}
            from your catalogue. This action cannot be undone.
          </>
        }
        confirmLabel="Confirm Delete"
        busyLabel="Deleting…"
        onConfirm={handleConfirmDelete}
        onCancel={() => setConfirmDelete(null)}
      />

      {showTransfer && (
        <TransferStockDialog
          warehouses={warehouses}
          onClose={() => setShowTransfer(false)}
          onDone={(message, moved) => {
            setShowTransfer(false);
            showToast(message, 'success');
            if (godownPicked) stockMoved();
            // The stock moved from one warehouse to the other; product totals stay as they were.
            stockStamp(moved.items.map((i) => i.productId), false);
            setWhStock((prev) => {
              const next = { ...prev };
              for (const { productId, quantity } of moved.items) {
                const counts = { ...next[productId] };
                counts[moved.fromWarehouseId] = roundQty((counts[moved.fromWarehouseId] ?? 0) - quantity);
                counts[moved.toWarehouseId] = roundQty((counts[moved.toWarehouseId] ?? 0) + quantity);
                next[productId] = counts;
              }
              return next;
            });
          }}
        />
      )}

      {/* Quick Adjust modal */}
      {adjustItem && (
        <div
          role="dialog"
          aria-modal="true"
          onMouseDown={() => !savingAdjust && setAdjustItem(null)}
          className="overflow-y-auto"
          style={{
            position: 'fixed', inset: 0, zIndex: 50,
            display: 'flex', alignItems: 'center', justifyContent: 'center',
            padding: 16, background: 'rgba(41, 38, 27, 0.35)',
            backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
          }}
        >
          <div
            onMouseDown={(e) => e.stopPropagation()}
            className="bg-white w-full max-w-sm my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
            style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', padding: 20 }}
          >
            <div className="flex items-center justify-between mb-5">
              <h3 className="text-lg font-bold text-on-surface m-0">Quick Adjust</h3>
              <button
                onClick={() => !savingAdjust && setAdjustItem(null)}
                className="text-outline hover:text-on-surface"
                aria-label="Close"
              >
                <X size={20} />
              </button>
            </div>
            <div className="mb-4">
              <div className="text-sm font-semibold text-on-surface">{adjustItem.name}</div>
              <div className="text-xs text-outline mt-1">
                {adjustChecking
                  ? 'Checking the current stock…'
                  : multiWarehouse && adjustWarehouseId != null
                  ? <>In {warehouses.find((w) => w.id === adjustWarehouseId)?.name}: {formatQty(adjustCurrent)} {adjustItem.unit || 'PC'} · Total: {formatQty(adjustItem.stockQuantity ?? 0)}</>
                  : <>Current stock: {formatQty(adjustItem.stockQuantity ?? 0)} {adjustItem.unit || 'PC'}</>}
              </div>
              {adjustMoved && !adjustChecking && (
                <div className="text-xs text-amber-700 mt-1">
                  The stock changed while this was open. The count above is the current one; Save sets it to the number below.
                </div>
              )}
            </div>
            {multiWarehouse && (
              <div className="mb-4">
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Warehouse</label>
                <div className="mt-1">
                  <SelectMenu
                    value={String(adjustWarehouseId ?? '')}
                    options={activeWarehouses.map((w) => ({ value: String(w.id), label: w.name }))}
                    onChange={(v) => {
                      const id = Number(v);
                      setAdjustWarehouseId(id);
                      setAdjustValue(stockIn(adjustItem.id, id));
                      setAdjustMoved(false);
                    }}
                    disabled={adjustChecking || savingAdjust}
                    buttonClassName="w-full px-3 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface focus:ring-2 focus:ring-primary/20 cursor-pointer"
                    ariaLabel="Warehouse to adjust"
                  />
                </div>
              </div>
            )}
            <div className="flex items-center justify-center gap-3 py-2">
              <button
                onClick={() => setAdjustValue((v) => stepQty(v, -1))}
                disabled={adjustChecking || savingAdjust}
                aria-label="Decrease quantity"
                className="w-10 h-10 rounded-xl bg-surface-container-low flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors disabled:opacity-50"
              >
                <Minus size={16} />
              </button>
              <QtyInput
                value={adjustValue}
                onChange={setAdjustValue}
                disabled={adjustChecking || savingAdjust}
                aria-label="Counted stock"
                className="w-24 text-center text-2xl font-extrabold text-on-surface bg-surface-container-low rounded-xl py-2 outline-none focus:ring-2 focus:ring-primary/20 disabled:opacity-50"
              />
              <button
                onClick={() => setAdjustValue((v) => stepQty(v, 1))}
                disabled={adjustChecking || savingAdjust}
                aria-label="Increase quantity"
                className="w-10 h-10 rounded-xl bg-surface-container-low flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors disabled:opacity-50"
              >
                <Plus size={16} />
              </button>
            </div>
            <div className="mt-5 flex gap-3">
              <button
                type="button"
                onClick={() => setAdjustItem(null)}
                disabled={savingAdjust}
                style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '10px 16px', borderColor: '#c9c4b1' }}
              >
                Cancel
              </button>
              <button
                type="button"
                onClick={handleSaveAdjust}
                disabled={savingAdjust || adjustChecking}
                style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '10px 16px', opacity: savingAdjust || adjustChecking ? 0.55 : 1 }}
              >
                {savingAdjust ? 'Saving…' : 'Save'}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Stock per warehouse — opened from a row's stock figure (All warehouses, more than one) */}
      {stockProduct && (
        <div
          className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto"
          onClick={() => setStockProduct(null)}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-labelledby="stock-per-warehouse-title"
            className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-sm shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start justify-between gap-4 mb-5">
              <div className="min-w-0">
                <div className="text-[10px] font-semibold text-outline uppercase tracking-[0.08em]">Stock per warehouse</div>
                <h3 id="stock-per-warehouse-title" className="text-lg font-bold text-on-surface truncate">{stockProduct.name}</h3>
              </div>
              <button onClick={() => setStockProduct(null)} aria-label="Close" className="text-outline hover:text-on-surface">
                <X size={20} />
              </button>
            </div>
            <div className="space-y-1">
              {warehouses.map((w) => (
                <div key={w.id} className="flex items-center justify-between gap-3 px-4 py-2.5 rounded-xl bg-surface-container-low text-sm">
                  <span className="inline-flex items-center gap-2 text-on-surface-variant truncate">
                    <WarehouseIcon size={15} className="shrink-0" />
                    {w.name}
                  </span>
                  <span className="font-semibold text-on-surface tabular-nums">
                    {formatQty(stockIn(stockProduct.id, w.id))} <span className="text-xs font-normal text-outline">{stockProduct.unit || 'PC'}</span>
                    {inBigUnits(stockIn(stockProduct.id, w.id), stockProduct) && (
                      <span className="ml-1.5 text-xs font-normal text-outline">({inBigUnits(stockIn(stockProduct.id, w.id), stockProduct)})</span>
                    )}
                  </span>
                </div>
              ))}
            </div>
            <div className="flex items-center justify-between gap-3 mt-4 pt-4 px-4 border-t border-outline-variant/40 text-sm">
              <span className="font-semibold text-on-surface">Total</span>
              <span className="font-bold text-on-surface tabular-nums">
                {formatQty(qtyOf(stockProduct))} <span className="text-xs font-normal text-outline">{stockProduct.unit || 'PC'}</span>
                {inBigUnits(qtyOf(stockProduct), stockProduct) && (
                  <span className="ml-1.5 text-xs font-normal text-outline">({inBigUnits(qtyOf(stockProduct), stockProduct)})</span>
                )}
              </span>
            </div>
          </div>
        </div>
      )}

      {/* Purchase History drawer — same slide-over pattern as the Bills page */}
      {historyProduct && (
        <div className="fixed inset-0 z-50">
          <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={() => setHistoryProduct(null)} />
          <div className="absolute right-0 top-0 h-full w-full sm:max-w-[520px] bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]">
            {/* Top bar */}
            <div className="bg-white px-5 sm:px-8 py-5 flex items-center justify-between gap-4 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
              <div className="min-w-0">
                <h3 className="text-xl font-extrabold text-on-surface tracking-tight truncate">
                  {historyProduct.name}
                </h3>
                <div className="mt-2 flex items-center gap-2 min-w-0">
                  <span className="text-xs font-semibold text-on-surface truncate">Purchase History</span>
                  <span className="text-xs text-outline truncate">
                    · {historyPurchases === null
                      ? 'loading…'
                      : `${historyPurchases.total} purchase${historyPurchases.total === 1 ? '' : 's'}`}
                  </span>
                </div>
              </div>
              <button onClick={() => setHistoryProduct(null)} className="text-outline hover:text-on-surface transition-colors shrink-0">
                <X size={20} />
              </button>
            </div>

            <div className="flex-1 overflow-y-auto">
              {(() => {
                const list = historyPurchases?.rows ?? null;
                if (list === null) {
                  return <div className="px-5 sm:px-8 py-12 text-center text-sm text-outline">Loading purchases…</div>;
                }
                if (list.length === 0) {
                  return (
                    <div className="px-5 sm:px-8 py-12 text-center text-sm text-outline">
                      No purchase records found for this product.
                    </div>
                  );
                }
                return (
                  <div className="px-5 sm:px-8 py-7 space-y-5">
                    {list.map((pur) => {
                      // Each purchase may include multiple line items; keep only this product's lines
                      const lines = pur.items.filter((it) => it.productId === historyProduct.id);
                      const totalQty = roundQty(lines.reduce((s, it) => s + (it.quantity ?? 0), 0));
                      const totalValue = lines.reduce((s, it) => s + (Number(it.totalPrice) || 0), 0);
                      const unitCost = totalQty > 0 ? totalValue / totalQty : 0;
                      return (
                        <div key={pur.id} className="bg-white rounded-2xl border border-outline-variant/40 p-5">
                          <div className="flex items-start justify-between gap-4 mb-3">
                            <div className="min-w-0">
                              <div className="text-sm font-bold text-on-surface">
                                {formatDate(pur.purchasedAt)}
                              </div>
                              <div className="text-xs text-outline mt-1">
                                Supplier: <span className="font-semibold text-on-surface">{pur.supplierName ?? '—'}</span>
                              </div>
                              <div className="text-xs text-outline mt-1">
                                Order #{pur.id}
                              </div>
                            </div>
                            <span className="text-sm font-extrabold text-on-surface shrink-0">
                              Rs. {totalValue.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
                            </span>
                          </div>
                          <div className="grid grid-cols-2 gap-3 pt-3 border-t border-outline-variant/40">
                            <div>
                              <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Quantity</div>
                              <div className="text-sm font-semibold text-on-surface mt-1">
                                {formatQty(totalQty)} {historyProduct.unit || 'PC'}
                              </div>
                            </div>
                            <div>
                              <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Unit Cost</div>
                              <div className="text-sm font-semibold text-on-surface mt-1">
                                Rs. {unitCost.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
                              </div>
                            </div>
                          </div>
                          {pur.notes && (
                            <div className="mt-3 pt-3 border-t border-outline-variant/40">
                              <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Notes</div>
                              <div className="text-xs text-on-surface-variant mt-1">{pur.notes}</div>
                            </div>
                          )}
                        </div>
                      );
                    })}
                    {historyPurchases && historyPurchases.total > list.length && (
                      <button
                        type="button"
                        onClick={showMoreHistory}
                        disabled={historyLoadingMore}
                        style={{ ...savePrintLook, width: '100%', justifyContent: 'center' }}
                        className="disabled:opacity-55"
                      >
                        {historyLoadingMore ? 'Loading…' : `Show more (${historyPurchases.total - list.length} more)`}
                      </button>
                    )}
                  </div>
                );
              })()}
            </div>
          </div>
        </div>
      )}

      <MultiFilterModal
        open={filterOpen === 'category'}
        title="Category"
        allLabel="All Categories"
        options={categories.map((c) => ({ value: String(c.id), label: c.name }))}
        selected={selectedCategories.map((id) => ({ value: String(id), label: categories.find((c) => c.id === id)?.name ?? 'Category' }))}
        onApply={(picked) => { setFilterOpen(null); setSelectedCategories(picked.map((o) => Number(o.value))); setCurrentPage(1); }}
        onClose={() => setFilterOpen(null)}
        emptyText="No categories yet"
      />
      <MultiFilterModal
        open={filterOpen === 'godown'}
        title="Godown"
        allLabel="All Godowns"
        options={warehouses.map((w) => ({ value: String(w.id), label: w.active ? w.name : `${w.name} (inactive)` }))}
        selected={warehouseFilter.map((id) => ({ value: String(id), label: warehouses.find((w) => w.id === id)?.name ?? 'Godown' }))}
        onApply={(picked) => { setFilterOpen(null); setWarehouseFilter(picked.map((o) => Number(o.value))); setCurrentPage(1); }}
        onClose={() => setFilterOpen(null)}
      />

      <UpdateInventoryFromBillModal
        open={invoice != null}
        prefill={invoice}
        addNewSupplier
        onClose={() => setInvoice(null)}
        onReadAgain={readInvoiceAgain ? () => {
          setInvoice(null);
          readInvoiceAgain();
        } : undefined}
        onSuccess={async () => {
          setListVersion((v) => v + 1);
          setSummaryVersion((v) => v + 1);
          await loadWarehouses();
        }}
      />
    </div>
  );
}

/**
 * Skeleton for InventoryPage — mirrors the whole page: title + subtitle, the
 * three stat cards, the search/action row, and the 7-column stock table at
 * its `min-w-[960px]` width.
 */
function InventoryPageSkeleton() {
  const gridStyle = {
    display: 'grid',
    gridTemplateColumns: 'repeat(7, minmax(0, 1fr))',
    gap: 16,
  } as const;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="mb-6">
        <div className="sk h-8 w-72" />
        <div className="sk h-4 w-96 mt-2" />
      </div>

      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        {[0, 1, 2].map((i) => (
          <div key={i} className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="sk h-3 w-32 mb-2" />
            <div className="sk h-8 w-28" />
          </div>
        ))}
      </div>

      <div className="flex flex-wrap items-center gap-2 sm:gap-3 mb-4">
        <div className="relative flex-1 min-w-[200px]">
          <div className="sk h-[42px] w-full rounded-xl" />
        </div>
        <div className="sk h-[38px] w-[140px] rounded-xl" />
        <div className="sk h-[38px] w-[160px] rounded-xl" />
      </div>

      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden mb-6">
        <div className="overflow-x-auto">
          <div className="min-w-[960px]">
            <div className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40" style={gridStyle}>
              {Array.from({ length: 7 }).map((_, i) => (
                <div key={i} className="sk h-3 w-20 mx-auto" />
              ))}
            </div>
            {Array.from({ length: 10 }).map((_, r) => (
              <div key={r} className="items-center px-4 sm:px-6 py-4 bg-white" style={gridStyle}>
                {Array.from({ length: 7 }).map((_, c) => (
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
