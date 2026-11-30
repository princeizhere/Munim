import { useEffect, useMemo, useState } from 'react';
import type { AxiosResponse } from 'axios';
import type { RecordHistory } from '../services/activityApi';

/**
 * Who did what to the record `id` (who added it, who changed it last, every change), read each
 * time it's opened, so it's never left from an earlier opening. Undefined while it loads (or
 * nothing is open); null if it can't be read (the record still shows, without it). A new
 * `version` reads it again while it's open (after a change made there), showing the last one meanwhile.
 */
export function useRecordHistory(
  id: number | null,
  read: (id: number) => Promise<AxiosResponse<RecordHistory>>,
  version = 0,
): RecordHistory | null | undefined {
  const opening = useMemo(() => ({ id }), [id]);
  const [loaded, setLoaded] = useState<{ opening: { id: number | null }; data: RecordHistory | null } | null>(null);
  useEffect(() => {
    if (opening.id == null) return;
    let live = true;
    read(opening.id)
      .then((res) => { if (live) setLoaded({ opening, data: res.data }); })
      .catch(() => { if (live) setLoaded({ opening, data: null }); });
    return () => { live = false; };
  }, [opening, read, version]);
  return loaded && loaded.opening === opening ? loaded.data : undefined;
}
