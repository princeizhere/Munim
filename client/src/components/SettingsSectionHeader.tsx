import { Loader2, Pencil, Save } from 'lucide-react';
import { primaryBtn, savePrintLook } from './OrderShared';

/**
 * A Settings section's title row (2 Nov 2026: each section is changed on its own, no page-wide save).
 * The title, and the line under it, on the left; Edit on the right, or Cancel and Save while the
 * section is being edited. Without `onEdit` (fields that always take typing) nothing shows there until
 * something has changed (`editing`). On phones Cancel and Save go under the title, side by side at equal widths;
 * on a computer they sit where Edit was, still equal. The section's own error shows under the row.
 *
 * Without `onSave`, Save submits the form the header is in (so Enter in a field saves too).
 */
export default function SettingsSectionHeader({
  title,
  titleId,
  note,
  editing,
  saving = false,
  canEdit = true,
  error,
  onEdit,
  onCancel,
  onSave,
  className = 'mb-6',
}: {
  title: string;
  titleId?: string;
  note?: React.ReactNode;
  editing: boolean;
  saving?: boolean;
  /** False while the section's values are still loading. */
  canEdit?: boolean;
  error?: string;
  onEdit?: () => void;
  onCancel: () => void;
  onSave?: () => void;
  className?: string;
}) {
  const row = editing
    ? `flex flex-col sm:flex-row ${note ? 'sm:items-start' : 'sm:items-center'} sm:justify-between gap-3`
    : `flex ${note ? 'items-start' : 'items-center'} justify-between gap-3`;

  return (
    <div className={className}>
      <div className={row}>
        <div className="min-w-0">
          <h3 id={titleId} className="text-sm font-bold text-on-surface uppercase tracking-wider">{title}</h3>
          {note && <p className="text-[13px] text-outline mt-1">{note}</p>}
        </div>
        {editing ? (
          <div className="grid grid-cols-2 gap-2 w-full sm:w-auto shrink-0">
            <button
              type="button"
              onClick={onCancel}
              disabled={saving}
              aria-label={`Cancel editing ${title}`}
              style={{ ...savePrintLook, justifyContent: 'center', borderColor: '#c9c4b1', cursor: saving ? 'not-allowed' : 'pointer' }}
              className="disabled:opacity-55"
            >
              Cancel
            </button>
            <button
              type={onSave ? 'button' : 'submit'}
              onClick={onSave}
              disabled={saving}
              aria-label={`Save ${title}`}
              className={primaryBtn}
            >
              {saving ? <Loader2 size={15} className="animate-spin" /> : <Save size={15} />}
              {saving ? 'Saving…' : 'Save'}
            </button>
          </div>
        ) : onEdit && (
          <button
            type="button"
            onClick={onEdit}
            disabled={!canEdit}
            aria-label={`Edit ${title}`}
            style={{ ...savePrintLook, cursor: canEdit ? 'pointer' : 'not-allowed' }}
            className="shrink-0 disabled:opacity-55"
          >
            <Pencil size={14} /> Edit
          </button>
        )}
      </div>
      {error && (
        <div role="alert" className="mt-4 px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium break-words">{error}</div>
      )}
    </div>
  );
}
