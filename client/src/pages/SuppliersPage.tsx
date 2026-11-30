import { useState, useEffect } from 'react';
import {
  Plus,
  Search,
  ChevronLeft,
  ChevronRight,
  X,
  CreditCard,
  History,
  Pencil,
  ChevronDown,
  Trash2,
  Eye,
} from 'lucide-react';
import { supplierApi, type SupplierBulkImportResponse, type SupplierSummary } from '../services/supplierApi';
import { importToast, IMPORT_FILES } from '../services/productApi';
import type { Supplier, SupplierPayment } from '../types';
import BulkImportExportCSV from '../components/BulkImportExportCSV';
import { FilterButton, MultiFilterModal } from '../components/MultiFilter';
import { ColumnCell, ColumnHeading, ColumnsButton, OwnColumnFields, usePageColumns } from '../components/ListColumns';
import { exportColumns, formValues, tableMinWidth, valuesChanged, type BuiltInColumn } from '../lib/columns';
import SelectMenu from '../components/SelectMenu';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { errorMessage, formatRs } from '../components/OrderShared';
import { useConfirm } from '../components/ConfirmDialog';
import { PERMISSIONS } from '../lib/permissions';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { useIsPhone } from '../hooks/useIsPhone';
import { useLatestRequest } from '../hooks/useLatestRequest';
import SupplierBillsPanel from '../components/SupplierBillsPanel';
import PaymentDateField from '../components/PaymentDateField';
import { paidOnNote, paymentDateProblem, todayIso } from '../lib/payments';
import { fetchAllPages } from '../lib/allPages';

/** Shared themed action-button style — matches Customers + Products pages. */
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

/** A supplier's companies as shown: "Nestlé · ITC" (the typed company for an older server); empty when none. */
const supplierCompanies = (s: Supplier) => (s.companies ?? (s.company ? [s.company] : [])).join(' · ');

/** The Suppliers table's own columns (renamed, hidden and moved per firm: components/ListColumns). */
const SUPPLIER_COLUMNS: BuiltInColumn<Supplier>[] = [
  { key: 'name', name: 'Supplier Name', fixed: true, className: 'text-sm font-semibold text-on-surface truncate', cell: (s) => s.name },
  // The companies bought from them, names only (owner, 22 Nov 2026), the most bought first, then the typed one.
  {
    key: 'company', name: 'Companies', className: 'text-sm text-on-surface truncate',
    cell: (s) => {
      const names = supplierCompanies(s);
      return names ? <span title={names}>{names}</span> : '—';
    },
  },
  { key: 'gstin', name: 'GSTIN', className: 'text-xs font-mono text-outline', cell: (s) => s.gstin || '—' },
  {
    key: 'lastPaid', name: 'Last Paid',
    cell: (s) => (s.lastPaymentDate ? (
      <>
        <div className="text-sm text-on-surface font-semibold whitespace-nowrap">
          Rs. {(s.lastPaymentAmount ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
        </div>
        <div className="text-[11px] text-outline">
          {new Date(s.lastPaymentDate).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })}
        </div>
      </>
    ) : (
      <span className="text-sm text-outline">—</span>
    )),
  },
  {
    key: 'due', name: 'Total Due',
    cell: (s) => (s.totalDue > 0
      ? <span className="text-sm font-bold text-red-500 whitespace-nowrap">Rs. {s.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}</span>
      : <span className="text-sm text-outline">Rs. 0.00</span>),
  },
];

