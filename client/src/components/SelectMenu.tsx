import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { ChevronDown, Check, Plus } from 'lucide-react';

export interface SelectOption {
  value: string;
  label: string;
  /** A muted line under the label (what a role allows). */
  description?: string;
  /** A small heading shown above the first option of a new section ("Your roles"). */
  section?: string;
  /** An action at the end of the list ("New role…"): a plus instead of the check, in the accent colour. */
  action?: boolean;
}

interface SelectMenuProps {
  value: string;
  options: SelectOption[];
  onChange: (value: string) => void;
  disabled?: boolean;
  /** Classes applied to the trigger button (mimics the old <select> styling). */
  buttonClassName?: string;
  /** Inline styles applied to the trigger button (for selects that used inline styles). */
  buttonStyle?: CSSProperties;
  placeholder?: string;
  ariaLabel?: string;
  /** Smaller option rows (12px text) for dense tables. */
  compact?: boolean;
  /** Icon shown before the label, e.g. the filter icon used by toolbar filters. */
  icon?: ReactNode;
}

interface MenuCoords {
  rectTop: number;
  rectBottom: number;
  left: number;
  width: number;
  maxHeight: number;
  placement: 'down' | 'up';
}

/**
 * A lightweight custom dropdown that replaces the native <select> so the menu
 * matches the app theme. The list is rendered through a portal with fixed
 * positioning, so it is never clipped by `overflow` on a modal or table.
 */
export default function SelectMenu({
  value,
  options,
  onChange,
  disabled = false,
  buttonClassName = '',
  buttonStyle,
  placeholder = 'Select…',
  ariaLabel,
  compact = false,
  icon,
}: SelectMenuProps) {
  const [open, setOpen] = useState(false);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const [coords, setCoords] = useState<MenuCoords>({
    rectTop: 0,
    rectBottom: 0,
    left: 0,
    width: 0,
    maxHeight: 280,
    placement: 'down',
  });

  const selected = options.find((o) => o.value === value);

  const recompute = () => {
    const el = triggerRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const spaceBelow = window.innerHeight - rect.bottom;
    const spaceAbove = rect.top;
    const placement: 'down' | 'up' = spaceBelow < 220 && spaceAbove > spaceBelow ? 'up' : 'down';
    const maxHeight = Math.max(140, Math.min(280, (placement === 'down' ? spaceBelow : spaceAbove) - 12));
    setCoords({ rectTop: rect.top, rectBottom: rect.bottom, left: rect.left, width: rect.width, maxHeight, placement });
  };

  useLayoutEffect(() => {
    if (open) recompute();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const onDocMouseDown = (e: MouseEvent) => {
      const t = e.target as Node;
      if (triggerRef.current?.contains(t) || menuRef.current?.contains(t)) return;
      setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false);
    };
    const close = () => setOpen(false);
    // Scrolling the list itself (a long one, like the staff roles) keeps it open.
    const onScroll = (e: Event) => {
      if (menuRef.current?.contains(e.target as Node)) return;
      setOpen(false);
    };
    // Capture phase: a modal that stops mousedown from leaving its panel (the product forms do,
    // so a press inside doesn't count as one on the backdrop) would otherwise keep the menu open.
    document.addEventListener('mousedown', onDocMouseDown, true);
    document.addEventListener('keydown', onKey);
    window.addEventListener('resize', close);
    // capture-phase scroll so scrolling any ancestor closes the menu
    window.addEventListener('scroll', onScroll, true);
    return () => {
      document.removeEventListener('mousedown', onDocMouseDown, true);
      document.removeEventListener('keydown', onKey);
      window.removeEventListener('resize', close);
      window.removeEventListener('scroll', onScroll, true);
    };
  }, [open]);

  const menuStyle: CSSProperties = {
    position: 'fixed',
    left: coords.left,
    // Menus grow to fit their longest option (bold + check icon) instead of truncating it,
    // but never narrower than the trigger or past the viewport edge. (A small trigger like
    // the tables' "Items per page" one left no room for the options' text.)
    width: 'max-content',
    minWidth: coords.width,
    maxWidth: Math.max(coords.width, window.innerWidth - coords.left - 8),
    maxHeight: coords.maxHeight,
    zIndex: 60,
    ...(coords.placement === 'down'
      ? { top: coords.rectBottom + 4 }
      : { bottom: window.innerHeight - coords.rectTop + 4 }),
  };

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        disabled={disabled}
        aria-label={ariaLabel}
        aria-haspopup="listbox"
        aria-expanded={open}
        onClick={() => !disabled && setOpen((o) => !o)}
        className={`flex items-center justify-between gap-2 text-left ${buttonClassName}`}
        style={buttonStyle}
      >
        {icon ? (
          <span className="flex items-center gap-2 min-w-0">
            {icon}
            <span className={`truncate ${selected ? '' : 'text-outline'}`}>{selected?.label ?? placeholder}</span>
          </span>
        ) : (
          <span className={`truncate ${selected ? '' : 'text-outline'}`}>{selected?.label ?? placeholder}</span>
        )}
        <ChevronDown
          size={14}
          className={`shrink-0 text-outline transition-transform duration-150 ${open ? 'rotate-180' : ''}`}
        />
      </button>

      {open &&
        createPortal(
          <div
            ref={menuRef}
            role="listbox"
            style={menuStyle}
            className="overflow-y-auto overscroll-contain rounded-xl bg-white border border-outline-variant/40 shadow-[0_12px_32px_rgba(25,28,30,0.16)] animate-[slideIn_0.12s_ease-out]"
          >
            {options.map((opt, i) => {
              const isSel = !opt.action && opt.value === value;
              const heading = opt.section && opt.section !== options[i - 1]?.section ? opt.section : null;
              const divider = i > 0 && (heading || (opt.action && !options[i - 1]?.action));
              return (
                <div key={opt.value}>
                  {divider && <div className="mx-3 my-1 border-t border-outline-variant/40" />}
                  {heading && (
                    <div className="px-3 pt-1.5 pb-0.5 text-[10px] font-semibold text-outline uppercase tracking-[0.06em]">{heading}</div>
                  )}
                  <button
                    type="button"
                    role="option"
                    aria-selected={isSel}
                    onClick={() => {
                      onChange(opt.value);
                      setOpen(false);
                    }}
                    className={`w-full flex gap-2 px-3 text-left transition-colors ${opt.description ? 'items-start' : 'items-center'} ${compact ? 'py-2 text-xs' : 'py-2.5 text-sm'} ${
                      opt.action
                        ? 'text-primary font-semibold hover:bg-primary-container/30'
                        : isSel
                          ? 'bg-primary-container/40 text-primary font-semibold'
                          : 'text-on-surface hover:bg-surface-container-low'
                    }`}
                  >
                    <span className={`w-4 shrink-0 flex items-center justify-center ${opt.description ? 'mt-0.5' : ''}`}>
                      {opt.action ? <Plus size={14} /> : isSel && <Check size={14} />}
                    </span>
                    <span className="min-w-0">
                      <span className="block truncate">{opt.label}</span>
                      {opt.description && (
                        <span className={`block text-[11px] font-normal leading-snug max-w-[240px] whitespace-normal ${isSel ? 'text-primary/70' : 'text-outline'}`}>
                          {opt.description}
                        </span>
                      )}
                    </span>
                  </button>
                </div>
              );
            })}
          </div>,
          document.body
        )}
    </>
  );
}
