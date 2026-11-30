import { useEffect, useState } from 'react';
import { fetchBillPdf, isWebKit, pdfKey } from '../lib/shareBill';
import type { Bill } from '../types';

/**
 * The bill's PDF, fetched as soon as the bill is shown in Apple's browser engine (an iPhone or iPad,
 * Safari on a Mac), so the WhatsApp button can hand it to the share sheet straight from the tap (it
 * refuses a share that waits on a download). Null until it's ready, and in every other browser: those
 * fetch it when WhatsApp is tapped, or share a link instead (lib/shareBill).
 */
export function usePrefetchedBillPdf(bill: Bill | null): File | null {
  const [pdf, setPdf] = useState<{ key: string; file: File } | null>(null);
  // A new key when the bill changes (edited, paid, cancelled), so the PDF is never stale.
  const key = bill ? pdfKey(bill) : '';

  useEffect(() => {
    if (!bill || !isWebKit()) return;
    let live = true;
    fetchBillPdf(bill)
      .then((file) => { if (live) setPdf({ key, file }); })
      .catch(() => { /* the button falls back to the link */ });
    return () => { live = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- refetch only when the bill's key changes
  }, [key]);

  return pdf && pdf.key === key ? pdf.file : null;
}
