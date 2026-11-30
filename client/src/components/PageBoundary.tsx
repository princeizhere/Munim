import { Component, type ReactNode } from 'react';
import { useLocation } from 'react-router-dom';
import { RefreshCw } from 'lucide-react';
import { PageFallback } from '../lib/lazyPage';

/**
 * Where pages whose code downloads on first use (lib/lazyPage.ts) show: `fallback` while the code
 * downloads, and a short note with Reload when it can't be (offline, or a newer version replaced
 * it). Moving to another page clears the note.
 */
export default function PageBoundary({ fallback, children }: { fallback: ReactNode; children: ReactNode }) {
  const { pathname } = useLocation();
  return (
    <LoadErrorBoundary resetKey={pathname}>
      <PageFallback.Provider value={fallback}>{children}</PageFallback.Provider>
    </LoadErrorBoundary>
  );
}

interface BoundaryState {
  failed: boolean;
  /** The page the note is for. */
  key: string;
}

class LoadErrorBoundary extends Component<{ resetKey: string; children: ReactNode }, BoundaryState> {
  state: BoundaryState = { failed: false, key: this.props.resetKey };

  static getDerivedStateFromError(): Partial<BoundaryState> {
    return { failed: true };
  }

  static getDerivedStateFromProps(props: { resetKey: string }, state: BoundaryState): Partial<BoundaryState> | null {
    return props.resetKey !== state.key ? { failed: false, key: props.resetKey } : null;
  }

  componentDidCatch(error: unknown) {
    console.error('A page failed to load:', error);
  }

  render() {
    return this.state.failed ? <PageLoadFailed /> : this.props.children;
  }
}

function PageLoadFailed() {
  return (
    <div className="p-6 md:p-10 flex justify-center" role="alert">
      <div className="bg-white w-full max-w-md text-center p-8" style={{ borderRadius: 'var(--r-xl)', boxShadow: 'var(--shadow-2)' }}>
        <h2 className="text-lg font-bold text-on-surface m-0">This page didn't open</h2>
        <p className="text-sm text-on-surface-variant mt-2">Check your internet connection, then reload.</p>
        <button type="button" onClick={() => window.location.reload()} className="inline-flex items-center gap-2 mt-5 px-5 py-2.5 rounded-xl text-sm font-semibold text-white bg-primary hover:opacity-90">
          <RefreshCw size={16} /> Reload
        </button>
      </div>
    </div>
  );
}

/** A page's place while its code downloads: a title and a list, in the pages' own skeleton style. */
export function PageSkeleton() {
  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20" aria-busy="true">
      <div className="mb-6">
        <div className="sk h-8 w-56" />
        <div className="sk h-4 w-80 max-w-full mt-2" />
      </div>
      <div className="sk h-[42px] w-full rounded-xl mb-4" />
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        {Array.from({ length: 6 }).map((_, i) => (
          <div key={i} className="flex items-center gap-4 px-4 sm:px-6 py-4 border-b border-outline-variant/30 last:border-b-0">
            <div className="sk h-4 w-40 max-w-[40%]" />
            <div className="sk h-4 w-24 ml-auto" />
          </div>
        ))}
      </div>
    </div>
  );
}
