import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useLocation } from 'react-router-dom';
import { Check, ChevronDown, Store } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { accessRoleLabel } from '../lib/permissions';
import { firmUrl, hostInfo, isMultiHost } from '../lib/hosts';
import {
  canEnter, contextFirm, firmStatusLabel, isOpenable, keepSectionPath, notOpenableLabel,
} from '../lib/hostFirm';
import type { FirmAccess } from '../types';

function FirmMark({ name, logoUrl }: { name: string; logoUrl: string | null }) {
  return logoUrl ? (
    <img className="shop-logo" src={logoUrl} alt="" />
  ) : (
    <span className="shop-logo shop-logo-empty" aria-hidden>
      {(name || 'S').trim()[0]?.toUpperCase() || 'S'}
    </span>
  );
}

/**
 * The shop chip in the top bar. Shows this tab's firm; with more than one firm
 * it opens the list of the person's firms, and picking one switches to it.
 * That's all it does. With
 * one firm there's nothing to switch to, so the chip is a plain label.
 * Firms that can't be opened right now (waiting, suspended, Plan Expired) are shown greyed
 * out with the reason.
 *
 * With an address per firm, each firm in the list is a link to its own address
 * (in the same section), and on the app's address the chip reads "Choose a firm".
 */
export default function FirmSwitcher() {
  const { user, firm, firms, switchFirm, switching } = useAuth();
  const location = useLocation();
  const multiHost = isMultiHost();
  const accountMode = multiHost && hostInfo().kind === 'APP';
  // On the app's address, the firm the person came from (Staff keeps its look).
  const context = accountMode ? contextFirm(user) : null;
  const current = accountMode ? context : firm;
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  // On phones the list is a sheet from the bottom of the screen. It's drawn at
  // page level: the top bar's blur would otherwise pin a fixed sheet to the bar.
  const [phone, setPhone] = useState(() => window.matchMedia?.('(max-width: 640px)').matches ?? false);
  useEffect(() => {
    const mq = window.matchMedia?.('(max-width: 640px)');
    if (!mq) return;
    const onChange = (e: MediaQueryListEvent) => setPhone(e.matches);
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, []);

  const interactive = firms.length > 1;

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      const t = e.target as Node;
      if (!rootRef.current?.contains(t) && !menuRef.current?.contains(t)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', onDown);
    window.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      window.removeEventListener('keydown', onKey);
    };
  }, [open]);

  const name = accountMode ? context?.name ?? 'Choose a firm' : firm?.name ?? (user?.isOwner ? 'No firm open' : 'Shop');
  const roleOf = accountMode ? context : firm;
  const role = roleOf ? accessRoleLabel(roleOf) : user?.isOwner ? accessRoleLabel({ role: 'OWNER' }) : null;

  const choose = async (f: FirmAccess) => {
    if (!canEnter(f) || f.id === firm?.id) return;
    setOpen(false);
    await switchFirm(f.id);
  };

  const menu = (
        <>
          <div className={'firm-menu-backdrop' + (phone ? ' sheet' : '')} onClick={() => setOpen(false)} aria-hidden />
          <div ref={menuRef} className={'firm-menu' + (phone ? ' sheet' : '')} role="menu" aria-label="Switch firm">
            <div className="firm-menu-title">Your firms</div>
            <div className="firm-menu-list">
              {firms.map((f) => {
                const selected = f.id === current?.id;
                // With an address per firm, a firm without one can't be opened yet either.
                const openable = multiHost ? isOpenable(f) : canEnter(f);
                const badge = openable ? null : multiHost ? notOpenableLabel(f) : firmStatusLabel(f.status);
                const className = 'firm-row' + (selected ? ' selected' : '') + (openable ? '' : ' disabled');
                const row = (
                  <>
                    <FirmMark name={f.name} logoUrl={f.logoUrl} />
                    <span className="firm-row-text">
                      <span className="firm-row-name">{f.name}</span>
                      <span className="firm-row-meta">
                        {accessRoleLabel(f)}
                        {badge && <span className="firm-badge">{badge}</span>}
                      </span>
                    </span>
                    {selected && <Check size={16} className="firm-row-check" aria-hidden />}
                  </>
                );
                // On the app's address even the shown firm is a link: it isn't open here.
                if (multiHost && openable && (!selected || accountMode)) {
                  return (
                    <a
                      key={f.id}
                      href={firmUrl(f.subdomain, keepSectionPath(location.pathname, f, user))}
                      role="menuitemradio"
                      aria-checked={selected}
                      className={className}
                      onClick={() => setOpen(false)}
                    >
                      {row}
                    </a>
                  );
                }
                return (
                  <button
                    key={f.id}
                    type="button"
                    role="menuitemradio"
                    aria-checked={selected}
                    className={className}
                    onClick={() => choose(f)}
                    disabled={!openable && !selected}
                  >
                    {row}
                  </button>
                );
              })}
            </div>
          </div>
        </>
  );

  const label = (
    <>
      <div className="who">
        <div className="n">{name}</div>
        <div className="r">{role ?? ''}</div>
      </div>
      {/* The firm's logo (or its first letter), not the person's photo. */}
      {accountMode && !context ? (
        <span className="shop-logo shop-logo-empty" aria-hidden><Store size={16} /></span>
      ) : (
        <FirmMark name={current?.name ?? 'S'} logoUrl={current?.logoUrl ?? null} />
      )}
    </>
  );

  // One firm: nothing to switch to, so the name is just a label.
  if (!interactive) {
    return (
      <div className="firm-switcher">
        <div className="user-chip">{label}</div>
      </div>
    );
  }

  return (
    <div className="firm-switcher" ref={rootRef}>
      <button
        type="button"
        className="user-chip"
        onClick={() => setOpen((o) => !o)}
        aria-haspopup="menu"
        aria-expanded={open}
        disabled={switching}
      >
        {label}
        <ChevronDown size={14} className="firm-chevron" aria-hidden />
      </button>

      {open && (phone ? createPortal(menu, document.body) : menu)}
    </div>
  );
}
