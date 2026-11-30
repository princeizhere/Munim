import { useEffect, useMemo, useState } from 'react';
import { customerApi, type OpenDue } from '../services/customerApi';

/**
 * What customer `id` still owes on, bills and opening dues, in the order a lump sum clears them;
 * read each time it's asked for (pass null in between, e.g. while the payment dialog is closed).
 * Undefined while it loads; an empty list if it can't be read.
 */
export function useOpenDues(id: number | null): OpenDue[] | undefined {
  const opening = useMemo(() => ({ id }), [id]);
  const [loaded, setLoaded] = useState<{ opening: { id: number | null }; data: OpenDue[] } | null>(null);
  useEffect(() => {
    if (opening.id == null) return;
    let live = true;
    customerApi.getOpenDues(opening.id)
      .then((res) => { if (live) setLoaded({ opening, data: res.data }); })
      .catch(() => { if (live) setLoaded({ opening, data: [] }); });
    return () => { live = false; };
  }, [opening]);
  return loaded && loaded.opening === opening ? loaded.data : undefined;
}
