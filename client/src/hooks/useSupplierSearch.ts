import { useEffect, useState } from 'react';
import type { Supplier } from '../types';
import { supplierApi } from '../services/supplierApi';
import { useLatestRequest } from './useLatestRequest';

/** The most suppliers a search shows; typing more narrows it. */
export const SUPPLIER_PICK_SIZE = 30;

/**
 * The firm's suppliers as a picker searches them: on the server, once typing pauses (300 ms), at
 * most {@link SUPPLIER_PICK_SIZE}, A to Z (the first ones before anything is typed). A firm with
 * thousands of suppliers never downloads them all. `rows` is null until the first answer.
 */
export function useSupplierSearch(open: boolean, query: string) {
  const [found, setFound] = useState<{ rows: Supplier[]; total: number } | null>(null);
  const [failed, setFailed] = useState(false);
  const nextRead = useLatestRequest();

  useEffect(() => {
    if (!open) return;
    const text = query.trim();
    const signal = nextRead();
    const timer = setTimeout(() => {
      supplierApi.list(0, SUPPLIER_PICK_SIZE, text, signal).then(
        (res) => {
          if (signal.aborted) return;
          setFound({ rows: res.data.content, total: res.data.totalElements });
          setFailed(false);
        },
        () => { if (!signal.aborted) setFailed(true); },
      );
    }, text ? 300 : 0);
    return () => clearTimeout(timer);
  }, [open, query, nextRead]);

  return { rows: found?.rows ?? null, total: found?.total ?? 0, failed };
}
