import { ChevronLeft, ChevronRight } from 'lucide-react';
import SelectMenu from './SelectMenu';
import { savePrintLook } from './OrderShared';

/**
 * Table footer with "Items per page" and Previous / Next — the same markup the Bills,
 * Customers, Products, Inventory and Suppliers tables use, for tables that page with
 * `usePagination`. Sits inside the table card, under the rows.
 */
export default function TablePager({ page, totalPages, perPage, onPage, onPerPage }: {
  page: number;
  totalPages: number;
  perPage: number;
  onPage: (page: number) => void;
  onPerPage: (perPage: number) => void;
}) {
  return (
    <div className="table-pager px-4 sm:px-6 py-2 flex flex-wrap items-center justify-between gap-2 bg-white border-t border-outline-variant/40">
      <div className="flex items-center gap-2 text-sm text-outline">
        <span className="sm:hidden">Per page:</span><span className="max-sm:hidden">Items per page:</span>
        <SelectMenu
          value={String(perPage)}
          options={[
            { value: '10', label: '10' },
            { value: '15', label: '15' },
            { value: '20', label: '20' },
          ]}
          onChange={(v) => onPerPage(Number(v))}
          buttonClassName="px-2 py-1.5 bg-surface rounded-lg text-sm font-semibold text-on-surface outline-none cursor-pointer hover:bg-surface-container-high focus:ring-2 focus:ring-primary/20 transition-colors"
          ariaLabel="Items per page"
        />
      </div>
      <div className="flex items-center gap-2">
        <button
          type="button"
          onClick={() => onPage(Math.max(1, page - 1))}
          disabled={page === 1}
          style={{ ...savePrintLook, padding: '8px 14px' }}
          className="disabled:opacity-40 disabled:cursor-not-allowed"
        >
          <ChevronLeft size={14} />
          Previous
        </button>
        <button
          type="button"
          onClick={() => onPage(Math.min(totalPages, page + 1))}
          disabled={page >= totalPages}
          style={{ ...savePrintLook, padding: '8px 14px' }}
          className="disabled:opacity-40 disabled:cursor-not-allowed"
        >
          Next
          <ChevronRight size={14} />
        </button>
      </div>
    </div>
  );
}
