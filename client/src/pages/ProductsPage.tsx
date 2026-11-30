import { useState, useEffect, useRef } from 'react';
import { shownError } from '../components/OrderShared';
import {
  ChevronLeft,
  ChevronRight,
  Plus,
  X,
  Search,
  Edit2,
  Trash2,
  History,
} from 'lucide-react';
import { productApi, categoryApi, importToast, IMPORT_FILES } from '../services/productApi';
import type { Product, Category } from '../types';
import type { BulkImportResponse, PageResponse } from '../services/productApi';
import BulkImportExportCSV from '../components/BulkImportExportCSV';
import ConfirmDialog from '../components/ConfirmDialog';
import { useToast } from '../context/ToastContext';
import { useAuth } from '../context/AuthContext';
import { PERMISSIONS } from '../lib/permissions';
import { fetchAllPages } from '../lib/allPages';
import SelectMenu from '../components/SelectMenu';
import RecordChanges, { RecordWho } from '../components/RecordChanges';
import { useRecordHistory } from '../hooks/useRecordHistory';
import { useIsPhone } from '../hooks/useIsPhone';
import { formatQty } from '../lib/quantity';
import ProductFormModal from '../components/ProductFormModal';
import { FilterButton, MultiFilterModal } from '../components/MultiFilter';
import { ColumnCell, ColumnHeading, ColumnsButton, usePageColumns } from '../components/ListColumns';
import { exportColumns, tableMinWidth, type BuiltInColumn } from '../lib/columns';

/**
 * Soft action-button style — same shape as Save & Print but with the
 * saturation dialled way down. Border uses the muted `primary-fixed-dim`
 * (#e9bfa8 — soft peach) and text uses the neutral on-surface-variant
 * (#56523f). No warm halo shadow, just a single hairline drop. Easier on
 * the eyes than the bright #d97757 outline. (TODO 2)
 */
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

/** The Products table's own columns (renamed, hidden and moved per firm: components/ListColumns). */
const PRODUCT_COLUMNS: BuiltInColumn<Product>[] = [
  { key: 'name', name: 'Product Name', fixed: true, className: 'text-sm font-semibold text-on-surface truncate', cell: (p) => p.name },
  { key: 'company', name: 'Company', cell: (p) => p.company || <span className="text-outline">—</span> },
  // The unit, and its box when it has one ("PC · 1 BOX = 24"). Stock lives on Inventory (owner, 16 Nov 2026).
  {
    key: 'unit', name: 'Unit',
    cell: (p) => (p.unit ? (
      <span>
        {p.unit}
        {p.packUnit && p.packSize ? <span className="text-outline"> · 1 {p.packUnit} = {formatQty(p.packSize)}</span> : null}
      </span>
    ) : (
      <span className="text-outline">—</span>
    )),
  },
  { key: 'mrp', name: 'MRP', cell: (p) => (p.mrp != null && p.mrp > 0 ? `Rs. ${p.mrp.toFixed(2)}` : <span className="text-outline">—</span>) },
  // No price yet (e.g. a product from a bill): a dash, never Rs. 0.00 (owner, 3 Nov 2026).
  {
    key: 'sale', name: 'Sale Price', className: 'text-sm font-medium text-on-surface',
    cell: (p) => (p.sellingPrice > 0 ? `Rs. ${p.sellingPrice.toFixed(2)}` : <span className="text-outline">—</span>),
  },
  { key: 'cost', name: 'Cost Price', className: 'text-sm text-outline', cell: (p) => (p.costPrice != null && p.costPrice > 0 ? `Rs. ${p.costPrice.toFixed(2)}` : '—') },
  {
    key: 'suppliers', name: 'Suppliers',
    cell: (p) => (p.suppliers && p.suppliers.length > 0 ? (
      <span title={p.suppliers.map((s) => s.name).join(', ')}>
        {p.suppliers.length === 1 ? p.suppliers[0].name : `${p.suppliers[0].name} +${p.suppliers.length - 1}`}
      </span>
    ) : (
      <span className="text-outline">—</span>
    )),
  },
];

