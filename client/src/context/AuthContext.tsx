import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { isAxiosError } from 'axios';
import { useLocation, useNavigate } from 'react-router-dom';
import type { FirmAccess, SelectedFirm, User } from '../types';
import { authApi } from '../services/authApi';
import { ACCOUNT_ON_HOLD, FIRM_ACCESS_LOST, SERVER_MISMATCH, setSigningOut } from '../services/api';
import {
  clearSelection, lastUsedFirm, pinSelection, selectedShopId, selectionFor, setFirmCount, setSelection, unpin,
} from '../lib/activeFirm';
import { clearDrafts, migrateOldDrafts } from '../lib/firmDrafts';
import { firstAccessiblePath, permissionsOf, safePathAfterSwitch } from '../lib/permissions';
import { firmUrl, isMultiHost, leaveTo, signInUrl } from '../lib/hosts';
import { canEnter, hostPin, isOpenable, keepSectionPath, normalizeProfile } from '../lib/hostFirm';
import { resetHandoff } from '../lib/handoff';
import { sessionProfile } from '../lib/session';
import { SIGNED_OUT_FRAGMENT, clearSignedIn, markSignedIn } from '../lib/signedInHint';
import { useToast } from './ToastContext';

interface AuthContextType {
  user: User | null;
  loading: boolean;
  /** The firm this tab works in (null = none can be opened). */
  firm: SelectedFirm | null;
  firms: FirmAccess[];
  /** True while switching firms: pages are unmounted until the new firm is loaded. */
  switching: boolean;
  /** The profile was loaded in this tab for the selected firm (not just the cached copy). */
  profileFresh: boolean;
  /** The server is older than the app; saving is blocked until it's updated. */
  serverOutOfStep: boolean;
  /** Signs in with the login response; may move to the firm this person last used. Returns the profile as committed. */
  login: (user: User) => Promise<User>;
  /**
   * Signs out. False when the server couldn't end the session (after a few tries): the
   * person stays signed in and is told, since the session would still work.
   */
  logout: () => Promise<boolean>;
  /** Applies a profile the server just returned for this tab's firm (e.g. after a save). */
  applyProfile: (user: User) => void;
  /** Reloads the profile for this tab's firm. */
  refresh: () => Promise<User | null>;
  switchFirm: (shopId: number) => Promise<boolean>;
  hasPermission: (permission: string) => boolean;
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

/**
 * Last known profile, kept so a page reload can paint the app shell (sidebar,
 * top bar) immediately instead of blanking the screen while `/auth/me` is in
 * flight. This is a rendering hint only — it grants no access. The httpOnly
 * `jwt` cookie remains the sole authority and every API call is still
 * authorised server-side; if revalidation fails the cache is dropped and the
 * user is bounced to /login.
 *
 * It's stored with the firm it describes and only used when this tab is on that
 * firm, so one firm's name or details are never shown under another.
 *
 * Not used with an address per firm (lib/hosts.ts): there every page decides
 * from the profile loaded for its own address, behind the splash and skeleton.
 */
const USER_CACHE_KEY = 'munim:me';
const OLD_USER_CACHE_KEY = 'smartshop.user';
const MISMATCH_RELOAD_KEY = 'munim:reloaded-for-mismatch';

interface CachedMe {
  userId: number;
  shopId: number | null;
  me: User;
}

function readCache(): CachedMe | null {
  try {
    localStorage.removeItem(OLD_USER_CACHE_KEY);
    const raw = localStorage.getItem(USER_CACHE_KEY);
    const parsed = raw ? (JSON.parse(raw) as CachedMe) : null;
    return parsed?.me && Array.isArray(parsed.me.firms) ? parsed : null;
  } catch {
    return null;
  }
}

function writeCache(user: User | null) {
  try {
    if (user) {
      const entry: CachedMe = { userId: user.id, shopId: user.selectedFirm?.id ?? null, me: user };
      localStorage.setItem(USER_CACHE_KEY, JSON.stringify(entry));
    } else {
      localStorage.removeItem(USER_CACHE_KEY);
    }
  } catch {
    // private mode / storage disabled — the app still works, just without the hint
  }
}

/** The cached profile, if it describes the firm this tab will open. */
function initialUser(): User | null {
  const cached = readCache();
  if (!cached) return null;
  const wanted = selectionFor(cached.userId) ?? lastUsedFirm(cached.userId);
  return wanted === cached.shopId ? cached.me : null;
}

/**
 * The cached profile to start from. With an address per firm there is none, and
 * nothing is sent for a firm until the profile says which one this address is.
 */
function startingUser(): User | null {
  if (isMultiHost()) {
    pinSelection(null);
    return null;
  }
  unpin();
  return initialUser();
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(startingUser);
  const [loading, setLoading] = useState(true);
  const [switching, setSwitching] = useState(false);
  const [profileFresh, setProfileFresh] = useState(false);
  const [serverOutOfStep, setServerOutOfStep] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  const { showToast } = useToast();
  const recovering = useRef(false);
  const switchingRef = useRef(false);

  /**
   * Makes `me` this tab's profile and firm, all at once. Every profile goes
   * through here, normalized for this page's address first (lib/hostFirm.ts);
   * returns the profile as committed.
   */
  const commit = useCallback((raw: User): User => {
    const me = normalizeProfile(raw);
    if (isMultiHost()) {
      // The address decides the firm; the tab selection and the profile cache aren't used.
      pinSelection(hostPin(me));
    } else {
      setSelection(me.id, me.selectedFirm?.id ?? null);
      writeCache(me);
    }
    setFirmCount(me.firms?.length ?? 0);
    if (me.selectedFirm) migrateOldDrafts(me.id, me.selectedFirm.id);
    // The landing page's `/` takes this person on into the app next time, without showing first (App.tsx, FrontDoor).
    markSignedIn();
    setUser(me);
    setProfileFresh(true);
    return me;
  }, []);

  // First load: ask for this tab's firm (or the person's last one). With an
  // address per firm, the server answers for the address's own firm.
  useEffect(() => {
    // A provider that's gone ignores its answer (HostGate builds the app again for a changed address).
    let live = true;
    const cached = isMultiHost() ? null : readCache();
    if (selectedShopId() == null && cached) {
      const last = lastUsedFirm(cached.userId);
      if (last != null) setSelection(cached.userId, last);
    }
    // The firm this asks for. A firm switch or sign-out made from the cached profile before it
    // answers is newer, so the answer is then dropped.
    const asked = selectedShopId();
    // The page load's GET /auth/session (shared with HostGate) answers the profile too, when it was
    // asked for this tab's firm; otherwise, or when it failed, GET /auth/me as before.
    const shared = sessionProfile();
    const profile = shared
      ? shared.then((me) => {
        if (!me) throw new Error('Signed out');
        return me;
      }, () => authApi.getProfile().then((res) => res.data))
      : authApi.getProfile().then((res) => res.data);
    profile
      .then((me) => {
        if (live && selectedShopId() === asked) commit(me);
      })
      .catch(() => {
        if (!live || selectedShopId() !== asked) return;
        clearSelection();
        writeCache(null);
        clearSignedIn();
        setUser(null);
      })
      .finally(() => {
        if (live) setLoading(false);
      });
    return () => {
      live = false;
    };
  }, [commit]);

  const login = useCallback(async (loggedIn: User) => {
    // Signed in (the form, a password link, or a hand-over): sign-in may be handed over here again next time.
    resetHandoff();
    // With an address per firm the reply is already for this address's firm.
    if (isMultiHost()) return commit(loggedIn);
    clearSelection();
    // Start in the firm this person last used, if they can still open it (read-only counts).
    const last = lastUsedFirm(loggedIn.id);
    if (last != null && last !== loggedIn.selectedFirm?.id && loggedIn.firms?.some((f) => f.id === last && canEnter(f))) {
      try {
        const res = await authApi.getProfile(last);
        if (res.data.selectedFirm?.id === last) {
          return commit(res.data);
        }
      } catch {
        // fall back to the server's default below
      }
    }
    return commit(loggedIn);
  }, [commit]);

  const endSession = useCallback(async () => {
    setSigningOut(true);
    // Tried again when the server couldn't end the session or wasn't reached; any other
    // answer means there's no session left to end.
    for (let attempt = 1; ; attempt++) {
      try {
        await authApi.logout();
        break;
      } catch (err) {
        const status = isAxiosError(err) ? err.response?.status : undefined;
        if (status !== undefined && status < 500) break;
        if (attempt === 3) {
          setSigningOut(false);
          showToast("Couldn't sign out. Check your connection and try again.", 'error');
          return false;
        }
        await new Promise((resolve) => setTimeout(resolve, 1000 * attempt));
      }
    }
    clearSelection();
    // No unsaved bill or order is left for the next person on this browser.
    clearDrafts();
    resetHandoff();
    writeCache(null);
    clearSignedIn();
    // Signed out, the landing page (Log in is on it): with an address per firm the base address's,
    // whichever address this was, which then forgets it was signed in (lib/signedInHint.ts). A page
    // load on one host too. The server ended this session on every address it was handed over to.
    // The page is left before its signed-in state is cleared: cleared first, the page's guard
    // (ProtectedRoute) showed the sign-in page for a moment before the landing page loaded (owner,
    // 15 Nov 2026). The next page loads with no session anyway; only a move that doesn't load a
    // page (the same address, only its #fragment changes) clears it here.
    const target = signInUrl('/' + SIGNED_OUT_FRAGMENT);
    const next = new URL(target, window.location.href);
    if (next.origin === window.location.origin && next.pathname === window.location.pathname && next.search === window.location.search) {
      setUser(null);
      setProfileFresh(false);
    }
    leaveTo(target);
    return true;
  }, [showToast]);

  // More clicks while signing out wait for the same sign-out instead of sending it again.
  const signingOut = useRef<Promise<boolean> | null>(null);
  const logout = useCallback(() => {
    signingOut.current ??= endSession().finally(() => {
      signingOut.current = null;
    });
    return signingOut.current;
  }, [endSession]);

  const applyProfile = useCallback((me: User) => {
    // A late answer for another firm must never replace this tab's firm. Compared
    // as this page uses it, so on the app's address (no firm) saves still apply.
    if ((normalizeProfile(me).selectedFirm?.id ?? null) !== selectedShopId()) return;
    commit(me);
  }, [commit]);

  const refresh = useCallback(async () => {
    // Asked for the tab's firm as it is now: a firm switch made before it answers is newer,
    // so the answer (for the firm left) is then dropped.
    const asked = selectedShopId();
    try {
      const res = await authApi.getProfile();
      return selectedShopId() === asked ? commit(res.data) : null;
    } catch {
      return null;
    }
  }, [commit]);

  const goSomewhereAllowed = useCallback((me: User, path: string) => {
    const perms = permissionsOf(me);
    const can = (p: string) => perms.has(p);
    navigate(safePathAfterSwitch(path, can) ?? firstAccessiblePath(can), { replace: true, state: null });
  }, [navigate]);

  const switchFirm = useCallback(async (shopId: number) => {
    if (switchingRef.current || shopId === selectedShopId()) return false;
    if (isMultiHost()) {
      // Each firm opens on its own address, in the same section when its role there allows.
      const target = user?.firms?.find((f) => f.id === shopId);
      if (!target || !isOpenable(target)) {
        showToast(`Can't open ${target?.name ?? 'that firm'} right now`, 'error');
        return false;
      }
      leaveTo(firmUrl(target.subdomain, keepSectionPath(location.pathname, target, user)));
      return true;
    }
    switchingRef.current = true;
    setSwitching(true); // pages unmount (and stop their work) before anything changes
    try {
      const res = await authApi.getProfile(shopId);
      const me = res.data;
      if (me.selectedFirm?.id !== shopId || me.selectionRejected) {
        const name = me.firms?.find((f) => f.id === shopId)?.name ?? 'that firm';
        showToast(`Can't open ${name} right now`, 'error');
        return false;
      }
      commit(me);
      goSomewhereAllowed(me, location.pathname);
      return true;
    } catch {
      showToast("Couldn't switch firms. Check your connection and try again.", 'error');
      return false;
    } finally {
      switchingRef.current = false;
      setSwitching(false);
    }
  }, [commit, goSomewhereAllowed, location.pathname, showToast, user]);

  // A firm stopped being usable (access removed, suspended, or its plan expired). Recover
  // once, and only if it's still this tab's firm — a late answer from before a switch is
  // ignored. A Plan Expired firm then shows its Renew page (Layout, the firm's address).
  useEffect(() => {
    const onLost = async (e: Event) => {
      const detail = (e as CustomEvent<{ shopId: number | null; code?: string }>).detail;
      const lost = detail?.shopId ?? null;
      if (recovering.current || lost !== selectedShopId()) return;
      recovering.current = true;
      if (isMultiHost()) {
        // The address keeps its firm: reload the profile (which pins again), and
        // the page then shows "no access" or "not open" if that's what changed.
        try {
          await refresh();
        } finally {
          recovering.current = false;
        }
        return;
      }
      const lostName = user?.firms?.find((f) => f.id === lost)?.name;
      try {
        if (user) setSelection(user.id, null);
        const res = await authApi.getProfile();
        commit(res.data);
        showToast(detail?.code === 'PLAN_EXPIRED'
          ? `${lostName ?? 'This firm'}'s plan has expired`
          : lostName ? `You can't open ${lostName} any more` : 'Choose a firm to continue', 'error');
        goSomewhereAllowed(res.data, location.pathname);
      } catch {
        // signed out — the 401 handling takes over
      } finally {
        recovering.current = false;
      }
    };
    window.addEventListener(FIRM_ACCESS_LOST, onLost);
    return () => window.removeEventListener(FIRM_ACCESS_LOST, onLost);
  }, [commit, goSomewhereAllowed, location.pathname, refresh, showToast, user]);

  // The account was put on hold while the page was open (a firm Munim paused or removed): the
  // profile, reloaded once at a time, says so, and the app shows only the hold screen (App.tsx).
  const holdCheck = useRef<Promise<unknown> | null>(null);
  useEffect(() => {
    const onHold = () => {
      holdCheck.current ??= refresh().finally(() => {
        holdCheck.current = null;
      });
    };
    window.addEventListener(ACCOUNT_ON_HOLD, onHold);
    return () => window.removeEventListener(ACCOUNT_ON_HOLD, onHold);
  }, [refresh]);

  // The server isn't using the firm this tab sent: it's older than the app.
  // Reload once; if that doesn't fix it, block saving until it's updated.
  useEffect(() => {
    const onMismatch = () => {
      let reloaded = false;
      try {
        reloaded = sessionStorage.getItem(MISMATCH_RELOAD_KEY) === '1';
        if (!reloaded) sessionStorage.setItem(MISMATCH_RELOAD_KEY, '1');
      } catch {
        reloaded = true;
      }
      if (reloaded) setServerOutOfStep(true);
      else window.location.reload();
    };
    window.addEventListener(SERVER_MISMATCH, onMismatch);
    return () => window.removeEventListener(SERVER_MISMATCH, onMismatch);
  }, []);

  const hasPermission = useCallback(
    (permission: string) =>
      !!user?.accountPermissions?.includes(permission) || !!user?.selectedFirm?.permissions?.includes(permission),
    [user]
  );

  return (
    <AuthContext.Provider value={{
      user,
      loading,
      firm: user?.selectedFirm ?? null,
      firms: user?.firms ?? [],
      switching,
      profileFresh,
      serverOutOfStep,
      login,
      logout,
      applyProfile,
      refresh,
      switchFirm,
      hasPermission,
    }}>
      {children}
    </AuthContext.Provider>
  );
}

// The hook belongs with its provider; Fast Refresh then reloads this file in full, which is fine.
// eslint-disable-next-line react-refresh/only-export-components
export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) {
    throw new Error('useAuth must be used within AuthProvider');
  }
  return context;
}
