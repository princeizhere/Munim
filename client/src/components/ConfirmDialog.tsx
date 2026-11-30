import { useCallback, useEffect, useRef, useState, type ComponentType, type ReactNode } from 'react';
import { Trash2 } from 'lucide-react';

/**
 * Shared confirmation modal — the same look as the original Products /
 * Inventory "Delete product?" dialog: blurred backdrop, danger icon tile,
 * title + message, Cancel and a red confirm button. Esc and a backdrop click
 * cancel (unless `busy`); body scroll is locked while open.
 */

const cancelLook: React.CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #c9c4b1',
  color: '#56523f',
  borderRadius: 12,
  padding: '12px 16px',
  fontSize: 13,
  fontWeight: 600,
  boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)',
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  gap: 8,
  flex: 1,
  transition: 'background 0.15s, border-color 0.15s, color 0.15s',
  whiteSpace: 'nowrap',
  fontFamily: 'inherit',
  outline: 'none',
};

const confirmLook: React.CSSProperties = {
  flex: 1, justifyContent: 'center', padding: '12px 16px',
  borderRadius: 12, border: '1.5px solid var(--danger)',
  background: 'var(--danger)', color: '#ffffff',
  fontSize: 13, fontWeight: 600,
  display: 'inline-flex', alignItems: 'center', gap: 8,
  boxShadow: '0 6px 16px rgba(220, 38, 38, 0.25), 0 2px 6px rgba(220, 38, 38, 0.15)',
  transition: 'background 0.15s, border-color 0.15s, opacity 0.15s',
  fontFamily: 'inherit', outline: 'none',
};

type IconType = ComponentType<{ size?: number; strokeWidth?: number }>;

export interface ConfirmOptions {
  title: string;
  message: ReactNode;
  /** Confirm button label (default "Confirm"). */
  confirmLabel?: string;
  /** Confirm button label while `busy` (default: confirmLabel + "…"). */
  busyLabel?: string;
  /** Cancel button label (default "Cancel"). */
  cancelLabel?: string;
  /** Icon in the danger tile and on the confirm button (default Trash2). */
  icon?: IconType;
}

interface ConfirmDialogProps extends ConfirmOptions {
  open: boolean;
  /** Disables both buttons and blocks dismissal while the action runs. */
  busy?: boolean;
  /** Keeps the confirm button off (e.g. until a required box in `message` is filled). */
  confirmDisabled?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

export default function ConfirmDialog({
  open,
  title,
  message,
  confirmLabel = 'Confirm',
  busyLabel,
  cancelLabel = 'Cancel',
  icon: Icon = Trash2,
  busy = false,
  confirmDisabled = false,
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  useEffect(() => {
    if (!open) return;
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !busy) onCancel(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [open, busy, onCancel]);

  if (!open) return null;

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onMouseDown={() => !busy && onCancel()}
      className="overflow-y-auto"
      style={{
        position: 'fixed', inset: 0, zIndex: 60,
        display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 16, background: 'rgba(41, 38, 27, 0.35)',
        backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
        animation: 'fadeIn 0.18s ease-out',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-md my-auto max-h-[calc(100vh-2rem)]"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', overflow: 'auto' }}
      >
        <div className="flex items-start gap-4 px-6 pt-6 pb-2">
          <div style={{ width: 44, height: 44, borderRadius: 12, background: 'var(--danger-soft)', color: 'var(--danger)', display: 'grid', placeItems: 'center', flexShrink: 0 }}>
            <Icon size={20} />
          </div>
          <div className="flex-1 min-w-0">
            <h3 className="text-lg font-bold text-on-surface m-0">{title}</h3>
            <p className="text-sm text-on-surface-variant mt-1">{message}</p>
          </div>
        </div>
        <div className="flex gap-3 px-6 py-5">
          <button
            type="button"
            onClick={onCancel}
            disabled={busy}
            style={{ ...cancelLook, opacity: busy ? 0.55 : 1, cursor: busy ? 'not-allowed' : 'pointer' }}
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            onClick={onConfirm}
            disabled={busy || confirmDisabled}
            style={{ ...confirmLook, cursor: busy || confirmDisabled ? 'not-allowed' : 'pointer', opacity: busy ? 0.7 : confirmDisabled ? 0.45 : 1 }}
          >
            <Icon size={14} strokeWidth={2.4} />
            {busy ? busyLabel ?? `${confirmLabel}…` : confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}

/**
 * Promise-based confirm — a drop-in for `window.confirm` in event handlers:
 *
 *   const [confirm, confirmDialog] = useConfirm();
 *   if (!(await confirm({ title, message, confirmLabel }))) return;
 *   ...
 *   return <>{page}{confirmDialog}</>;
 */
// eslint-disable-next-line react-refresh/only-export-components -- a helper kept beside its component (a full reload on edit is fine)
export function useConfirm(): [(options: ConfirmOptions) => Promise<boolean>, ReactNode] {
  const [options, setOptions] = useState<ConfirmOptions | null>(null);
  const resolveRef = useRef<((ok: boolean) => void) | null>(null);

  const confirm = useCallback((opts: ConfirmOptions) => {
    resolveRef.current?.(false);
    setOptions(opts);
    return new Promise<boolean>((resolve) => { resolveRef.current = resolve; });
  }, []);

  const settle = useCallback((ok: boolean) => {
    resolveRef.current?.(ok);
    resolveRef.current = null;
    setOptions(null);
  }, []);

  const onConfirm = useCallback(() => settle(true), [settle]);
  const onCancel = useCallback(() => settle(false), [settle]);

  const dialog = options ? (
    <ConfirmDialog open {...options} onConfirm={onConfirm} onCancel={onCancel} />
  ) : null;

  return [confirm, dialog];
}
