import { createContext, useContext, useState, useCallback, useEffect, useMemo, useRef, useSyncExternalStore, type ReactNode } from 'react';
import { X, CheckCircle, AlertTriangle, Info, XCircle } from 'lucide-react';

type ToastType = 'success' | 'error' | 'warning' | 'info';

interface ToastOptions {
  /** How long the toast stays, in ms; `false` keeps it until it's closed. Default: 4 s, or 6 s for errors and warnings. */
  duration?: number | false;
}

interface Toast {
  id: number;
  message: string;
  type: ToastType;
  duration: number | false;
  /** Goes up each time the same message comes again: the toast restarts its time instead of stacking. */
  repeat: number;
  /** Playing its exit animation; it's removed EXIT_MS later. */
  leaving: boolean;
}

interface ToastContextType {
  showToast: (message: string, type?: ToastType, options?: ToastOptions) => void;
}

const ToastContext = createContext<ToastContextType | null>(null);

const DEFAULT_DURATION: Record<ToastType, number> = { success: 4000, info: 4000, error: 6000, warning: 6000 };
/** At most this many at once: a new one pushes the oldest out. */
const MAX_SHOWN = 3;
/** Length of the exit animation (`toast-out` in index.css). */
const EXIT_MS = 200;

const iconMap = {
  success: <CheckCircle size={18} />,
  error: <XCircle size={18} />,
  warning: <AlertTriangle size={18} />,
  info: <Info size={18} />,
};

const colorMap = {
  success: 'bg-green-600 text-white',
  error: 'bg-red-600 text-white',
  warning: 'bg-amber-500 text-white',
  info: 'bg-primary text-white',
};

/** The time-left bar: a light shade of the toast's own colour. */
const barColorMap = {
  success: 'bg-green-200',
  error: 'bg-red-200',
  warning: 'bg-amber-100',
  info: 'bg-primary-container',
};

// While the tab is hidden, every toast's time stands still.
const subscribeToVisibility = (onChange: () => void) => {
  document.addEventListener('visibilitychange', onChange);
  return () => document.removeEventListener('visibilitychange', onChange);
};
const isTabHidden = () => document.hidden;
/** Drawn at build time (src/prerender.tsx): there's no tab. */
const noTab = () => false;

let toastId = 0;

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const tabHidden = useSyncExternalStore(subscribeToVisibility, isTabHidden, noTab);

  const showToast = useCallback((message: string, type: ToastType = 'info', options: ToastOptions = {}) => {
    const duration = options.duration ?? DEFAULT_DURATION[type];
    const id = ++toastId;
    setToasts(prev => {
      const shown = prev.filter(t => !t.leaving);
      const last = shown[shown.length - 1];
      if (last && last.message === message && last.type === type) {
        return prev.map(t => (t === last ? { ...t, duration, repeat: t.repeat + 1 } : t));
      }
      const pushedOut = new Set(shown.slice(0, Math.max(0, shown.length + 1 - MAX_SHOWN)).map(t => t.id));
      return [
        ...prev.map(t => (pushedOut.has(t.id) ? { ...t, leaving: true } : t)),
        { id, message, type, duration, repeat: 0, leaving: false },
      ];
    });
  }, []);

  const dismiss = useCallback((id: number) => {
    setToasts(prev => prev.map(t => (t.id === id && !t.leaving ? { ...t, leaving: true } : t)));
  }, []);

  const remove = useCallback((id: number) => {
    setToasts(prev => prev.filter(t => t.id !== id));
  }, []);

  const value = useMemo(() => ({ showToast }), [showToast]);

  return (
    <ToastContext.Provider value={value}>
      {children}
      {/* Top right; full width between 16 px gutters on phones */}
      <div className="fixed top-4 inset-x-4 sm:top-5 sm:left-auto sm:right-5 z-[9999] flex flex-col pointer-events-none">
        {toasts.map(toast => (
          <ToastItem key={toast.id} toast={toast} tabHidden={tabHidden} onDismiss={dismiss} onRemove={remove} />
        ))}
      </div>
    </ToastContext.Provider>
  );
}

function ToastItem({ toast, tabHidden, onDismiss, onRemove }: {
  toast: Toast;
  tabHidden: boolean;
  onDismiss: (id: number) => void;
  onRemove: (id: number) => void;
}) {
  const { id, type, duration, repeat, leaving } = toast;
  const [hovered, setHovered] = useState(false);
  const [focused, setFocused] = useState(false);
  // Hover, a finger on it or keyboard focus inside holds the toast; leaving goes on with the time left.
  const paused = hovered || focused || tabHidden;
  // Time left, kept across pauses; `repeat` says which showing of the message it belongs to.
  const clock = useRef({ repeat: -1, left: 0 });

  useEffect(() => {
    if (duration === false || leaving || paused) return;
    if (clock.current.repeat !== repeat) clock.current = { repeat, left: duration };
    const started = performance.now();
    const timer = window.setTimeout(() => onDismiss(id), clock.current.left);
    return () => {
      window.clearTimeout(timer);
      clock.current.left -= performance.now() - started;
    };
  }, [id, duration, repeat, leaving, paused, onDismiss]);

  useEffect(() => {
    if (!leaving) return;
    const timer = window.setTimeout(() => onRemove(id), EXIT_MS);
    return () => window.clearTimeout(timer);
  }, [id, leaving, onRemove]);

  return (
    <div className="toast-slot" data-leaving={leaving || undefined}>
      <div className="toast-slot-inner">
        <div
          role={type === 'error' ? 'alert' : 'status'}
          className={`pointer-events-auto relative overflow-hidden flex items-center gap-3 px-4 py-3 rounded-xl shadow-xl sm:min-w-[380px] sm:max-w-[520px] ${colorMap[type]}`}
          onPointerEnter={() => setHovered(true)}
          onPointerLeave={() => setHovered(false)}
          onFocus={() => setFocused(true)}
          onBlur={e => { if (!e.currentTarget.contains(e.relatedTarget)) setFocused(false); }}
        >
          <span className="shrink-0">{iconMap[type]}</span>
          <span className="text-sm font-medium flex-1">{toast.message}</span>
          <button
            type="button"
            onClick={() => onDismiss(id)}
            aria-label="Close"
            className="shrink-0 opacity-70 hover:opacity-100 transition-opacity"
          >
            <X size={16} />
          </button>
          {duration !== false && (
            // A new key on a repeat starts the bar again from full.
            <span
              key={repeat}
              aria-hidden="true"
              className={`toast-bar ${barColorMap[type]}`}
              style={{ animationDuration: `${duration}ms`, animationPlayState: paused ? 'paused' : 'running' }}
            />
          )}
        </div>
      </div>
    </div>
  );
}

// The hook belongs with its provider; Fast Refresh then reloads this file in full, which is fine.
// eslint-disable-next-line react-refresh/only-export-components
export function useToast() {
  const context = useContext(ToastContext);
  if (!context) throw new Error('useToast must be used within ToastProvider');
  return context;
}
