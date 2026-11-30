import api from './api';

/** The lists whose columns a firm can rename, hide, move and add to (owner, 16 Nov 2026). */
export type ListPage = 'products' | 'customers' | 'suppliers' | 'inventory' | 'bills';

/** What one of the firm's own columns holds. */
export type ColumnKind = 'text' | 'number' | 'date' | 'yesno' | 'choice';

/**
 * One column as the firm set it (server: dto/columns/ColumnDef). A built-in column has its own key
 * (`company`) and no kind; the firm's own column has a key like `c1` and a kind. A new own column is
 * sent without a key and gets one on save.
 */
export interface ColumnDef {
  key: string | null;
  /** The name shown; null on a built-in column keeps its own name. */
  name: string | null;
  kind: ColumnKind | null;
  choices: string[] | null;
  hidden: boolean | null;
  /** A built-in column's own name, for the activity log. */
  builtIn?: string | null;
}

/** A record's values in the firm's own columns, by column key. */
export type ExtraValues = Record<string, string>;

export const columnsApi = {
  /** Every list's columns as the firm set them; a list it never changed isn't in it. */
  getAll: () => api.get<Record<string, ColumnDef[]>>('/columns'),
  save: (page: ListPage, columns: ColumnDef[]) => api.put<ColumnDef[]>(`/columns/${page}`, columns),
};
