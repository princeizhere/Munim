import { useState } from 'react';
import { useAuth } from '../context/AuthContext';

/**
 * The firm a page belongs to, read once when the page mounts. Pages remount on
 * every firm switch, so this never changes under them, and a save that finishes
 * after a switch still clears its own firm's draft.
 */
export function usePageFirmId(): number | null {
  const { firm } = useAuth();
  const [id] = useState(() => firm?.id ?? null);
  return id;
}

/** The person signed in when the page mounted: its drafts are kept under their own key (lib/firmDrafts). */
export function usePageUserId(): number | null {
  const { user } = useAuth();
  const [id] = useState(() => user?.id ?? null);
  return id;
}
