/**
 * "Probably signed in here": a mark this address keeps (localStorage, per origin), so the landing
 * page's `/` can wait for the sign-in check on a plain splash instead of showing the landing page
 * first to someone who is about to be taken on into the app (App.tsx, FrontDoor).
 *
 * Set each time the server confirms a session on this page (AuthContext), and gone when it says
 * nobody is signed in, on logout (also from another address: it arrives at `/#signed-out`), or a
 * day after it was last set (a session lasts a day, app.jwt.expiration). It grants nothing: the
 * httpOnly `jwt` cookie stays the only authority, and a stale mark costs one splash before the
 * landing page, which then clears it.
 *
 * landing.html checks the same mark before its drawn page paints (client/vite.config.ts,
 * signedInFirst): keep the key, the class, the day and the fragment there in step with this file.
 */
export const SIGNED_IN_HINT_KEY = 'munim:signed-in';
/** On <html> while landing.html keeps its drawn page hidden for someone probably signed in. */
export const SIGNED_IN_CLASS = 'munim-signed-in';
/**
 * Logging out lands on `/` with this fragment: on another address (a firm's, the app's) the mark
 * here couldn't be cleared, so the landing page shows at once instead of after a splash.
 */
export const SIGNED_OUT_FRAGMENT = '#signed-out';
const HINT_TTL_MS = 24 * 60 * 60 * 1000;

/** The server just confirmed a session on this page. */
export function markSignedIn(now = Date.now()): void {
  try {
    localStorage.setItem(SIGNED_IN_HINT_KEY, String(now + HINT_TTL_MS));
  } catch {
    // storage unavailable — `/` then shows the landing page while it checks, as before
  }
}

/** Signed out, or the server said nobody is signed in on this page. */
export function clearSignedIn(): void {
  try {
    localStorage.removeItem(SIGNED_IN_HINT_KEY);
  } catch {
    // ignore
  }
}

/**
 * A session was confirmed here within the last day and hasn't been seen to end since. Arriving
 * from a logout (SIGNED_OUT_FRAGMENT), not, and the mark goes; the landing page drops the fragment.
 */
export function probablySignedIn(now = Date.now()): boolean {
  if (window.location.hash === SIGNED_OUT_FRAGMENT) {
    clearSignedIn();
    return false;
  }
  try {
    const until = Number(localStorage.getItem(SIGNED_IN_HINT_KEY));
    return until > now && until - now <= HINT_TTL_MS;
  } catch {
    return false;
  }
}
