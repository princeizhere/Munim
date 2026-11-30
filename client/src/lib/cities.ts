/**
 * Cities as the City filters (Customers, Loading & Delivery) compare them: case and extra spaces
 * don't count, so "Indore", "indore" and "Indore " are one city.
 */

/** The city as typed, with its spaces tidied: "  New   Delhi " is "New Delhi". */
const tidyCity = (city: string | null | undefined) => (city ?? '').trim().replace(/\s+/g, ' ');

/** What two spellings of one city share. */
export const cityKey = (city: string | null | undefined) => tidyCity(city).toLowerCase();

/**
 * Loading & Delivery's City filter runs on the server, which drops only the spaces at the ends
 * and ignores capitals (`lower(btrim(city))`): "Indore " is Indore there, but "New  Delhi" isn't
 * "New Delhi". That page tells its cities apart the same way, so each one finds all its bills.
 */
export const serverCitySpelling = (city: string | null | undefined) => (city ?? '').replace(/^ +| +$/g, '');
export const serverCityKey = (city: string | null | undefined) => serverCitySpelling(city).toLowerCase();

/**
 * Each city once, A to Z, spelled as first seen; empty ones left out. `asServer`: told apart
 * as the server's filter does (above), for a filter the server runs.
 */
export function distinctCities(cities: Iterable<string | null | undefined>, asServer = false): string[] {
  const key = asServer ? serverCityKey : cityKey;
  const spell = asServer ? serverCitySpelling : tidyCity;
  const byKey = new Map<string, string>();
  for (const city of cities) {
    const k = key(city);
    if (k && !byKey.has(k)) byKey.set(k, spell(city));
  }
  return [...byKey.values()].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
}
