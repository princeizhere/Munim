/**
 * Where the backend lives, for the deployed app.
 *
 * - Unset (default): the API is on the same origin as the site — the Vite dev
 *   proxy locally, or a reverse proxy / CDN forwarding /api and /ws in production.
 * - VITE_API_URL=https://api.example.com: the API is on its own domain. The server
 *   must then list this site in APP_ALLOWED_ORIGINS (and use APP_COOKIE_SAMESITE=None
 *   if the two domains are unrelated).
 */
const API_ORIGIN = (import.meta.env.VITE_API_URL ?? '').trim().replace(/\/+$/, '');

/** Base URL for REST calls. */
export const API_BASE_URL = `${API_ORIGIN}/api/v1`;

/** Absolute ws(s):// URL for a WebSocket path such as "/ws/voice". */
export function wsUrl(path: string): string {
  if (API_ORIGIN) return API_ORIGIN.replace(/^http/, 'ws') + path;
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}${path}`;
}
