import { useEffect, useRef, useState } from 'react';
import {
  Camera, Check, CircleAlert, CircleCheck, CopyCheck, FileText, ImagePlus, Loader2, Save, ScanLine, ScanText, Search,
  ShieldCheck, Trash2, UserX, X,
} from 'lucide-react';
import { customerApi, type DuesPhotoLine, type OpeningDuesSaved } from '../services/customerApi';
import CustomerPickerModal from './CustomerPickerModal';
import { formatRs, primaryBtn, savePrintLook, shownError } from './OrderShared';
import { rs } from '../lib/payments';
import { shrinkPhoto } from '../lib/image';
import { canTakePhoto } from '../lib/camera';
import { IMPORT_WAIT_SECONDS, importProgressText, importResult, type ImportJob } from '../lib/importJob';
import { DOCUMENT_FILES, acceptsFile } from '../services/importApi';
import { useToast } from '../context/ToastContext';
import { ownColumns, useSavedColumns } from '../lib/columns';
import { OwnColumnCell } from './ListColumns';

/**
 * Import Dues (Customers page): dues bill by bill from photos of the paper dues register, a
 * khata page or paper bills. Two steps in one dialog (owner, 3 Nov 2026, as Products' import):
 * 1. Choose photos (up to 10, 10 MB each), or PDF, Excel or CSV files of the same register.
 * 2. Check what we read: lines matched to customers (edit or remove them), and lines we couldn't
 *    read or match (pick the customer and type it, or skip it). Nothing is saved before Save;
 *    Save closes the dialog and a message says what was saved, already there and not added.
 * The server reads each photo with the vision model and matches names; see OpeningDueService.
 * Each saved line becomes an opening due on the customer, never a sale. Nobody types a bill
 * number (decided 28 Oct 2026): the server numbers each one (OD-02-09-26-0001), and a number the
 * photo shows is kept as a note ("Written as 142").
 */

const MAX_PHOTOS = 10;
const MAX_BYTES = 10 * 1024 * 1024;
const PHOTO_TYPES = /^image\/(jpeg|png|webp|heic|heif)$/;
const PHOTO_NAMES = /\.(jpe?g|png|webp|heic|heif)$/i;
/** A photo (shrunk and shown as a thumbnail), not a PDF, Excel or CSV file (sent as it is). */
const isPhoto = (file: File) => PHOTO_TYPES.test(file.type) || PHOTO_NAMES.test(file.name);
/** Long side of the photo sent: handwriting stays readable and the upload small on mobile data. */
const READ_SIZE = 2400;
/** Photos read at the same time: each reading takes seconds at the AI, so a few go together. */
const READ_AT_ONCE = 3;

type Step = 'choose' | 'reading' | 'check' | 'saving';

interface Photo {
  file: File;
  /** The thumbnail's object URL; null for a PDF, Excel or CSV file. */
  url: string | null;
}

type RowState = 'matched' | 'open' | 'skipped' | 'removed' | 'already';

interface Row {
  key: string;
  /** Photo (from 1) and line (from 1) it came from; null for a line typed by hand. */
  photo: number | null;
  line: number | null;
  written: string | null;
  seen: string | null;
  readable: boolean;
  mobile: string | null;
  customerId: number | null;
  matchedBy: 'MOBILE' | 'NAME' | 'YOU' | null;
  suggestions: DuesPhotoLine['suggestions'];
  /** The bill number the photo shows: a note, sent back with the line, never typed. */
  writtenRef: string | null;
  /** Already in Munim: the number of the opening due it repeats, and its amount there. */
  alreadyAs: string | null;
  alreadyAmount: number | null;
  /** The paper shows it paid, in full or in part: it waits for the owner, never added by itself. */
  markedPaid: boolean;
  date: string;
  dateText: string | null;
  amount: string;
  source: 'PHOTO' | 'TYPED';
  state: RowState;
  /** The firm's own Customers columns' values read off the line, by column key (owner, 22 Nov 2026). */
  own?: Record<string, string>;
}

const today = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

const amountOf = (r: Row) => Number(r.amount);
const rowOk = (r: Row) => amountOf(r) > 0 && (!r.date || r.date <= today());
const from = (r: Row) => (r.photo != null ? `photo ${r.photo}, line ${r.line}` : 'typed by hand');

const HEIC_REFUSED = "This HEIC photo can't be opened here. Save it as JPG and choose it again.";
const isHeic = (file: File) => /hei[cf]/i.test(file.type) || /\.hei[cf]$/i.test(file.name);

/**
 * Whether this browser can open the photo. Desktop Chrome can't open HEIC (iPhone photos): such a
 * photo is refused as it's chosen, never shown as a broken thumbnail and refused only at Read.
 */
async function opens(file: File): Promise<boolean> {
  try {
    const bitmap = await createImageBitmap(file);
    bitmap.close();
    return true;
  } catch {
    return false;
  }
}