export default function ProductsPage() {
  const { hasPermission } = useAuth();
  // Phones get a shorter search placeholder, so it fits beside Add Product.
  const isPhone = useIsPhone();
  // Owner and Manager: add, edit (prices included) and delete products (27 Oct 2026).
  const canManage = hasPermission(PERMISSIONS.PRODUCTS_MANAGE);
  // The firm's columns: renamed, hidden, moved, and its own (owner, 16 Nov 2026).
  const cols = usePageColumns('products', PRODUCT_COLUMNS);
  // Phones: the two filters share their row with Columns (8 + 8 + 8), or fill it without it (12 + 12).
  const filterSpan = cols.canEdit || cols.canEditOwn ? 'col-span-8' : 'col-span-12';
  const [products, setProducts] = useState<Product[]>([]);
  const [categories, setCategories] = useState<Category[]>([]);
  const [page, setPage] = useState(0);
  const [pageSize, setPageSize] = useState(10);
  const [pageData, setPageData] = useState<PageResponse<Product> | null>(null);
  // Category filter: several can be ticked (owner, 19 Nov 2026). The ref is what requests read (always
  // the newest pick, even before React has re-rendered).
  const [selectedCategories, setSelectedCategories] = useState<number[]>([]);
  const categoriesRef = useRef<number[]>([]);
  const [loading, setLoading] = useState(true);
  const [lowStockCount, setLowStockCount] = useState(0);
  // Total inventory value across the WHOLE shop (not just current page).
  // Recomputed any time products are added/edited/deleted/imported.
  const [totalInventoryValue, setTotalInventoryValue] = useState(0);
  // The search box, and the search the list was asked for (2 letters or more, else none): the
  // server finds a name, barcode or category, a page at a time; pages, filters and saves keep it.
  const [searchQuery, setSearchQuery] = useState('');
  const searchTerm = useRef('');
  // Counts list requests (page, category, search); only the newest one's answer
  // is shown, so a slow search can't land on top of a newer one.
  const listSeq = useRef(0);
  // The search waiting for typing to pause, and the request of the one sent.
  const searchTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const searchAbort = useRef<AbortController | null>(null);
  // Cancelled when the page closes: an export's pages stop downloading.
  const leaving = useRef<AbortController | null>(null);
  // The filter window open now (components/MultiFilter).
  const [filterOpen, setFilterOpen] = useState<'category' | 'company' | null>(null);
  // Company filter: several can be picked; the list shows products of any of them. The ref is what
  // requests read (always the newest pick, even before React has re-rendered).
  const [selectedCompanies, setSelectedCompanies] = useState<string[]>([]);
  const companiesRef = useRef<string[]>([]);
  const [companies, setCompanies] = useState<string[] | null>(null);

  // The Add / Edit Product form (components/ProductFormModal, shared with Inventory): 'new' adds one.
  const [formFor, setFormFor] = useState<Product | 'new' | null>(null);

  // Delete confirmation
  const [confirmDelete, setConfirmDelete] = useState<Product | null>(null);
  const [deleting, setDeleting] = useState(false);

  // History panel: who added the product, who changed it last, and every change (anyone who can see products).
  const [historyFor, setHistoryFor] = useState<Product | null>(null);
  const record = useRecordHistory(historyFor?.id ?? null, productApi.getHistory);

  const { showToast } = useToast();

  const loadProducts = async (p = page, size = pageSize) => {
    const id = ++listSeq.current;
    try {
      const res = await productApi.getAll(p, size, { categoryIds: categoriesRef.current, q: searchTerm.current, companies: companiesRef.current });
      if (id !== listSeq.current) return; // a newer request has started
      setProducts(res.data.content);
      setPageData(res.data);
    } catch (err) {
      console.error('Failed to load products:', err);
    }
  };

  /** Header-card counters (inventory value + low-stock count) in one small
      request. Previously this pulled all 10,000 products client-side to sum
      them, and a second full fetch of every low-stock row just to count it —
      ~330 kB of JSON to render two numbers. */
  const refreshStats = async () => {
    try {
      const res = await productApi.getStats();
      setTotalInventoryValue(res.data.totalInventoryValue);
      setLowStockCount(res.data.lowStockCount);
    } catch (err) {
      console.error('Failed to load product stats:', err);
    }
  };

  useEffect(() => {
    const ctrl = new AbortController();
    leaving.current = ctrl;
    const init = async () => {
      setLoading(true);
      try {
        // Suppliers are only needed once the add/edit modal opens, so they are
        // fetched lazily there rather than on every page load.
        const [catRes] = await Promise.all([
          categoryApi.getAll(),
          loadProducts(0),
          refreshStats(),
        ]);
        setCategories(catRes.data);
      } catch (err) {
        console.error('Failed to initialize:', err);
      } finally {
        setLoading(false);
      }
    };
    init();
    // Leaving the page: no search left waiting or on its way, and no export still downloading.
    return () => {
      clearTimeout(searchTimer.current);
      searchAbort.current?.abort();
      ctrl.abort();
    };
  }, []);

  const openAddModal = () => setFormFor('new');
  const openEditModal = (p: Product) => setFormFor(p);

  const handleConfirmDelete = async () => {
    if (!confirmDelete) return;
    setDeleting(true);
    try {
      await productApi.delete(confirmDelete.id);
      showToast(`${confirmDelete.name} deleted`, 'success');
      setConfirmDelete(null);
      await Promise.all([loadProducts(page), refreshStats()]);
    } catch (err: unknown) {
      showToast(shownError(err, "Couldn't delete the product"), 'error');
    } finally {
      setDeleting(false);
    }
  };

  const handlePageChange = async (newPage: number) => {
    setPage(newPage);
    await loadProducts(newPage);
  };

  /** Keep the list to these categories (none: every category), from the first page. */
  const handleCategoryFilter = async (ids: number[]) => {
    categoriesRef.current = ids;
    setSelectedCategories(ids);
    setPage(0);
    await loadProducts(0);
  };

  /** Keep the list to these companies (none: every company), from the first page. */
  const handleCompanyFilter = async (picked: string[]) => {
    companiesRef.current = picked;
    setSelectedCompanies(picked);
    setPage(0);
    await loadProducts(0);
  };

  /** The company picker: opened with the firm's companies as they are now (read each time it opens). */
  const openCompanyModal = async () => {
    setFilterOpen('company');
    try {
      const res = await productApi.companies();
      setCompanies(res.data);
    } catch (err) {
      console.error('Failed to load companies:', err);
      setCompanies((prev) => prev ?? []);
    }
  };

  const handlePageSizeChange = async (size: number) => {
    setPageSize(size);
    setPage(0);
    await loadProducts(0, size);
  };

  /** Search products by name, barcode or category on the server, a page at a time, once typing
      pauses (one request per search, not per key; the one for older text is cancelled), in the
      category chosen. Empty: the list without a search. */
  const handleSearch = (q: string) => {
    setSearchQuery(q);
    clearTimeout(searchTimer.current);
    searchAbort.current?.abort();
    const text = q.trim();
    if (text.length === 1) {
      listSeq.current++; // one letter: drop any search still on its way
      return;
    }
    setPage(0);
    const id = ++listSeq.current;
    searchTimer.current = setTimeout(async () => {
      searchTerm.current = text;
      const controller = new AbortController();
      searchAbort.current = controller;
      try {
        const res = await productApi.getAll(0, pageSize, { categoryIds: categoriesRef.current, q: text, companies: companiesRef.current }, controller.signal);
        if (id !== listSeq.current) return; // the text has changed since
        setProducts(res.data.content);
        setPageData(res.data);
      } catch (err) {
        if (!controller.signal.aborted) console.error('Search failed:', err);
      }
    }, text ? 300 : 0);
  };

  /** What the import (BulkImportExportCSV, the universal import) saved: the toast's text and a fresh list. */
  const handleProductsImported = async (data: BulkImportResponse): Promise<string> => {
    const { imported, updated = 0, skipped, errors = [] } = data;
    // Refresh totals + product list + low-stock count + inventory value
    await Promise.all([loadProducts(0), refreshStats()]);
    setPage(0);
    return importToast(imported, 'product', { updated, notImported: skipped + errors.length });
  };

  // Note: was previously `products.reduce(...)` which only summed the
  // current page. Now we use `totalInventoryValue` (whole-shop total).
  const totalPages = pageData?.totalPages ?? 1;
  const totalElements = pageData?.totalElements ?? 0;

  if (loading) {
    return <ProductsPageSkeleton rows={pageSize} />;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Product Catalog</h1>
        <p className="text-sm text-outline mt-1">Manage your inventory, pricing, and stock levels.</p>
      </div>

      {/* Stat cards — same structure & sizing as Customers/Suppliers pages */}
      {/* On phones (under 640px) the cards are tighter and the figures smaller, so the
          inventory value stays on one line ("Rs." is smaller still); larger screens are unchanged. */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Inventory Value</div>
          </div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface whitespace-nowrap">
            <span className="text-xs sm:text-2xl">Rs. </span>{totalInventoryValue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
          </div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Items Below Min. Level</div>
          </div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{lowStockCount} Items</div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Products</div>
          </div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{totalElements} Items</div>
        </div>
      </div>

      {/* Filter / action row.
          Search bar on the left (matches Customers page pattern), then the
          existing controls cluster pinned to the right via ml-auto.
          On phones only (under 640px), in a 24-column grid with `order` (owner, 16 Nov 2026): the
          search box on its own row, then All Categories + All Companies + Columns (8 each), then
          Bulk Import + Add Product + Export CSV (8 each). Without Columns the two filters share
          their row (12 + 12); without manage rights Export CSV takes its own row (24). Computers:
          one flex row, with All Companies after All Categories. */}
      <div className="mobile-toolbar grid grid-cols-24 gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-6">
        <div className="relative max-sm:order-first col-span-24 flex-1 sm:min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            placeholder={isPhone ? 'Search product by name' : 'Search products by name or barcode…'}
            value={searchQuery}
            onChange={(e) => handleSearch(e.target.value)}
            className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
          />
        </div>
        {/* Category and Company: several can be ticked in each (components/MultiFilter). */}
        <FilterButton
          allLabel="All Categories"
          picked={selectedCategories.map((id) => categories.find((c) => c.id === id)?.name ?? 'Category')}
          onOpen={() => setFilterOpen('category')}
          onClear={() => handleCategoryFilter([])}
          style={savePrintLook}
          className={`${filterSpan} max-sm:order-1`}
          title="Filter by category"
        />
        <FilterButton
          allLabel="All Companies"
          picked={selectedCompanies}
          onOpen={openCompanyModal}
          onClear={() => handleCompanyFilter([])}
          style={savePrintLook}
          className={`${filterSpan} max-sm:order-2`}
          title="Filter by company"
        />

        <BulkImportExportCSV
          className={`contents ${canManage
            ? '[&>button]:col-span-8 max-sm:[&>button:first-of-type]:order-4 max-sm:[&>button:last-of-type]:order-6'
            : '[&>button]:col-span-24 max-sm:[&>button]:order-6'} sm:flex sm:flex-wrap sm:items-center sm:gap-3`}
          entityLabel="products"
          importConfig={canManage ? {
            label: 'Bulk Import',
            title: 'Import products from Tally (Master.xml), Busy (Excel or CSV), a PDF or a CSV',
            accept: IMPORT_FILES,
            kind: 'PRODUCTS',
            onImported: handleProductsImported,
            // Product details and prices only: qty and godowns are imported on the Inventory page (owner, 8 Nov 2026).
            detailsOnly: true,
          } : undefined}
          exportConfig={{
            title: 'Export products as CSV',
            fileName: 'products',
            headers: ['name', 'company', 'unit', 'quantity', 'mrp', 'price', 'costPrice', 'barcode', ...exportColumns(cols.own).headers],
            // Every product the category, companies and search find, not just the page on screen,
            // read page by page only when Export is pressed.
            rows: async () =>
              (await fetchAllPages((p, size) =>
                productApi.getAll(p, size, { categoryIds: categoriesRef.current, q: searchTerm.current, companies: companiesRef.current }, leaving.current?.signal))
              ).map((p) => [
                p.name,
                p.company ?? '',
                p.unit ?? '',
                p.stockQuantity ?? 0,
                p.mrp != null && p.mrp > 0 ? p.mrp : '',
                p.sellingPrice > 0 ? p.sellingPrice : '',
                p.costPrice != null && p.costPrice > 0 ? p.costPrice : '',
                p.barcode ?? '',
                ...exportColumns(cols.own).cells(p.extra),
              ]),
          }}
        />
        {canManage && (
          <button type="button" onClick={openAddModal} style={savePrintLook} className="col-span-8 max-sm:order-5">
            <Plus size={14} />
            Add Product
          </button>
        )}
        <ColumnsButton cols={cols} style={savePrintLook} className="col-span-8 max-sm:order-3" />
      </div>

      {/* Table — TODO 3: each of the 6 columns gets exactly 1fr (minmax(0, 1fr))
          so they're perfectly even. TODO 4: every header cell is text-center. */}
      {/* Table card — all sections white; hairline separators distinguish
          header from body and body from footer. Horizontal scroll wrapper
          ensures the 7-column grid stays readable on mobile. */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
       <div className="overflow-x-auto">
        <div style={{ minWidth: tableMinWidth(1040, 8, cols.visible.length + 1) }}>
        {/* Header — white background, hairline border-b separates from body. Its columns are the
            firm's (renamed, hidden, moved, own ones): double-click a heading to rename it. */}
        <div
          className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40"
          style={{
            display: 'grid',
            gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`,
            gap: 16,
          }}
        >
          {cols.visible.map((c) => <ColumnHeading key={c.key} col={c} cols={cols} />)}
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center">Actions</span>
        </div>

        {/* Rows */}
        {products.length === 0 ? (
          <div className="px-6 py-12 text-center text-sm text-outline">No products found</div>
        ) : (
          products.map((p) => {
            return (
              <div
                key={p.id}
                className="items-center px-4 sm:px-6 py-5 bg-white"
                style={{
                  display: 'grid',
                  gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`,
                  gap: 16,
                }}
              >
                {cols.visible.map((c) => <ColumnCell key={c.key} col={c} row={p} extra={p.extra} />)}
                <div className="flex items-center justify-center gap-1">
                  <button
                    onClick={() => setHistoryFor(p)}
                    aria-label={`History of ${p.name}`}
                    data-tooltip="History"
                    className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-high hover:text-on-surface transition-colors"
                  >
                    <History size={14} />
                  </button>
                  {canManage && (
                    <button
                      onClick={() => openEditModal(p)}
                      aria-label={`Edit ${p.name}`}
                      data-tooltip="Edit Product"
                      className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-high hover:text-primary transition-colors"
                    >
                      <Edit2 size={14} />
                    </button>
                  )}
                  {canManage && (
                    <button
                      onClick={() => setConfirmDelete(p)}
                      aria-label={`Delete ${p.name}`}
                      data-tooltip="Delete Product"
                      className="w-8 h-8 rounded-lg flex items-center justify-center text-outline hover:bg-red-50 hover:text-red-600 transition-colors"
                    >
                      <Trash2 size={14} />
                    </button>
                  )}
                </div>
              </div>
            );
          })
        )}
        </div>
       </div>

        {/* Pagination footer:
            LEFT  → items-per-page selector (10 / 20 / 30, default 10)
            RIGHT → Previous / page indicator / Next */}
        {/* Footer — white background, hairline border-t separates from body */}
        <div className="table-pager px-4 sm:px-6 py-2 flex flex-wrap items-center justify-between gap-2 bg-white border-t border-outline-variant/40">
          {/* Page size selector */}
          <div className="flex items-center gap-2 text-sm text-outline">
            <span className="sm:hidden">Per page:</span><span className="max-sm:hidden">Items per page:</span>
            <SelectMenu
              value={String(pageSize)}
              options={[
                { value: '10', label: '10' },
                { value: '20', label: '20' },
                { value: '30', label: '30' },
              ]}
              onChange={(v) => handlePageSizeChange(Number(v))}
              ariaLabel="Items per page"
              buttonClassName="pl-3 pr-3 py-1.5 bg-surface-container-low rounded-lg text-sm font-semibold text-on-surface outline-none cursor-pointer hover:bg-surface-container-high focus:ring-2 focus:ring-primary/20 transition-colors"
            />
          </div>

          {/* Prev / page / Next */}
          <div className="flex items-center gap-2">
            <button
              onClick={() => handlePageChange(Math.max(0, page - 1))}
              disabled={page === 0}
              style={{
                ...savePrintLook,
                padding: '8px 14px',
                opacity: undefined,
              }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              <ChevronLeft size={14} />
              Previous
            </button>
            {/* "Page X of Y" indicator removed per request */}
            <button
              onClick={() => handlePageChange(Math.min(totalPages - 1, page + 1))}
              disabled={page >= totalPages - 1}
              style={{
                ...savePrintLook,
                padding: '8px 14px',
                opacity: undefined,
              }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              Next
              <ChevronRight size={14} />
            </button>
          </div>
        </div>
      </div>

      <MultiFilterModal
        open={filterOpen === 'category'}
        title="Category"
        allLabel="All Categories"
        options={categories.map((c) => ({ value: String(c.id), label: c.name }))}
        selected={selectedCategories.map((id) => ({ value: String(id), label: categories.find((c) => c.id === id)?.name ?? 'Category' }))}
        onApply={(picked) => { setFilterOpen(null); handleCategoryFilter(picked.map((o) => Number(o.value))); }}
        onClose={() => setFilterOpen(null)}
        emptyText="No categories yet"
      />
      <MultiFilterModal
        open={filterOpen === 'company'}
        title="Company"
        allLabel="All Companies"
        options={companies?.map((c) => ({ value: c, label: c })) ?? null}
        selected={selectedCompanies.map((c) => ({ value: c, label: c }))}
        onApply={(picked) => { setFilterOpen(null); handleCompanyFilter(picked.map((o) => o.value)); }}
        onClose={() => setFilterOpen(null)}
        emptyText="No companies on your products yet"
      />

      {/* Add / Edit Product: the same form as on Inventory */}
      {formFor && (
        <ProductFormModal
          product={formFor === 'new' ? null : formFor}
          categories={categories}
          onCategoryCreated={(c) => setCategories((cs) => [...cs, c])}
          ownColumns={cols.own}
          onClose={() => setFormFor(null)}
          onSaved={() => { void Promise.all([loadProducts(page), refreshStats()]); }}
        />
      )}

      {/* History slide-over: who did what to the product, as the Customers and Suppliers panels show */}
      {historyFor && (
        <div className="fixed inset-0 z-50">
          <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={() => setHistoryFor(null)} />
          <div className="absolute right-0 top-0 h-full w-full sm:max-w-[440px] bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]">
            <div className="bg-white px-4 sm:px-6 py-4 flex items-center justify-between shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
              <h3 className="text-lg font-extrabold text-on-surface tracking-tight">History</h3>
              <button onClick={() => setHistoryFor(null)} aria-label="Close" className="text-outline hover:text-on-surface transition-colors">
                <X size={20} />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto px-5 py-5 space-y-3">
              <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
                <div className="text-sm font-semibold text-on-surface">{historyFor.name}</div>
                {(historyFor.company || historyFor.categoryName) && (
                  <div className="text-[11px] text-outline">{[historyFor.company, historyFor.categoryName].filter(Boolean).join(' · ')}</div>
                )}
                {record === undefined ? (
                  <div className="mt-3 pt-3 border-t border-surface-container-low space-y-1.5">
                    <div className="sk h-3 w-44" />
                    <div className="sk h-3 w-52" />
                  </div>
                ) : (
                  <RecordWho who={record} className="mt-3 pt-3 border-t border-surface-container-low" />
                )}
              </div>
              {record && (
                <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
                  <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-4">Changes</div>
                  {record.history.length > 0 ? (
                    <RecordChanges kind="product" history={record.history} />
                  ) : (
                    <div className="text-sm text-outline">No changes recorded yet</div>
                  )}
                </div>
              )}
            </div>
          </div>
        </div>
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

    </div>
  );
}

/**
 * Skeleton for ProductsPage — mirrors this page's real structure one-for-one:
 * title + subtitle, three stat cards in the same grid, the search/action row,
 * then the 7-column table card with its header and `rows` body rows. Sizes and
 * wrapper classes are copied from the live markup above so nothing shifts when
 * the data arrives.
 */
function ProductsPageSkeleton({ rows }: { rows: number }) {
  const cols = Array.from({ length: 8 });
  const gridStyle = {
    display: 'grid',
    gridTemplateColumns: 'repeat(8, minmax(0, 1fr))',
    gap: 16,
  } as const;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {/* Title + subtitle */}
      <div className="mb-6">
        <div className="sk h-8 w-64" />
        <div className="sk h-4 w-80 mt-2" />
      </div>

      {/* Three stat cards */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        {[0, 1, 2].map((i) => (
          <div key={i} className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="flex items-center justify-between mb-2">
              <div className="sk h-3 w-32" />
            </div>
            <div className="sk h-8 w-40" />
          </div>
        ))}
      </div>

      {/* Search + action buttons */}
      <div className="flex flex-wrap items-center gap-2 sm:gap-3 mb-6">
        <div className="relative flex-1 min-w-[200px]">
          <div className="sk h-[42px] w-full rounded-xl" />
        </div>
        <div className="sk h-[38px] w-[140px] rounded-xl" />
        <div className="sk h-[38px] w-[124px] rounded-xl" />
        <div className="sk h-[38px] w-[118px] rounded-xl" />
        <div className="sk h-[38px] w-[152px] rounded-xl" />
      </div>

      {/* Table card */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        <div className="overflow-x-auto">
          <div className="min-w-[1040px]">
            {/* Header */}
            <div className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40" style={gridStyle}>
              {cols.map((_, i) => (
                <div key={i} className="sk h-3 w-20 mx-auto" />
              ))}
            </div>

            {/* Body rows */}
            {Array.from({ length: rows }).map((_, r) => (
              <div key={r} className="items-center px-4 sm:px-6 py-5 bg-white" style={gridStyle}>
                {cols.map((_, c) => (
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
