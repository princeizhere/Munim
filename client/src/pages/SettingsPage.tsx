import { useCallback, useEffect, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { authApi } from '../services/authApi';
import { mediaApi } from '../services/mediaApi';
import PhotoMenu from '../components/PhotoMenu';
import { checkImage, prepareImage } from '../lib/image';
import LogoCropDialog from '../components/LogoCropDialog';
import { roleLabel, PERMISSIONS } from '../lib/permissions';
import { hostOrigin, isMultiHost, webAddress } from '../lib/hosts';
import WarehouseSettings from '../components/WarehouseSettings';
import WhatsAppSettings from '../components/WhatsAppSettings';
import PasswordDialog from '../components/PasswordSettings';
import SettingsSectionHeader from '../components/SettingsSectionHeader';
import type { SelectedFirm, User } from '../types';
import { isAxiosError } from 'axios';
import { shownError } from '../components/OrderShared';
import {
  Camera, Check, ChevronLeft, ChevronRight, Copy, KeyRound, Loader2, MessageCircle, ReceiptText, Store,
  UserRound, Warehouse, type LucideIcon,
} from 'lucide-react';
import Switch from '../components/Switch';
import { SidePanel } from '../components/CustomerPanel';
import { useMediaQuery } from '../hooks/useMediaQuery';
import { warehouseApi } from '../services/warehouseApi';
import { whatsappApi } from '../services/whatsappApi';

const labelClass =
  'block text-[11px] font-semibold text-on-surface-variant uppercase tracking-[0.05em] mb-2';
const inputClass =
  'w-full px-4 py-3 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 transition-shadow';
const cardClass = 'bg-white rounded-2xl border border-outline-variant/30 p-4 sm:p-6 mb-6';
/** The settings menu's cards (a phone's list, a large screen's column). */
const menuCard = 'bg-white rounded-2xl border border-outline-variant/30';
const smallButtonClass =
  'inline-flex items-center gap-1.5 px-3.5 py-3 rounded-xl text-[13px] font-semibold border border-outline-variant/60 bg-white text-on-surface-variant hover:bg-surface-container-low transition-colors disabled:opacity-50 disabled:cursor-not-allowed';

/** Personal fields come from the person; business fields from this tab's firm. */
const personalOf = (u: User | null) => ({
  name: u?.name ?? '',
  email: u?.email ?? '',
  phone: u?.phone ?? '',
});
const businessOf = (f: SelectedFirm | null) => ({
  shopName: f?.name ?? '',
  gstNumber: f?.gstNumber ?? '',
  shopAddress: f?.address ?? '',
  shopPhone: f?.phone ?? '',
});
/** Settings → Bills: what every bill shows and how its total is worked out. */
const billsOf = (f: SelectedFirm | null) => ({
  billTerms: f?.billTerms ?? '',
  // 'on' or 'off' (every field of the form is text, for the changed-check below).
  roundOff: f?.roundOffBills === false ? 'off' : 'on',
  noStock: f?.billWithoutStock === true ? 'on' : 'off',
});
type PersonalForm = ReturnType<typeof personalOf>;
type BusinessForm = ReturnType<typeof businessOf>;
type BillsForm = ReturnType<typeof billsOf>;
/** True when any field of a section's draft differs from what's saved. */
const changed = <T extends Record<string, string>>(draft: T, saved: T) =>
  (Object.keys(draft) as (keyof T)[]).some((k) => draft[k] !== saved[k]);
/** The firm's details as the server saves them all at once: one section's draft, the other's as saved. */
const shopRequest = (b: BusinessForm, bills: BillsForm) => ({
  name: b.shopName, address: b.shopAddress, phone: b.shopPhone, gstNumber: b.gstNumber,
  billTerms: bills.billTerms.trim(), roundOffBills: bills.roundOff !== 'off',
  billWithoutStock: bills.noStock === 'on',
});

/** Longest terms printed on bills. */
const BILL_TERMS_MAX = 500;

/**
 * The owner's settings, by section (owner, 5 Nov 2026): a large screen shows a tile per section with
 * what's set in it, and a tile opens its section in a side panel; a phone shows the list, then the
 * section with Back.
 */
type SectionId = 'business' | 'bills' | 'godowns' | 'whatsapp' | 'account';
interface Section { id: SectionId; group: string; label: string; sub: string; icon: LucideIcon }
/** What's set in the sections that keep their own data, read for the tiles (null while not read). */
interface Summaries { godowns: string | null; whatsapp: string | null }
const NO_SUMMARIES: Summaries = { godowns: null, whatsapp: null };

export default function SettingsPage() {
  const { user, firm, firms, profileFresh, applyProfile, hasPermission } = useAuth();
  const { showToast } = useToast();
  // Business details belong to this tab's firm, and only its owner changes them
  // (the server asks for the Owner role as well as the permission, so does this).
  // They're shown only once this firm's profile has loaded in this tab, so one
  // firm's details can never be shown — or saved — under another.
  const canManageSettings = hasPermission(PERMISSIONS.SETTINGS_MANAGE) && firm?.role === 'OWNER';
  const businessReady = canManageSettings && profileFresh;
  const myRole = firm?.role ?? user?.firms[0]?.role
    ?? (user?.isOwner ? 'OWNER' : user?.accountPermissions.includes(PERMISSIONS.PLATFORM_ADMIN) ? 'SUPER_ADMIN' : undefined);
  // An own role reads by its name ("Delivery Boy").
  const myRoleText = myRole ? ((firm ? firm.roleName : user?.firms[0]?.roleName) || roleLabel(myRole)) : null;
  // On the app's own address (one address per firm) no firm is open, so there's
  // no role to show: personal settings only (Business Details and Warehouses need a firm too).
  const showRole = !!firm || !isMultiHost();
  const [copied, setCopied] = useState(false);

  // The section on screen (?section=bills). On a large screen one always is (Business details first); on a
  // phone none is until one is picked from the list, and Back goes to the list again.
  const [params, setParams] = useSearchParams();
  const wide = useMediaQuery('(min-width: 1024px)');
  const picked0 = params.get('section');
  // What's set in the sections with data of their own, read again each time a section is closed.
  const [summaries, setSummaries] = useState<Summaries>(NO_SUMMARIES);
  const whatsappOn = !!user?.features?.whatsapp;
  const readAgain = picked0 == null;
  useEffect(() => {
    if (!businessReady || !firm || !readAgain) return;
    let live = true;
    const put = (part: Partial<Summaries>) => { if (live) setSummaries((s0) => ({ ...s0, ...part })); };
    warehouseApi.getAll().then((r) => {
      const active = r.data.filter((w) => w.active);
      const main = active.find((w) => w.isDefault);
      put({ godowns: `${active.length} ${active.length === 1 ? 'godown' : 'godowns'}${main ? ` · ${main.name} is the default` : ''}` });
    }).catch(() => {});
    if (whatsappOn) {
      whatsappApi.get().then((r) => {
        const c = r.data.connection;
        put({ whatsapp: !c ? 'Not connected' : c.status === 'CONNECTED' ? `Connected${c.displayNumber ? ` · ${c.displayNumber}` : ''}` : 'Needs reconnecting' });
      }).catch(() => {});
    }
    return () => { live = false; };
  }, [businessReady, firm, readAgain, whatsappOn]);

  const missing = [!firm?.phone && 'phone', !firm?.address && 'address'].filter(Boolean).join(' and ');
  const sections: Section[] = canManageSettings ? [
    {
      id: 'business', group: 'Your firm', label: 'Business details', icon: Store,
      sub: `${firm?.name ?? 'Your firm'}${missing ? ` · ${missing} not set` : firm?.phone ? ` · ${firm.phone}` : ''}`,
    },
    {
      id: 'bills', group: 'Your firm', label: 'Bills', icon: ReceiptText,
      sub: `Round off ${firm?.roundOffBills === false ? 'off' : 'on'} · Terms ${firm?.billTerms ? 'set' : 'not set'}`,
    },
    { id: 'godowns', group: 'Your firm', label: 'Godowns', sub: summaries.godowns ?? 'Where your stock is kept', icon: Warehouse },
    ...(whatsappOn
      ? [{ id: 'whatsapp' as const, group: 'Selling', label: 'WhatsApp', sub: summaries.whatsapp ?? 'Send bills from your own number', icon: MessageCircle }]
      : []),
    {
      id: 'account', group: 'You', label: 'My account', icon: UserRound,
      sub: [user?.name, myRoleText ? myRoleText : null].filter(Boolean).join(' · ') || 'Name, email, password',
    },
  ] : [];
  const picked = sections.find((x) => x.id === picked0)?.id ?? null;
  // Without the firm's settings (staff, or no firm open) there's only the person's own section.
  const shown: SectionId = canManageSettings ? picked ?? 'business' : 'account';
  const open = (id: SectionId) => setParams({ section: id });
  const backToList = () => setParams({});

  const copyWebAddress = async () => {
    if (!firm?.subdomain) return;
    try {
      // With an address per firm, the full link people can open; otherwise the address as shown.
      await navigator.clipboard.writeText(isMultiHost() ? hostOrigin(firm.subdomain) : webAddress(firm.subdomain));
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      showToast("Couldn't copy. Select the address and copy it.", 'error');
    }
  };

  // Profile photo and shop logo upload straight away, whether or not their section is being edited.
  const avatarInput = useRef<HTMLInputElement>(null);
  const logoInput = useRef<HTMLInputElement>(null);
  const [uploading, setUploading] = useState<'avatar' | 'logo' | null>(null);
  // Instagram-style: clicking a picture that exists opens Upload / Remove / Cancel;
  // with no picture yet it goes straight to the file picker.
  const [menu, setMenu] = useState<'avatar' | 'logo' | null>(null);
  const closeMenu = useCallback(() => setMenu(null), []);
  const openPicture = (kind: 'avatar' | 'logo') => {
    if (uploading) return;
    const has = kind === 'avatar' ? !!user?.avatarUrl : !!firm?.logoUrl;
    if (has) setMenu(kind);
    else (kind === 'avatar' ? avatarInput : logoInput).current?.click();
  };

  const errorText = shownError;

  // A logo picked: the Adjust logo window opens on it first (owner, 26 Nov 2026), and saves the square
  // put on the logo (a photo of a logo on paper on a table came out tiny on bills).
  const [cropping, setCropping] = useState<File | null>(null);
  const saveCroppedLogo = async (logo: File) => {
    setUploading('logo');
    try {
      const res = await mediaApi.uploadShopLogo(logo);
      applyProfile(res.data);
      showToast('Shop logo updated', 'success');
      setCropping(null);
    } catch (err) {
      showToast(errorText(err, "Couldn't upload the image"), 'error');
      throw err;
    } finally {
      setUploading(null);
    }
  };

  const onPickImage = (kind: 'avatar' | 'logo') => async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    if (kind === 'logo') {
      try {
        checkImage(file);
        setCropping(file);
      } catch (err) {
        showToast(errorText(err, "Couldn't open the image"), 'error');
      }
      return;
    }
    setUploading(kind);
    try {
      const img = await prepareImage(file, { max: 256, square: true });
      const res = await mediaApi.uploadAvatar(img);
      applyProfile(res.data);
      showToast('Profile photo updated', 'success');
    } catch (err) {
      showToast(errorText(err, "Couldn't upload the image"), 'error');
    } finally {
      setUploading(null);
    }
  };

  const onRemoveImage = async (kind: 'avatar' | 'logo') => {
    setUploading(kind);
    try {
      const res = kind === 'avatar' ? await mediaApi.removeAvatar() : await mediaApi.removeShopLogo();
      applyProfile(res.data);
      showToast(kind === 'avatar' ? 'Profile photo removed' : 'Shop logo removed', 'success');
    } catch (err) {
      showToast(errorText(err, "Couldn't remove the image"), 'error');
    } finally {
      setUploading(null);
    }
  };

  // Each section is changed on its own (2 Nov 2026). Its fields take typing at once, no Edit first
  // (owner, 19 Nov 2026); once one differs from the saved value, Save and Cancel show, and nothing
  // is saved until Save. A section's draft is null until something is typed, so what's shown then is
  // always the saved profile.
  const [personal, setPersonal] = useState<PersonalForm | null>(null);
  const [savingPersonal, setSavingPersonal] = useState(false);
  const [personalError, setPersonalError] = useState('');
  const [business, setBusiness] = useState<BusinessForm | null>(null);
  const [savingBusiness, setSavingBusiness] = useState(false);
  const [businessError, setBusinessError] = useState('');
  const [bills, setBills] = useState<BillsForm | null>(null);
  const [savingBills, setSavingBills] = useState(false);
  const [billsError, setBillsError] = useState('');
  const shownPersonal = personal ?? personalOf(user);
  const shownBusiness = business ?? businessOf(firm);
  const shownBills = bills ?? billsOf(firm);
  // A new email or phone number needs the current password (the email signs in; support's
  // login links go to the phone), so someone at an unattended session can't take the account.
  const [currentPassword, setCurrentPassword] = useState('');
  // Change password: a popup opened from My account, in either mode.
  const [passwordOpen, setPasswordOpen] = useState(false);
  const closePassword = useCallback(() => setPasswordOpen(false), []);
  const contactChanged = !!user && !!personal && (personal.email.trim().toLowerCase() !== (user.email ?? '').trim().toLowerCase()
    || personal.phone.trim() !== (user.phone ?? '').trim());

  // A draft started from the cached profile is dropped once /auth/me answers, and when the person
  // (My account) or this tab's firm (Business details, Bills) changes. Other profile updates (a
  // logo upload, another section's save) leave it alone, so what's being typed is never wiped.
  const personalSource = `${user?.id ?? ''}:${profileFresh}`;
  const [personalFor, setPersonalFor] = useState(personalSource);
  if (personalFor !== personalSource) {
    setPersonalFor(personalSource);
    setPersonal(null);
    setCurrentPassword('');
    setPersonalError('');
  }
  const businessSource = `${firm?.id ?? ''}:${profileFresh}`;
  const [businessFor, setBusinessFor] = useState(businessSource);
  if (businessFor !== businessSource) {
    setBusinessFor(businessSource);
    setBusiness(null);
    setBusinessError('');
    setBills(null);
    setBillsError('');
  }

  const setPersonalField = (field: keyof PersonalForm) => (e: { target: { value: string } }) => {
    setPersonal((p) => ({ ...(p ?? personalOf(user)), [field]: e.target.value }));
    setPersonalError('');
  };
  const setBusinessField = (field: keyof BusinessForm) => (e: { target: { value: string } }) => {
    setBusiness((b) => ({ ...(b ?? businessOf(firm)), [field]: e.target.value }));
    setBusinessError('');
  };
  const setBillsField = (field: keyof BillsForm) => (e: { target: { value: string } }) => {
    setBills((b) => ({ ...(b ?? billsOf(firm)), [field]: e.target.value }));
    setBillsError('');
  };

  /** The server's reason a save failed (the first field it names, else its message), or ours. */
  const saveError = (err: unknown, fallback: string) => {
    const data = isAxiosError<{ error?: string; details?: Record<string, string> }>(err) ? err.response?.data : undefined;
    const firstDetail = data?.details ? Object.values(data.details)[0] : undefined;
    return firstDetail || data?.error || fallback;
  };

  const cancelPersonal = () => {
    setPersonal(null);
    setCurrentPassword('');
    setPersonalError('');
  };

  // My account → Save: PUT /auth/profile, only when something changed.
  const savePersonal = async (e: FormEvent) => {
    e.preventDefault();
    if (!personal || savingPersonal) return;
    if (!personal.name.trim() || !personal.email.trim()) {
      setPersonalError('Name and email are required');
      return;
    }
    if (contactChanged && !currentPassword) {
      setPersonalError('Enter your current password to change your email or phone number');
      return;
    }
    if (!changed(personal, personalOf(user))) {
      cancelPersonal();
      return;
    }
    setSavingPersonal(true);
    setPersonalError('');
    try {
      const res = await authApi.updateProfile({
        name: personal.name, email: personal.email, phone: personal.phone, currentPassword: contactChanged ? currentPassword : undefined,
      });
      applyProfile(res.data);
      cancelPersonal();
      showToast('Personal information saved', 'success');
    } catch (err) {
      // The section stays open with what was typed (a wrong current password, an email already in use…).
      setPersonalError(saveError(err, "Couldn't save your details. Try again."));
    } finally {
      setSavingPersonal(false);
    }
  };

  const cancelBusiness = () => {
    setBusiness(null);
    setBusinessError('');
  };

  // Business details → Save: PUT /shop (with Bills as saved), only when something changed.
  const saveBusiness = async (e: FormEvent) => {
    e.preventDefault();
    if (!business || !firm || savingBusiness) return;
    if (!business.shopName.trim()) {
      setBusinessError('Shop name is required');
      return;
    }
    if (!changed(business, businessOf(firm))) {
      cancelBusiness();
      return;
    }
    // The firm these details are for, fixed now: switching firms while the save runs can't send
    // them to the other firm (the server checks the firm on every request).
    const shopId = firm.id;
    setSavingBusiness(true);
    setBusinessError('');
    try {
      const res = await authApi.updateShop(shopRequest(business, billsOf(firm)), shopId);
      applyProfile(res.data);
      cancelBusiness();
      showToast('Business details saved', 'success');
    } catch (err) {
      // The section stays open with what was typed, to fix and save again.
      setBusinessError(saveError(err, "Couldn't save the business details. Try again."));
    } finally {
      setSavingBusiness(false);
    }
  };

  const cancelBills = () => {
    setBills(null);
    setBillsError('');
  };

  // Bills → Save: PUT /shop (with Business details as saved), only when something changed.
  const saveBills = async (e: FormEvent) => {
    e.preventDefault();
    if (!bills || !firm || savingBills) return;
    if (!changed(bills, billsOf(firm))) {
      cancelBills();
      return;
    }
    const shopId = firm.id;
    setSavingBills(true);
    setBillsError('');
    try {
      const res = await authApi.updateShop(shopRequest(businessOf(firm), bills), shopId);
      applyProfile(res.data);
      cancelBills();
      showToast('Bill settings saved', 'success');
    } catch (err) {
      setBillsError(saveError(err, "Couldn't save the bill settings. Try again."));
    } finally {
      setSavingBills(false);
    }
  };

  // The fields always take typing; a section has Save and Cancel while it differs from what's saved.
  const businessDirty = !!business && !!firm && changed(business, businessOf(firm));
  const billsDirty = !!bills && !!firm && changed(bills, billsOf(firm));
  const personalDirty = !!personal && !!user && (changed(personal, personalOf(user)) || currentPassword !== '');
  const businessInput = inputClass;
  const billsInput = inputClass;
  const personalInput = inputClass;
  // An empty field shows its example.
  const hint = (example: string) => example;
  // Password is full width when the fields before it fill whole rows, so nothing sits alone in half a row.
  const passwordWide = (3 + Number(showRole) + Number(contactChanged)) % 2 === 0;

  const loadingFirm = (
    <div className={cardClass} aria-busy>
      <div className="flex items-center gap-2 text-sm text-outline"><Loader2 size={16} className="animate-spin" /> Loading this firm's details…</div>
    </div>
  );

  // ------------------------------------------------------------------ the sections

  const businessSection = !businessReady ? loadingFirm : (
    <form onSubmit={saveBusiness} className={`${cardClass} min-w-0`} aria-labelledby="business-details-title">
      <SettingsSectionHeader
        title="Business Details"
        titleId="business-details-title"
        note={firms.length > 1 ? `For ${firm?.name}. Each firm has its own details.` : 'Printed on your bills.'}
        editing={businessDirty}
        saving={savingBusiness}
        error={businessError}
        onCancel={cancelBusiness}
      />

      <div className="flex items-center gap-5 mb-8">
        <div className="relative shrink-0">
          <button
            type="button"
            onClick={() => openPicture('logo')}
            disabled={uploading !== null}
            aria-label={firm?.logoUrl ? 'Change shop logo' : 'Add shop logo'}
            className="block rounded-2xl focus:outline-none focus-visible:ring-2 focus-visible:ring-primary/40 focus-visible:ring-offset-2"
          >
          {firm?.logoUrl ? (
            <img
              src={firm.logoUrl}
              alt="Shop logo"
              className="w-20 h-20 rounded-2xl object-contain bg-white border border-outline-variant/50 p-1.5"
            />
          ) : (
            <div className="w-20 h-20 rounded-2xl bg-primary-container border border-primary/20 flex items-center justify-center text-primary text-2xl font-bold">
              {(shownBusiness.shopName || firm?.name || 'S').trim()[0]?.toUpperCase() || 'S'}
            </div>
          )}
          </button>
          {uploading === 'logo' && (
            <div className="absolute inset-0 rounded-2xl bg-black/40 flex items-center justify-center text-white">
              <Loader2 size={20} className="animate-spin" />
            </div>
          )}
          <button
            type="button"
            onClick={() => openPicture('logo')}
            disabled={uploading !== null}
            tabIndex={-1}
            aria-hidden
            className="absolute -bottom-1.5 -right-1.5 w-7 h-7 rounded-full bg-white border border-outline-variant/60 flex items-center justify-center text-on-surface-variant shadow-sm hover:bg-surface-container-low transition-colors"
          >
            <Camera size={12} />
          </button>
          <input ref={logoInput} type="file" accept="image/png,image/jpeg,image/webp" hidden onChange={onPickImage('logo')} data-testid="shop-logo-input" />
        </div>
        <div className="min-w-0">
          <div className="text-lg font-bold text-on-surface truncate">{shownBusiness.shopName || firm?.name || 'Your shop'}</div>
          <div className="text-sm text-outline">Logo appears in the top bar and on printed bills</div>
        </div>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 sm:gap-6">
        <div>
          <label htmlFor="shop-name" className={labelClass}>Shop Name</label>
          <input id="shop-name" type="text" value={shownBusiness.shopName} onChange={setBusinessField('shopName')}
            maxLength={150} className={businessInput} />
        </div>
        <div>
          <div className="flex items-baseline justify-between gap-2">
            <label htmlFor="shop-phone" className={labelClass}>Shop Phone</label>
            <span className="text-[11px] text-outline mb-2">Printed on bills</span>
          </div>
          <input id="shop-phone" type="tel" value={shownBusiness.shopPhone} onChange={setBusinessField('shopPhone')}
            maxLength={15} placeholder={hint('+91 98765 43210')} className={businessInput} />
        </div>
        <div>
          <div className="flex items-baseline justify-between gap-2">
            <label htmlFor="shop-address" className={labelClass}>Business Address</label>
            <span className="text-[11px] text-outline mb-2">Printed on bills</span>
          </div>
          <input id="shop-address" type="text" value={shownBusiness.shopAddress} onChange={setBusinessField('shopAddress')}
            maxLength={300} placeholder={hint('Shop no., street, area, city and PIN code')} className={businessInput} />
        </div>
        <div>
          <div className="flex items-baseline justify-between gap-2">
            <label htmlFor="shop-gstin" className={labelClass}>GSTIN</label>
            <span className="text-[11px] text-outline mb-2">Optional</span>
          </div>
          <input id="shop-gstin" type="text" value={shownBusiness.gstNumber} onChange={setBusinessField('gstNumber')}
            maxLength={20} placeholder={hint('22AAAAA0000A1Z5')} className={`${businessInput} uppercase placeholder:normal-case`} />
        </div>
        {/* Set when the firm was created; it can't be changed here, only copied (in either mode). */}
        <div className="sm:col-span-2">
          <label htmlFor="shop-web-address" className={labelClass}>Web address</label>
          {/* Text, not an input, so the whole address shows on phones (it wraps); Copy sits beside it, as tall as it. */}
          <div className="flex items-stretch gap-2">
            <output
              id="shop-web-address"
              className={`block flex-1 min-w-0 px-4 py-3 bg-surface-container rounded-xl text-sm break-all ${firm?.subdomain ? 'text-on-surface select-all' : 'text-outline'}`}
            >
              {firm?.subdomain ? webAddress(firm.subdomain) : 'Not set yet'}
            </output>
            <button type="button" onClick={copyWebAddress} disabled={!firm?.subdomain} className={`${smallButtonClass} shrink-0`}>
              {copied ? <Check size={14} /> : <Copy size={14} />} {copied ? 'Copied' : 'Copy'}
            </button>
          </div>
        </div>
      </div>
    </form>
  );

  const billsSection = !businessReady ? loadingFirm : (
    <form onSubmit={saveBills} className={`${cardClass} min-w-0`} aria-labelledby="bills-title">
      <SettingsSectionHeader
        title="Bills"
        titleId="bills-title"
        note="What every bill shows, and how its total is worked out."
        editing={billsDirty}
        saving={savingBills}
        error={billsError}
        onCancel={cancelBills}
      />
      <div className="space-y-4 sm:space-y-6">
        <div className="flex items-center justify-between gap-4 rounded-xl bg-surface-container-low px-4 py-3" data-testid="settings-round-off">
          <div className="min-w-0">
            <div className="text-sm font-semibold text-on-surface">Round off bills</div>
            <p className="text-[13px] text-outline m-0 mt-0.5">₹1,234.40 becomes ₹1,234; ₹1,234.50 becomes ₹1,235.</p>
          </div>
          <Switch
            on={shownBills.roundOff !== 'off'}
            onChange={(on) => setBillsField('roundOff')({ target: { value: on ? 'on' : 'off' } })}
            label="Round off bills"
          />
        </div>
        {/* Bill without stock (owner, 15 Nov 2026): no bill is stopped for stock; it may go below 0. */}
        <div className="flex items-center justify-between gap-4 rounded-xl bg-surface-container-low px-4 py-3" data-testid="settings-bill-without-stock">
          <div className="min-w-0">
            <div className="text-sm font-semibold text-on-surface">Bill without stock</div>
            <p className="text-[13px] text-outline m-0 mt-0.5">Bill items even when stock is 0 or less. Stock can go below 0.</p>
          </div>
          <Switch
            on={shownBills.noStock === 'on'}
            onChange={(on) => setBillsField('noStock')({ target: { value: on ? 'on' : 'off' } })}
            label="Bill without stock"
          />
        </div>
        <div>
          <div className="flex items-baseline justify-between gap-2">
            <label htmlFor="shop-bill-terms" className={labelClass}>Terms on bills</label>
            <span className="text-[11px] text-outline mb-2">Optional</span>
          </div>
          <textarea
            id="shop-bill-terms"
            value={shownBills.billTerms}
            onChange={setBillsField('billTerms')}
           
            maxLength={BILL_TERMS_MAX}
            rows={3}
            placeholder={hint('e.g. Goods once sold will not be taken back.')}
            aria-describedby="shop-bill-terms-count"
            className={`${billsInput} resize-y min-h-[84px] block`}
          />
          <div id="shop-bill-terms-count" className="text-[11px] text-outline mt-1.5 text-right tabular-nums">
            {shownBills.billTerms.length}/{BILL_TERMS_MAX}
          </div>
        </div>
      </div>
    </form>
  );

  // My account — the person's own details; every role's. Its own form (Enter in a field saves it while
  // it's being edited). The photo and Change password work in either mode.
  const accountSection = (
    <form onSubmit={savePersonal} className={`${cardClass} min-w-0`} aria-labelledby="personal-info-title">
      <SettingsSectionHeader
        title={canManageSettings ? 'My Account' : 'Personal Information'}
        titleId="personal-info-title"
        editing={personalDirty}
        saving={savingPersonal}
        error={personalError}
        onCancel={cancelPersonal}
      />

      <div className="flex items-center gap-5 mb-8">
        <div className="relative">
          <button
            type="button"
            onClick={() => openPicture('avatar')}
            disabled={uploading !== null}
            aria-label={user?.avatarUrl ? 'Change profile photo' : 'Add profile photo'}
            className="block rounded-full focus:outline-none focus-visible:ring-2 focus-visible:ring-primary/40 focus-visible:ring-offset-2"
          >
          {user?.avatarUrl ? (
            <img src={user.avatarUrl} alt="Your profile photo" className="w-20 h-20 rounded-full object-cover bg-surface-container" />
          ) : (
            <div className="w-20 h-20 rounded-full bg-primary flex items-center justify-center text-white text-2xl font-bold">
              {(user?.name || 'U')[0].toUpperCase()}
            </div>
          )}
          </button>
          {uploading === 'avatar' && (
            <div className="absolute inset-0 rounded-full bg-black/40 flex items-center justify-center text-white">
              <Loader2 size={20} className="animate-spin" />
            </div>
          )}
          <button
            type="button"
            onClick={() => openPicture('avatar')}
            disabled={uploading !== null}
            tabIndex={-1}
            aria-hidden
            className="absolute -bottom-0.5 -right-0.5 w-7 h-7 rounded-full bg-white border border-outline-variant/60 flex items-center justify-center text-on-surface-variant shadow-sm hover:bg-surface-container-low transition-colors"
          >
            <Camera size={12} />
          </button>
          <input ref={avatarInput} type="file" accept="image/png,image/jpeg,image/webp" hidden onChange={onPickImage('avatar')} />
        </div>
        <div>
          <div className="text-lg font-bold text-on-surface">{user?.name || 'Store Owner'}</div>
          <div className="text-sm text-outline">{showRole ? (myRoleText ? myRoleText : 'Administrator') : user?.email}</div>
        </div>
      </div>

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 sm:gap-6">
        <div>
          <label htmlFor="my-name" className={labelClass}>Full Name</label>
          <input id="my-name" type="text" value={shownPersonal.name} onChange={setPersonalField('name')}
            maxLength={100} className={personalInput} />
        </div>
        <div>
          <label htmlFor="my-email" className={labelClass}>Email Address</label>
          <input id="my-email" type="email" value={shownPersonal.email} onChange={setPersonalField('email')}
            maxLength={150} className={personalInput} />
        </div>
        <div>
          <label htmlFor="my-phone" className={labelClass}>Phone Number</label>
          <input id="my-phone" type="tel" value={shownPersonal.phone} onChange={setPersonalField('phone')}
            maxLength={15} placeholder={hint('+91 98765 43210')} className={personalInput} />
        </div>
        {/* Only while editing, once the email or phone differs from the saved one. */}
        {contactChanged && (
          <div>
            <label htmlFor="my-current-password" className={labelClass}>Current Password</label>
            <input id="my-current-password" type="password" value={currentPassword}
              onChange={(e) => { setCurrentPassword(e.target.value); setPersonalError(''); }}
              autoComplete="current-password" className={inputClass} />
            <p className="text-[11px] text-outline mt-1.5">Needed to change your email or phone number.</p>
          </div>
        )}
        {showRole && (
          <div>
            <label className={labelClass}>Role</label>
            <input
              type="text"
              value={myRoleText ? myRoleText : 'Administrator'}
              disabled
              readOnly
              className="w-full px-4 py-3 bg-surface-container rounded-xl text-sm text-outline cursor-not-allowed"
            />
          </div>
        )}
        {/* The password, hidden, with Change password beside it (the popup below), in either mode. Full
            width when the fields above fill whole rows, so no field sits alone in half a row. */}
        <div className={passwordWide ? 'sm:col-span-2' : undefined}>
          <label htmlFor="my-password" className={labelClass}>Password</label>
          <div className="flex items-stretch gap-2">
            <output id="my-password" className="block flex-1 min-w-0 px-4 py-3 bg-surface-container rounded-xl text-sm text-on-surface tracking-[0.2em]">
              ••••••••
            </output>
            <button type="button" onClick={() => setPasswordOpen(true)} className={`${smallButtonClass} shrink-0`}>
              <KeyRound size={14} /> Change password
            </button>
          </div>
        </div>
      </div>
    </form>
  );

  // Each of the firm's sections keyed by the firm (and its name), so drafts never carry over to another firm.
  const body = (() => {
    switch (shown) {
      case 'business': return businessSection;
      case 'bills': return billsSection;
      case 'godowns': return businessReady && firm ? <WarehouseSettings key={`warehouses-${firm.id}`} shopId={firm.id} /> : loadingFirm;
      // No Edit: it has no fields to save, only actions that save at once (WhatsAppSettings).
      case 'whatsapp': return businessReady ? <WhatsAppSettings key={`whatsapp-${firm?.id}`} /> : loadingFirm;
      default: return accountSection;
    }
  })();

  const groups = [...new Set(sections.map((x) => x.group))];
  const pickedSection = sections.find((x) => x.id === picked) ?? null;
  // A phone with a section open: that section alone, with Back.
  const phoneSection = canManageSettings && !wide && picked != null;

  return (
    <div className="px-4 sm:px-6 lg:px-10 py-6 sm:py-8 pb-16">
      {phoneSection ? (
        <button type="button" onClick={backToList} className="inline-flex items-center gap-1 text-sm font-semibold mb-4"
          style={{ color: 'var(--color-primary)' }} data-testid="settings-back">
          <ChevronLeft size={18} /> Settings
        </button>
      ) : (
        <div className="mb-6">
          <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Settings</h1>
          <p className="text-sm text-outline mt-1">
            {canManageSettings ? 'Your firm, how it sells, and your own account.' : 'Your own details and password.'}
          </p>
        </div>
      )}

      {!canManageSettings ? accountSection : phoneSection ? (
        <div className="min-w-0" data-testid={`settings-section-${shown}`}>{body}</div>
      ) : wide ? (
        // Large screens: a tile per section, with what's set in it; a tile opens its section beside the page.
        <div className="grid grid-cols-2 xl:grid-cols-3 gap-4" data-testid="settings-tiles">
          {sections.map((x) => (
            <button key={x.id} type="button" onClick={() => open(x.id)} data-testid={`settings-item-${x.id}`}
              className={`${menuCard} text-left p-5 hover:shadow-[0_8px_24px_-12px_rgba(41,38,27,0.18)] hover:border-outline-variant/60 transition-shadow`}>
              <span className="w-10 h-10 rounded-xl grid place-items-center mb-3.5" style={{ background: 'var(--color-primary-container)', color: '#c2532f' }}>
                <x.icon size={19} />
              </span>
              <span className="block text-base font-bold text-on-surface">{x.label}</span>
              <span className="block text-[13px] text-outline mt-0.5 truncate">{x.sub}</span>
              <span className="inline-flex items-center gap-0.5 mt-3 text-[13px] font-semibold" style={{ color: '#c2532f' }}>
                Open <ChevronRight size={15} />
              </span>
            </button>
          ))}
        </div>
      ) : (
        // Phones: the list, grouped, each with what's set in it.
        <nav aria-label="Settings sections" className="space-y-5" data-testid="settings-menu">
          {groups.map((g) => (
            <div key={g}>
              <div className="text-[11px] font-semibold text-outline uppercase tracking-[0.08em] px-1 mb-2">{g}</div>
              <div className="space-y-2">
                {sections.filter((x) => x.group === g).map((x) => (
                  <button key={x.id} type="button" onClick={() => open(x.id)}
                    className={`${menuCard} w-full flex items-center gap-3 px-4 py-3.5 text-left`} data-testid={`settings-item-${x.id}`}>
                    <span className="w-8 h-8 rounded-lg grid place-items-center shrink-0 bg-surface-container text-on-surface-variant">
                      <x.icon size={16} />
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block text-[15px] font-semibold text-on-surface">{x.label}</span>
                      <span className="block text-[13px] text-outline truncate">{x.sub}</span>
                    </span>
                    <ChevronRight size={18} className="text-outline shrink-0" />
                  </button>
                ))}
              </div>
            </div>
          ))}
        </nav>
      )}

      {/* Large screens: the section picked from the tiles, in a side panel over the page. */}
      {canManageSettings && wide && pickedSection && (
        <SidePanel title={pickedSection.label} onClose={backToList} wide>
          <div className="flex-1 overflow-y-auto p-4 sm:p-6" data-testid={`settings-section-${shown}`}>{body}</div>
        </SidePanel>
      )}

      {/* Upload / Remove for the photo and the logo: they save at once, in either mode. */}
      <PhotoMenu
        open={menu === 'avatar'}
        title="Profile photo"
        subtitle="Shown in the top bar and on your staff profile."
        previewSrc={user?.avatarUrl}
        uploadLabel="Upload new photo"
        uploadHint="PNG, JPG or WebP"
        removeLabel="Remove photo"
        removeHint="Your initials will show instead"
        onUpload={() => { setMenu(null); avatarInput.current?.click(); }}
        onRemove={() => { setMenu(null); onRemoveImage('avatar'); }}
        onClose={closeMenu}
      />
      <PhotoMenu
        open={menu === 'logo'}
        title="Shop logo"
        subtitle="Shown in the top bar and on printed bills."
        previewSrc={firm?.logoUrl}
        previewShape="square"
        uploadLabel="Upload new logo"
        uploadHint="PNG, JPG or WebP"
        removeLabel="Remove logo"
        removeHint="The shop's first letter will show instead"
        onUpload={() => { setMenu(null); logoInput.current?.click(); }}
        onRemove={() => { setMenu(null); onRemoveImage('logo'); }}
        onClose={closeMenu}
      />

      {/* Adjust logo: the square of the picked photo that becomes the shop logo. */}
      {cropping && (
        <LogoCropDialog
          file={cropping}
          firmName={(shownBusiness.shopName || firm?.name || 'Your shop').trim()}
          firmAddress={shownBusiness.shopAddress || firm?.address}
          onClose={() => setCropping(null)}
          onSave={saveCroppedLogo}
        />
      )}

      {/* Change Password — every role's own, opened from My account. It saves on its own,
          not with the section's Save. */}
      {passwordOpen && <PasswordDialog onClose={closePassword} />}

    </div>
  );
}
