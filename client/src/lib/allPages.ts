/** The part of a server page (Spring's `Page`) this needs. */
interface PageOf<T> {
  content: T[];
  totalPages: number;
}

/** The most rows the server gives in one page, whatever is asked (server: util/Paging.java). */
export const MAX_PAGE_SIZE = 100;

/**
 * Every row of a paged list, not just its first page, for pages that count,
 * search and export across all of them. The first page says how many pages
 * there are; the rest are then asked for a few at a time, each of the largest
 * size the server gives. Each row is kept once (by id), so a row pushed onto
 * the next page while this runs (a new one was added at the top) isn't listed twice.
 */
export async function fetchAllPages<T extends { id: number }>(
  fetchPage: (page: number, size: number) => Promise<{ data: PageOf<T> }>,
  parallel = 4,
): Promise<T[]> {
  const first = (await fetchPage(0, MAX_PAGE_SIZE)).data;
  const pages: T[][] = [first.content];
  let next = 1;
  const worker = async () => {
    while (next < first.totalPages) {
      const page = next++;
      pages[page] = (await fetchPage(page, MAX_PAGE_SIZE)).data.content;
    }
  };
  const workers = Math.min(parallel, Math.max(0, first.totalPages - 1));
  await Promise.all(Array.from({ length: workers }, worker));

  const seen = new Set<number>();
  return pages.flat().filter((row) => {
    if (seen.has(row.id)) return false;
    seen.add(row.id);
    return true;
  });
}
