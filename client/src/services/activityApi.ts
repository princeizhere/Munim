/** One field of a change: before and after. `from` is null for something new, `to` for something deleted. */
export interface ActivityChange {
  field: string;
  from: string | null;
  to: string | null;
}

/** One entry in the activity log: "Imran (Cashier) created a bill · B-2026-0012 · Ram Traders · Rs 5,000". */
export interface ActivityEntry {
  id: number;
  at: string;
  /** Null for someone who wasn't signed in (an online catalogue order). */
  userId: number | null;
  actorName: string | null;
  /** OWNER, MANAGER, CASHIER, …, ADMIN (the Munim team) or CUSTOMER (online catalogue). */
  actorRole: string | null;
  area: string | null;
  areaLabel: string | null;
  action: string;
  /** What they did, after their name: "created a bill". */
  label: string;
  entityType: string;
  entityId: number | null;
  summary: string | null;
  changes: ActivityChange[];
  /** A staff member's history only: the firm (several, for a step logged in each). */
  shopId?: number | null;
  shopName?: string | null;
}

/**
 * Who did what to one product, customer, supplier or staff member, shown on the record itself:
 * who added it, who changed it last, and every change, oldest first.
 */
export interface RecordHistory {
  /** Null when nobody is on record as adding it (added before the log began, or imported before 27 Oct 2026). */
  addedByName: string | null;
  addedAt: string | null;
  /** Where an imported record came from ("a Tally XML import"); null for one added by hand. */
  addedFrom: string | null;
  /** Null if never changed. */
  changedByName: string | null;
  changedAt: string | null;
  history: ActivityEntry[];
}
