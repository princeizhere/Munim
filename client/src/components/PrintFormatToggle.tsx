import { useState } from 'react';
import { PRINT_FORMATS, getPrintFormat, setPrintFormat, type PrintFormat } from '../lib/printBill';

/**
 * 80 mm / A4 paper-size switch shown next to Print buttons. The choice is
 * remembered on this device and reused by Billing's "Save & Print".
 */
// eslint-disable-next-line react-refresh/only-export-components -- a helper kept beside its component (a full reload on edit is fine)
export function usePrintFormat(): [PrintFormat, (f: PrintFormat) => void] {
  const [format, setFormat] = useState<PrintFormat>(getPrintFormat);
  const update = (f: PrintFormat) => {
    setFormat(f);
    setPrintFormat(f);
  };
  return [format, update];
}

export default function PrintFormatToggle({
  value,
  onChange,
}: {
  value: PrintFormat;
  onChange: (f: PrintFormat) => void;
}) {
  return (
    <div
      role="radiogroup"
      aria-label="Paper size"
      className="inline-flex shrink-0 items-center gap-0.5 p-0.5 rounded-lg bg-surface-container-high"
    >
      {PRINT_FORMATS.map((f) => (
        <button
          key={f.value}
          type="button"
          role="radio"
          aria-checked={value === f.value}
          onClick={() => onChange(f.value)}
          className={`px-2.5 py-1 rounded-md text-[11px] font-semibold transition-colors ${
            value === f.value
              ? 'bg-white text-on-surface shadow-[0_1px_3px_rgba(25,28,30,0.12)]'
              : 'text-on-surface-variant hover:text-on-surface'
          }`}
        >
          {f.label}
        </button>
      ))}
    </div>
  );
}
