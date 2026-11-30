import { useState } from 'react';

/**
 * Client-side paging for a list table, the way the Bills and Customers pages do it:
 * 10 rows a page to start, back to page 1 whenever `resetKey` changes (a new search,
 * filter or answer from the server), and never past the last page.
 * Pass a string or a value that stays the same between renders as `resetKey`.
 */
export function usePagination<T>(items: T[], resetKey: unknown) {
  const [perPage, setPerPage] = useState(10);
  const [page, setPage] = useState(1);
  const [lastKey, setLastKey] = useState(resetKey);
  if (!Object.is(lastKey, resetKey)) {
    setLastKey(resetKey);
    setPage(1);
  }
  const totalPages = Math.max(1, Math.ceil(items.length / perPage));
  const current = Math.min(page, totalPages);
  return {
    page: current,
    totalPages,
    perPage,
    pageItems: items.slice((current - 1) * perPage, current * perPage),
    setPage,
    setPerPage: (n: number) => { setPerPage(n); setPage(1); },
  };
}
