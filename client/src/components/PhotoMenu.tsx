import { useEffect, useRef } from 'react';
import { ImageUp, Trash2, X } from 'lucide-react';

interface PhotoMenuProps {
  open: boolean;
  title: string;
  subtitle: string;
  /** Picture shown at the top of the menu, if any. */
  previewSrc?: string | null;
  previewShape?: 'circle' | 'square';
  uploadLabel: string;
  uploadHint: string;
  removeLabel: string;
  removeHint: string;
  onUpload: () => void;
  onRemove: () => void;
  onClose: () => void;
}

/**
 * Menu for a profile photo or shop logo: Upload / Remove, plus Cancel.
 * Same look as the app's ConfirmDialog — warm blurred backdrop, white card
 * with --r-xl corners, icon tiles, and the outlined secondary button.
 * Closes on Escape, the × button or a backdrop click.
 */
export default function PhotoMenu({
  open,
  title,
  subtitle,
  previewSrc,
  previewShape = 'circle',
  uploadLabel,
  uploadHint,
  removeLabel,
  removeHint,
  onUpload,
  onRemove,
  onClose,
}: PhotoMenuProps) {
  const firstOption = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) return;
    firstOption.current?.focus();
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { window.removeEventListener('keydown', onKey); document.body.style.overflow = prev; };
  }, [open, onClose]);

  if (!open) return null;

  const option =
    'w-full flex items-center gap-3.5 px-3 py-3 rounded-xl text-left transition-colors hover:bg-surface-container-low focus:outline-none focus-visible:bg-surface-container-low';

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onMouseDown={onClose}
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
        className="bg-white w-full max-w-sm"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', overflow: 'hidden' }}
      >
        {/* Header: current picture, title, close */}
        <div className="flex items-center gap-4 px-5 pt-5 pb-4">
          {previewSrc && (
            <img
              src={previewSrc}
              alt=""
              className={`w-12 h-12 shrink-0 bg-surface-container ${
                previewShape === 'circle'
                  ? 'rounded-full object-cover'
                  : 'rounded-xl object-contain p-1 border border-outline-variant/50 bg-white'
              }`}
            />
          )}
          <div className="flex-1 min-w-0">
            <h3 className="text-[17px] font-bold text-on-surface m-0">{title}</h3>
            <p className="text-[13px] text-on-surface-variant mt-0.5">{subtitle}</p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close"
            className="w-8 h-8 shrink-0 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-low hover:text-on-surface transition-colors"
          >
            <X size={18} />
          </button>
        </div>

        {/* Options */}
        <div className="px-2 pb-2">
          <button ref={firstOption} type="button" onClick={onUpload} className={option}>
            <span className="w-10 h-10 shrink-0 rounded-xl grid place-items-center" style={{ background: 'var(--accent-soft)', color: 'var(--color-primary)' }}>
              <ImageUp size={18} />
            </span>
            <span className="min-w-0">
              <span className="block text-sm font-semibold text-on-surface">{uploadLabel}</span>
              <span className="block text-[12px] text-outline">{uploadHint}</span>
            </span>
          </button>
          <button type="button" onClick={onRemove} className={option}>
            <span className="w-10 h-10 shrink-0 rounded-xl grid place-items-center" style={{ background: 'var(--danger-soft)', color: 'var(--danger)' }}>
              <Trash2 size={18} />
            </span>
            <span className="min-w-0">
              <span className="block text-sm font-semibold" style={{ color: 'var(--danger)' }}>{removeLabel}</span>
              <span className="block text-[12px] text-outline">{removeHint}</span>
            </span>
          </button>
        </div>

        {/* Footer: same outlined secondary button as ConfirmDialog */}
        <div className="px-5 pb-5 pt-1">
          <button
            type="button"
            onClick={onClose}
            className="w-full inline-flex items-center justify-center rounded-xl text-[13px] font-semibold transition-colors hover:bg-surface-container-low"
            style={{ border: '1.5px solid #c9c4b1', color: '#56523f', padding: '12px 16px', boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)' }}
          >
            Cancel
          </button>
        </div>
      </div>
    </div>
  );
}
