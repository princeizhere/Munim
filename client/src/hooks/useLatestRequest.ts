import { useCallback, useEffect, useRef } from 'react';

/**
 * For one kind of request on a page (its list, a panel's history, a check): each call gives the
 * signal for a new request and cancels the one before it, and leaving the page cancels whatever
 * is still running. So an older answer can't land on top of a newer one, and nothing keeps
 * downloading for a panel or page that's gone. Once `signal.aborted`, drop the request's answer
 * or error, and leave its spinner to the request that replaced it.
 */
export function useLatestRequest(): () => AbortSignal {
  const current = useRef<AbortController | null>(null);
  useEffect(() => () => current.current?.abort(), []);
  return useCallback(() => {
    current.current?.abort();
    current.current = new AbortController();
    return current.current.signal;
  }, []);
}
