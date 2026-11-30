import { createElement } from 'react';
import { flushSync } from 'react-dom';
import { createRoot } from 'react-dom/client';
import type { Bill } from '../types';
import BillReceipt from '../components/BillReceipt';
import { appToken } from './appVersion';
import { downloadPdf, fetchBillPdf, isApple, isPhone } from './shareBill';

/**
 * Printing a bill, from the print dialog (Billing's "Save & Print", a bill's panel). 80 mm, the
 * default since 1 Nov 2026, prints the counter receipt (BillReceipt) as a self-contained HTML
 * document (inline CSS, no app styles) from a hidden iframe, so it works without pop-ups and looks
 * the same from any page. A4 prints the bill's PDF from the server since 1 Nov 2026: the same file
 * the PDF button downloads, so a bill has one A4 look (no WhatsApp QR code on it: owner, 22 Nov 2026).
 */

export type PrintFormat = 'A4' | 'THERMAL_80';

export const PRINT_FORMATS: { value: PrintFormat; label: string }[] = [
  { value: 'THERMAL_80', label: '80 mm' },
  { value: 'A4', label: 'A4' },
];

const FORMAT_STORAGE_KEY = 'smartshop:print-format';

/** The paper size last used on this device (defaults to 80 mm). */
export function getPrintFormat(): PrintFormat {
  try {
    return localStorage.getItem(FORMAT_STORAGE_KEY) === 'A4' ? 'A4' : 'THERMAL_80';
  } catch {
    return 'THERMAL_80';
  }
}

export function setPrintFormat(format: PrintFormat) {
  try {
    localStorage.setItem(FORMAT_STORAGE_KEY, format);
  } catch { /* storage unavailable — default next time */ }
}

const esc = (v: unknown) =>
  String(v ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');

/**
 * The 80 mm receipt: BillReceipt, drawn once off-screen and printed as its HTML. The page
 * has no margin, so the browser prints no date, address or page number of its own; the receipt is
 * 80 mm wide with its own padding, leaving the 72 mm a roll printer prints on.
 */
function buildThermal(bill: Bill) {
  const host = document.createElement('div');
  const root = createRoot(host);
  flushSync(() => root.render(createElement(BillReceipt, { bill })));
  const receipt = host.innerHTML;
  root.unmount();
  return `
  <style>
    @page { size: 80mm auto; margin: 0; }
    html, body { margin: 0; background: #fff; }
    .rcpt-paper { width: 80mm; margin: 0 auto; }
  </style>
  ${receipt}`;
}

/**
 * Print a bill in the given paper format (defaults to the last one used). Call straight from the
 * tap (no await before it). Done once the print is on its way: A4 waits for the bill's PDF, and
 * fails when it can't be fetched.
 */
export async function printBill(bill: Bill, format: PrintFormat = getPrintFormat()): Promise<void> {
  if (format === 'A4') return printPdf(bill);
  const html = `<!doctype html><html><head><meta charset="utf-8"><title>${esc(bill.billNumber)}</title></head><body>${buildThermal(bill)}</body></html>`;

  const iframe = document.createElement('iframe');
  iframe.setAttribute('aria-hidden', 'true');
  iframe.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;border:0;visibility:hidden;';
  document.body.appendChild(iframe);

  const doc = iframe.contentDocument;
  const win = iframe.contentWindow;
  if (!doc || !win) {
    iframe.remove();
    return;
  }
  doc.open();
  doc.write(html);
  doc.close();

  let removed = false;
  const cleanup = () => {
    if (removed) return;
    removed = true;
    iframe.remove();
  };
  win.addEventListener('afterprint', () => setTimeout(cleanup, 100));
  // Wait for the shop logo (if any) to load — up to 3 s — so it isn't printed blank.
  const pending = Array.from(doc.images).filter((img) => !img.complete);
  const imagesReady = Promise.race([
    Promise.all(pending.map((img) => new Promise((r) => { img.onload = img.onerror = r; }))),
    new Promise((r) => setTimeout(r, 3000)),
  ]);
  // Give the iframe a tick to lay out before opening the print dialog.
  imagesReady.then(() => setTimeout(() => {
    // One page as long as the receipt. Chrome reads "80mm auto" as no size at all and would use the
    // printer's own paper (A4 when saving a PDF), cutting a long receipt into pages.
    const page = doc.createElement('style');
    page.textContent = `@page { size: 80mm ${Math.ceil((doc.documentElement.scrollHeight * 25.4) / 96) + 1}mm; margin: 0; }`;
    doc.body.appendChild(page);
    win.focus();
    win.print();
    // Fallback for browsers that never fire afterprint.
    setTimeout(cleanup, 60_000);
  }, 150));
}

/**
 * How this browser prints a PDF: from a hidden frame (Chrome and Edge on a computer, which show PDFs
 * in the page), in a new tab to print from the browser's own viewer (Safari, Firefox, iPhones and
 * iPads, where a frame prints blank or not at all; also Munim's Android app, whose shim.js takes the
 * PDF pointed at from window.open('') to Android's print dialog), or saved, to print from the phone's
 * PDF app (Android's browsers, which show no PDFs; also a computer's browser set to download them).
 */
function pdfPrintWay(): 'frame' | 'tab' | 'save' {
  if (appToken()?.platform === 'ANDROID') return 'tab';
  if (isPhone()) return isApple() ? 'tab' : 'save';
  if (navigator.pdfViewerEnabled === false) return 'save';
  return /Chrome\//.test(navigator.userAgent) ? 'frame' : 'tab';
}

/** The last A4 print's frame and its PDF: kept until the next one, as Chrome prints from it while its dialog is open. */
let lastFrame: { iframe: HTMLIFrameElement; url: string } | null = null;

/** A4: the bill's PDF, as the PDF button downloads it, printed the way this browser can (pdfPrintWay). */
async function printPdf(bill: Bill) {
  const way = pdfPrintWay();
  // Opened at once, inside the tap, so the browser doesn't block it; pointed at the PDF once it's here.
  const tab = way === 'tab' ? window.open('', '_blank') : null;
  let file: File;
  try {
    file = await fetchBillPdf(bill);
  } catch (err) {
    tab?.close();
    throw err;
  }
  // Also when the browser blocked the tab.
  if (way === 'save' || (way === 'tab' && !tab)) {
    downloadPdf(file);
    return;
  }
  const url = URL.createObjectURL(file);
  if (tab) {
    tab.location.href = url;
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
    return;
  }
  if (lastFrame) {
    lastFrame.iframe.remove();
    URL.revokeObjectURL(lastFrame.url);
  }
  const iframe = document.createElement('iframe');
  iframe.setAttribute('aria-hidden', 'true');
  // Hidden, but not with display: none, where Chrome wouldn't load the PDF.
  iframe.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;border:0;visibility:hidden;';
  // Give the PDF viewer a tick to draw the bill before opening the print dialog.
  iframe.onload = () => setTimeout(() => {
    iframe.contentWindow?.focus();
    iframe.contentWindow?.print();
  }, 150);
  iframe.src = url;
  document.body.appendChild(iframe);
  lastFrame = { iframe, url };
}