/**
 * Shrinks a phone photo to READ_SIZE as a JPG (lib/image); a photo the browser can't open goes as it
 * is (HEIC there is refused). A PDF, Excel or CSV file goes as it is.
 */
async function photoForReading(file: File): Promise<File> {
  if (!isPhoto(file)) return file;
  const shrunk = await shrinkPhoto(file, READ_SIZE);
  if (shrunk) return shrunk;
  if (isHeic(file)) throw new Error(HEIC_REFUSED);
  return file;
}

export default function ImportDuesDialog({ onClose, onSaved }: {
  onClose: () => void;
  onSaved: () => void;
}) {
  const { showToast } = useToast();
  const [step, setStep] = useState<Step>('choose');
  const [photos, setPhotos] = useState<Photo[]>([]);
  const [chooseError, setChooseError] = useState<string | null>(null);
  // Photos read so far, and the ones being read now.
  const [progress, setProgress] = useState(0);
  const [readingNow, setReadingNow] = useState<number[]>([]);
  const [photoErrors, setPhotoErrors] = useState<{ name: string; error: string }[]>([]);
  const [rows, setRows] = useState<Row[]>([]);
  const [pickingFor, setPickingFor] = useState<string | null>(null);
  const [saveError, setSaveError] = useState<string | null>(null);
  /** How far a long save has got, once the server says it's still going (lib/importJob). */
  const [saveJob, setSaveJob] = useState<ImportJob | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  // Take photo (phones and tablets): the rear camera, a page at a time, added like chosen photos.
  const cameraInput = useRef<HTMLInputElement>(null);
  const camera = canTakePhoto();
  const keySeq = useRef(0);
  const urls = useRef<string[]>([]);
  const busy = step === 'reading' || step === 'saving';

  // Thumbnails are object URLs: let them go with the dialog.
  useEffect(() => () => { urls.current.forEach((u) => URL.revokeObjectURL(u)); }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !busy && !pickingFor) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [busy, pickingFor, onClose]);

  // The customers the lines name, as the server matched or suggested them, or as picked: the firm's
  // whole list is never read (the server matches the lines against it).
  const [known, setKnown] = useState<Map<number, { name: string; phone: string | null }>>(() => new Map());
  const learn = (list: { id: number; name: string; phone: string | null }[]) => setKnown((m) => {
    const next = new Map(m);
    for (const c of list) next.set(c.id, { name: c.name, phone: c.phone });
    return next;
  });
  const nameOf = (id: number | null) => (id != null ? known.get(id)?.name ?? `Customer ${id}` : '');
  const nextKey = () => `r${++keySeq.current}`;
  const update = (key: string, patch: Partial<Row>) => setRows((list) => list.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  // The firm's own Customers columns (owner, 22 Nov 2026): read from the photos, checked per customer here,
  // saved on the customer; an empty cell keeps the customer's own value.
  const savedColumns = useSavedColumns();
  const ownCols = ownColumns(savedColumns?.customers);
  /** A customer's value for column `key`: its latest line's that has one (the latest wins, as when saved). */
  const ownOf = (list: Row[], key: string) => [...list].reverse().find((r) => r.own?.[key]?.trim())?.own?.[key] ?? '';
  /** Sets column `key` on every line of a customer, so the value saved is the one shown. */
  const setOwn = (list: Row[], key: string, v: string) => {
    const keys = new Set(list.map((r) => r.key));
    setRows((rs) => rs.map((r) => (keys.has(r.key) ? { ...r, own: { ...(r.own ?? {}), [key]: v } } : r)));
  };

  // ── Step 1: choose photos

  const addPhotos = async (list: FileList | null) => {
    if (!list) return;
    const files = Array.from(list);
    if (fileInput.current) fileInput.current.value = '';
    if (cameraInput.current) cameraInput.current.value = '';
    const problems: string[] = [];
    const next = [...photos];
    for (const file of files) {
      if (!isPhoto(file) && !acceptsFile(file, DOCUMENT_FILES)) { problems.push(`${file.name} isn't a photo (JPG, PNG, HEIC), a PDF, or an Excel or CSV file.`); continue; }
      if (file.size > MAX_BYTES) { problems.push(`${file.name} is over 10 MB.`); continue; }
      if (next.length >= MAX_PHOTOS) { problems.push(`Up to ${MAX_PHOTOS} photos or files at a time.`); break; }
      // Opened here or not at all (see opens): Reading would refuse it anyway.
      if (isHeic(file) && !(await opens(file))) { problems.push(`${file.name}: ${HEIC_REFUSED}`); continue; }
      const url = isPhoto(file) ? URL.createObjectURL(file) : null;
      if (url) urls.current.push(url);
      next.push({ file, url });
    }
    setPhotos(next);
    setChooseError(problems.length ? problems.join(' ') : null);
  };

  const removePhoto = (i: number) => setPhotos((ps) => ps.filter((_, j) => j !== i));

  // ── Step 2: read them, one request per photo (each stays under the upload limit), READ_AT_ONCE
  // at a time; lines and problems are listed in photo order whichever answers first.

  const readPhotos = async () => {
    setStep('reading');
    setPhotoErrors([]);
    setProgress(0);
    const read: { lines: DuesPhotoLine[]; error: string | null }[] = new Array(photos.length);
    let next = 0;
    let done = 0;
    const reader = async () => {
      while (next < photos.length) {
        const i = next++;
        const { file } = photos[i];
        setReadingNow((now) => [...now, i]);
        try {
          const res = await customerApi.readDuesPhoto(await photoForReading(file));
          read[i] = { lines: res.data.lines, error: res.data.photos[0]?.error ?? null };
        } catch (e) {
          read[i] = { lines: [], error: shownError(e, "It couldn't be read just now.") };
        }
        setReadingNow((now) => now.filter((n) => n !== i));
        setProgress(++done);
      }
    };
    await Promise.all(Array.from({ length: Math.min(READ_AT_ONCE, photos.length) }, reader));
    const lines: { photo: number; l: DuesPhotoLine }[] = [];
    const errors: { name: string; error: string }[] = [];
    read.forEach((r, i) => {
      if (r.error) errors.push({ name: `Photo ${i + 1} (${photos[i].file.name})`, error: r.error });
      r.lines.forEach((l) => lines.push({ photo: i + 1, l }));
    });
    setPhotoErrors(errors);
    learn(lines.flatMap(({ l }) => [
      ...(l.customerId != null && l.customerName != null ? [{ id: l.customerId, name: l.customerName, phone: l.customerPhone }] : []),
      ...l.suggestions,
    ]));
    setRows(lines.map(({ photo, l }) => ({
      key: nextKey(),
      photo,
      line: l.line,
      written: l.name,
      seen: l.text,
      readable: l.readable,
      mobile: l.mobile,
      customerId: l.customerId,
      matchedBy: l.matchedBy,
      suggestions: l.suggestions,
      writtenRef: l.writtenRef,
      alreadyAs: l.alreadyAs,
      alreadyAmount: l.alreadyAmount ?? null,
      markedPaid: l.markedPaid,
      date: l.date ?? '',
      dateText: l.dateText,
      amount: l.amount != null ? String(l.amount) : '',
      source: 'PHOTO',
      ...(l.own && Object.keys(l.own).length ? { own: { ...l.own } } : {}),
      state: l.alreadyThere ? 'already' : l.customerId != null && l.readable && !l.markedPaid ? 'matched' : 'open',
    })));
    setStep('check');
  };

  const addByHand = () => setRows((list) => [...list, {
    key: nextKey(), photo: null, line: null, written: null, seen: null, readable: true, mobile: null, customerId: null,
    matchedBy: null, suggestions: [], writtenRef: null, alreadyAs: null, alreadyAmount: null, markedPaid: false, date: '', dateText: null, amount: '', source: 'TYPED', state: 'open',
  }]);

  // ── Step 3: save

  const matched = rows.filter((r) => r.state === 'matched');
  const needYou = rows.filter((r) => r.state === 'open');
  const already = rows.filter((r) => r.state === 'already');
  const skipped = rows.filter((r) => r.state === 'skipped' || r.state === 'removed');
  const bad = matched.filter((r) => !rowOk(r)).length;
  const total = matched.reduce((s, r) => s + (amountOf(r) || 0), 0);
  const groups = new Map<number, Row[]>();
  for (const r of matched) groups.set(r.customerId!, [...(groups.get(r.customerId!) ?? []), r]);

  const save = async () => {
    if (matched.length === 0 || bad > 0) return;
    setStep('saving');
    setSaveError(null);
    setSaveJob(null);
    try {
      const saved = await importResult(await customerApi.saveOpeningDues(matched.map((r) => ({
        customerId: r.customerId!,
        writtenRef: r.writtenRef,
        billDate: r.date || null,
        amount: amountOf(r),
        source: r.source,
        ...(r.own && Object.values(r.own).some((v) => v.trim()) ? { own: r.own } : {}),
      })), IMPORT_WAIT_SECONDS), 'DUES', setSaveJob, { keep: false }) as OpeningDuesSaved;
      // What the photos had that isn't saved: lines not matched, skipped or removed (a line
      // typed by hand and then left out wasn't on the paper).
      const notAdded = [...needYou, ...skipped].filter((r) => r.photo != null).length;
      const alreadyThere = already.length + saved.alreadyThere.length;
      showToast(
        `Saved ${saved.added} bill${saved.added === 1 ? '' : 's'} (${formatRs(saved.amount)})`
          + (alreadyThere > 0 ? ` · ${alreadyThere} already in Munim` : '')
          + (notAdded > 0 ? ` · ${notAdded} not added` : ''),
        'success',
      );
      onSaved();
      onClose();
    } catch (e) {
      // A save that failed on the server after answering says why in its own words (lib/importJob).
      setSaveError(shownError(e, "The dues couldn't be saved. Try again."));
      setStep('check');
    }
  };

  // ── Layout

  const wide = step === 'check' || step === 'saving';
  const subtitle = {
    choose: 'Photos of your dues register or paper bills. We read each line: customer, date and amount.',
    reading: 'Reading your photos…',
    check: 'Check what we read before saving. Fix any line, or remove it. Munim numbers each bill when you save.',
    saving: 'Saving…',
  }[step];
  const stepNo = step === 'choose' || step === 'reading' ? 0 : 1;

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Import Dues"
      className="fixed inset-0 bg-black/40 backdrop-blur-sm flex items-center justify-center z-50 p-4 overflow-y-auto"
    >
      <div className={`bg-white rounded-2xl shadow-2xl w-full my-auto max-h-[calc(100vh-2rem)] flex flex-col ${wide ? 'max-w-5xl' : 'max-w-2xl'}`}>
        {/* Header */}
        <div className="px-5 sm:px-7 pt-5 sm:pt-6 pb-4 border-b border-outline-variant/40">
          <div className="flex items-start justify-between gap-3">
            <div>
              <h3 className="text-xl font-extrabold text-on-surface tracking-tight">Import Dues</h3>
              <p className="text-sm text-on-surface-variant mt-1">{subtitle}</p>
            </div>
            <button type="button" onClick={onClose} disabled={busy} aria-label="Close" className="text-outline hover:text-on-surface disabled:opacity-40">
              <X size={20} />
            </button>
          </div>
          <ol className="flex flex-wrap items-center gap-2 mt-4 text-sm">
            {['Choose photos', 'Check and save'].map((label, i) => (
              <li key={label} className="flex items-center gap-2">
                {i > 0 && <span className="w-8 h-px bg-outline-variant hidden sm:block" />}
                <span className={`w-5 h-5 rounded-full flex items-center justify-center text-[11px] font-bold ${
                  i <= stepNo ? 'bg-primary text-white' : 'bg-surface-container-high text-on-surface-variant'
                }`}>
                  {i < stepNo ? <Check size={12} /> : i + 1}
                </span>
                <span className={i === stepNo ? 'font-semibold text-primary' : 'text-on-surface-variant'}>{label}</span>
              </li>
            ))}
          </ol>
        </div>

        {/* Body */}
        <div className="flex-1 overflow-y-auto px-5 sm:px-7 py-5">
          {(step === 'choose' || step === 'reading') && (
            <ChoosePhotos
              photos={photos}
              reading={step === 'reading'}
              readingNow={readingNow}
              error={chooseError}
              onChoose={() => fileInput.current?.click()}
              onTakePhoto={camera ? () => cameraInput.current?.click() : undefined}
              onRemove={removePhoto}
            />
          )}
          <input
            ref={fileInput}
            type="file"
            multiple
            accept={`image/jpeg,image/png,image/webp,image/heic,image/heif,${DOCUMENT_FILES}`}
            onChange={(e) => { void addPhotos(e.target.files); }}
            className="hidden"
            aria-label="Choose photos"
          />
          {/* accept is image/* here: the app opens the camera only for that (MunimPlugin.kt), and
              addPhotos checks the type as for chosen photos. */}
          {camera && (
            <input
              ref={cameraInput}
              type="file"
              accept="image/*"
              capture="environment"
              onChange={(e) => { void addPhotos(e.target.files); }}
              className="hidden"
              aria-label="Take photo"
              data-testid="dues-camera-input"
            />
          )}

          {(step === 'check' || step === 'saving') && (
            <div className="space-y-5">
              <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
                <Tile label="Read" value={`${rows.filter((r) => r.photo != null).length} lines`} sub={`from ${photos.length} photo${photos.length === 1 ? '' : 's'}`} />
                <Tile label="Matched" value={`${groups.size} customer${groups.size === 1 ? '' : 's'}`} sub={`${matched.length} bill${matched.length === 1 ? '' : 's'} · ${rs(total)}`} />
                <Tile label="Need you" value={`${needYou.length} line${needYou.length === 1 ? '' : 's'}`} sub="couldn't read or match" hot={needYou.length > 0} />
                <Tile label="Already there" value={`${already.length} bill${already.length === 1 ? '' : 's'}`} sub="won't be added again" />
              </div>

              {photoErrors.length > 0 && (
                <div className="rounded-xl bg-red-50 px-4 py-3 text-sm text-red-700 space-y-1" role="alert">
                  {photoErrors.map((p) => (
                    <div key={p.name} className="flex gap-2"><CircleAlert size={16} className="shrink-0 mt-0.5" /><span><b>{p.name}</b> couldn't be read: {p.error}</span></div>
                  ))}
                </div>
              )}

              <div className="grid lg:grid-cols-2 gap-5 items-start">
                {/* Read and matched */}
                <section aria-label="Read and matched">
                  <div className="flex items-baseline justify-between gap-3 mb-2">
                    <h4 className="text-base font-bold text-on-surface">Read and matched</h4>
                    <span className="text-sm text-on-surface-variant">{groups.size} customer{groups.size === 1 ? '' : 's'} · {rs(total)}</span>
                  </div>
                  {groups.size === 0 && <div className="rounded-2xl border border-outline-variant/50 px-4 py-6 text-center text-sm text-outline">Nothing matched yet.</div>}
                  <div className="space-y-3">
                    {[...groups.entries()].map(([id, list]) => {
                      const c = known.get(id);
                      const ways = [...new Set(list.map((r) => r.matchedBy))];
                      const matchedOn = ways.filter((w) => w === 'MOBILE' || w === 'NAME').map((w) => (w === 'MOBILE' ? 'mobile' : 'name'));
                      const by = [matchedOn.length ? `matched by ${matchedOn.join(' and ')}` : '', ways.includes('YOU') ? 'you picked' : '']
                        .filter(Boolean).join(', ');
                      return (
                        <div key={id} className="rounded-2xl border border-outline-variant/50 p-4" data-testid="dues-group">
                          <div className="flex items-start justify-between gap-3 mb-3">
                            <div className="flex gap-2 min-w-0">
                              <CircleCheck size={17} className="text-emerald-600 shrink-0 mt-0.5" />
                              <div className="min-w-0">
                                <div className="text-sm font-bold text-on-surface truncate">{nameOf(id)}</div>
                                <div className="text-xs text-on-surface-variant">{c?.phone ?? 'No phone'} · {by}</div>
                              </div>
                            </div>
                            <div className="text-right shrink-0">
                              <div className="text-xs text-on-surface-variant">{list.length} bill{list.length === 1 ? '' : 's'}</div>
                              <div className="text-base font-extrabold text-on-surface">{rs(list.reduce((s, r) => s + (amountOf(r) || 0), 0))}</div>
                            </div>
                          </div>
                          {ownCols.length > 0 && (
                            // The firm's own columns, as read from the photo (owner, 22 Nov 2026): by kind; empty keeps the customer's.
                            <div className="grid grid-cols-2 sm:grid-cols-3 gap-2 mb-3" data-testid="dues-group-own">
                              {ownCols.map((c) => {
                                const key = c.key as string;
                                return (
                                  <div key={key} className="min-w-0">
                                    <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-1 truncate">{c.name}</div>
                                    <OwnColumnCell def={c} value={ownOf(list, key)} onChange={(v) => setOwn(list, key, v)}
                                      ariaLabel={`${c.name ?? ''}, ${nameOf(id)}`} className={field} testId={`dues-own-${key}-${id}`} />
                                  </div>
                                );
                              })}
                            </div>
                          )}
                          {/* On a phone the date takes a row of its own, under the amount, so its year shows. */}
                          <div className={`${lineGrid} text-[11px] font-semibold text-outline uppercase tracking-[0.05em] mb-1`}>
                            <span className="hidden sm:block">Date</span><span className="text-right">Amount</span><span className="w-7" />
                          </div>
                          {list.map((r) => (
                            <div key={r.key} className="mb-2">
                              <div className={`${lineGrid} items-center`}>
                                <input aria-label="Date" type="date" max={today()} value={r.date} onChange={(e) => update(r.key, { date: e.target.value })} className={`${field} ${dateCell} ${r.date && r.date > today() ? 'ring-2 ring-red-300' : ''}`} />
                                <input aria-label="Amount" type="number" inputMode="decimal" min={0} step="0.01" value={r.amount} onChange={(e) => update(r.key, { amount: e.target.value })} className={`${field} text-right ${amountOf(r) > 0 ? '' : 'ring-2 ring-red-300'}`} />
                                <button type="button" aria-label="Remove" title="Remove this line" onClick={() => update(r.key, { state: 'removed' })} className="w-7 h-7 rounded-lg flex items-center justify-center text-on-surface-variant hover:bg-surface-container-high">
                                  <Trash2 size={14} />
                                </button>
                              </div>
                              {(r.writtenRef || !r.date) && (
                                <div className="text-[11px] text-on-surface-variant mt-1">
                                  {r.writtenRef && `Written as ${r.writtenRef}${r.date ? '' : ' · '}`}
                                  {!r.date && `${r.dateText ? `Written "${r.dateText}", not a date we could read: ` : 'No date on the photo: '}counts as the oldest due`}
                                </div>
                              )}
                            </div>
                          ))}
                        </div>
                      );
                    })}
                  </div>
                </section>

                {/* Couldn't read or match */}
                <section aria-label="Couldn't read or match">
                  <div className="flex items-baseline justify-between gap-3 mb-2">
                    <h4 className={`text-base font-bold ${needYou.length ? 'text-primary' : 'text-on-surface'}`}>Couldn't read or match ({needYou.length})</h4>
                    <span className="text-sm text-on-surface-variant">Add by hand or skip</span>
                  </div>
                  <div className="space-y-3">
                    {needYou.map((r) => (
                      <NeedsYou
                        key={r.key}
                        row={r}
                        customerName={nameOf(r.customerId)}
                        onChange={(patch) => update(r.key, patch)}
                        onPick={() => setPickingFor(r.key)}
                      />
                    ))}
                    {already.length > 0 && (
                      <div className="rounded-2xl border border-outline-variant/50 px-4 py-3" data-testid="dues-already">
                        <div className="flex items-center gap-2 text-sm font-bold text-on-surface"><CopyCheck size={16} className="text-outline" />Already in Munim</div>
                        {already.map((r) => (
                          <div key={r.key} className="text-xs text-on-surface-variant mt-1">
                            {nameOf(r.customerId)} · {r.writtenRef ? `written as ${r.writtenRef} · ` : ''}{rs(r.alreadyAmount ?? amountOf(r))} was imported before
                            {r.alreadyAs ? ` as ${r.alreadyAs}` : ''}, so it won't be added twice.
                            {r.alreadyAmount != null && r.alreadyAmount !== amountOf(r) && ` This photo reads ${rs(amountOf(r))}: if that's right, correct the amount on the customer.`}
                            {' '}<span className="text-outline">({from(r)})</span>
                          </div>
                        ))}
                      </div>
                    )}
                    {skipped.length > 0 && (
                      <div className="rounded-2xl bg-surface-container-low px-4 py-3">
                        <div className="text-sm font-semibold text-on-surface">Left out ({skipped.length})</div>
                        {skipped.map((r) => (
                          <div key={r.key} className="flex items-center justify-between gap-3 text-xs text-on-surface-variant mt-1">
                            <span className="min-w-0 truncate">{describeRow(r, nameOf(r.customerId))}</span>
                            <button type="button" className="shrink-0 font-semibold text-primary hover:underline"
                              onClick={() => update(r.key, { state: r.state === 'removed' ? 'matched' : 'open' })}>Undo</button>
                          </div>
                        ))}
                      </div>
                    )}
                    <button type="button" onClick={addByHand}
                      className="w-full rounded-2xl border-2 border-dashed border-[#e9bfa8] py-3 text-sm font-semibold text-on-surface hover:bg-primary-container/10">
                      + Add a line by hand
                    </button>
                  </div>
                </section>
              </div>
              {saveError && <div className="rounded-xl bg-red-50 px-4 py-3 text-sm text-red-700" role="alert">{saveError}</div>}
            </div>
          )}

        </div>

        {/* Footer */}
        <div className="px-5 sm:px-7 py-4 border-t border-outline-variant/40 bg-surface-container-low/60 rounded-b-2xl flex flex-wrap items-center justify-between gap-3">
          {(step === 'choose' || step === 'reading') && (
            <>
              <span className="flex items-center gap-2 text-sm text-on-surface-variant"><ShieldCheck size={16} />Nothing is saved until you check and press Save.</span>
              <div className="flex items-center gap-2 ml-auto">
                <button type="button" onClick={onClose} disabled={busy} style={{ ...savePrintLook, borderColor: '#c9c4b1' }}>Cancel</button>
                <button type="button" onClick={readPhotos} disabled={photos.length === 0 || busy} className={primaryBtn}>
                  {step === 'reading' ? <Loader2 size={15} className="animate-spin" /> : <ScanText size={15} />}
                  {step === 'reading' ? `Reading photos… ${progress} of ${photos.length} done`
                    : photos.length === 0 ? 'Read photos'
                      : `Read ${photos.length} ${photos.every((p) => p.url) ? 'photo' : 'file'}${photos.length === 1 ? '' : 's'}`}
                </button>
              </div>
            </>
          )}
          {(step === 'check' || step === 'saving') && (
            <>
              <span className="text-sm text-on-surface-variant" data-testid="dues-summary">
                Saving adds <b className="text-on-surface">{matched.length} bill{matched.length === 1 ? '' : 's'}</b> ({rs(total)}) to{' '}
                <b className="text-on-surface">{groups.size} customer{groups.size === 1 ? '' : 's'}</b>.
                {needYou.length > 0 && ` ${needYou.length} line${needYou.length === 1 ? '' : 's'} still need${needYou.length === 1 ? 's' : ''} you.`}
                {bad > 0 && <span className="text-red-700"> Fix the amount or date on {bad} line{bad === 1 ? '' : 's'}.</span>}
              </span>
              <div className="flex items-center gap-2 ml-auto">
                <button type="button" onClick={() => setStep('choose')} disabled={busy} style={{ ...savePrintLook, borderColor: '#c9c4b1' }}>Back</button>
                <button type="button" onClick={save} disabled={busy || matched.length === 0 || bad > 0} className={primaryBtn}>
                  {step === 'saving' ? <Loader2 size={15} className="animate-spin" /> : <Save size={15} />}
                  {step === 'saving' && saveJob ? importProgressText(saveJob, 'Saving')
                    : `Save ${matched.length} bill${matched.length === 1 ? '' : 's'}`}
                </button>
              </div>
            </>
          )}
        </div>
      </div>

      <CustomerPickerModal
        open={pickingFor != null}
        selectedId={rows.find((r) => r.key === pickingFor)?.customerId ?? null}
        hideWalkIn
        onSelect={(c) => {
          if (!pickingFor || !c) return;
          learn([c]);
          update(pickingFor, { customerId: c.id });
        }}
        onClose={() => setPickingFor(null)}
      />
    </div>
  );
}

