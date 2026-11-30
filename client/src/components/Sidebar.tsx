import { NavLink } from 'react-router-dom';
import {
  Receipt,
  Package,
  Users,
  Truck,
  Boxes,
  FileText,
  UserCog,
  Settings,
  LogOut,
  ChevronLeft,
  ChevronRight,
  LayoutGrid,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { APP_HOST_PAGES, PERMISSIONS } from '../lib/permissions';
import { firmUrl, hostInfo, isFirmHost, isMultiHost } from '../lib/hosts';
import { appUrlFromHere, contextFirm } from '../lib/hostFirm';
import { preloadPageAt } from '../lazyPages';
import type { ComponentType } from 'react';

interface NavLinkDef {
  label: string;
  icon: ComponentType<{ size?: number; className?: string }>;
  path: string;
  badge?: string;
  /** Permission required to see this item. Omitted = visible to everyone. */
  permission?: string;
  /** Role required as well (in this tab's firm), for Owner-only pages. */
  role?: string;
}

const NAV: { section: string; items: NavLinkDef[] }[] = [
  {
    section: 'Workspace',
    items: [
      { label: 'Billing', icon: Receipt, path: '/billing', badge: 'LIVE', permission: PERMISSIONS.BILLING_CREATE },
    ],
  },
  {
    section: 'Catalog',
    items: [
      { label: 'Products', icon: Package, path: '/products', permission: PERMISSIONS.PRODUCTS_VIEW },
      { label: 'Customers', icon: Users, path: '/customers', permission: PERMISSIONS.CUSTOMERS_VIEW },
      { label: 'Suppliers', icon: Truck, path: '/suppliers', permission: PERMISSIONS.SUPPLIERS_VIEW },
    ],
  },
  {
    section: 'Operations',
    items: [
      { label: 'Inventory', icon: Boxes, path: '/inventory', permission: PERMISSIONS.INVENTORY_VIEW },
      { label: 'Bills', icon: FileText, path: '/bills', permission: PERMISSIONS.BILLS_VIEW },
    ],
  },
  {
    section: 'Administration',
    items: [
      // Staff is the owner's, and a Manager's for the firms they manage.
      { label: 'Manage Staff', icon: UserCog, path: '/staff', permission: PERMISSIONS.STAFF_MANAGE },
      { label: 'Settings', icon: Settings, path: '/settings' },
    ],
  },
];

/** The app's own address (one address per firm): the person's account, no firm pages. */
const ACCOUNT_NAV: { section: string; items: NavLinkDef[] }[] = [
  {
    section: 'Account',
    items: [
      { label: 'Your firms', icon: LayoutGrid, path: '/' },
      { label: 'Manage Staff', icon: UserCog, path: '/staff', permission: PERMISSIONS.STAFF_MANAGE },
      { label: 'Settings', icon: Settings, path: '/settings' },
    ],
  },
];

interface SidebarProps {
  collapsed: boolean;
  onToggleCollapsed: () => void;
  onCloseDrawer?: () => void;
}

export default function Sidebar({ collapsed, onToggleCollapsed }: SidebarProps) {
  const { user, firm, logout, hasPermission } = useAuth();
  const accountMode = isMultiHost() && hostInfo().kind === 'APP';
  // On a firm's address, Staff opens on the app's address.
  const firmHost = isFirmHost();
  // On the app's address, the firm the person came from: its full menu is shown,
  // its pages linking back to its own address, so Staff looks the same.
  const context = accountMode ? contextFirm(user) : null;
  const can = context
    ? (p: string) => context.permissions.includes(p) || !!user?.accountPermissions?.includes(p)
    : hasPermission;
  const role = context ? context.role : firm?.role;

  // Hide nav items the user lacks permission for, then drop empty sections.
  const visibleNav = (accountMode && !context ? ACCOUNT_NAV : NAV)
    .map((group) => ({
      ...group,
      items: group.items.filter((item) =>
        (!item.permission || can(item.permission)) && (!item.role || role === item.role)),
    }))
    .filter((group) => group.items.length > 0);

  // Signed out, logout() itself goes to the landing page (the base address's, with an address per firm).
  const handleLogout = () => void logout();

  return (
    <aside className={'sidebar' + (collapsed ? ' collapsed' : '')}>
      <div
        className="brand"
        style={collapsed ? { padding: '22px 0 18px', justifyContent: 'center' } : undefined}
      >
        <div className="brand-mark" aria-hidden />
        {!collapsed && (
          <div className="flex-1 min-w-0">
            <div className="brand-name">MUNIM</div>
          </div>
        )}
      </div>

      <nav className="nav" style={collapsed ? { padding: 8 } : undefined}>
        {visibleNav.map((group, gi) => (
          <div key={group.section}>
            {!collapsed && <div className="nav-section">{group.section}</div>}
            {collapsed && gi > 0 && (
              <div style={{ height: 1, background: 'var(--line)', margin: 6 }} />
            )}
            {group.items.map((item) => {
              const Icon = item.icon;
              const content = (
                <>
                  <Icon className="nav-icon" />
                  {!collapsed && <span>{item.label}</span>}
                  {!collapsed && item.badge && <span className="nav-badge">{item.badge}</span>}
                  {collapsed && item.badge && (
                    <span
                      style={{
                        position: 'absolute',
                        top: 4,
                        right: 6,
                        width: 6,
                        height: 6,
                        borderRadius: '50%',
                        background: 'var(--accent)',
                      }}
                    />
                  )}
                </>
              );
              const href = firmHost && APP_HOST_PAGES.includes(item.path) ? appUrlFromHere(item.path)
                : context && !APP_HOST_PAGES.includes(item.path) ? firmUrl(context.subdomain, item.path)
                  : null;
              if (href) {
                return (
                  <a key={item.path} href={href} className="nav-item" title={collapsed ? item.label : undefined}>
                    {content}
                  </a>
                );
              }
              // Pointing at a link (or touching it) starts downloading its page's code, ahead of the click.
              const preload = () => preloadPageAt(item.path);
              return (
                <NavLink
                  key={item.path}
                  to={item.path}
                  end={item.path === '/'}
                  className="nav-item"
                  title={collapsed ? item.label : undefined}
                  onMouseEnter={preload}
                  onFocus={preload}
                  onTouchStart={preload}
                >
                  {content}
                </NavLink>
              );
            })}
          </div>
        ))}
      </nav>

      <div className="sidebar-foot" style={{ position: 'relative', ...(collapsed ? { padding: 8 } : {}) }}>
        <button
          type="button"
          className="nav-item"
          onClick={handleLogout}
          title={collapsed ? 'Logout' : undefined}
        >
          <LogOut className="nav-icon" />
          {!collapsed && <span>Logout</span>}
        </button>

        {/* Floating collapse handle — desktop-only, hidden via CSS at < 1024px. */}
        <button
          type="button"
          onClick={onToggleCollapsed}
          aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
          title={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
          className="sidebar-handle"
          style={{
            position: 'absolute',
            // Sits in the foot and is pinned to its top border (the divider line):
            // the 24px handle's centre lands on the 1px line whether the sidebar is
            // open or collapsed (the foot is shorter when collapsed, so a fixed
            // distance from the bottom drifted off the line). Offsets count from inside
            // the 1px border, hence the extra half pixel each way.
            top: -12.5,
            bottom: 'auto',
            // Straddle the sidebar's right border: right = -(width / 2) places
            // the 24px handle's horizontal center exactly on the 1px edge, so the
            // vertical border bisects the icon (relies on .sidebar overflow: visible).
            right: -12.5,
            width: 24,
            height: 24,
            borderRadius: 6,
            background: 'var(--surface)',
            border: '1px solid var(--line)',
            display: 'grid',
            placeItems: 'center',
            cursor: 'pointer',
            color: 'var(--ink-3)',
            zIndex: 30,
            boxShadow: '0 1px 3px rgba(0, 0, 0, 0.06)',
            transition: 'background 0.15s, color 0.15s, border-color 0.15s',
            opacity: 1,
            transform: 'translateX(0)',
          }}
          onMouseEnter={(e) => {
            e.currentTarget.style.background = 'var(--ink)';
            e.currentTarget.style.borderColor = 'var(--ink)';
            e.currentTarget.style.color = 'var(--surface)';
          }}
          onMouseLeave={(e) => {
            e.currentTarget.style.background = 'var(--surface)';
            e.currentTarget.style.borderColor = 'var(--line)';
            e.currentTarget.style.color = 'var(--ink-3)';
          }}
        >
          {collapsed ? (
            <ChevronRight size={12} strokeWidth={2.2} />
          ) : (
            <ChevronLeft size={12} strokeWidth={2.2} />
          )}
        </button>
      </div>
    </aside>
  );
}
