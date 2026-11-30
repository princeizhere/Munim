import { useState, useEffect, useRef } from 'react';
import {
  Plus,
  ChevronLeft,
  ChevronRight,
  Search,
  CreditCard,
  History,
  Pencil,
  Camera,
  Receipt,
  FilePlus,
} from 'lucide-react';
import { customerApi, type CustomerBulkImportResponse, type CustomerSummary } from '../services/customerApi';
import { importToast, IMPORT_FILES } from '../services/productApi';
import type { Customer, CustomerPayment } from '../types';
import BulkImportExportCSV from '../components/BulkImportExportCSV';
import { ColumnCell, ColumnHeading, ColumnsButton, usePageColumns } from '../components/ListColumns';
import { exportColumns, tableMinWidth, valuesChanged, type BuiltInColumn } from '../lib/columns';
import SelectMenu from '../components/SelectMenu';
import CustomerFormModal, { type CustomerFormValues } from '../components/CustomerFormModal';
import { useAuth } from '../context/AuthContext';
import { LoadFailed } from '../components/OrderShared';
import { PERMISSIONS } from '../lib/permissions';
import { useRecordHistory } from '../hooks/useRecordHistory';
import { useIsPhone } from '../hooks/useIsPhone';
import { useLatestRequest } from '../hooks/useLatestRequest';
import { RecordWho } from '../components/RecordChanges';
import ImportDuesDialog from '../components/ImportDuesDialog';
import RecordPaymentDialog from '../components/RecordPaymentDialog';
import AddDueDialog from '../components/AddDueDialog';
import { describePaidTo } from '../lib/payments';
import { CustomerCard, EmptyNote, MonthCard, MonthCardsSkeleton, PanelTotal, PanelTotals, SidePanel, TotalDue } from '../components/CustomerPanel';
import CustomerBillHistory from '../components/CustomerBillHistory';
import { FilterButton, MultiFilterModal } from '../components/MultiFilter';
import { distinctCities } from '../lib/cities';
import { fetchAllPages } from '../lib/allPages';

/** The table's columns: the firm's (renamed, hidden, moved, own ones), then Actions, never narrower than its five icons. */
const tableColumns = (n: number) => `repeat(${n}, minmax(0, 1fr)) minmax(156px, 1fr)`;

/** The Customers table's own columns (renamed, hidden and moved per firm: components/ListColumns). */
const CUSTOMER_COLUMNS: BuiltInColumn<Customer>[] = [
  { key: 'name', name: 'Customer Name', fixed: true, className: 'text-sm font-semibold text-on-surface truncate', cell: (c) => c.name },
  { key: 'phone', name: 'Contact', cell: (c) => c.phone || '—' },
  { key: 'city', name: 'City', cell: (c) => c.city || '—' },
  {
    key: 'lastPaid', name: 'Last Paid',
    cell: (c) => (c.lastPaymentDate ? (
      <>
        <div className="text-sm text-on-surface font-semibold">
          Rs. {(c.lastPaymentAmount ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
        </div>
        <div className="text-[11px] text-outline">
          {new Date(c.lastPaymentDate).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })}
        </div>
      </>
    ) : (
      <span className="text-sm text-outline">—</span>
    )),
  },
  {
    key: 'due', name: 'Total Due',
    cell: (c) => (c.totalDue > 0 ? (
      <span className="text-sm font-bold text-primary">Rs. {c.totalDue.toLocaleString('en-IN', { minimumFractionDigits: 2 })}</span>
    ) : c.totalDue < 0 ? (
      // Below zero: the advance they hold (money of a bill moved, deleted or cancelled).
      <span className="text-sm font-semibold text-emerald-700">Advance Rs. {(-c.totalDue).toLocaleString('en-IN', { minimumFractionDigits: 2 })}</span>
    ) : (
      <span className="text-sm text-outline">Rs. 0.00</span>
    )),
  },
];

