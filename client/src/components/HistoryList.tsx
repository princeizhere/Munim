import type { ActivityChange, ActivityEntry } from '../services/activityApi';

/**
 * Everything done to one record, oldest first, the way an order card says who took it: who did
 * each thing, their role, when, and what changed (before → after). Each record says it in its
 * own words: bills through BillHistory, products, customers, suppliers and staff through
 * RecordChanges.
 */

const ROLE: Record<string, string> = {
  OWNER: 'Owner',
  MANAGER: 'Manager',
  CASHIER: 'Cashier',
  INVENTORY_MANAGER: 'Inventory Manager',
  ACCOUNTANT: 'Accountant',
  ADMIN: 'Munim team',
};

const when = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });

/** With no role to lead the line (a catalogue customer, or none on record), the action starts it: "Made the bill". */
const capitalised = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

const everyChange = (e: ActivityEntry): ActivityChange[] => e.changes.filter((c) => c.from !== null || c.to !== null);

export interface HistoryWording {
  /** What they did, after their name, as read on this record ("made the bill"). Default: the log's words. */
  label?: (e: ActivityEntry) => string;
  /** A short note after it, or null. */
  detail?: (e: ActivityEntry) => string | null;
  /** The changes listed under it. Default: all of them. */
  changes?: (e: ActivityEntry) => ActivityChange[];
  /** The dot's colour class. Default: bg-primary. */
  tone?: (e: ActivityEntry) => string;
}

export default function HistoryList({ history, label, detail, changes = everyChange, tone }: { history: ActivityEntry[] } & HistoryWording) {
  if (history.length === 0) return null;
  return (
    <ol className="relative">
      {history.map((e, i) => {
        const role = e.actorRole ? ROLE[e.actorRole] : null;
        const action = label ? label(e) : e.label;
        const extra = detail ? detail(e) : null;
        const shown = changes(e);
        return (
          <li key={e.id} className="relative pl-6 pb-4 last:pb-0">
            {i < history.length - 1 && <span className="absolute left-[5px] top-3 bottom-0 w-px bg-outline-variant/60" aria-hidden />}
            <span
              className={`absolute left-0 top-1.5 w-[11px] h-[11px] rounded-full border-2 border-white ${tone ? tone(e) : 'bg-primary'}`}
              aria-hidden
            />
            {/* Name on its own line; role and what they did under it ("Owner made the bill"); then when. */}
            <div className="text-sm font-semibold text-on-surface break-words">{e.actorName ?? 'Someone'}</div>
            <div className="text-sm text-on-surface break-words">
              {role ? <><span className="text-outline">{role}</span> {action}</> : capitalised(action)}
              {extra && <span className="text-on-surface-variant"> · {extra}</span>}
            </div>
            <div className="mt-0.5 text-xs text-outline tabular-nums">{when(e.at)}</div>
            {shown.length > 0 && (
              <div className="mt-1 space-y-0.5">
                {shown.map((c) => (
                  <div key={c.field} className="text-xs text-on-surface-variant break-words">
                    <span className="text-outline">{c.field}:</span>{' '}
                    {c.from !== null && <span className="line-through decoration-red-300 text-red-600/80">{c.from}</span>}
                    {c.from !== null && c.to !== null && <span className="text-outline mx-1">→</span>}
                    {c.to !== null && <span className="text-emerald-700">{c.to}</span>}
                  </div>
                ))}
              </div>
            )}
          </li>
        );
      })}
    </ol>
  );
}
