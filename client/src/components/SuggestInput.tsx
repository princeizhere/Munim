import { useId, useMemo, useState } from 'react';
import { Plus } from 'lucide-react';

/**
 * A text box that lists the firm's names as you type (its companies, its categories) and takes
 * a new one as typed: "Add "Astral"" when no name matches. `onChange` follows every key; `onPick`
 * runs when a name is chosen, Enter is pressed or the box is left, for callers that apply the
 * value only then. Its list is a `listbox`, so Esc closes the list and not the dialog under it.
 */
export default function SuggestInput({ value, onChange, onPick, options, placeholder, ariaLabel, testId, className = '', floating = false, disabled = false }: {
  value: string;
  onChange: (value: string) => void;
  onPick?: (value: string) => void;
  options: string[];
  placeholder?: string;
  ariaLabel: string;
  testId?: string;
  className?: string;
  /** In a table that scrolls sideways: the list is placed over the page (fixed), so the table doesn't clip it. */
  floating?: boolean;
  disabled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  // Where a floating list goes: under the box, as it was when the list opened.
  const [at, setAt] = useState<{ top: number; left: number; width: number } | null>(null);
  const place = (el: HTMLInputElement) => {
    if (!floating) return;
    const r = el.getBoundingClientRect();
    setAt({ top: r.bottom + 4, left: r.left, width: Math.max(r.width, 180) });
  };
  const [active, setActive] = useState(0);
  const listId = useId();
  const typed = value.trim();
  const shown = useMemo(() => {
    const q = typed.toLowerCase();
    return options.filter((o) => o.toLowerCase().includes(q)).slice(0, 50);
  }, [options, typed]);
  const isNew = typed !== '' && !options.some((o) => o.toLowerCase() === typed.toLowerCase());
  // The choices in order: a new name first (as typed), then the firm's names that match.
  const choices = isNew ? [typed, ...shown] : shown;

  const pick = (v: string) => {
    onChange(v);
    onPick?.(v);
    setOpen(false);
  };

  return (
    <div className="relative min-w-0">
      <input
        type="text"
        value={value}
        onChange={(e) => { onChange(e.target.value); place(e.currentTarget); setOpen(true); setActive(0); }}
        onFocus={(e) => { place(e.currentTarget); setOpen(true); }}
        onBlur={() => { setOpen(false); onPick?.(value.trim()); }}
        onKeyDown={(e) => {
          if (e.key === 'ArrowDown') { e.preventDefault(); setOpen(true); setActive((i) => Math.min(i + 1, choices.length - 1)); }
          if (e.key === 'ArrowUp') { e.preventDefault(); setActive((i) => Math.max(i - 1, 0)); }
          if (e.key === 'Enter') {
            e.preventDefault();
            pick(open && choices[active] !== undefined ? choices[active] : typed);
          }
          if (e.key === 'Escape' && open) setOpen(false);
        }}
        placeholder={placeholder}
        disabled={disabled}
        maxLength={100}
        role="combobox"
        aria-expanded={open}
        aria-controls={listId}
        aria-autocomplete="list"
        aria-label={ariaLabel}
        data-testid={testId}
        className={`w-full ${className}`}
      />
      {open && choices.length > 0 && (
        <ul id={listId} role="listbox" aria-label={ariaLabel}
          style={floating && at ? { position: 'fixed', top: at.top, left: at.left, width: at.width, marginTop: 0 } : undefined}
          className="absolute z-20 left-0 right-0 mt-1 max-h-52 overflow-y-auto rounded-xl bg-white border border-outline-variant/40 shadow-[0_12px_32px_rgba(25,28,30,0.16)] py-1">
          {choices.map((c, i) => (
            <li key={`${i}-${c}`} role="option" aria-selected={i === active}
              // mousedown, not click: picked before the box's blur closes the list.
              onMouseDown={(e) => { e.preventDefault(); pick(c); }}
              onMouseEnter={() => setActive(i)}
              className={`px-3 py-2 text-sm cursor-pointer truncate ${i === active ? 'bg-primary/10 text-on-surface' : 'text-on-surface'}`}>
              {isNew && i === 0
                ? <span className="inline-flex items-center gap-1.5 text-primary font-semibold"><Plus size={13} />Add “{c}”</span>
                : c}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
