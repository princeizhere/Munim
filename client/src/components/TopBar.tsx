import { Menu } from 'lucide-react';
import FirmSwitcher from './FirmSwitcher';

interface TopBarProps {
  onOpenDrawer?: () => void;
}

export default function TopBar({ onOpenDrawer }: TopBarProps) {
  return (
    <div className="topbar">
      <button
        type="button"
        className="topbar-hamburger"
        aria-label="Open menu"
        onClick={onOpenDrawer}
      >
        <Menu size={18} />
      </button>

      {/* App brand — shown only when the sidebar (which carries it) is hidden. */}
      <div className="topbar-brand">
        <div className="brand-mark" aria-hidden />
        <span className="brand-name">MUNIM</span>
      </div>

      <div style={{ flex: 1 }} />

      {/* This tab's firm; opens the firm list when there's more than one. */}
      <FirmSwitcher />
    </div>
  );
}