export default function SuppliersPage() {
  const { hasPermission, firm } = useAuth();
  const { showToast } = useToast();
  const shopId = usePageFirmId();
  const canManage = hasPermission(PERMISSIONS.SUPPLIERS_MANAGE);
  // The firm's columns: renamed, hidden, moved, and its own (owner, 16 Nov 2026).
  const cols = usePageColumns('suppliers', SUPPLIER_COLUMNS);
  // Phones get a little more width, so an amount ("Rs. 2,80,736.00") stays on one line.
  const isPhoneWidth = useIsPhone();
  const [extraForm, setExtraForm] = useState<Record<string, string>>({});
  // Deleting a supplier: the Owner alone (5 Nov 2026); the server refuses one with purchases, payments or a balance.
  const canDelete = firm?.role === 'OWNER';
  const [confirm, confirmDialog] = useConfirm();
  // One page of suppliers at a time, A to Z, searched on the server (it gives at most 100 a page),
  // so the page never downloads a firm's whole list. The figures above come from the server too.
  const [suppliers, setSuppliers] = useState<Supplier[]>([]);
  const [totalPages, setTotalPages] = useState(1);
  const [summary, setSummary] = useState<SupplierSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [searchQuery, setSearchQuery] = useState('');
  // The search box once typing pauses: one request per search, not per key.
  const [searchTerm, setSearchTerm] = useState('');
  // Bumped to read the page and the figures again after an import.
  const [version, setVersion] = useState(0);
  // Company filter (22 Nov 2026): several can be ticked; the list shows suppliers of any of them.
  const [companyFilterOpen, setCompanyFilterOpen] = useState(false);
  const [selectedCompanies, setSelectedCompanies] = useState<string[]>([]);
  const [companyOptions, setCompanyOptions] = useState<string[] | null>(null);
  const [showAddModal, setShowAddModal] = useState(false);
  const [showPaymentModal, setShowPaymentModal] = useState(false);
  const [selectedSupplier, setSelectedSupplier] = useState<Supplier | null>(null);
  const [paymentAmount, setPaymentAmount] = useState('');
  const [paymentMode, setPaymentMode] = useState('CASH');
  // The day it was paid (yyyy-mm-dd): today each time Record Payment opens, or an earlier day.
  const [paymentDate, setPaymentDate] = useState(todayIso);
  const [savingPayment, setSavingPayment] = useState(false);
  const [paymentNotes, setPaymentNotes] = useState('');
  const paymentBlocked = !paymentAmount || savingPayment || paymentDateProblem(paymentDate) != null;
  const [formData, setFormData] = useState({ name: '', phone: '', gstin: '', company: '' });
  const [savingSupplier, setSavingSupplier] = useState(false);
  const [itemsPerPage, setItemsPerPage] = useState(10);
  const [currentPage, setCurrentPage] = useState(1);
  const [showHistoryPanel, setShowHistoryPanel] = useState(false);
  const [paymentHistory, setPaymentHistory] = useState<SupplierPayment[]>([]);
  const [historyLoading, setHistoryLoading] = useState(false);
  // Opening another supplier's history cancels the one still loading, so its answer can't fill this panel.
  const nextHistoryRequest = useLatestRequest();
  const [expandedMonths, setExpandedMonths] = useState<Set<string>>(new Set());
  // The supplier whose bills are open (the eye button, or a click on the row).
  const [billsFor, setBillsFor] = useState<Supplier | null>(null);

  // A new search starts at its first page.
  useEffect(() => {
    const t = setTimeout(() => {
      setSearchTerm(searchQuery.trim());
      setCurrentPage(1);
    }, 300);
    return () => clearTimeout(t);
  }, [searchQuery]);

  // The page asked for: a newer page or search (or leaving) cancels the one on its way.
  useEffect(() => {
    const ctrl = new AbortController();
    supplierApi.list(currentPage - 1, itemsPerPage, searchTerm, ctrl.signal, selectedCompanies)
      .then((res) => {
        setSuppliers(res.data.content);
        setTotalPages(Math.max(1, res.data.totalPages));
        if (currentPage > 1 && res.data.content.length === 0) setCurrentPage(Math.max(1, res.data.totalPages));
      })
      .catch((err) => { if (!ctrl.signal.aborted) console.error('Failed to load suppliers:', err); })
      .finally(() => { if (!ctrl.signal.aborted) setLoading(false); });
    return () => ctrl.abort();
  }, [currentPage, itemsPerPage, searchTerm, version, selectedCompanies]);

  /** Keep the list to these companies (none: every company), from the first page. */
  const filterCompanies = (picked: string[]) => {
    setSelectedCompanies(picked);
    setCurrentPage(1);
  };

  /** The Company filter: opened with the companies as they are now (read each time it opens). */
  const openCompanyFilter = () => {
    setCompanyFilterOpen(true);
    supplierApi.companies()
      .then((res) => setCompanyOptions(res.data))
      .catch((err) => {
        console.error('Failed to load companies:', err);
        setCompanyOptions((prev) => prev ?? []);
      });
  };

  // The figures are over every supplier (the search doesn't narrow them, as before).
  useEffect(() => {
    const ctrl = new AbortController();
    supplierApi.summary(ctrl.signal)
      .then((res) => setSummary(res.data))
      .catch((err) => { if (!ctrl.signal.aborted) console.error('Failed to load supplier figures:', err); });
    return () => ctrl.abort();
  }, [version]);

  const totalPayables = summary?.totalDue ?? 0;
  const withDuesCount = summary?.withDues ?? 0;

  /** A supplier's row as the server answered it, in place (the figures move by what changed). */
  const putSupplier = (saved: Supplier, before: Supplier | null) => {
    setSuppliers((list) => (before
      ? list.map((s) => (s.id === saved.id ? saved : s))
      : [saved, ...list].slice(0, itemsPerPage)));
    setSummary((sum) => (sum ? {
      suppliers: sum.suppliers + (before ? 0 : 1),
      withDues: sum.withDues + (saved.totalDue > 0 ? 1 : 0) - (before && before.totalDue > 0 ? 1 : 0),
      totalDue: sum.totalDue + saved.totalDue - (before?.totalDue ?? 0),
    } : sum));
  };

  const openAddModal = () => {
    setSelectedSupplier(null);
    setFormData({ name: '', phone: '', gstin: '', company: '' });
    setExtraForm(formValues(cols.own, null));
    setShowAddModal(true);
  };

  const deleteSupplier = async (supplier: Supplier) => {
    const ok = await confirm({
      title: `Delete ${supplier.name}?`,
      message: 'The supplier goes for good, with its links to products. A supplier you bought from or paid can\'t be deleted.',
      confirmLabel: 'Delete',
    });
    if (!ok) return;
    try {
      await supplierApi.remove(supplier.id);
      setSuppliers((list) => list.filter((x) => x.id !== supplier.id));
      setVersion((v) => v + 1);
      showToast(`${supplier.name} deleted`, 'success');
    } catch (err) {
      showToast(errorMessage(err, 'Couldn\'t delete the supplier'), 'error');
    }
  };

  const openEditModal = (supplier: Supplier) => {
    setSelectedSupplier(supplier);
    setFormData({
      name: supplier.name,
      phone: supplier.phone ?? '',
      gstin: supplier.gstin ?? '',
      company: supplier.company ?? '',
    });
    setExtraForm(formValues(cols.own, supplier.extra));
    setShowAddModal(true);
  };

  const handleSaveSupplier = async () => {
    // One request per save: the button stays disabled until the answer is back.
    if (savingSupplier) return;
    setSavingSupplier(true);
    try {
      // The answer goes straight into the page shown (a new one at the top; it takes its A to Z place on the next read).
      if (selectedSupplier) {
        const extra = valuesChanged(extraForm, selectedSupplier.extra) ? { extra: extraForm } : {};
        putSupplier((await supplierApi.update(selectedSupplier.id, { ...formData, ...extra })).data, selectedSupplier);
      } else {
        putSupplier((await supplierApi.create({ ...formData, extra: extraForm })).data, null);
      }
      setShowAddModal(false);
    } catch (err) {
      console.error('Failed to save supplier:', err);
      showToast(errorMessage(err, "Couldn't save the supplier"), 'error');
    } finally {
      setSavingSupplier(false);
    }
  };

  const openPaymentModal = (supplier: Supplier) => {
    // A new payment: never taken for a retry of an earlier one (lib/saveRequestId).
    clearSaveRequestId(shopId, `supplier-payment:${supplier.id}`, true);
    setSelectedSupplier(supplier);
    setPaymentAmount('');
    setPaymentMode('CASH');
    setPaymentDate(todayIso());
    setPaymentNotes('');
    setShowPaymentModal(true);
  };

  const handleRecordPayment = async () => {
    // One request per payment: the button stays disabled until the answer is back.
    if (!selectedSupplier || paymentBlocked) return;
    setSavingPayment(true);
    const scope = `supplier-payment:${selectedSupplier.id}`;
    try {
      const body = { amount: Number(paymentAmount), paymentMode, paidOn: paymentDate, notes: paymentNotes || undefined };
      // Same payment resent (e.g. the reply was lost) → same id → recorded once.
      const res = await supplierApi.recordPayment(selectedSupplier.id, { ...body, clientRequestId: saveRequestId(shopId, scope, body, true) });
      clearSaveRequestId(shopId, scope, true);
      setShowPaymentModal(false);
      putSupplier(res.data, selectedSupplier);
      showToast(`${formatRs(body.amount)} recorded${paidOnNote(paymentDate)}`, 'success');
    } catch (err) {
      console.error('Failed to record payment:', err);
      showToast(errorMessage(err, "Couldn't record the payment"), 'error');
    } finally {
      setSavingPayment(false);
    }
  };

  const openHistoryPanel = async (supplier: Supplier) => {
    setSelectedSupplier(supplier);
    setShowHistoryPanel(true);
    setHistoryLoading(true);
    // Every month starts closed; the user opens the one they want.
    setExpandedMonths(new Set());
    const signal = nextHistoryRequest();
    try {
      const res = await supplierApi.getPaymentHistory(supplier.id, signal);
      if (signal.aborted) return;
      setPaymentHistory(res.data);
    } catch (err) {
      if (signal.aborted) return;
      console.error('Failed to load payment history:', err);
      setPaymentHistory([]);
    } finally {
      if (!signal.aborted) setHistoryLoading(false);
    }
  };

  const toggleMonth = (key: string) => {
    setExpandedMonths(prev => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const groupPaymentsByMonth = (payments: SupplierPayment[]) => {
    const groups: { key: string; label: string; total: number; payments: SupplierPayment[] }[] = [];
    const map = new Map<string, { label: string; total: number; payments: SupplierPayment[] }>();
    for (const p of payments) {
      const d = new Date(p.paidAt);
      const key = `${d.getFullYear()}-${d.getMonth()}`;
      const label = d.toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });
      if (!map.has(key)) {
        const group = { label, total: 0, payments: [] as SupplierPayment[] };
        map.set(key, group);
        groups.push({ key, ...group });
      }
      const g = map.get(key)!;
      g.total += p.amount;
      g.payments.push(p);
      // Update the reference in groups array
      const idx = groups.findIndex(gr => gr.key === key);
      groups[idx].total = g.total;
      groups[idx].payments = g.payments;
    }
    return groups.reverse();
  };

  /** Upload suppliers via the shared BulkImportExportCSV component: a PDF, or a Tally or Busy export. */
  const handleSuppliersImported = async (data: SupplierBulkImportResponse): Promise<string> => {
    const { imported, skipped, errors = [] } = data;
    setVersion((v) => v + 1);
    return importToast(imported, 'supplier', { notImported: skipped + errors.length });
  };

  const handleSearch = (q: string) => setSearchQuery(q);

  if (loading) {
    return <SuppliersPageSkeleton />;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {confirmDialog}
      <MultiFilterModal
        open={companyFilterOpen}
        title="Company"
        allLabel="All Companies"
        options={companyOptions?.map((c) => ({ value: c, label: c })) ?? null}
        selected={selectedCompanies.map((c) => ({ value: c, label: c }))}
        onApply={(picked) => { setCompanyFilterOpen(false); filterCompanies(picked.map((o) => o.value)); }}
        onClose={() => setCompanyFilterOpen(false)}
        emptyText="No companies yet: they come from what you buy from your suppliers"
      />
      {/* Header */}
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Manage Suppliers</h1>
        <p className="text-sm text-outline mt-1">Manage your supplier relations and pending payables.</p>
      </div>

      {/* Stats. On phones (under 640px) the cards are tighter and the figures smaller, so the
          payables stay on one line ("Rs." is smaller still); larger screens are unchanged. */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">Total Suppliers</div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{summary?.suppliers ?? 0}</div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">With Dues</div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{withDuesCount}</div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-2">Total Payables</div>
          <div className={`text-lg sm:text-2xl font-extrabold whitespace-nowrap ${totalPayables > 0 ? 'text-red-500' : 'text-on-surface'}`}>
            <span className="text-xs sm:text-2xl">Rs. </span>{totalPayables.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
          </div>
        </div>
      </div>

      {/* Search & Actions Bar — matches Customers page pattern */}
      <div className={`mobile-toolbar grid ${canManage ? 'grid-cols-3' : 'grid-cols-1'} gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-4`}>
        <div className="relative col-span-full flex-1 min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            placeholder="Search by name, GSTIN, phone, or company..."
            value={searchQuery}
            onChange={(e) => handleSearch(e.target.value)}
            className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
          />
        </div>
        {/* Company: several can be ticked (components/MultiFilter); on phones it takes its own row. */}
        <FilterButton
          allLabel="All Companies"
          picked={selectedCompanies}
          onOpen={openCompanyFilter}
          onClear={() => filterCompanies([])}
          style={savePrintLook}
          className="col-span-full"
          title="Filter by company"
          testId="supplier-company-filter"
        />
        <BulkImportExportCSV
          className="contents max-sm:[&>button]:order-1 sm:flex sm:flex-wrap sm:items-center sm:gap-3"
          entityLabel="suppliers"
          importConfig={canManage ? {
            label: 'Bulk Import',
            title: 'Import suppliers from Tally (Master.xml), Busy (Excel or CSV) or a PDF',
            accept: IMPORT_FILES,
            kind: 'SUPPLIERS',
            onImported: handleSuppliersImported,
          } : undefined}
          exportConfig={{
            title: 'Export suppliers as CSV',
            fileName: 'suppliers',
            headers: ['name', 'phone', 'gstin', 'company', 'companies', 'totalDue', 'lastPaymentAmount', 'lastPaymentDate', ...exportColumns(cols.own).headers],
            // Every supplier the search finds, read page by page only when Export is pressed.
            rows: async () =>
              (await fetchAllPages((page, size) => supplierApi.list(page, size, searchTerm, undefined, selectedCompanies)))
                .map((s) => [
                  s.name,
                  s.phone ?? '',
                  s.gstin ?? '',
                  s.company ?? '',
                  supplierCompanies(s),
                  s.totalDue ?? 0,
                  s.lastPaymentAmount ?? '',
                  s.lastPaymentDate ?? '',
                  ...exportColumns(cols.own).cells(s.extra),
                ]),
          }}
        />
        {canManage && (
          <button
            type="button"
            onClick={openAddModal}
            style={savePrintLook}
            // Phones (owner, 16 Nov 2026): Bulk Import, Export CSV and Columns on one row, this on the next.
            className={cols.canEdit || cols.canEditOwn ? 'col-span-full max-sm:order-2' : undefined}
          >
            <Plus size={14} />
            Add New Supplier
          </button>
        )}
        <ColumnsButton cols={cols} style={savePrintLook} className="max-sm:order-1" />
      </div>

      {/* Table — same look as Customers: white sections, hairline dividers,
          six equal columns, every cell center-aligned, no row hover.
          Wrapped in overflow-x-auto for mobile; inner block has a min-width
          so columns don't squish below a usable size. On phones it's a little wider, so an
          amount ("Rs. 2,80,736.00") stays on one line. */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
       <div className="overflow-x-auto">
        <div style={{ minWidth: tableMinWidth(isPhoneWidth ? 880 : 760, 6, cols.visible.length + 1) }}>
        <div
          className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40"
          style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
        >
          {cols.visible.map((c) => <ColumnHeading key={c.key} col={c} cols={cols} />)}
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center">Actions</span>
        </div>

        {suppliers.length === 0 ? (
          <div className="px-6 py-12 text-center text-sm text-outline">No suppliers found</div>
        ) : (
          suppliers.map((s) => (
            <div
              key={s.id}
              role="button"
              tabIndex={0}
              aria-label={`Bills from ${s.name}`}
              onClick={() => setBillsFor(s)}
              onKeyDown={(e) => { if (e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); setBillsFor(s); } }}
              className="items-center px-4 sm:px-6 py-4 bg-white cursor-pointer hover:bg-surface-container-low/50 transition-colors outline-none focus-visible:bg-surface-container-low"
              style={{ display: 'grid', gridTemplateColumns: `repeat(${cols.visible.length + 1}, minmax(0, 1fr))`, gap: 16 }}
              data-testid="supplier-row"
            >
              {cols.visible.map((c) => <ColumnCell key={c.key} col={c} row={s} extra={s.extra} />)}
              <div className="flex items-center justify-center gap-1" onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()}>
                <button
                  onClick={() => setBillsFor(s)}
                  data-tooltip="View Bills"
                  aria-label="View Bills"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                  data-testid="supplier-view-bills"
                >
                  <Eye size={15} />
                </button>
                {canManage && (
                  <button
                    onClick={() => openPaymentModal(s)}
                    data-tooltip="Record Payment"
                    aria-label="Record Payment"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors"
                  >
                    <CreditCard size={15} />
                  </button>
                )}
                <button
                  onClick={() => openHistoryPanel(s)}
                  data-tooltip="Payment History"
                  aria-label="Payment History"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                >
                  <History size={15} />
                </button>
                {canManage && (
                  <button
                    onClick={() => openEditModal(s)}
                    data-tooltip="Edit Supplier"
                    aria-label="Edit Supplier"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                  >
                    <Pencil size={15} />
                  </button>
                )}
                {canDelete && (
                  <button
                    onClick={() => void deleteSupplier(s)}
                    data-tooltip="Delete Supplier"
                    aria-label="Delete Supplier"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-red-600 hover:bg-red-50 transition-colors"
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

        {/* Footer — white, hairline border-t, themed pagination buttons */}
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
              disabled={currentPage >= totalPages}
              style={{ ...savePrintLook, padding: '8px 14px' }}
              className="disabled:opacity-40 disabled:cursor-not-allowed"
            >
              Next
              <ChevronRight size={14} />
            </button>
          </div>
        </div>
      </div>

      {/* Add/Edit Supplier Modal */}
      {showAddModal && (
        <div className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto">
          <div className="bg-white rounded-2xl p-5 sm:p-6 w-full max-w-md shadow-2xl my-auto max-h-[calc(100vh-2rem)] overflow-y-auto">
            <div className="flex items-center justify-between mb-5">
              <h3 className="text-lg font-bold text-on-surface">
                {selectedSupplier ? 'Edit Supplier' : 'New Supplier'}
              </h3>
              <button onClick={() => setShowAddModal(false)} className="text-outline hover:text-on-surface">
                <X size={20} />
              </button>
            </div>
            <div className="space-y-4">
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Name *</label>
                <input
                  type="text"
                  value={formData.name}
                  onChange={(e) => setFormData({ ...formData, name: e.target.value })}
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                />
              </div>
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Company</label>
                <input
                  type="text"
                  value={formData.company}
                  onChange={(e) => setFormData({ ...formData, company: e.target.value })}
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                />
              </div>
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Phone</label>
                <input
                  type="text"
                  value={formData.phone}
                  onChange={(e) => setFormData({ ...formData, phone: e.target.value })}
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                />
              </div>
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">GSTIN</label>
                <input
                  type="text"
                  value={formData.gstin}
                  onChange={(e) => setFormData({ ...formData, gstin: e.target.value })}
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                />
              </div>
              <OwnColumnFields
                cols={cols.own}
                values={extraForm}
                onChange={setExtraForm}
                labelClassName="block text-xs font-semibold text-outline uppercase tracking-wider mb-1"
              />
              <div className="flex gap-3 pt-2">
                <button
                  type="button"
                  onClick={() => setShowAddModal(false)}
                  style={{
                    ...savePrintLook,
                    flex: 1,
                    justifyContent: 'center',
                    padding: '12px 16px',
                    borderColor: '#c9c4b1',
                    color: '#56523f',
                  }}
                >
                  Cancel
                </button>
                <button
                  type="button"
                  onClick={handleSaveSupplier}
                  disabled={!formData.name.trim() || savingSupplier}
                  style={{
                    ...savePrintLook,
                    flex: 1,
                    justifyContent: 'center',
                    padding: '12px 16px',
                    opacity: !formData.name.trim() || savingSupplier ? 0.55 : 1,
                    cursor: !formData.name.trim() || savingSupplier ? 'not-allowed' : 'pointer',
                  }}
                >
                  {savingSupplier ? 'Saving…' : selectedSupplier ? 'Update' : 'Create'}
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* A supplier's bills, from the eye or a click on the row: a side panel like Payment History. */}
      {billsFor && <SupplierBillsPanel supplier={billsFor} onClose={() => setBillsFor(null)} />}

      {/* Payment History Slide-over Panel: the payments only (owner, 8 Nov 2026). */}
      {showHistoryPanel && (
        <div className="fixed inset-0 z-50">
          <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={() => setShowHistoryPanel(false)} />
          <div className="absolute right-0 top-0 h-full w-full sm:max-w-[440px] bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]">

            {/* Top bar */}
            <div className="bg-white px-4 sm:px-6 py-4 flex items-center justify-between shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
              <h3 className="text-lg font-extrabold text-on-surface tracking-tight">Payment History</h3>
              <button onClick={() => setShowHistoryPanel(false)} className="text-outline hover:text-on-surface transition-colors">
                <X size={20} />
              </button>
            </div>

            {/* Supplier info + stats */}
            {selectedSupplier && (
              <div className="bg-white mx-5 mt-5 rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
                <div className="mb-4">
                  <div className="text-sm font-semibold text-on-surface">{selectedSupplier.name}</div>
                  {supplierCompanies(selectedSupplier) && <div className="text-[11px] text-outline">{supplierCompanies(selectedSupplier)}</div>}
                </div>
                {!historyLoading && (
                  <div className="pt-3 border-t border-surface-container-low space-y-2">
                    <div className="flex items-baseline justify-between gap-3">
                      <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Payments</div>
                      <div className="text-base font-extrabold text-on-surface">{paymentHistory.length}</div>
                    </div>
                    <div className="flex items-baseline justify-between gap-3">
                      <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Paid</div>
                      <div className="text-base font-extrabold text-on-surface">
                        Rs. {paymentHistory.reduce((s, p) => s + p.amount, 0).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                      </div>
                    </div>
                    <div className="flex items-baseline justify-between gap-3">
                      <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Due</div>
                      <div className={`text-base font-extrabold ${selectedSupplier.totalDue > 0 ? 'text-red-500' : 'text-on-surface'}`}>
                        Rs. {selectedSupplier.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                      </div>
                    </div>
                  </div>
                )}
              </div>
            )}

            {/* Month-grouped payments */}
            <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
              {historyLoading ? (
                <SupplierPaymentHistorySkeleton />
              ) : paymentHistory.length === 0 ? (
                <div className="py-16 text-center">
                  <History size={28} className="mx-auto text-outline/30 mb-2" />
                  <div className="text-sm text-outline">No payments recorded yet</div>
                </div>
              ) : (
                groupPaymentsByMonth(paymentHistory).map((group) => (
                  <div key={group.key} className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
                    {/* Month row */}
                    <button
                      onClick={() => toggleMonth(group.key)}
                      className="w-full flex items-center justify-between px-5 py-3.5 hover:bg-surface-container-low/50 transition-colors"
                    >
                      <div className="flex items-center gap-2">
                        <ChevronDown
                          size={14}
                          className={`text-outline transition-transform duration-200 ${expandedMonths.has(group.key) ? '' : '-rotate-90'}`}
                        />
                        <span className="text-sm font-semibold text-on-surface">{group.label}</span>
                        <span className="text-[11px] text-outline">· {group.payments.length} payment{group.payments.length > 1 ? 's' : ''}</span>
                      </div>
                      <span className="text-sm font-bold text-on-surface">
                        Rs. {group.total.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                      </span>
                    </button>

                    {/* Expanded payment rows */}
                    {expandedMonths.has(group.key) && group.payments.map((p) => (
                      <div key={p.id} className="px-5 py-3 border-t border-surface-container-low">
                        <div className="flex items-center justify-between">
                          <div>
                            <div className="text-sm font-extrabold text-on-surface">
                              Rs. {p.amount.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                            </div>
                            <div className="text-xs text-on-surface-variant mt-0.5">
                              {new Date(p.paidAt).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })}
                              <span className="mx-1">·</span>
                              {p.paidByName}
                            </div>
                            {p.notes && (
                              <div className="text-xs text-on-surface-variant mt-1 italic">"{p.notes}"</div>
                            )}
                          </div>
                          <span className={`text-[11px] font-semibold px-2.5 py-1 rounded-lg ${
                            p.paymentMode === 'CASH' ? 'bg-emerald-50 text-emerald-700' :
                            p.paymentMode === 'UPI' ? 'bg-purple-50 text-purple-700' :
                            'bg-blue-50 text-blue-700'
                          }`}>
                            {p.paymentMode === 'BANK_TRANSFER' ? 'Bank' : p.paymentMode}
                          </span>
                        </div>
                      </div>
                    ))}
                  </div>
                ))
              )}
            </div>
          </div>
        </div>
      )}

      {/* Record Payment Modal — themed to match the website */}
      {showPaymentModal && selectedSupplier && (
        <div
          role="dialog"
          aria-modal="true"
          onMouseDown={() => setShowPaymentModal(false)}
          className="overflow-y-auto"
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 50,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            padding: 16,
            background: 'rgba(41, 38, 27, 0.35)',
            backdropFilter: 'blur(8px)',
            WebkitBackdropFilter: 'blur(8px)',
          }}
        >
          <div
            onMouseDown={(e) => e.stopPropagation()}
            className="bg-white w-full max-w-sm my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
            style={{
              borderRadius: 'var(--r-xl)',
              boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
              padding: 20,
            }}
          >
            <div className="flex items-center justify-between mb-5">
              <h3 className="text-lg font-bold text-on-surface m-0">Record Payment</h3>
              <button onClick={() => setShowPaymentModal(false)} className="text-outline hover:text-on-surface">
                <X size={20} />
              </button>
            </div>
            <div className="mb-4">
              <div className="text-sm font-semibold text-on-surface">{selectedSupplier.name}</div>
              <div className="text-xs text-outline">
                Due: Rs. {selectedSupplier.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
              </div>
            </div>
            <div className="space-y-4">
              {/* Amount and the day it was paid side by side; stacked on a phone. */}
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-start">
                <div className="min-w-0">
                  <label htmlFor="supplier-pay-amount" className="text-xs font-semibold text-outline uppercase tracking-wider">Amount</label>
                  <input
                    id="supplier-pay-amount"
                    type="number"
                    value={paymentAmount}
                    onChange={(e) => setPaymentAmount(e.target.value)}
                    placeholder="Enter amount"
                    autoFocus
                    className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
                  />
                </div>
                <PaymentDateField id="supplier-pay-date" value={paymentDate} onChange={setPaymentDate} />
              </div>
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Payment Mode</label>
                {/* Three-way segmented control. Active = white pill + soft shadow.
                    Inactive = flat text in a tinted track. No per-button borders. */}
                <div
                  className="flex gap-1 mt-1 p-1 rounded-xl"
                  style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}
                >
                  {['CASH', 'UPI', 'BANK_TRANSFER'].map(mode => {
                    const active = paymentMode === mode;
                    return (
                      <button
                        key={mode}
                        type="button"
                        onClick={() => setPaymentMode(mode)}
                        aria-pressed={active}
                        style={{
                          flex: 1,
                          padding: '10px 8px',
                          borderRadius: 8,
                          border: 'none',
                          fontSize: 13,
                          fontWeight: 600,
                          cursor: 'pointer',
                          transition: 'background 0.15s, color 0.15s, box-shadow 0.15s',
                          background: active ? '#ffffff' : 'transparent',
                          color: active ? '#29261b' : '#56523f',
                          boxShadow: active
                            ? '0 1px 2px rgba(41, 38, 27, 0.12), 0 1px 0 rgba(41, 38, 27, 0.04)'
                            : 'none',
                        }}
                      >
                        {mode === 'BANK_TRANSFER' ? 'Bank' : mode === 'CASH' ? 'Cash' : 'UPI'}
                      </button>
                    );
                  })}
                </div>
              </div>
              <div>
                <label className="text-xs font-semibold text-outline uppercase tracking-wider">Notes (optional)</label>
                <textarea
                  value={paymentNotes}
                  onChange={(e) => setPaymentNotes(e.target.value)}
                  rows={2}
                  className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 resize-none"
                />
              </div>
              <div className="flex gap-3 pt-2">
                <button
                  type="button"
                  onClick={() => setShowPaymentModal(false)}
                  style={{
                    ...savePrintLook,
                    flex: 1,
                    justifyContent: 'center',
                    padding: '12px 16px',
                    borderColor: '#c9c4b1',
                    color: '#56523f',
                  }}
                >
                  Cancel
                </button>
                <button
                  type="button"
                  onClick={handleRecordPayment}
                  disabled={paymentBlocked}
                  style={{
                    ...savePrintLook,
                    flex: 1,
                    justifyContent: 'center',
                    padding: '12px 16px',
                    opacity: paymentBlocked ? 0.55 : 1,
                    cursor: paymentBlocked ? 'not-allowed' : 'pointer',
                  }}
                >
                  {savingPayment ? 'Saving…' : 'Record Payment'}
                </button>
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/**
 * Skeleton for SuppliersPage — mirrors its real structure: title + subtitle, three
 * stat cards in the same grid, the search/import/export row, then the
 * 6-column table card with its header and body rows at matching sizes.
 */
function SuppliersPageSkeleton() {
  const gridStyle = {
    display: 'grid',
    gridTemplateColumns: 'repeat(6, minmax(0, 1fr))',
    gap: 16,
  } as const;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {/* Title + subtitle */}
      <div className="mb-6">
        <div className="sk h-8 w-64" />
        <div className="sk h-4 w-96 mt-2" />
      </div>

      {/* Three stat cards */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        {[0, 1, 2].map((i) => (
          <div key={i} className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="sk h-3 w-32 mb-2" />
            <div className="sk h-8 w-36" />
          </div>
        ))}
      </div>

      {/* Search + import/export + add */}
      <div className="flex flex-wrap items-center gap-2 sm:gap-3 mb-4">
        <div className="relative flex-1 min-w-[200px]">
          <div className="sk h-[42px] w-full rounded-xl" />
        </div>
        <div className="sk h-[38px] w-[124px] rounded-xl" />
        <div className="sk h-[38px] w-[118px] rounded-xl" />
        <div className="sk h-[38px] w-[140px] rounded-xl" />
      </div>

      {/* Table card */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        <div className="overflow-x-auto">
          <div className="min-w-[760px]">
            <div className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40" style={gridStyle}>
              {Array.from({ length: 6 }).map((_, i) => (
                <div key={i} className="sk h-3 w-20" />
              ))}
            </div>
            {Array.from({ length: 8 }).map((_, r) => (
              <div
                key={r}
                className="items-center px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/20 last:border-0"
                style={gridStyle}
              >
                {Array.from({ length: 6 }).map((_, c) => (
                  <div key={c} className="sk h-4 w-24" />
                ))}
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

/**
 * Skeleton for the payment-history modal body — mirrors the collapsible
 * month-group cards the real list renders (rounded card + header row with a
 * month label and a total on the right).
 */
function SupplierPaymentHistorySkeleton() {
  return (
    <>
      {Array.from({ length: 3 }).map((_, i) => (
        <div key={i} className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
          <div className="w-full flex items-center justify-between px-5 py-3.5">
            <div className="sk h-4 w-32" />
            <div className="sk h-4 w-24" />
          </div>
        </div>
      ))}
    </>
  );
}
