import { billApi } from '../services/billApi';
import type { Bill } from '../types';

/**
 * Sharing a bill on WhatsApp (research: docs/research_notes/WhatsApp bill sharing).
 *
 * A WhatsApp link (wa.me) carries text only, so the bill reaches the customer one of two ways:
 * - **The PDF, through the share sheet:** phones, and since 1 Nov 2026 computers whose browser can
 *   share files (Chrome and Edge on Windows and Mac, Safari on a Mac; there the WhatsApp app is in
 *   the sheet when it's installed). The trader picks WhatsApp, then the customer's chat. Apple's
 *   browser engine (every iPhone and iPad browser, Safari on a Mac) refuses a share that waits on a
 *   download after the tap, so there the PDF is fetched before it (usePrefetchedBillPdf). Other
 *   browsers fetch it when WhatsApp is tapped (Android and Chrome let the share sheet open for a
 *   few seconds after the tap), so a bill that's only looked at downloads no PDF.
 * - **A link** (browsers that can't share files; on those computers too as "Send WhatsApp link",
 *   for WhatsApp Web, which isn't in the share sheet): the customer's WhatsApp chat opens with a
 *   short message and a link to the bill, where the customer sees it and downloads the PDF.
 */

/** A phone or tablet, where the share sheet lists WhatsApp. */
export function isPhone(): boolean {
  const ua = navigator.userAgent;
  const touchMac = /Macintosh/.test(ua) && navigator.maxTouchPoints > 1; // iPadOS reports a Mac
  return /Android|iPhone|iPad|iPod/i.test(ua) || touchMac;
}

/** An iPhone, iPad or Mac: WhatsApp there drops the PDF when a message is shared with it. */
export function isApple(): boolean {
  return /iPhone|iPad|iPod|Macintosh/.test(navigator.userAgent);
}

/** Apple's browser engine (every iPhone and iPad browser, Safari on a Mac): its share sheet opens only straight from the tap. */
export function isWebKit(): boolean {
  return isApple() && !/Chrome\/|Firefox\//.test(navigator.userAgent);
}

/** Whether this browser can hand the PDF to the share sheet. */
export function canSharePdf(file: File | null): file is File {
  if (!file || typeof navigator.canShare !== 'function') return false;
  try {
    return navigator.canShare({ files: [file] });
  } catch {
    return false;
  }
}

/** The same, asked before the PDF is fetched (with an empty one of the same kind). */
function canShareFiles(): boolean {
  return canSharePdf(new File([], 'Bill.pdf', { type: 'application/pdf' }));
}

/** A computer whose WhatsApp button shares the PDF: "Send WhatsApp link" is offered too, for WhatsApp Web. */
export function offersLinkToo(): boolean {
  return !isPhone() && canShareFiles();
}

/** The bill as it stands (edited, paid, cancelled, returned): its PDF changes with it. */
export const pdfKey = (bill: Bill) =>
  `${bill.id}:${bill.editedAt ?? ''}:${bill.paidAmount}:${bill.status}:${bill.returnedAmount ?? 0}`;

/** The PDF fetched at the last tap, kept a minute, so a second tap shares it at once. */
let tapped: { key: string; file: File; at: number } | null = null;

const rs = (n: number | null | undefined) =>
  `Rs. ${Number(n ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

/** The short message that goes with the bill (the same words the server uses). */
export function shareMessage(bill: Bill): string {
  const lines = [`*Bill ${bill.billNumber}*${bill.shopName ? ` from ${bill.shopName}` : ''}`, `Total: ${rs(bill.totalAmount)}`];
  if (bill.status === 'CANCELLED') lines.push('This bill is cancelled.');
  else if ((bill.dueAmount ?? 0) > 0) lines.push(`Due: ${rs(bill.dueAmount)}`);
  else lines.push('Paid in full. Thank you!');
  return lines.join('\n');
}

/** The bill as a File for the share sheet: an ASCII name with dashes, as Android requires. */
export async function fetchBillPdf(bill: Bill): Promise<File> {
  const res = await billApi.pdf(bill.id);
  const name = `Bill-${(bill.billNumber || String(bill.id)).replace(/[^A-Za-z0-9-]/g, '-')}.pdf`;
  return new File([res.data], name, { type: 'application/pdf' });
}

/** `tapAgain`: the PDF came too late for this tap's share sheet; it's kept, so the next tap shares it. */
export type ShareOutcome = 'shared' | 'opened' | 'cancelled' | 'tapAgain';

/**
 * Shares the bill. Call straight from the tap (no await before it). Where the browser can share
 * files, the PDF goes to the share sheet: `pdf` when it's ready (Apple's engine), else fetched now.
 * Otherwise the customer's WhatsApp chat opens with the message and a link to the bill.
 */
export async function shareBillOnWhatsApp(bill: Bill, pdf: File | null): Promise<ShareOutcome> {
  let file = pdf;
  let waited = false;
  if (!file && !isWebKit() && canShareFiles()) {
    const key = pdfKey(bill);
    if (tapped && tapped.key === key && Date.now() - tapped.at < 60_000) {
      file = tapped.file;
    } else {
      file = await fetchBillPdf(bill);
      waited = true;
      tapped = { key, file, at: Date.now() };
    }
  }
  if (canSharePdf(file)) {
    try {
      await navigator.share(isApple() ? { files: [file] } : { files: [file], text: shareMessage(bill) });
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') return 'cancelled';
      // A slow download outlasted the tap's permission to open the share sheet.
      if (waited && err instanceof DOMException && err.name === 'NotAllowedError') return 'tapAgain';
      throw err;
    }
    void billApi.share(bill.id, { link: false }).catch(() => { /* only the activity note is lost */ });
    return 'shared';
  }

  await sendBillLink(bill);
  return 'opened';
}

/**
 * Opens the customer's WhatsApp chat (the app, or WhatsApp Web) with the message and a link to the
 * bill. Call straight from the tap (no await before it).
 */
export async function sendBillLink(bill: Bill): Promise<void> {
  // Opened at once, inside the tap, so the browser doesn't block it; pointed at WhatsApp once
  // the link is ready.
  const win = window.open('', '_blank');
  try {
    const { data } = await billApi.share(bill.id);
    const text = data.token ? `${data.text}\nView or download: ${window.location.origin}/b/${data.token}` : data.text;
    const url = `https://wa.me/${data.phone ?? ''}?text=${encodeURIComponent(text)}`;
    if (win) win.location.href = url;
    else window.location.assign(url);
  } catch (err) {
    win?.close();
    throw err;
  }
}

/** Saves the bill's PDF to the device. */
export function downloadPdf(file: File) {
  const url = URL.createObjectURL(file);
  const a = document.createElement('a');
  a.href = url;
  a.download = file.name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