const field = 'w-full min-w-0 px-3 py-2 bg-surface-container-low rounded-lg text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
/** A matched bill's row: date, amount, remove; on a phone the date goes under the rest (see dateCell). */
const lineGrid = 'grid grid-cols-[minmax(0,1fr)_auto] sm:grid-cols-[1.2fr_1fr_auto] gap-2';
/** A date box: a row of its own on a phone (a narrow one cuts off the year), in line from sm up. */
const dateCell = 'order-last col-span-2 sm:order-none sm:col-span-1';

function Tile({ label, value, sub, hot = false }: { label: string; value: string; sub: string; hot?: boolean }) {
  return (
    <div className={`rounded-2xl px-4 py-3 ${hot ? 'bg-primary-container/30' : 'bg-surface-container-low'}`}>
      <div className={`text-[11px] font-semibold uppercase tracking-[0.05em] ${hot ? 'text-primary' : 'text-outline'}`}>{label}</div>
      <div className={`text-lg font-extrabold ${hot ? 'text-primary' : 'text-on-surface'}`}>{value}</div>
      <div className="text-xs text-on-surface-variant">{sub}</div>
    </div>
  );
}

function ChoosePhotos({ photos, reading, readingNow, error, onChoose, onTakePhoto, onRemove }: {
  photos: Photo[]; reading: boolean; readingNow: number[]; error: string | null; onChoose: () => void;
  /** Phones and tablets only: Take photo, again for each next page. */
  onTakePhoto?: () => void;
  onRemove: (i: number) => void;
}) {
  const full = reading || photos.length >= MAX_PHOTOS;
  return (
    <div className="space-y-4">
      <div className="rounded-2xl border-2 border-dashed border-[#e9bfa8] bg-surface-container-low/60 px-5 py-8 text-center">
        <div className="w-12 h-12 rounded-full bg-primary-container/40 text-primary flex items-center justify-center mx-auto mb-3"><Camera size={20} /></div>
        <div className="text-base font-bold text-on-surface">Take photos or choose them</div>
        <div className="text-sm text-on-surface-variant mt-1">Photos (JPG, PNG, HEIC), PDF, Excel or CSV · up to 10, 10 MB each · one page per photo works best</div>
        {onTakePhoto ? (
          <div className="flex flex-wrap items-center justify-center gap-2" style={{ marginTop: 16 }}>
            <button type="button" onClick={onTakePhoto} disabled={full} style={savePrintLook} className="disabled:opacity-50" data-testid="dues-camera">
              <Camera size={15} />Take photo
            </button>
            <button type="button" onClick={onChoose} disabled={full} style={savePrintLook} className="disabled:opacity-50">
              <ImagePlus size={15} />Choose from gallery
            </button>
          </div>
        ) : (
          <button type="button" onClick={onChoose} disabled={full} style={{ ...savePrintLook, marginTop: 16 }} className="disabled:opacity-50">
            <ImagePlus size={15} />Choose photos or files
          </button>
        )}
      </div>
      {error && <div className="rounded-xl bg-red-50 px-4 py-2.5 text-sm text-red-700" role="alert">{error}</div>}
      {photos.length > 0 && (
        <div className="grid grid-cols-2 sm:grid-cols-3 gap-3">
          {photos.map((p, i) => (
            <div key={p.url ?? `${i}-${p.file.name}`} className={`rounded-xl border border-outline-variant/50 overflow-hidden ${reading && readingNow.includes(i) ? 'ring-2 ring-primary/40' : ''}`}>
              {p.url ? (
                <img src={p.url} alt={p.file.name} className="w-full h-32 object-cover bg-surface-container-low" />
              ) : (
                <div className="w-full h-32 bg-surface-container-low flex flex-col items-center justify-center gap-1 text-outline" data-testid="dues-file-tile">
                  <FileText size={28} />
                  <span className="text-[11px] font-semibold uppercase">{p.file.name.split('.').pop()}</span>
                </div>
              )}
              <div className="flex items-center justify-between gap-2 px-3 py-2">
                <span className="text-sm text-on-surface truncate">{p.file.name}</span>
                <button type="button" onClick={() => onRemove(i)} disabled={reading} aria-label={`Remove ${p.file.name}`} className="text-outline hover:text-on-surface disabled:opacity-40"><X size={14} /></button>
              </div>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

function describeRow(r: Row, customer: string) {
  const what = r.written ? `"${r.written}"` : r.seen ? `"${r.seen}"` : customer || 'A line typed by hand';
  const amount = Number(r.amount) > 0 ? ` · ${rs(Number(r.amount))}` : '';
  return `${what}${amount} (${from(r)})`;
}

function NeedsYou({ row: r, customerName, onChange, onPick }: {
  row: Row; customerName: string; onChange: (patch: Partial<Row>) => void; onPick: () => void;
}) {
  const typed = r.photo == null;
  const canAdd = r.customerId != null && Number(r.amount) > 0 && (!r.date || r.date <= today());
  return (
    <div className="rounded-2xl border border-[#e9bfa8] bg-primary-container/10 px-4 py-3" data-testid="dues-needs-you">
      <div className="flex flex-wrap items-baseline gap-x-2 text-sm">
        {typed ? (
          <span className="font-bold text-on-surface">A line typed by hand</span>
        ) : r.readable && r.written ? (
          <span className="flex items-center gap-1.5 font-bold text-on-surface">
            {r.markedPaid ? <CircleAlert size={15} className="text-primary" /> : <UserX size={15} className="text-primary" />}
            "{r.written}"{Number(r.amount) > 0 && ` · ${rs(Number(r.amount))}`}
          </span>
        ) : (
          <span className="flex items-center gap-1.5 font-bold text-on-surface"><ScanLine size={15} className="text-primary" />Couldn't read</span>
        )}
        {!typed && <span className="text-xs text-outline">{from(r)}</span>}
      </div>
      {!typed && r.markedPaid && (
        <div className="text-xs font-semibold text-primary mt-1">
          The paper shows this paid (a tick, जमा or &quot;paid&quot;). Add it only if money is still owed, with the amount still owed.
        </div>
      )}
      {!typed && (!r.readable || !r.written || r.markedPaid) && r.seen && (
        <div className="text-xs text-on-surface-variant mt-1">We saw: <code className="bg-surface-container-low px-1.5 py-0.5 rounded">"{r.seen}"</code></div>
      )}
      {!typed && r.writtenRef && <div className="text-xs text-on-surface-variant mt-1">Written as {r.writtenRef}</div>}
      {/* A line marked paid that was matched to a customer only waits for the owner's check. */}
      {!typed && r.readable && r.written && !(r.markedPaid && r.matchedBy != null) && (
        <div className="text-xs text-on-surface-variant mt-1">
          {r.mobile ? `No customer has the mobile ${r.mobile}.` : 'No customer with this name.'}
          {r.suggestions.length > 0 && (
            <> Did you mean{' '}
              {r.suggestions.map((s, i) => (
                <span key={s.id}>
                  {i > 0 && (i === r.suggestions.length - 1 ? ' or ' : ', ')}
                  <button type="button" className="underline font-semibold text-on-surface" onClick={() => onChange({ customerId: s.id })}>{s.name}</button>
                </span>
              ))}?
            </>
          )}
        </div>
      )}
      {/* Customer, then date and amount (each a row of its own on a phone, so the date's year shows). */}
      <div className="grid grid-cols-2 gap-2 mt-2.5">
        <button type="button" onClick={onPick} aria-label="Pick a customer"
          className={`${field} col-span-2 flex items-center justify-between gap-2 text-left ${r.customerId ? 'font-semibold' : 'text-outline'}`}>
          <span className="truncate">{r.customerId ? customerName : 'Pick a customer'}</span>
          <Search size={13} className="shrink-0 text-outline" />
        </button>
        <input aria-label="Date" type="date" max={today()} value={r.date} onChange={(e) => onChange({ date: e.target.value })} className={`${field} col-span-2 sm:col-span-1`} />
        <input aria-label="Amount" placeholder="Amount" type="number" inputMode="decimal" min={0} step="0.01" value={r.amount} onChange={(e) => onChange({ amount: e.target.value })} className={`${field} col-span-2 sm:col-span-1 text-right`} />
      </div>
      <div className="flex items-center justify-end gap-2 mt-2.5">
        <button type="button" onClick={() => onChange({ state: 'skipped' })} className="px-3 py-1.5 text-sm font-semibold text-on-surface hover:bg-surface-container-high rounded-lg">Skip</button>
        <button type="button" disabled={!canAdd} onClick={() => onChange({ state: 'matched', matchedBy: 'YOU', source: typed ? 'TYPED' : r.readable ? 'PHOTO' : 'TYPED' })}
          className={`${primaryBtn} !px-4 !py-1.5`}>Add</button>
      </div>
    </div>
  );
}
