/**
 * Munim's desktop and phone apps (Tauri shells around this website) add `MunimApp/<platform>/<version>`
 * to their webview's User-Agent (`MunimApp/MAC/1.2.0`). Read here by the server's rules
 * (server util/AppVersion.java and security/AppVersionFilter.java), so the page and the server always
 * agree on whether this is the app, and which version:
 * - the first token with a known platform (MAC, WINDOWS, ANDROID or IOS, in any case; `macos` is MAC)
 *   and a version it can read counts, and only one not inside a longer word (`xMunimApp/...` isn't one);
 * - a version is MAJOR.MINOR.PATCH, three whole numbers of at most 9 digits without leading zeros;
 *   a leading `v` is dropped (`v1.2.0` is 1.2.0).
 * In a browser there's no token: nothing here applies, and nothing is asked.
 */

export type AppPlatform = 'MAC' | 'WINDOWS' | 'ANDROID' | 'IOS';

/** What the app's token says, its version spelled as the server spells it (`1.2.0`). */
export interface AppToken {
  platform: AppPlatform;
  version: string;
}

/** GET /public/app-version's answer (server dto/appversion/AppVersionCheck.java). */
export interface AppVersionCheck {
  platform: AppPlatform;
  version: string;
  /** UPDATE_AVAILABLE: a reminder, for 7 days after the release that replaced this version; UPDATE_REQUIRED: blocked. */
  status: 'UP_TO_DATE' | 'UPDATE_AVAILABLE' | 'UPDATE_REQUIRED';
  latestVersion: string | null;
  latestReleasedAt: string | null;
  /** Where Update goes: what the app installs (install_update), or opens in a browser. */
  downloadUrl: string | null;
  notes: string | null;
  /** The deadline (ISO-8601); null when up to date. */
  updateBy: string | null;
  /** Whole days left before updateBy, rounded up; only while UPDATE_AVAILABLE. */
  daysLeft: number | null;
}

/**
 * The body of a 426 the server sends a blocked app for any API call (security/AppVersionFilter.java),
 * signed in or not: code UPDATE_REQUIRED, with the versions and where to update.
 */
export interface AppUpdateRefusal {
  code: 'UPDATE_REQUIRED';
  message?: string;
  platform?: AppPlatform | null;
  version?: string | null;
  latestVersion?: string | null;
  downloadUrl?: string | null;
  updateBy?: string | null;
}

export const APP_UPDATE_CODE = 'UPDATE_REQUIRED';

/**
 * The token's parts; checked after, as on the server. Instead of the server's look-behind (not every
 * webview this runs in reads one), the character before the token is matched and skipped.
 */
const TOKEN = /(^|[^A-Za-z0-9_])MunimApp\/([A-Za-z]{1,16})\/([0-9A-Za-z.+-]{1,40})/gi;
const VERSION = /^[vV]?(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})$/;
const PLATFORMS: readonly AppPlatform[] = ['MAC', 'WINDOWS', 'ANDROID', 'IOS'];

/** The platform named, in any case; `macos` (what Tauri calls it) is MAC. Null for anything else. */
export function parseAppPlatform(name: string | null | undefined): AppPlatform | null {
  if (name == null) return null;
  const n = name.trim().toUpperCase();
  if (n === 'MACOS') return 'MAC';
  return PLATFORMS.find((p) => p === n) ?? null;
}

/** The version written in `text`, spelled `1.2.0`, or null when it isn't one. */
export function parseAppVersion(text: string | null | undefined): string | null {
  if (text == null) return null;
  const t = text.trim();
  if (!t || t.length > 40) return null;
  const m = VERSION.exec(t);
  return m ? `${m[1]}.${m[2]}.${m[3]}` : null;
}

/** The app's token in a User-Agent, or null (a browser). */
export function appTokenOf(userAgent: string | null | undefined): AppToken | null {
  if (!userAgent) return null;
  for (const m of userAgent.matchAll(TOKEN)) {
    const platform = parseAppPlatform(m[2]);
    const version = parseAppVersion(m[3]);
    if (platform && version) return { platform, version };
  }
  return null;
}

let token: AppToken | null | undefined;

/** This page's token: null in a browser (and where there's no `navigator`, as when pages are drawn at build time). */
export function appToken(): AppToken | null {
  if (token === undefined) token = typeof navigator === 'undefined' ? null : appTokenOf(navigator.userAgent);
  return token;
}
