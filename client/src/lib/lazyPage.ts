import { createContext, createElement, useContext, useEffect, useState, type ComponentType, type ReactNode } from 'react';

/** When this tab last reloaded because a page's code couldn't be downloaded. */
const RELOAD_KEY = 'munim:reloaded-for-code';

/**
 * A page's code couldn't be downloaded. Most likely a new version went out while this tab was
 * open and the old files are gone, so the app is loaded again: at most once a minute, so a file
 * that's really missing can't cause a reload loop, and not while offline, where the browser
 * would show its own error page instead of the app. False when it doesn't reload.
 */
function reloadForNewVersion(): boolean {
  if (!navigator.onLine) return false;
  try {
    const last = Number(sessionStorage.getItem(RELOAD_KEY));
    if (last && Date.now() - last < 60_000) return false;
    sessionStorage.setItem(RELOAD_KEY, String(Date.now()));
  } catch {
    return false; // storage unavailable — never reload, so it can't loop
  }
  window.location.reload();
  return true;
}

/** Something whose code can be downloaded ahead of time. */
export interface Preloadable {
  /** Starts downloading the code, if it isn't here yet. Never fails: a real failure shows when it's opened. */
  preload: () => Promise<void>;
}

/** What a page shows while its code downloads: set by the PageBoundary around it. */
export const PageFallback = createContext<ReactNode>(null);

/**
 * A page (or layout) whose code downloads when it's first shown, or earlier through `preload`,
 * instead of with the app. Until the code is here it shows its PageBoundary's fallback; once it
 * is, the page renders straight away. (Not React.lazy and Suspense: React holds content back for
 * up to 300 ms after a Suspense fallback shows, so code that was already on its way, or cached,
 * would still cost that wait.) A download that fails is thrown to the PageBoundary.
 */
export function lazyPage<P extends object>(load: () => Promise<{ default: ComponentType<P> }>): ComponentType<P> & Preloadable {
  let loaded: ComponentType<P> | null = null;
  const fetchCode = () => load().then((module) => {
    loaded = module.default;
    return module.default;
  });
  function Page(props: P) {
    const fallback = useContext(PageFallback);
    const [Shown, setShown] = useState<ComponentType<P> | null>(() => loaded);
    const [failed, setFailed] = useState<{ error: unknown } | null>(null);
    useEffect(() => {
      if (Shown) return;
      let live = true;
      fetchCode().then(
        (component) => { if (live) setShown(() => component); },
        (error: unknown) => { if (live && !reloadForNewVersion()) setFailed({ error }); },
      );
      return () => { live = false; };
    }, [Shown]);
    if (failed) throw failed.error;
    return Shown ? createElement(Shown, props) : fallback;
  }
  return Object.assign(Page, {
    preload: () => fetchCode().then(() => undefined, () => undefined),
  });
}

/**
 * Downloads these pages' code in the background, two at a time, once the page on screen has
 * had `afterMs` and the browser is idle, so moving to them later doesn't wait for it.
 * Skipped when the browser asks to save data. Returns a function that stops it.
 */
export function prefetchPages(pages: Preloadable[], afterMs = 3000): () => void {
  const connection = (navigator as Navigator & { connection?: { saveData?: boolean } }).connection;
  if (connection?.saveData || pages.length === 0) return () => {};
  let stopped = false;
  const queue = [...pages];
  const next = (): Promise<void> => {
    const page = queue.shift();
    return stopped || !page ? Promise.resolve() : page.preload().then(next);
  };
  const start = () => {
    if (!stopped) void Promise.all([next(), next()]);
  };
  const timer = setTimeout(() => {
    if (typeof window.requestIdleCallback === 'function') window.requestIdleCallback(start, { timeout: 5000 });
    else start();
  }, afterMs);
  return () => {
    stopped = true;
    clearTimeout(timer);
  };
}
