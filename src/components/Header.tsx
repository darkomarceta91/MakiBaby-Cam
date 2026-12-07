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
      <header className="sticky top-0 z-30 w-full max-w-full overflow-hidden border-b border-[#0F172A]/10 bg-[#FAF8F4]/95 backdrop-blur-md">
        <div className="mx-auto flex max-w-7xl items-center justify-between gap-8 px-4 py-3 sm:px-6">
          <button
            type="button"
            onClick={() => onNavigate('welcome')}
            className="font-display text-base sm:text-lg font-bold tracking-tight text-[#0F172A] whitespace-nowrap shrink-0 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0F172A] rounded-md px-1"
          >
            MakiBaby Sleep
          </button>

          <nav className="hidden md:flex items-center gap-6 text-sm font-medium text-[#475569]">
            {navItems.map((item) => {
              const active = currentView === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => onNavigate(item.id)}
                  className={`whitespace-nowrap shrink-0 transition-colors pb-0.5 border-b-2 ${
                    active
                      ? 'text-[#0F172A] border-[#0F172A]'
                      : 'border-transparent hover:text-[#0F172A] hover:border-[#A8C7FA]'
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
              className="inline-flex items-center justify-center rounded-xl bg-[#0F172A] px-4 py-2 text-xs font-semibold text-[#FAF8F4] transition-colors hover:bg-[#1E293B] whitespace-nowrap shrink-0 min-h-[38px]"
            >
              Dodaj uređaj
            </button>
          </div>
        </div>
      </header>

      {/* Fixed Bottom Navigation on Mobile — 4 clean consumer destinations */}
      <nav
        aria-label="Mobilna navigacija"
        className="fixed bottom-0 left-0 right-0 z-40 grid grid-cols-4 border-t border-[#0F172A]/10 bg-white/95 backdrop-blur-md md:hidden"
      >
        {navItems.map((item) => {
          const active = currentView === item.id;
          const Icon = item.icon;
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => onNavigate(item.id)}
              className={`flex flex-col items-center justify-center py-2 px-1 min-h-[56px] transition-colors ${
                active ? 'text-[#0F172A] font-semibold' : 'text-[#64748B]'
              }`}
            >
              <Icon className={`h-5 w-5 ${active ? 'text-[#3B6FD8]' : ''}`} />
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
