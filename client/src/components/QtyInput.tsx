import { useState, type InputHTMLAttributes } from 'react';
import { cleanQtyInput, parseQty, qtyText } from '../lib/quantity';

type Props = Omit<InputHTMLAttributes<HTMLInputElement>, 'value' | 'onChange' | 'type'> & {
  value: number;
  /** The typed quantity; 0 while the box is empty or holds no amount yet ("", ".", "0."). */
  onChange: (n: number) => void;
  /** Show 0 as an empty box (its placeholder shows instead). */
  blankZero?: boolean;
};

/**
 * A quantity box that takes decimals (2.5 kg): digits and one point, up to 3 places.
 * While typing, the box keeps what was typed when it means the value ("2." for 2) or no
 * amount yet (""); a change from outside (a +/− button, voice) shows the new value.
 */
export default function QtyInput({ value, onChange, onBlur, blankZero = false, ...rest }: Props) {
  const [text, setText] = useState<string | null>(null);
  const [seen, setSeen] = useState(value);
  if (value !== seen) {
    setSeen(value);
    if (text !== null && (parseQty(text) ?? 0) !== value) setText(null);
  }
  const typed = text === null ? null : parseQty(text);
  const shown = text !== null && (typed === value || typed === null || typed <= 0)
    ? text
    : blankZero && value === 0 ? '' : qtyText(value);
  return (
    <input
      type="text"
      inputMode="decimal"
      autoComplete="off"
      {...rest}
      value={shown}
      onChange={(e) => {
        const t = cleanQtyInput(e.target.value);
        setText(t);
        onChange(parseQty(t) ?? 0);
      }}
      onBlur={(e) => {
        setText(null);
        onBlur?.(e);
      }}
    />
  );
}
