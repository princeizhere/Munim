/** Build and download a CSV file (Excel-friendly: UTF-8 with BOM, quoted cells). */
type Cell = string | number | null | undefined;

/**
 * One CSV cell, safe to open in a spreadsheet: quoted when it holds a separator, quote or
 * line break, and text starting with = + - @ (or a tab or CR) gets a leading ' so Excel and
 * Sheets show it as text instead of running it as a formula (a customer's name can come from
 * the public catalogue). Numbers, and number-like text such as "-250.00" or "+9198…", stay as
 * they are.
 */
export const csvCell = (v: Cell): string => {
  if (v == null) return '';
  if (typeof v === 'number') return String(v);
  let s = String(v);
  if (/^[=+\-@\t\r]/.test(s) && !/^[+-]?\d+(\.\d+)?$/.test(s)) s = `'${s}`;
  return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
};

export function downloadCsv(fileName: string, headers: string[], rows: Cell[][]) {
  const csv = [headers, ...rows].map((r) => r.map(csvCell).join(',')).join('\r\n');
  const blob = new Blob(['﻿' + csv], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName.endsWith('.csv') ? fileName : `${fileName}.csv`;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
