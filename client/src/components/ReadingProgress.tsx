import { useEffect, useState } from 'react';

/**
 * About how long the AI takes to read a picture, measured 3 Nov 2026 on a WhatsApp photo of a
 * 13-line Tally invoice (gpt-6.1-terra): ~4 s before the answer starts, then the answer's length.
 * A longer list or a scanned PDF of several pages (read side by side) takes a little longer.
 */
export const USUAL_READ_SECONDS = {
  /** Update Inventory / Add Bill photo (POST /bills/parse-image). */
  billPhoto: 10,
  /** Bulk Import of a bill photo or scanned PDF into purchase lines. */
  importBill: 11,
  /** Bulk Import of a price list, party list or stock list photo. */
  importList: 15,
} as const;

/** How long the full bar shows once the read is done, before the review replaces it. */
export const READ_DONE_PAUSE_MS = 350;

/** Waits READ_DONE_PAUSE_MS: the parent sets `done`, then awaits this before showing the review. */
// eslint-disable-next-line react-refresh/only-export-components -- a helper kept beside its component (a full reload on edit is fine)
export const readDonePause = () => new Promise<void>((resolve) => window.setTimeout(resolve, READ_DONE_PAUSE_MS));

/**
 * Per cent filled `seconds` into a read that usually takes `usual`: ~77% at the usual time, ~91%
 * at twice it, then still creeping towards 98% (never a hard stop) until the read is done.
 */
function percentAt(seconds: number, usual: number) {
  const x = seconds / Math.max(1, usual);
  return Math.min(98, 90 * (1 - Math.exp(-1.8 * x)) + 8 * (x / (x + 3)));
}

/**
 * The bar shown while a photo or scanned PDF is read: it fills on its own over about
 * `usualSeconds`, slowing near the end, and runs to 100% once the parent sets `done` (the parent
 * then waits readDonePause before showing the review). Counts from when it is shown; used in
 * UpdateInventoryFromBillModal's `parsing` block and BulkImportExportCSV's `step === 'reading'` block.
 */
export default function ReadingProgress({
  what = 'your bill',
  usualSeconds = USUAL_READ_SECONDS.billPhoto,
  done = false,
  testId = 'reading-progress',
}: {
  what?: string;
  usualSeconds?: number;
  done?: boolean;
  testId?: string;
}) {
  const [seconds, setSeconds] = useState(0);
  useEffect(() => {
    if (done) return;
    const started = Date.now() - seconds * 1000;
    const timer = window.setInterval(() => setSeconds((Date.now() - started) / 1000), 200);
    return () => window.clearInterval(timer);
    // Started once, and stopped when done; `seconds` only carries the count over.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [done]);

  const percent = done ? 100 : Math.round(percentAt(seconds, usualSeconds));
  return (
    <div className="w-full max-w-xs flex flex-col items-center gap-2" data-testid={testId}>
      <div
        className="w-full h-2.5 rounded-full bg-primary-container/60 overflow-hidden"
        role="progressbar"
        aria-label={`Reading ${what}`}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent}
        data-testid={`${testId}-bar`}
      >
        <div className="read-bar" style={{ width: `${percent}%` }} />
      </div>
      <div className="text-xs font-semibold text-outline tabular-nums" aria-hidden="true" data-testid={`${testId}-percent`}>
        {percent}%
      </div>
    </div>
  );
}
