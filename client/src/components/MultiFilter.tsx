import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { Check, Search, SlidersHorizontal, X } from 'lucide-react';
import { useLatestRequest } from '../hooks/useLatestRequest';

/**
 * A list's filter where several can be ticked (owner, 19 Nov 2026; docs/prototypes/multi-select-filters.html,
 * deleted once built): Category, Company, City, Customer, Godown, Status, Type, Staff, Vehicle. Nothing
 * ticked shows everything. The page's other filters still apply with it. Date ranges, tabs and sorts stay
 * one choice and don't use this.
 */
export interface FilterOption {
  /** What the list is filtered by: an id or a name, as text. */
  value: string;
  label: string;
  /** A second line (a customer's city). */
  sub?: string;
}

/** The filter's button: "All Companies", one name, or the first name and "+2"; its × clears the filter. */
export function FilterButton({ allLabel, picked, onOpen, onClear, style, className = '', title, testId }: {
  allLabel: string;
  /** The ticked choices' labels, in the order ticked. */
  picked: string[];
  onOpen: () => void;
  onClear: () => void;
  style?: CSSProperties;
  className?: string;
  title?: string;
  testId?: string;
}) {
  const on = picked.length > 0;
  return (
    <button
      type="button"
      onClick={onOpen}
      title={on ? picked.join(', ') : title}
      data-testid={testId}
      // The whole border, never borderColor alone: going back to `style` (a `border` shorthand), React
      // would clear borderColor and leave the border in the text's colour, a dark line.
      style={on ? { ...style, border: '1.5px solid #d97757', backgroundColor: '#fff7f3', color: '#29261b' } : style}
      className={`${className} min-w-0`}
    >
      <SlidersHorizontal size={14} className="shrink-0" />
      <span className="truncate max-w-[170px]">{on ? picked[0] : allLabel}</span>
      {picked.length > 1 && (
        <span className="shrink-0 rounded-full bg-primary text-white text-[11px] font-bold leading-none px-1.5 py-[3px]">
          +{picked.length - 1}
        </span>
      )}
      {on && (
        <span
          role="button"
          tabIndex={0}
          aria-label={`Clear: ${allLabel}`}
          onClick={(e) => { e.stopPropagation(); onClear(); }}
          onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); e.stopPropagation(); onClear(); } }}
          className="shrink-0 -mr-1 grid place-items-center w-[18px] h-[18px] rounded-md text-outline hover:bg-surface-container-high hover:text-on-surface"
        >
          <X size={12} strokeWidth={2.6} />
        </span>
      )}
    </button>
  );
}

/** A long list gets a search box; a short one (statuses, godowns) doesn't. */
const SEARCH_FROM = 9;

/**
 * The filter's window: tick any number, see them as chips, then Apply. Closing (×, Esc, outside) keeps the
 * filter as it was. `options` is the whole list, searched here; `search` asks the server instead (a firm's
 * customers can be thousands), with what's typed ('' for the first list).
 */
