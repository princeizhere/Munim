import api, { forFirm, SHOP_HEADER } from './api';
import type { LoginRequest, UpdateProfileRequest, UpdateShopRequest, User } from '../types';
import type { SessionAnswer } from '../lib/session';

// There is no sign-up: shops and their Owners are onboarded by the platform admin,
// and staff accounts are added by the Owner on the People page.
export const authApi = {
  login: (data: LoginRequest) =>
    api.post<User>('/auth/login', data),

  /** Short limit: signing out is tried again a few times (AuthContext), and must not hang. */
  logout: () =>
    api.post('/auth/logout', undefined, { timeout: 10_000 }),

  /** A one-time code that signs this person in on another of the app's addresses (`target`, host[:port]); lib/handoff.ts. */
  startHandoff: (target: string) =>
    api.post<{ code: string }>('/auth/handoff', { target }),

  /** Signs in on this address with a code from startHandoff. */
  redeemHandoff: (code: string) =>
    api.post<User>('/auth/handoff/redeem', { code }),

  /**
   * This address and the signed-in person in one answer (`me` null when signed out), with the
   * details of `shopId` (none: no firm asked for). Asked once per page load (lib/session.ts).
   * `answered`: the answer index.html already has; it isn't asked again, but goes through the same checks.
   */
  getSession: (shopId: number | null, answered?: { data: SessionAnswer; headers: Record<string, string> }) =>
    api.get<SessionAnswer>('/auth/session', {
      ...(shopId != null ? { headers: { [SHOP_HEADER]: String(shopId) } } : {}),
      ...(answered ? { adapter: async (config) => ({ ...answered, status: 200, statusText: 'OK', config }) } : {}),
    }),

  /** The signed-in person, with the details of `shopId` (default: this tab's firm). */
  getProfile: (shopId?: number) =>
    api.get<User>('/auth/me', shopId != null ? { headers: { [SHOP_HEADER]: String(shopId) } } : undefined),

  /** Personal details only. */
  updateProfile: (data: UpdateProfileRequest) =>
    api.put<User>('/auth/profile', data),

  /** A firm's own details (Owner only), for the firm the save started in. Returns the refreshed profile. */
  updateShop: (data: UpdateShopRequest, shopId: number) =>
    api.put<User>('/shop', data, forFirm(shopId)),

  changePassword: (currentPassword: string, newPassword: string) =>
    api.post('/auth/change-password', { currentPassword, newPassword }),
};
