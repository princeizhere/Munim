import { Fragment, useEffect, useState, type ReactNode } from 'react';
import { isAxiosError } from 'axios';
import { hostApi } from '../services/hostApi';
import { loadSession } from '../lib/session';
import {
  asHostInfo, cacheHostInfo, cachedHostInfo, confirmHostInfo, hostInfo, isMultiHostInfo, needsHandoffInfo,
  setHostInfo, type HostInfo,
} from '../lib/hosts';
import { captureContextFirm } from '../lib/hostFirm';
import { useHostConfirmed } from '../hooks/useHostInfo';
import NoFirmHerePage from '../pages/hosts/NoFirmHerePage';

/** With a cached answer showing: asked once more, this long after a failed answer. */
const RETRY_MS = 3000;
/** With nothing cached: asked again this long after each failed answer, while the splash shows. */
const FIRST_RETRIES_MS = [1000, 2000];
/** Then running on one host: asked one last time in the background, this long after. */
const LAST_RETRY_MS = 5000;
/** Set while this tab has reloaded for a changed answer, so servers that disagree can't cause a reload loop. */
const RELOAD_KEY = 'munim:reloaded-for-host-info';

/**
 * This address, from the page load's GET /auth/session (lib/session.ts), whose profile AuthProvider
 * takes from the same answer. A server without it (older than the app, 404) is asked GET /public/host.
 */
async function fetchHost(): Promise<HostInfo> {
  let raw: unknown;
  try {
    raw = (await loadSession()).host;
  } catch (err) {
    if (!isAxiosError(err) || err.response?.status !== 404) throw err;
    raw = (await hostApi.getHost()).data;
  }
  const info = asHostInfo(raw);
  if (!info) throw new Error('Not a host answer');
  return info;
}

/** Answers that need the app built again for this address, not just new names (sign-in handed over or not, too). */
function routingChanged(a: HostInfo, b: HostInfo): boolean {
  return a.enabled !== b.enabled || a.kind !== b.kind || a.subdomain !== b.subdomain
    || a.baseDomain !== b.baseDomain || needsHandoffInfo(a) !== needsHandoffInfo(b);
}

/** Starts again with the new answer (already cached), at most once until an answer matches. False when it won't. */
function reloadOnce(): boolean {
  try {
    if (sessionStorage.getItem(RELOAD_KEY) === '1') return false;
    sessionStorage.setItem(RELOAD_KEY, '1');
  } catch {
    return false; // storage unavailable — never reload, so it can't loop
  }
  window.location.reload();
  return true;
}

function settled() {
  try {
    sessionStorage.removeItem(RELOAD_KEY);
  } catch {
    // ignore
  }
}

/**
 * Uses this answer for the page. On the app's address the firm the tab came from
 * (`?firm=`) is kept and dropped from the address bar here, before the router
 * below is built and reads the location, so no redirect carries it on.
 */
function applyHostInfo(info: HostInfo) {
  setHostInfo(info);
  captureContextFirm();
}

/**
 * Decides which of the app's addresses this page is on before anything else
 * renders (it sits outside every provider). The last answer for this origin is
 * kept, so a returning visit renders straight away while the server is asked
 * again in the background; a first visit shows a splash until it answers.
 * Either way the answer is confirmed for this page load (lib/hosts.ts) once the
 * server has had its say, or couldn't be asked.
 */
export default function HostGate({ children }: { children: ReactNode }) {
  const [cached] = useState(cachedHostInfo);
  const [ready, setReady] = useState(() => {
    if (cached) applyHostInfo(cached);
    return !!cached;
  });
  // Goes up when a new answer is applied without a reload: everything below is built again for it.
  const [build, setBuild] = useState(0);
  const confirmed = useHostConfirmed();

  useEffect(() => {
    let stopped = false;
    let retry: ReturnType<typeof setTimeout> | undefined;
    const later = (ms: number, run: () => void) => {
      retry = setTimeout(run, ms);
    };

    /** Asks the server. Its answer is kept for next time. */
    const ask = (answered: (fresh: HostInfo) => void, failed: () => void) => {
      fetchHost()
        .then((fresh) => {
          if (stopped) return;
          cacheHostInfo(fresh);
          answered(fresh);
        })
        .catch(() => {
          if (!stopped) failed();
        });
    };

    /** The page goes on with the server's answer. */
    const adopt = (fresh: HostInfo) => {
      settled();
      applyHostInfo(fresh);
      setReady(true);
      confirmHostInfo();
    };

    /** An answer that changes what this address is, when the page won't reload again: built again for it instead. */
    const rebuild = (fresh: HostInfo) => {
      applyHostInfo(fresh);
      setReady(true);
      setBuild((n) => n + 1);
    };

    if (cached) {
      const answered = (fresh: HostInfo) => {
        // Same kind of address as shown: at most the firm's name or logo changed.
        if (!routingChanged(cached, fresh)) adopt(fresh);
        else if (!reloadOnce()) rebuild(fresh);
      };
      // No answer: ask once more, then keep using what this address was last time.
      ask(answered, () => later(RETRY_MS, () => ask(answered, confirmHostInfo)));
    } else {
      // No answer and nothing known: keep the splash while asking twice more, then run on one host, as before.
      const runOnOneHost = () => {
        setReady(true);
        confirmHostInfo();
        // One last try; an address per firm needs the app started again.
        later(LAST_RETRY_MS, () => ask((fresh) => {
          if (!isMultiHostInfo(fresh)) adopt(fresh); // still one host; web addresses can now show the domain
          else if (!reloadOnce()) rebuild(fresh);
        }, () => { /* stay on one host */ }));
      };
      const first = (attempt: number) => ask(adopt, () => {
        if (attempt < FIRST_RETRIES_MS.length) later(FIRST_RETRIES_MS[attempt], () => first(attempt + 1));
        else runOnOneHost();
      });
      first(0);
    }

    return () => {
      stopped = true;
      if (retry) clearTimeout(retry);
    };
  }, [cached]);

  // Built again for a new answer (the old pages and their moves are gone): it's final now.
  useEffect(() => {
    if (build > 0) confirmHostInfo();
  }, [build]);

  if (!ready) return <HostSplash />;
  if (hostInfo().kind === 'UNKNOWN') return confirmed ? <NoFirmHerePage /> : <HostSplash />;
  return <Fragment key={build}>{children}</Fragment>;
}

/** Full-screen brand splash while the app works out where it is, or leaves for another address (saying why, with `message`). */
export function HostSplash({ message }: { message?: string }) {
  return (
    <div className="fixed inset-0 grid place-items-center" style={{ background: 'var(--bg)' }} role="status" aria-label={message ?? 'Loading Munim'}>
      <div className="flex flex-col items-center gap-3 fade-in">
        <div className="flex items-center gap-2.5">
          <div className="brand-mark" aria-hidden />
          <span className="brand-name">MUNIM</span>
        </div>
        {message && <p className="text-sm text-on-surface-variant m-0">{message}</p>}
      </div>
    </div>
  );
}
