import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import { ArrowRight, UserCog } from 'lucide-react';
import { useAuth } from '../../context/AuthContext';
import { adminUrl, firmUrl, leaveWhenConfirmed, webAddress } from '../../lib/hosts';
import { firmStartPath, isOpenable, notOpenableLabel } from '../../lib/hostFirm';
import { PERMISSIONS, accessRoleLabel } from '../../lib/permissions';
import type { FirmAccess } from '../../types';

const cardClass = 'bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)] flex items-center gap-4 min-w-0';
const linkBtn =
  'inline-flex items-center gap-1.5 px-3 py-2 rounded-xl text-[13px] font-semibold border border-outline-variant/60 bg-white text-on-surface-variant hover:bg-surface-container-low transition-colors';

function FirmLogo({ firm }: { firm: FirmAccess }) {
  return firm.logoUrl ? (
    <img src={firm.logoUrl} alt="" className="w-12 h-12 rounded-xl object-contain bg-white border border-outline-variant/50 p-1 shrink-0" />
  ) : (
    <div className="w-12 h-12 rounded-xl bg-primary-container border border-primary/20 grid place-items-center text-primary text-lg font-bold shrink-0" aria-hidden>
      {(firm.name || 'S').trim()[0]?.toUpperCase() || 'S'}
    </div>
  );
}

/**
 * The app address's front page: choose a firm, which opens on its own web
 * address. With exactly one firm to open it goes straight there, and the
 * platform admin goes to the admin console.
 */
export default function FirmChooserPage() {
  const { user, firms, profileFresh } = useAuth();
  const openable = firms.filter(isOpenable);
  // Decided only from the profile loaded just now, never an older copy.
  const forward = !user || !profileFresh ? null
    : user.accountPermissions?.includes(PERMISSIONS.PLATFORM_ADMIN) ? adminUrl('/admin')
    : openable.length === 1 ? firmUrl(openable[0].subdomain, firmStartPath(openable[0], user))
    : null;

  // And only once this address is confirmed for this page load: a cached answer may be out of date.
  useEffect(() => {
    if (forward) return leaveWhenConfirmed(forward, { replace: true });
  }, [forward]);

  if (!user || !profileFresh || forward) return <ChooserSkeleton />;

  const lastId = user.lastShopId;
  // The firm opened last comes first.
  const ready = [...openable].sort((a, b) => Number(b.id === lastId) - Number(a.id === lastId));
  const others = firms.filter((f) => !isOpenable(f));
  const owner = !!user.isOwner;

  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8 pb-16 sm:pb-20">
      <div className="flex flex-wrap items-end justify-between gap-3 mb-6">
        <div>
          <h1 className="text-2xl sm:text-3xl font-extrabold text-on-surface tracking-tight">Your firms</h1>
          <p className="text-sm text-outline mt-1">
            {ready.length > 0 ? 'Choose a firm to open. Each firm has its own web address.' : 'Firms you can open show here.'}
          </p>
        </div>
        {owner && (
          // ml-auto keeps them on the right, also when they wrap under the title on phones.
          <div className="flex flex-wrap gap-2 ml-auto">
            <Link to="/staff" className={linkBtn}><UserCog size={14} /> Staff</Link>
          </div>
        )}
      </div>

      {ready.length === 0 ? (
        <div className="bg-white rounded-2xl p-6 sm:p-8 text-center shadow-[0_1px_16px_rgba(25,28,30,0.04)] max-w-xl">
          <h2 className="text-lg font-bold text-on-surface m-0">
            {owner ? 'None of your firms is open yet' : "You don't have a firm to open"}
          </h2>
          <p className="text-sm text-on-surface-variant mt-2">
            {owner ? 'Paused firms open again once Munim support starts them.' : 'Ask your owner to give you access.'}
          </p>
        </div>
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 min-[90rem]:grid-cols-3 gap-3 sm:gap-4">
          {ready.map((f) => (
            <a
              key={f.id}
              href={firmUrl(f.subdomain, firmStartPath(f, user))}
              className={`${cardClass} group border border-transparent hover:border-primary/30 transition-colors`}
            >
              <FirmLogo firm={f} />
              <div className="min-w-0 flex-1">
                <div className="flex items-center gap-2 min-w-0">
                  <span className="text-[15px] font-bold text-on-surface truncate">{f.name}</span>
                  {f.id === lastId && (
                    <span className="shrink-0 text-[11px] font-semibold px-2 py-0.5 rounded-lg bg-primary-container/60 text-primary">Last opened</span>
                  )}
                </div>
                <div className="text-[12px] text-outline">{accessRoleLabel(f)}</div>
                <div className="text-[12px] text-on-surface-variant truncate">{webAddress(f.subdomain ?? '')}</div>
              </div>
              <ArrowRight size={18} className="shrink-0 text-outline group-hover:text-primary transition-colors" aria-hidden />
            </a>
          ))}
        </div>
      )}

      {others.length > 0 && (
        <>
          <h2 className="text-xs font-semibold text-outline uppercase tracking-wider mt-8 mb-3">Not open right now</h2>
          <div className="grid grid-cols-1 md:grid-cols-2 min-[90rem]:grid-cols-3 gap-3 sm:gap-4">
            {others.map((f) => (
              <div key={f.id} className={`${cardClass} opacity-70`}>
                <FirmLogo firm={f} />
                <div className="min-w-0 flex-1">
                  <div className="text-[15px] font-bold text-on-surface truncate">{f.name}</div>
                  <div className="text-[12px] text-outline">{accessRoleLabel(f)}</div>
                </div>
                <span className="shrink-0 text-[11px] font-semibold px-2.5 py-1 rounded-lg bg-gray-100 text-gray-600">{notOpenableLabel(f)}</span>
              </div>
            ))}
          </div>
        </>
      )}
    </div>
  );
}

function ChooserSkeleton() {
  return (
    <div className="px-4 sm:px-6 lg:px-10 pt-6 sm:pt-8" aria-busy>
      <div className="sk" style={{ height: 30, width: 170 }} />
      <div className="sk" style={{ height: 14, width: 240, marginTop: 10 }} />
      <div className="grid grid-cols-1 md:grid-cols-2 gap-3 sm:gap-4 mt-6">
        {[0, 1].map((i) => <div key={i} className="sk" style={{ height: 90, borderRadius: 16 }} />)}
      </div>
    </div>
  );
}
