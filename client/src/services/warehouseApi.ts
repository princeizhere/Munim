import api, { forFirm } from './api';

export interface Warehouse {
  id: number;
  name: string;
  address: string | null;
  isDefault: boolean;
  active: boolean;
  /** The firm's built-in Shop: the stock at the counter (never switched off; a new firm's default). */
  isShop?: boolean;
  /** Number of products with stock here: only from `getAllWithTotals`. */
  productCount?: number;
}

export interface WarehouseRequest {
  name: string;
  address?: string;
  /** Create only: make it the shop's default warehouse. */
  makeDefault?: boolean;
}

export const warehouseApi = {
  getAll: (signal?: AbortSignal) => api.get<Warehouse[]>('/warehouses', { signal }),

  /** With how many products each holds (Settings); that reads every stock row, so only where it's shown. */
  getAllWithTotals: () => api.get<Warehouse[]>('/warehouses', { params: { withTotals: true } }),

  // Changes are saved by Settings → Warehouses → Save, for the firm the save started in (shopId).
  create: (data: WarehouseRequest, shopId: number) => api.post<Warehouse>('/warehouses', data, forFirm(shopId)),

  update: (id: number, data: WarehouseRequest, shopId: number) => api.put<Warehouse>(`/warehouses/${id}`, data, forFirm(shopId)),

  makeDefault: (id: number, shopId: number) => api.patch<Warehouse>(`/warehouses/${id}/default`, undefined, forFirm(shopId)),

  setActive: (id: number, active: boolean, shopId: number) =>
    api.patch<Warehouse>(`/warehouses/${id}/active`, { active }, forFirm(shopId)),
};
