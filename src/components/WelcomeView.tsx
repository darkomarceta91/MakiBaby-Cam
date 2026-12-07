import React from 'react';
import {
  Camera,
  Smartphone,
  Tv,
  QrCode,
  ShieldCheck,
  Wifi,
  History,
  Settings,
  ArrowRight,
  ChevronRight,
} from 'lucide-react';
import { AppView, DeviceRole, PairedDevice } from '../types/monitor';

interface WelcomeViewProps {
  savedDevices: PairedDevice[];
  rememberedRole: DeviceRole | null;
  onStartCamera: () => void;
  onStartParent: (device?: PairedDevice) => void;
  onStartTvMode: () => void;
  onNavigate: (view: AppView) => void;
}

export const WelcomeView: React.FC<WelcomeViewProps> = ({
  savedDevices,
  rememberedRole,
  onStartCamera,
  onStartParent,
  onStartTvMode,
  onNavigate,
}) => {
  return (
    <main className="w-full pb-6 md:mx-auto md:max-w-7xl md:px-6 md:py-6 lg:py-10">
      <div className="grid grid-cols-1 gap-7 lg:grid-cols-12 lg:gap-8 lg:items-stretch">
        {/* Left: Seamless Nocturnal Sleep Hero (full-bleed from top on mobile) */}
        <section className="relative lg:col-span-5 flex flex-col justify-between overflow-hidden rounded-b-[32px] md:rounded-[32px] bg-[#091930] text-[#F5F8FD] shadow-[0_24px_60px_-16px_rgba(9,25,48,0.48)]">
          {/* Ambient radial moonlight */}
          <div
            aria-hidden="true"
            className="pointer-events-none absolute -top-20 -left-16 h-72 w-72 rounded-full bg-[#6FA6FF]/18 blur-3xl"
          />
          <div
            aria-hidden="true"
            className="pointer-events-none absolute top-10 right-0 h-56 w-56 rounded-full bg-[#FDE68A]/10 blur-3xl"
          />

          <div className="relative z-10 px-7 pt-9 pb-4 sm:px-9 sm:pt-10 sm:pb-5">
            <div className="flex items-center gap-4">
              <img
                src="/src/assets/images/makibaby_app_icon_1796589708054.jpg"
                alt="MakiBaby Sleep"
                referrerPolicy="no-referrer"
                className="h-15 w-15 sm:h-16 sm:w-16 rounded-2xl object-cover shadow-[0_10px_28px_rgba(0,0,0,0.45)] ring-1 ring-white/20 shrink-0"
              />
              <div className="min-w-0">
                <h1 className="font-display text-2xl sm:text-[28px] font-bold tracking-tight text-white text-balance leading-tight">
                  MAKIBABY SLEEP
                </h1>
                <p className="mt-1 text-sm sm:text-[15px] font-medium text-[#A8C7FA]">
                  Bezbednost i miran san vašeg mališana.
                </p>
              </div>
            </div>

            <p className="mt-6 text-[14px] leading-relaxed text-[#CBD7EA]">
              Pratite bebu uživo sa drugog telefona ili televizora — kod kuće i u pokretu. Bez podešavanja, bez reklama i bez pretplata.
            </p>

            <div className="mt-5 flex flex-wrap items-center gap-x-3 gap-y-2 text-xs font-medium text-[#9BB4DA]">
              <span className="inline-flex items-center gap-1.5">
                <ShieldCheck className="h-4 w-4 text-[#A8C7FA]" />
                Šifrovana privatna veza
              </span>
              <span aria-hidden="true" className="text-[#4F6B94]">
                ·
              </span>
              <span className="inline-flex items-center gap-1.5">
                <Wifi className="h-4 w-4 text-[#A8C7FA]" />
                Radi na svakoj mreži
              </span>
            </div>
          </div>

          {/* Seamless feathered nursery illustration — zero hard divider seam */}
          <div className="relative mt-2 h-48 w-full sm:h-56 lg:h-60 overflow-hidden">
            <img
              src="/src/assets/images/makibaby_nursery_night_1796589708386.jpg"
              alt="Miran san u dečijoj sobi"
              referrerPolicy="no-referrer"
              className="h-full w-full scale-[1.04] object-cover object-center animate-gentle-float"
            />
            <div
              aria-hidden="true"
              className="absolute inset-0 bg-gradient-to-b from-[#091930] via-[#091930]/20 to-transparent"
            />
            <div
              aria-hidden="true"
              className="absolute inset-x-0 bottom-0 h-16 bg-gradient-to-t from-[#071324]/75 to-transparent"
            />
          </div>
        </section>

        {/* Right: Elevated Role Selection */}
        <section className="lg:col-span-7 flex flex-col justify-between gap-4 px-5 sm:px-6 md:px-0">
          <div className="px-0.5">
            <h2 className="font-display text-xl sm:text-2xl font-bold tracking-tight text-[#0B172A] dark:text-white">
              Izaberite ulogu ovog uređaja
            </h2>
            <p className="mt-1 text-sm text-[#526581] dark:text-[#94AACD]">
              {rememberedRole === 'CAMERA'
                ? 'Ovaj uređaj je zapamćen kao kamera za dečiju sobu.'
                : rememberedRole === 'PARENT_MOBILE' && savedDevices.length > 0
                  ? `Povezani ste sa kamerom: ${savedDevices[0].deviceName}.`
                  : 'Jednom uparite uređaje i svaki sledeći put veza kreće automatski.'}
            </p>
          </div>

          {/* Primary Role Card: Roditeljski telefon */}
          <button
            type="button"
            onClick={() => onStartParent(savedDevices[0])}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-[26px] bg-gradient-to-br from-white via-white to-[#EDF3FD] dark:from-[#0F1B33] dark:via-[#0F1B33] dark:to-[#162749] p-5 sm:p-6 text-left border border-[#C8DAF7] dark:border-[#27406F] shadow-[0_14px_34px_-14px_rgba(40,94,199,0.22)] transition-all duration-200 hover:-translate-y-0.5 hover:border-[#8AB4F8] hover:shadow-[0_18px_40px_-14px_rgba(40,94,199,0.3)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#285EC7]"
          >
            <div className="flex h-14 w-14 sm:h-16 sm:w-16 shrink-0 items-center justify-center rounded-2xl bg-gradient-to-br from-[#1C4794] to-[#326CE0] text-white shadow-[0_8px_20px_-6px_rgba(40,94,199,0.55)] transition-transform duration-200 group-hover:scale-105">
              <Smartphone className="h-7 w-7 sm:h-8 sm:w-8" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-xl font-bold text-[#0B172A] dark:text-white">
                  Roditeljski telefon
                </h3>
                <ArrowRight className="h-5 w-5 text-[#285EC7] dark:text-[#9AC2FF] shrink-0 transition-transform duration-200 group-hover:translate-x-1" />
              </div>
              <p className="mt-1 text-sm text-[#4F6380] dark:text-[#A4B9DA]">
                {savedDevices.length > 0
                  ? `Dodirnite da odmah gledate i slušate bebu (${savedDevices[0].deviceName}).`
                  : 'Ovaj telefon koristite da gledate i čujete bebu uživo.'}
              </p>
            </div>
          </button>

          {/* Role Card: Kamera u sobi */}
          <button
            type="button"
            onClick={onStartCamera}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-[26px] bg-white dark:bg-[#0D172B] p-5 sm:p-6 text-left border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_8px_24px_-12px_rgba(11,23,42,0.08)] transition-all duration-200 hover:-translate-y-0.5 hover:border-[#A8C7FA] dark:hover:border-[#34548F] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0B172A]"
          >
            <div className="flex h-14 w-14 sm:h-16 sm:w-16 shrink-0 items-center justify-center rounded-2xl bg-gradient-to-br from-[#091930] to-[#152D54] text-[#A8C7FA] shadow-sm transition-transform duration-200 group-hover:scale-105">
              <Camera className="h-7 w-7 sm:h-8 sm:w-8" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-xl font-bold text-[#0B172A] dark:text-white">
                  Kamera
                </h3>
                <ArrowRight className="h-5 w-5 text-[#647794] dark:text-[#89A0C4] shrink-0 transition-transform duration-200 group-hover:translate-x-1" />
              </div>
              <p className="mt-1 text-sm text-[#526581] dark:text-[#94AACD]">
                Ovaj telefon ostaje u bebinoj sobi pored kreveca.
              </p>
            </div>
          </button>

          {/* Role Card: Roditeljski TV */}
          <button
            type="button"
            onClick={onStartTvMode}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-[22px] bg-white/90 dark:bg-[#0D172B]/90 p-4 sm:p-5 text-left border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_4px_16px_-10px_rgba(11,23,42,0.06)] transition-all duration-200 hover:border-[#A8C7FA] dark:hover:border-[#34548F] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0B172A]"
          >
            <div className="flex h-12 w-12 sm:h-13 sm:w-13 shrink-0 items-center justify-center rounded-2xl bg-[#E9F0FC] dark:bg-[#162749] text-[#285EC7] dark:text-[#9AC2FF]">
              <Tv className="h-6 w-6" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-lg font-bold text-[#0B172A] dark:text-white">
                  Roditeljski TV prikaz
                </h3>
                <ChevronRight className="h-5 w-5 text-[#647794] dark:text-[#89A0C4] shrink-0 transition-transform duration-200 group-hover:translate-x-1" />
              </div>
              <p className="mt-0.5 text-xs sm:text-sm text-[#526581] dark:text-[#94AACD]">
                Pregled na velikom ekranu (Android TV / Google TV, samo gledanje i slušanje).
              </p>
            </div>
          </button>

          {/* Cohesive segmented quick utility dock */}
          <div className="grid grid-cols-3 rounded-2xl bg-white dark:bg-[#0D172B] border border-[#DCE4F0] dark:border-[#1E2F52] p-1.5 shadow-sm divide-x divide-[#E8EEF6] dark:divide-[#1C2C4A]">
            <button
              type="button"
              onClick={() => onNavigate('pairing')}
              className="flex items-center justify-center gap-2 rounded-l-xl px-3 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-[#EAF1FF] hover:bg-[#F3F7FE] dark:hover:bg-[#152544] transition-colors min-h-[46px]"
            >
              <QrCode className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
              <span className="truncate">Poveži</span>
            </button>
            <button
              type="button"
              onClick={() => onNavigate('history')}
              className="flex items-center justify-center gap-2 px-3 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-[#EAF1FF] hover:bg-[#F3F7FE] dark:hover:bg-[#152544] transition-colors min-h-[46px]"
            >
              <History className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
              <span className="truncate">Istorija</span>
            </button>
            <button
              type="button"
              onClick={() => onNavigate('settings')}
              className="flex items-center justify-center gap-2 rounded-r-xl px-3 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-[#EAF1FF] hover:bg-[#F3F7FE] dark:hover:bg-[#152544] transition-colors min-h-[46px]"
            >
              <Settings className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
              <span className="truncate">Podešavanja</span>
            </button>
          </div>
        </section>
      </div>

      {savedDevices.length > 0 && (
        <section className="mx-5 sm:mx-6 md:mx-0 mt-8 rounded-[26px] bg-white dark:bg-[#0D172B] p-5 sm:p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-sm">
          <div className="flex flex-wrap items-center justify-between gap-4 border-b border-[#E8EEF6] dark:border-[#1C2C4A] pb-3.5">
            <div>
              <h3 className="font-display text-lg font-semibold text-[#0B172A] dark:text-white">
                Pouzdane kamere
              </h3>
              <p className="text-xs text-[#647794] dark:text-[#89A0C4]">
                Brzo povezivanje jednim dodirom.
              </p>
            </div>
            <button
              type="button"
              onClick={() => onNavigate('pairing')}
              className="text-xs font-semibold text-[#285EC7] dark:text-[#9AC2FF] hover:underline whitespace-nowrap"
            >
              Upravljaj uređajima
            </button>
          </div>
          <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {savedDevices.map((dev) => (
              <div
                key={dev.roomCode}
                className="flex items-center justify-between gap-3 rounded-2xl bg-[#F4F7FC] dark:bg-[#132240] border border-[#E2EAF6] dark:border-[#223760] p-4"
              >
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-[#0B172A] dark:text-white">
                    {dev.deviceName}
                  </p>
                  <p className="font-mono text-xs text-[#647794] dark:text-[#94AACD] tabular-nums">
                    {dev.roomCode}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => onStartParent(dev)}
                  className="rounded-xl bg-[#0B1930] dark:bg-[#9AC2FF] px-4 py-2.5 text-xs font-semibold text-white dark:text-[#071122] hover:bg-[#152B4F] shrink-0 min-h-[42px] whitespace-nowrap"
                >
                  Gledaj
                </button>
              </div>
            ))}
          </div>
        </section>
      )}
    </main>
  );
};