export function MultiFilterModal({ open, title, allLabel, options, search, selected, onApply, onClose, searchPlaceholder, emptyText }: {
  open: boolean;
  /** "Company": shown under "Filter by". */
  title: string;
  allLabel: string;
  /** The choices; null while they're read. */
  options?: FilterOption[] | null;
  search?: (text: string, signal: AbortSignal) => Promise<FilterOption[]>;
  /** What the list is filtered by now. */
  selected: FilterOption[];
  onApply: (picked: FilterOption[]) => void;
  onClose: () => void;
  searchPlaceholder?: string;
  /** Shown when there's nothing to pick from at all. */
  emptyText?: string;
}) {
  const [draft, setDraft] = useState<FilterOption[]>(selected);
  const [query, setQuery] = useState('');
  const [found, setFound] = useState<{ text: string; rows: FilterOption[] } | null>(null);
  const [failed, setFailed] = useState(false);
  const nextRead = useLatestRequest();
  const inputRef = useRef<HTMLInputElement>(null);
  const text = query.trim();

  // A fresh copy of the filter each time it opens. Done while rendering (as in Layout).
  const [shownOpen, setShownOpen] = useState(open);
  if (shownOpen !== open) {
    setShownOpen(open);
    if (open) {
      setDraft(selected);
      setQuery('');
      setFound(null);
      setFailed(false);
    }
  }

  // The server's choices for what's typed, once typing pauses (at once for the first list).
  useEffect(() => {
    if (!open || !search) return;
    const signal = nextRead();
    const timer = setTimeout(() => {
      search(text, signal).then(
        (rows) => { if (!signal.aborted) { setFound({ text, rows }); setFailed(false); } },
        () => { if (!signal.aborted) setFailed(true); },
      );
    }, text ? 300 : 0);
    return () => clearTimeout(timer);
  }, [open, search, text, nextRead]);

  useEffect(() => {
    if (!open) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => {
      document.body.style.overflow = prev;
      window.removeEventListener('keydown', onKey);
    };
  }, [open, onClose]);

  const searchable = !!search || (options?.length ?? 0) >= SEARCH_FROM;
  useEffect(() => {
    if (open && searchable) inputRef.current?.focus();
  }, [open, searchable]);

  const rows = useMemo(() => {
    if (search) return found?.rows ?? null;
    if (!options) return null;
    const q = text.toLowerCase();
    return q ? options.filter((o) => o.label.toLowerCase().includes(q) || (o.sub ?? '').toLowerCase().includes(q)) : options;
  }, [search, found, options, text]);

  if (!open) return null;

  const ticked = new Set(draft.map((o) => o.value));
  const toggle = (o: FilterOption) =>
    setDraft((d) => (d.some((x) => x.value === o.value) ? d.filter((x) => x.value !== o.value) : [...d, o]));
  const waiting = rows === null || (!!search && found?.text !== text && !failed);

  return (
    <div className="fixed inset-0 z-[60] bg-black/40 backdrop-blur-sm flex items-center justify-center p-4" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div role="dialog" aria-modal="true" aria-label={`Filter by ${title}`} data-testid="multi-filter"
        className="bg-white w-full max-w-[420px] max-h-[calc(100dvh-2rem)] rounded-[22px] shadow-2xl flex flex-col overflow-hidden">
        <div className="px-5 pt-5 pb-3 flex items-start justify-between gap-3">
          <div className="min-w-0">
            <div className="text-[11px] font-bold uppercase tracking-[0.08em] text-outline">Filter by</div>
            <h3 className="text-[19px] font-extrabold text-on-surface mt-0.5">{title}</h3>
          </div>
          <button type="button" onClick={onClose} aria-label="Close"
            className="w-9 h-9 grid place-items-center rounded-xl text-outline hover:bg-surface-container-low hover:text-on-surface">
            <X size={18} />
          </button>
        </div>

        {searchable && (
          <label className="mx-5 mb-2.5 flex items-center gap-2 h-[42px] px-3 rounded-xl bg-surface-container-low border-[1.5px] border-transparent focus-within:border-primary focus-within:bg-white">
            <Search size={16} className="text-outline shrink-0" />
            <input ref={inputRef} value={query} onChange={(e) => setQuery(e.target.value)} autoComplete="off"
              placeholder={searchPlaceholder ?? `Search ${title.toLowerCase()}…`}
              className="flex-1 min-w-0 bg-transparent outline-none text-sm text-on-surface placeholder:text-outline" />
          </label>
        )}

        <div className="mx-5 mb-2 flex flex-wrap items-center gap-1.5 min-h-[30px]">
          {draft.length === 0 ? (
            <span className="text-[12.5px] text-outline">Nothing ticked: {allLabel.toLowerCase()} are shown.</span>
          ) : draft.map((o) => (
            <button key={o.value} type="button" onClick={() => toggle(o)} title={`Remove ${o.label}`}
              className="inline-flex items-center gap-1 h-7 pl-2.5 pr-1.5 rounded-full bg-primary-container text-[#b4552f] text-[12.5px] font-semibold max-w-full">
              <span className="truncate">{o.label}</span>
              <X size={12} strokeWidth={2.6} className="shrink-0" />
            </button>
          ))}
        </div>

        {/* At most 256px (about six rows, as the old filter windows): a long list scrolls inside, so every
            filter's window is the same size (owner, 19 Nov 2026). */}
        <div className="flex-1 min-h-[120px] max-h-64 overflow-y-auto border-t border-outline-variant/40 px-3 py-1">
          {!text && (
            <OptionRow label={allLabel} on={draft.length === 0} round onClick={() => setDraft([])} divider />
          )}
          {waiting && !rows?.length ? (
            <div className="py-7 text-center text-sm text-outline">{failed ? "Couldn't load the list. Try again." : 'Loading…'}</div>
          ) : rows && rows.length === 0 ? (
            <div className="py-7 text-center text-sm text-outline">
              {text ? `Nothing matches "${text}".` : (emptyText ?? 'Nothing to pick yet.')}
            </div>
          ) : rows?.map((o) => (
            <OptionRow key={o.value} label={o.label} sub={o.sub} on={ticked.has(o.value)} onClick={() => toggle(o)} />
          ))}
        </div>

        <div className="px-5 pt-3.5 pb-4 border-t border-outline-variant/40 flex items-center justify-between gap-3">
          <button type="button" onClick={() => setDraft([])} disabled={draft.length === 0}
            className="text-sm font-semibold text-on-surface-variant px-1 py-2 disabled:opacity-35 disabled:cursor-default">
            Clear
          </button>
          <button type="button" onClick={() => onApply(draft)} data-testid="multi-filter-apply"
            className="h-11 px-5 rounded-xl bg-primary hover:bg-[#c4643f] text-white text-sm font-bold shadow-[0_6px_14px_rgba(217,119,87,0.3)]">
            {draft.length === 0 ? 'Show all' : `Apply (${draft.length})`}
          </button>
        </div>
      </div>
    </div>
  );
}

function OptionRow({ label, sub, on, onClick, round = false, divider = false }: {
  label: string; sub?: string; on: boolean; onClick: () => void; round?: boolean; divider?: boolean;
}) {
  return (
    <button type="button" onClick={onClick} aria-pressed={on}
      className={`w-full flex items-center gap-3 px-2.5 py-2.5 rounded-xl text-left text-sm hover:bg-surface-container-low ${
        on ? 'text-on-surface font-semibold' : 'text-on-surface-variant'} ${divider ? 'border-b border-outline-variant/40 rounded-b-none mb-1' : ''}`}>
      <span className={`w-5 h-5 shrink-0 grid place-items-center border-[1.75px] transition-colors ${round ? 'rounded-full' : 'rounded-md'} ${
        on ? 'bg-primary border-primary' : 'bg-white border-outline-variant'}`}>
        {on && <Check size={12} strokeWidth={3.4} className="text-white" />}
      </span>
      <span className="flex-1 min-w-0">
        <span className="block truncate">{label}</span>
        {sub && <span className="block truncate text-[12px] font-normal text-outline">{sub}</span>}
      </span>
    </button>
  );
}
