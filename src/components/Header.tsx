import React from 'react';
import { Home, QrCode, Clock, Settings } from 'lucide-react';
import { AppView, DeviceRole } from '../types/monitor';

interface HeaderProps {
  currentView: AppView;
  lockedRole: DeviceRole | null;
  onNavigate: (view: AppView) => void;
}

export const Header: React.FC<HeaderProps> = ({ currentView, lockedRole, onNavigate }) => {
  // TV mode is strictly viewing-only: hide camera/pairing/settings tabs
  if (lockedRole === 'PARENT_TV' || currentView === 'tv') {
    return null;
  }

  const navItems: Array<{
    id: AppView;
    label: string;
    shortLabel: string;
    icon: React.ComponentType<{ className?: string }>;
  }> = [
    { id: 'welcome', label: 'Početna', shortLabel: 'Početna', icon: Home },
    { id: 'pairing', label: 'Poveži uređaje', shortLabel: 'Poveži', icon: QrCode },
    { id: 'history', label: 'Istorija', shortLabel: 'Istorija', icon: Clock },
    { id: 'settings', label: 'Podešavanja', shortLabel: 'Opcije', icon: Settings },
  ];

  return (
    <>
      <header className="hidden md:block sticky top-0 z-30 w-full max-w-full overflow-hidden border-b border-[#DCE4F0]/80 dark:border-[#1B2B4A] bg-[#F3F6FB]/85 dark:bg-[#060B16]/85 backdrop-blur-xl">
        <div className="mx-auto flex max-w-7xl items-center justify-between gap-8 px-6 py-3.5">
          <button
            type="button"
            onClick={() => onNavigate('welcome')}
            className="font-display text-lg font-bold tracking-tight text-[#0B172A] dark:text-[#F4F8FF] whitespace-nowrap shrink-0 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#285EC7] rounded-md px-1"
          >
            MakiBaby Sleep
          </button>

          <nav className="hidden md:flex items-center gap-7 text-sm font-medium text-[#526581] dark:text-[#9FB4D6]">
            {navItems.map((item) => {
              const active = currentView === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => onNavigate(item.id)}
                  className={`whitespace-nowrap shrink-0 transition-colors pb-0.5 border-b-2 ${
                    active
                      ? 'text-[#0B172A] dark:text-white border-[#285EC7] dark:border-[#9AC2FF] font-semibold'
                      : 'border-transparent hover:text-[#0B172A] dark:hover:text-white hover:border-[#A8C7FA]'
                  }`}
                >
                  {item.label}
                </button>
              );
            })}
          </nav>

          <div className="hidden md:flex items-center shrink-0">
            <button
              type="button"
              onClick={() => onNavigate('pairing')}
              className="inline-flex items-center justify-center rounded-xl bg-[#0B1930] dark:bg-[#9AC2FF] px-4 py-2 text-xs font-semibold text-white dark:text-[#071122] shadow-sm transition-all hover:bg-[#152B4F] dark:hover:bg-[#B8D5FF] whitespace-nowrap shrink-0 min-h-[38px]"
            >
              Dodaj uređaj
            </button>
          </div>
        </div>
      </header>

      {/* Fixed Frosted Mobile Tab Bar */}
      <nav
        aria-label="Mobilna navigacija"
        className="fixed bottom-0 left-0 right-0 z-40 grid grid-cols-4 border-t border-[#DCE4F0] dark:border-[#1B2B4A] bg-white/92 dark:bg-[#0B1528]/92 backdrop-blur-xl shadow-[0_-10px_28px_-14px_rgba(11,23,42,0.14)] md:hidden"
      >
        {navItems.map((item) => {
          const active = currentView === item.id;
          const Icon = item.icon;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => onNavigate(item.id)}
              className={`flex flex-col items-center justify-center py-2 px-1 min-h-[60px] transition-colors ${
                active
                  ? 'text-[#0B172A] dark:text-white font-semibold'
                  : 'text-[#647794] dark:text-[#89A0C4]'
              }`}
            >
              <span
                className={`flex items-center justify-center rounded-xl px-3.5 py-1 transition-colors ${
                  active ? 'bg-[#E9F1FE] dark:bg-[#192F59]' : 'bg-transparent'
                }`}
              >
                <Icon
                  className={`h-[19px] w-[19px] ${
                    active ? 'text-[#285EC7] dark:text-[#9AC2FF]' : ''
                  }`}
                />
              </span>
              <span className="mt-0.5 text-[11px] leading-tight truncate max-w-full">
                {item.shortLabel}
              </span>
            </button>
          );
        })}
      </nav>
    </>
  );
};
