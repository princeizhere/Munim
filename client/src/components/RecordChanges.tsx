import type { ActivityEntry, RecordHistory } from '../services/activityApi';
import HistoryList from './HistoryList';

/**
 * Who did what to a product, customer, supplier or staff member, shown on the record itself the
 * way a bill says Made by and Edited by: "Added by …" and "Last changed by …" (RecordWho), and
 * every change with what it changed (RecordChanges).
 */

export type RecordKind = 'product' | 'customer' | 'supplier' | 'staff';

const day = (iso: string) => new Date(iso).toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });

/** "added a product" → "added the product"; on a staff member, "changed a staff member's access" → "changed their access". */
function onThisRecord(kind: RecordKind, label: string): string {
  if (kind === 'staff') return label.replace("a staff member's", 'their').replace('a staff member', 'them');
  return label.replace(` a ${kind}`, ` the ${kind}`);
}

/**
 * "Added by Lakshya · 12 Oct 2026" (with "· from a Tally XML import" for an imported record),
 * "Last changed by Imran · 26 Oct 2026". Nothing while it loads.
 */
export function RecordWho({ who, className = '' }: { who: RecordHistory | null; className?: string }) {
  if (!who || (!who.addedAt && !who.changedAt)) return null;
  return (
    <div className={className}>
      {who.addedAt && (
        <div className="text-xs text-outline truncate">
          Added{who.addedByName && <> by <span className="text-on-surface-variant">{who.addedByName}</span></>} · {day(who.addedAt)}
          {who.addedFrom && <> · from {who.addedFrom}</>}
        </div>
      )}
      {who.changedAt && (
        <div className="mt-0.5 text-xs text-amber-700 truncate">
          Last changed{who.changedByName ? ` by ${who.changedByName}` : ''} · {day(who.changedAt)}
        </div>
      )}
    </div>
  );
}

/** On a customer, which opening due an add, edit or delete was about: "No. 112, 2 Sep 2026" (the summary before " · "). */
const openingDue = (e: ActivityEntry) =>
  e.action === 'OPENING_DUE_ADDED' || e.action === 'OPENING_DUE_EDITED' || e.action === 'OPENING_DUE_DELETED'
    ? e.summary?.split(' · ')[0] ?? null : null;

/** Every change to the record, oldest first. `showFirms` names the firm of each staff change (an owner of several). */
export default function RecordChanges({ kind, history, showFirms = false }: {
  kind: RecordKind;
  history: ActivityEntry[];
  showFirms?: boolean;
}) {
  return (
    <HistoryList
      history={history}
      label={(e) => onThisRecord(kind, e.label)}
      detail={(e) => (showFirms ? e.shopName ?? null : openingDue(e))}
      tone={(e) => (e.action === 'STAFF_DISABLED' || e.action === 'OPENING_DUE_DELETED' ? 'bg-red-500' : 'bg-primary')}
    />
  );
}

/** The latest change in one line, for a folded list: "Lakshya Bagani set their password · 4 Nov". */
export function RecordLastChange({ kind, history }: { kind: RecordKind; history: ActivityEntry[] }) {
  const last = history[history.length - 1];
  if (!last) return null;
  const date = new Date(last.at).toLocaleDateString('en-IN', { day: 'numeric', month: 'short' });
  return <>{last.actorName ? `${last.actorName} ` : ''}{onThisRecord(kind, last.label)} · {date}</>;
}