/**
 * Shared "Save & Print look" — same outlined-peach button style used across
 * the Billing and Products pages, kept consistent across the website theme.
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

export default function CustomersPage() {
  const { hasPermission } = useAuth();
  const isPhone = useIsPhone();
  const canManage = hasPermission(PERMISSIONS.CUSTOMERS_MANAGE);
  // The firm's columns: renamed, hidden, moved, and its own (owner, 16 Nov 2026).
  const cols = usePageColumns('customers', CUSTOMER_COLUMNS);
  // Phones: New Customer and All Cities share their row with Columns (8 + 8 + 8), or fill it without it (12 + 12).
  const firstRowSpan = cols.canEdit || cols.canEditOwn ? 'col-span-8' : 'col-span-12';
  // Owner and Manager: edit or delete an opening due that was read or typed wrong.
  const canCorrectDues = hasPermission(PERMISSIONS.DUES_CORRECT);
  // Bill History needs the bills too (BILLS_VIEW); every role that sees customers has it today.
  const canSeeBills = hasPermission(PERMISSIONS.BILLS_VIEW);
  // One page of customers at a time, A to Z, searched and filtered on the server (it gives at most
  // 100 a page), so the page never downloads a firm's whole list. The figures above the table and
  // the City filter's cities come from the server too, over every customer the search finds.
  const [customers, setCustomers] = useState<Customer[]>([]);
  const [totalPages, setTotalPages] = useState(1);
  const [summary, setSummary] = useState<CustomerSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [searchQuery, setSearchQuery] = useState('');
  // The search box once typing pauses: one request per search, not per key.
  const [searchTerm, setSearchTerm] = useState('');
  // Bumped to read the page (list) or the figures (summary) again after an import or a correction.
  const [listVersion, setListVersion] = useState(0);
  const [summaryVersion, setSummaryVersion] = useState(0);
  // The newest read of the page, or of the figures, failed: the page says so (with Retry)
  // instead of showing an empty firm or zeros.
  const [listFailed, setListFailed] = useState(false);
  const [summaryFailed, setSummaryFailed] = useState(false);
  // The City filter's cities, read when it opens, for the search they were read with.
  const [cities, setCities] = useState<{ term: string; list: string[] } | null>(null);
  const [showAddModal, setShowAddModal] = useState(false);
  const [showPaymentModal, setShowPaymentModal] = useState(false);
  const [selectedCustomer, setSelectedCustomer] = useState<Customer | null>(null);
  const [itemsPerPage, setItemsPerPage] = useState(10);
  const [currentPage, setCurrentPage] = useState(1);
  // The cities ticked in the City filter (none: every city; owner, 19 Nov 2026: several).
  const [cityFilter, setCityFilter] = useState<string[]>([]);
  const [showCityModal, setShowCityModal] = useState(false);
  const [showHistoryPanel, setShowHistoryPanel] = useState(false);
  const [paymentHistory, setPaymentHistory] = useState<CustomerPayment[]>([]);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [expandedMonths, setExpandedMonths] = useState<Set<string>>(new Set());
  // Who added the open customer, who changed them last, and every change: read when the panel
  // opens, and again after an opening due is edited or deleted there.
  const [recordVersion, setRecordVersion] = useState(0);
  const record = useRecordHistory(showHistoryPanel ? selectedCustomer?.id ?? null : null, customerApi.getHistory, recordVersion);
  // The customer whose payments the panel shows (a reload for another one is dropped).
  const historyFor = useRef<number | null>(null);
  // Opening another customer's history cancels the one still loading, so its answer can't fill this panel.
  const nextHistoryRequest = useLatestRequest();
  const [showDuesImport, setShowDuesImport] = useState(false);
  // The customer whose Bill History panel is open.
  const [billHistoryOf, setBillHistoryOf] = useState<Customer | null>(null);
  // Add Due's customer (AddDueDialog), while it's open.
  const [addDueOf, setAddDueOf] = useState<Customer | null>(null);

  // A new search starts at its first page.
  useEffect(() => {
    const t = setTimeout(() => {
      setSearchTerm(searchQuery.trim());
      setCurrentPage(1);
    }, 300);
    return () => clearTimeout(t);
  }, [searchQuery]);

  // The page asked for: a newer page, search or filter (or leaving) cancels the one on its way.
  useEffect(() => {
    const ctrl = new AbortController();
    customerApi.list(currentPage - 1, itemsPerPage, { q: searchTerm, cities: cityFilter }, ctrl.signal)
      .then((res) => {
        setCustomers(res.data.content);
        setTotalPages(Math.max(1, res.data.totalPages));
        setListFailed(false);
        // The last customer on the last page went (another search found fewer): show the page before it.
        if (currentPage > 1 && res.data.content.length === 0) setCurrentPage(Math.max(1, res.data.totalPages));
      })
      .catch((err) => {
        if (ctrl.signal.aborted) return;
        console.error('Failed to load customers:', err);
        setListFailed(true);
      })
      .finally(() => { if (!ctrl.signal.aborted) setLoading(false); });
    return () => ctrl.abort();
  }, [currentPage, itemsPerPage, searchTerm, cityFilter, listVersion]);

  // The figures follow the search (not the City filter), as they did when the page filtered here.
  useEffect(() => {
    const ctrl = new AbortController();
    customerApi.summary(searchTerm, ctrl.signal)
      .then((res) => {
        setSummary(res.data);
        setSummaryFailed(false);
      })
      .catch((err) => {
        if (ctrl.signal.aborted) return;
        console.error('Failed to load customer figures:', err);
        // Not the figures of an earlier search.
        setSummary(null);
        setSummaryFailed(true);
      });
    return () => ctrl.abort();
  }, [searchTerm, summaryVersion]);

  /** Retry: the page again, and the figures if they failed too. */
  const retryLoad = () => {
    setListVersion((v) => v + 1);
    if (summaryFailed) setSummaryVersion((v) => v + 1);
  };

  const reloadAll = () => {
    setListVersion((v) => v + 1);
    setSummaryVersion((v) => v + 1);
    setCities(null);
  };

  const handleSearch = (q: string) => setSearchQuery(q);

  const openCityPicker = () => {
    setShowCityModal(true);
    if (cities?.term === searchTerm) return;
    const term = searchTerm;
    customerApi.cities(term)
      .then((res) => setCities({ term, list: res.data }))
      .catch((err) => console.error('Failed to load cities:', err));
  };

  // Cities are compared ignoring case and extra spaces, so "Indore", "indore"
  // and "Indore " are one city. The first spelling seen is the one shown (lib/cities, as on Loading & Delivery).
  const uniqueCities = distinctCities(cities?.term === searchTerm ? cities.list : []);

  const totalDues = summary?.totalDue ?? 0;
  const activeCount = summary?.withDues ?? 0;

  const openAddModal = () => {
    setSelectedCustomer(null);
    setShowAddModal(true);
  };

  const openEditModal = (customer: Customer) => {
    setSelectedCustomer(customer);
    setShowAddModal(true);
  };

  // Errors propagate to the modal, which shows them inline and stays open. The saved customer
  // comes back in the answer and goes straight into the page shown (no reload of the list).
  const handleSaveCustomer = async (values: CustomerFormValues) => {
    const data = { name: values.name, phone: values.phone || undefined, city: values.city || undefined };
    if (selectedCustomer) {
      const extra = values.extra && valuesChanged(values.extra, selectedCustomer.extra) ? { extra: values.extra } : {};
      const { data: saved } = await customerApi.update(selectedCustomer.id, { ...data, ...extra });
      // The answer leaves out the last payment, which an edit doesn't change.
      setCustomers((list) => list.map((c) => (c.id === saved.id
        ? { ...saved, lastPaymentDate: c.lastPaymentDate, lastPaymentAmount: c.lastPaymentAmount }
        : c)));
    } else {
      const { data: saved } = await customerApi.create({ ...data, ...(values.extra ? { extra: values.extra } : {}) });
      // At the top of the page shown, so it's seen at once; it takes its A to Z place on the next read.
      setCustomers((list) => [saved, ...list].slice(0, itemsPerPage));
      if (!searchTerm) setSummary((sum) => (sum ? { ...sum, customers: sum.customers + 1 } : sum));
      if (saved.city) setCities(null);
    }
    setShowAddModal(false);
  };

  const openPaymentModal = (customer: Customer) => {
    setSelectedCustomer(customer);
    setShowPaymentModal(true);
  };

  /** A payment recorded in Record Payment (RecordPaymentDialog): only this customer's row and the figures change. */
  const onPaymentRecorded = (payment: CustomerPayment) => {
    setShowPaymentModal(false);
    if (!selectedCustomer) return;
    // The answer has the customer's new total due: only their row changes (no reload of every
    // customer). Last Paid becomes this payment unless it's dated before the one shown.
    const due = payment.customerDue;
    const customerId = selectedCustomer.id;
    if (due == null) {
      reloadAll();
    } else {
      setCustomers((list) => list.map((c) => (c.id !== customerId ? c : {
        ...c,
        totalDue: due,
        ...(!c.lastPaymentDate || Date.parse(payment.paidAt) >= Date.parse(c.lastPaymentDate)
          ? { lastPaymentDate: payment.paidAt, lastPaymentAmount: payment.amount } : {}),
      })));
      // The figures move by the payment; whether the customer still owes anything, by their new due.
      const before = selectedCustomer.totalDue;
      setSummary((sum) => (sum ? {
        ...sum,
        totalDue: sum.totalDue - payment.amount,
        withDues: sum.withDues - (before > 0 && due <= 0 ? 1 : 0),
      } : sum));
    }
  };

  /** A due added in Add Due: the customer's due goes up by it (an advance they held pays it, the balance the same). */
  const onDueAdded = (amount: number) => {
    const customerId = addDueOf?.id;
    setAddDueOf(null);
    if (customerId == null) return;
    setCustomers((list) => list.map((c) => (c.id !== customerId ? c : { ...c, totalDue: c.totalDue + amount })));
    setSummaryVersion((v) => v + 1);
  };

  const openHistoryPanel = async (customer: Customer) => {
    historyFor.current = customer.id;
    setSelectedCustomer(customer);
    setShowHistoryPanel(true);
    setHistoryLoading(true);
    // Every month starts closed; the user opens the one they want.
    setExpandedMonths(new Set());
    const signal = nextHistoryRequest();
    try {
      const res = await customerApi.getPaymentHistory(customer.id, signal);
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

  // An opening due was edited or deleted in Bill History: the customer's total due (the open panel's
  // and their row), their payments (what each cleared), their Changes and the list are read again.
  const refreshAfterDueChange = async (customerId: number) => {
    setRecordVersion((v) => v + 1);
    try {
      const [customer, payments] = await Promise.all([
        customerApi.getById(customerId), customerApi.getPaymentHistory(customerId),
      ]);
      setSelectedCustomer((prev) => (prev?.id === customerId ? customer.data : prev));
      setBillHistoryOf((prev) => (prev?.id === customerId ? customer.data : prev));
      if (historyFor.current === customerId) setPaymentHistory(payments.data);
      // Only this customer's row changed: it's replaced with the one just read; the figures are read again.
      setCustomers((list) => list.map((c) => (c.id === customerId ? customer.data : c)));
      setSummaryVersion((v) => v + 1);
    } catch (err) {
      console.error('Failed to reload the customer:', err);
      reloadAll();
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

  const groupPaymentsByMonth = (payments: CustomerPayment[]) => {
    const groups: { key: string; label: string; total: number; payments: CustomerPayment[] }[] = [];
    const map = new Map<string, { label: string; total: number; payments: CustomerPayment[] }>();
    for (const p of payments) {
      const d = new Date(p.paidAt);
      const key = `${d.getFullYear()}-${d.getMonth()}`;
      const label = d.toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });
      if (!map.has(key)) {
        const group = { label, total: 0, payments: [] as CustomerPayment[] };
        map.set(key, group);
        groups.push({ key, ...group });
      }
      const g = map.get(key)!;
      g.total += p.amount;
      g.payments.push(p);
      const idx = groups.findIndex(gr => gr.key === key);
      groups[idx].total = g.total;
      groups[idx].payments = g.payments;
    }
    return groups.reverse();
  };

  /** Upload customers via the shared BulkImportExportCSV component: a PDF, a CSV, or a Tally or Busy export. */
  const handleCustomersImported = async (data: CustomerBulkImportResponse): Promise<string> => {
    const { imported, skipped, errors = [] } = data;
    reloadAll();
    return importToast(imported, 'customer', { notImported: skipped + errors.length });
  };

  if (loading) {
    return <CustomersPageSkeleton />;
  }

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="mb-6">
        <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Customer CRM</h1>
        <p className="text-sm text-outline mt-1">Manage your client relations and pending receivables.</p>
      </div>

      {/* Stats. On phones (under 640px) the cards are tighter and the figures smaller, so the
          receivables stay on one line ("Rs." is smaller still); larger screens are unchanged. */}
      <div className="grid grid-cols-2 sm:grid-cols-3 gap-3 sm:gap-4 mb-6">
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Customers</div>
          </div>
          {/* No figures (still coming, or they couldn't be read): a dash, never a made-up 0. */}
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{summary ? summary.customers : '—'}</div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">With Dues</div>
          </div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface">{summary ? activeCount : '—'}</div>
        </div>
        <div className="bg-white rounded-2xl p-4 sm:p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-center justify-between mb-2">
            <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Total Receivables</div>
          </div>
          <div className="text-lg sm:text-2xl font-extrabold text-on-surface whitespace-nowrap">
            {summary
              ? <><span className="text-xs sm:text-2xl">Rs. </span>{totalDues.toLocaleString('en-IN', { minimumFractionDigits: 2 })}</>
              : '—'}
          </div>
        </div>
      </div>

      {/* Search & Filter Bar.
          On phones only (under 640px), in a 24-column grid: the search box on its own row, then
          New Customer + All Cities + Columns (8 each; 12 + 12 without Columns), then Bulk Import,
          Import Dues and Export CSV (8 each). Without manage rights: search, then All Cities + Export CSV. */}
      <div className="mobile-toolbar grid grid-cols-24 gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-3 mb-4">
        <div className="relative max-sm:order-1 col-span-24 flex-1 sm:min-w-[200px]">
          <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
          <input
            type="text"
            placeholder={isPhone ? 'Search customer by name' : 'Search customers by name or phone...'}
            value={searchQuery}
            onChange={(e) => handleSearch(e.target.value)}
            className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
          />
        </div>
        <BulkImportExportCSV
          className={`contents ${canManage
            ? '[&>button]:col-span-8'
            : '[&>button]:col-span-12'} max-sm:[&>button]:order-4 sm:flex sm:flex-wrap sm:items-center sm:gap-3`}
          entityLabel="customers"
          importConfig={canManage ? {
            label: 'Bulk Import',
            title: 'Import customers from Tally (Master.xml), Busy (Excel or CSV), a PDF or a CSV',
            accept: IMPORT_FILES,
            kind: 'CUSTOMERS',
            onImported: handleCustomersImported,
          } : undefined}
          extraButton={canManage ? {
            label: 'Import Dues',
            title: 'Dues bill by bill from photos of your dues register or paper bills',
            icon: <Camera size={14} />,
            onClick: () => setShowDuesImport(true),
          } : undefined}
          exportConfig={{
            title: 'Export customers as CSV',
            fileName: 'customers',
            headers: ['name', 'phone', 'city', 'totalDue', 'lastPaymentAmount', 'lastPaymentDate', ...exportColumns(cols.own).headers],
            // Every customer the search and city find, read page by page only when Export is pressed.
            rows: async () =>
              (await fetchAllPages((page, size) => customerApi.list(page, size, { q: searchTerm, cities: cityFilter })))
                .map((c) => [
                  c.name,
                  c.phone ?? '',
                  c.city ?? '',
                  c.totalDue ?? 0,
                  c.lastPaymentAmount ?? '',
                  c.lastPaymentDate ?? '',
                  ...exportColumns(cols.own).cells(c.extra),
                ]),
          }}
        />
        <FilterButton
          allLabel="All Cities"
          picked={cityFilter}
          onOpen={openCityPicker}
          onClear={() => { setCityFilter([]); setCurrentPage(1); }}
          style={savePrintLook}
          className={`${firstRowSpan} max-sm:order-3`}
          title="Filter by city"
        />
        {canManage && (
          <button
            type="button"
            onClick={openAddModal}
            style={savePrintLook}
            className={`${firstRowSpan} max-sm:order-2`}
          >
            <Plus size={14} />
            New Customer
          </button>
        )}
        <ColumnsButton cols={cols} style={savePrintLook} className="col-span-8 max-sm:order-3" />
      </div>

      {/* Table — six columns, evenly distributed and center-aligned (Actions never narrower than
          its four icons). All sections white; hairline border separates header→body and body→footer.
          Horizontal scroll wrapper kicks in below ~760px so columns don't squish. */}
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
       <div className="overflow-x-auto">
        <div style={{ minWidth: tableMinWidth(760, 6, cols.visible.length + 1) }}>
        <div
          className="px-4 sm:px-6 py-4 bg-white border-b border-outline-variant/40"
          style={{ display: 'grid', gridTemplateColumns: tableColumns(cols.visible.length), gap: 16 }}
        >
          {cols.visible.map((c) => <ColumnHeading key={c.key} col={c} cols={cols} />)}
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center">Actions</span>
        </div>

        {listFailed ? (
          <LoadFailed text="Couldn't load the customers." onRetry={retryLoad} />
        ) : customers.length === 0 ? (
          <div className="px-6 py-12 text-center text-sm text-outline">No customers found</div>
        ) : (
          customers.map((c) => (
            <div
              key={c.id}
              className="items-center px-4 sm:px-6 py-4 bg-white"
              style={{ display: 'grid', gridTemplateColumns: tableColumns(cols.visible.length), gap: 16 }}
            >
              {cols.visible.map((col) => <ColumnCell key={col.key} col={col} row={c} extra={c.extra} />)}
              <div className="flex items-center justify-center gap-1">
                {canManage && (
                  <button
                    onClick={() => openPaymentModal(c)}
                    data-tooltip="Record Payment"
                    aria-label="Record Payment"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors"
                  >
                    <CreditCard size={15} />
                  </button>
                )}
                {canManage && (
                  <button
                    onClick={() => setAddDueOf(c)}
                    data-tooltip="Add Due"
                    aria-label="Add Due"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-primary hover:bg-primary-container/20 transition-colors"
                  >
                    <FilePlus size={15} />
                  </button>
                )}
                <button
                  onClick={() => openHistoryPanel(c)}
                  data-tooltip="Payment History"
                  aria-label="Payment History"
                  className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                >
                  <History size={15} />
                </button>
                {canSeeBills && (
                  <button
                    onClick={() => setBillHistoryOf(c)}
                    data-tooltip="Bill History"
                    aria-label="Bill History"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                  >
                    <Receipt size={15} />
                  </button>
                )}
                {canManage && (
                  <button
                    onClick={() => openEditModal(c)}
                    data-tooltip="Edit Customer"
                    aria-label="Edit Customer"
                    className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high transition-colors"
                  >
                    <Pencil size={15} />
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

      {/* Add/Edit Customer Modal (shared with Take Order) */}
      <CustomerFormModal
        open={showAddModal}
        title={selectedCustomer ? 'Edit Customer' : 'New Customer'}
        submitLabel={selectedCustomer ? 'Update' : 'Create'}
        initial={selectedCustomer ? { name: selectedCustomer.name, phone: selectedCustomer.phone ?? '', city: selectedCustomer.city ?? '', extra: selectedCustomer.extra ?? undefined } : undefined}
        ownColumns={cols.own}
        onSubmit={handleSaveCustomer}
        onClose={() => setShowAddModal(false)}
      />

      {/* Payment History Slide-over Panel */}
      {showHistoryPanel && (
        <SidePanel title="Payment History" onClose={() => setShowHistoryPanel(false)}>
          {/* Customer info + stats */}
          {selectedCustomer && (
            <CustomerCard customer={selectedCustomer}>
              <RecordWho who={record ?? null} className="-mt-1 mb-4" />
              {!historyLoading && (
                <PanelTotals>
                  <PanelTotal label="Payments">{paymentHistory.length}</PanelTotal>
                  <PanelTotal label="Total Paid">
                    Rs. {paymentHistory.reduce((s, p) => s + p.amount, 0).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                  </PanelTotal>
                  <TotalDue customer={selectedCustomer} />
                </PanelTotals>
              )}
            </CustomerCard>
          )}

          {/* Month-grouped payments */}
          <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
            {historyLoading ? (
              <MonthCardsSkeleton />
            ) : paymentHistory.length === 0 ? (
              <EmptyNote icon={<History size={28} />} text="No payments recorded yet" />
            ) : (
              groupPaymentsByMonth(paymentHistory).map((group) => (
                <MonthCard
                  key={group.key}
                  label={group.label}
                  count={`${group.payments.length} payment${group.payments.length > 1 ? 's' : ''}`}
                  total={group.total}
                  open={expandedMonths.has(group.key)}
                  onToggle={() => toggleMonth(group.key)}
                >
                  {group.payments.map((p) => (
                    <div key={p.id} className="px-5 py-3 border-t border-surface-container-low">
                      <div className="flex items-center justify-between">
                        <div>
                          <div className="text-sm font-extrabold text-on-surface">
                            Rs. {p.amount.toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                          </div>
                          <div className="text-xs text-on-surface-variant mt-0.5">
                            {new Date(p.paidAt).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })}
                            <span className="mx-1">·</span>
                            {p.receivedByName}
                          </div>
                          {p.notes && (
                            <div className="text-xs text-on-surface-variant mt-1 italic">"{p.notes}"</div>
                          )}
                          {/* What it paid: the bills and opening dues it cleared or part-paid. */}
                          {p.paidTo && p.paidTo.length > 0 && (
                            <div className="text-xs text-on-surface mt-1">{describePaidTo(p)}</div>
                          )}
                        </div>
                        <div className="flex flex-col items-end gap-1 shrink-0">
                          {/* How it was entered: lump sum (oldest first) or bill by bill. */}
                          <span className={`text-[10px] font-bold uppercase tracking-wide px-2 py-0.5 rounded-md ${
                            p.allocation === 'BILL_BY_BILL' ? 'bg-blue-50 text-blue-700' : 'bg-primary-container/30 text-primary'
                          }`}>
                            {p.allocation === 'BILL_BY_BILL' ? 'Bill by bill' : 'Lump sum'}
                          </span>
                          <span className={`text-[11px] font-semibold px-2.5 py-1 rounded-lg ${
                            p.paymentMode === 'CASH' ? 'bg-emerald-50 text-emerald-700' :
                            p.paymentMode === 'UPI' ? 'bg-purple-50 text-purple-700' :
                            'bg-blue-50 text-blue-700'
                          }`}>
                            {p.paymentMode === 'BANK_TRANSFER' ? 'Bank' : p.paymentMode}
                          </span>
                        </div>
                      </div>
                    </div>
                  ))}
                </MonthCard>
              ))
            )}
          </div>
        </SidePanel>
      )}

      {/* Bill History: the customer's bills by month, each opening its full bill. */}
      {billHistoryOf && (
        <CustomerBillHistory
          key={billHistoryOf.id}
          customer={billHistoryOf}
          onClose={() => setBillHistoryOf(null)}
          canCorrectDues={canCorrectDues}
          onDuesChanged={() => { void refreshAfterDueChange(billHistoryOf.id); }}
        />
      )}

      {/* City filter: several can be ticked (components/MultiFilter, as on Loading & Delivery). */}
      <MultiFilterModal
        open={showCityModal}
        title="City"
        allLabel="All Cities"
        options={cities?.term === searchTerm ? uniqueCities.map((c) => ({ value: c, label: c })) : null}
        selected={cityFilter.map((c) => ({ value: c, label: c }))}
        onApply={(picked) => { setShowCityModal(false); setCityFilter(picked.map((o) => o.value)); setCurrentPage(1); }}
        onClose={() => setShowCityModal(false)}
        emptyText="No cities on your customers yet"
      />

      {/* Record Payment: the same window a bill's row opens on the Bills page. */}
      {showPaymentModal && selectedCustomer && (
        <RecordPaymentDialog
          customer={selectedCustomer}
          onClose={() => setShowPaymentModal(false)}
          onRecorded={onPaymentRecorded}
        />
      )}

      {/* Add Due: one due from before Munim, typed in for this customer (saved as an opening due). */}
      {addDueOf && (
        <AddDueDialog
          customer={addDueOf}
          onClose={() => setAddDueOf(null)}
          onAdded={(due) => onDueAdded(due.amount)}
        />
      )}

      {/* Import Dues: dues bill by bill from photos of the paper dues register. */}
      {showDuesImport && (
        <ImportDuesDialog onClose={() => setShowDuesImport(false)} onSaved={reloadAll} />
      )}
    </div>
  );
}

/**
 * Skeleton for CustomersPage — mirrors its real structure: title + subtitle, three
 * stat cards in the same grid, the search/import/export row, then the
 * 6-column table card with its header and body rows at matching sizes.
 */
function CustomersPageSkeleton() {
  const gridStyle = {
    display: 'grid',
    gridTemplateColumns: 'repeat(6, minmax(0, 1fr))',
    gap: 16,
  } as const;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      {/* Title + subtitle */}
      <div className="mb-6">
        <div className="sk h-8 w-56" />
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
