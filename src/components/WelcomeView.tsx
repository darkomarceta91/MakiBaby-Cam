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
    <main className="mx-auto max-w-7xl px-4 py-5 sm:px-6 lg:py-10">
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12 lg:items-stretch">
        {/* Left: Calm Nursery Hero */}
        <section className="lg:col-span-5 flex flex-col justify-between overflow-hidden rounded-3xl bg-[#0F172A] text-[#FAF8F4] shadow-lg">
          <div className="p-6 sm:p-8">
            <div className="flex items-center gap-4">
              <img
                src="/src/assets/images/makibaby_app_icon_1796589708054.jpg"
                alt="MakiBaby Sleep"
                referrerPolicy="no-referrer"
                className="h-14 w-14 sm:h-16 sm:w-16 rounded-2xl object-cover shadow-md ring-1 ring-white/15 shrink-0"
              />
              <div className="min-w-0">
                <h1 className="font-display text-2xl sm:text-3xl font-bold tracking-tight text-[#F5EFE6] text-balance">
                  MAKIBABY SLEEP
                </h1>
                <p className="mt-1 text-sm sm:text-base text-[#A8C7FA]">
                  Bezbednost i miran san vašeg mališana.
                </p>
              </div>
            </div>

            <p className="mt-5 text-sm leading-relaxed text-[#CBD5E1]">
              Pratite bebu uživo sa drugog telefona ili televizora — kod kuće i u pokretu. Bez podešavanja, bez reklama i bez pretplata.
            </p>

            <div className="mt-5 flex flex-wrap items-center gap-x-3 gap-y-2 text-xs text-[#94A3B8]">
              <span className="inline-flex items-center gap-1.5">
                <ShieldCheck className="h-4 w-4 text-[#A8C7FA]" />
                Šifrovana privatna veza
              </span>
              <span aria-hidden="true">·</span>
              <span className="inline-flex items-center gap-1.5">
                <Wifi className="h-4 w-4 text-[#A8C7FA]" />
                Radi na svakoj mreži
              </span>
            </div>
          </div>

          <div className="relative h-40 w-full sm:h-52 overflow-hidden border-t border-white/10">
            <img
              src="/src/assets/images/makibaby_nursery_night_1796589708386.jpg"
              alt="Miran san u dečijoj sobi"
              referrerPolicy="no-referrer"
              className="h-full w-full object-cover animate-gentle-float"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#0F172A] via-transparent to-transparent" />
          </div>
        </section>

        {/* Right: Simple Role Selection */}
        <section className="lg:col-span-7 flex flex-col justify-between gap-4">
          <div className="px-1">
            <h2 className="font-display text-lg sm:text-xl font-bold text-[#0F172A]">
              Izaberite ulogu ovog uređaja
            </h2>
            <p className="text-sm text-[#475569]">
              {rememberedRole === 'CAMERA'
                ? 'Ovaj uređaj je zapamćen kao kamera za dečiju sobu.'
                : rememberedRole === 'PARENT_MOBILE' && savedDevices.length > 0
                  ? `Povezani ste sa kamerom: ${savedDevices[0].deviceName}.`
                  : 'Jednom uparite uređaje i svaki sledeći put veza kreće automatski.'}
            </p>
          </div>

          {/* Option 1: Kamera */}
          <button
            type="button"
            onClick={onStartCamera}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-3xl bg-white p-5 sm:p-6 text-left shadow-sm ring-1 ring-[#0F172A]/10 transition-all hover:shadow-md hover:ring-[#0F172A]/25 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0F172A]"
          >
            <div className="flex h-14 w-14 sm:h-16 sm:w-16 shrink-0 items-center justify-center rounded-2xl bg-[#0F172A] text-[#A8C7FA] transition-transform group-hover:scale-105">
              <Camera className="h-7 w-7 sm:h-8 sm:w-8" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-xl font-bold text-[#0F172A]">Kamera</h3>
                <ArrowRight className="h-5 w-5 text-[#64748B] shrink-0 transition-transform group-hover:translate-x-1" />
              </div>
              <p className="mt-1 text-sm text-[#475569]">
                Ovaj telefon ostaje u bebinoj sobi pored kreveca.
              </p>
            </div>
          </button>

          {/* Option 2: Roditeljski telefon */}
          <button
            type="button"
            onClick={() => onStartParent(savedDevices[0])}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-3xl bg-[#F5EFE6] p-5 sm:p-6 text-left shadow-sm ring-1 ring-[#0F172A]/10 transition-all hover:shadow-md hover:ring-[#0F172A]/25 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0F172A]"
          >
            <div className="flex h-14 w-14 sm:h-16 sm:w-16 shrink-0 items-center justify-center rounded-2xl bg-[#1E293B] text-[#F5EFE6] transition-transform group-hover:scale-105">
              <Smartphone className="h-7 w-7 sm:h-8 sm:w-8" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-xl font-bold text-[#0F172A]">
                  Roditeljski telefon
                </h3>
                <ArrowRight className="h-5 w-5 text-[#64748B] shrink-0 transition-transform group-hover:translate-x-1" />
              </div>
              <p className="mt-1 text-sm text-[#475569]">
                {savedDevices.length > 0
                  ? `Dodirnite da odmah gledate i slušate bebu (${savedDevices[0].deviceName}).`
                  : 'Ovaj telefon koristite da gledate i čujete bebu.'}
              </p>
            </div>
          </button>

          {/* Option 3: Roditeljski TV (View-only) */}
          <button
            type="button"
            onClick={onStartTvMode}
            className="group flex w-full items-center gap-4 sm:gap-5 rounded-3xl bg-white p-5 text-left shadow-sm ring-1 ring-[#0F172A]/10 transition-all hover:shadow-md hover:ring-[#0F172A]/25 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#0F172A]"
          >
            <div className="flex h-12 w-12 sm:h-14 sm:w-14 shrink-0 items-center justify-center rounded-2xl bg-[#E2E8F0] text-[#0F172A]">
              <Tv className="h-6 w-6" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="flex items-center justify-between gap-2">
                <h3 className="font-display text-lg font-bold text-[#0F172A]">
                  Roditeljski TV prikaz
                </h3>
                <ArrowRight className="h-5 w-5 text-[#64748B] shrink-0 transition-transform group-hover:translate-x-1" />
              </div>
              <p className="mt-0.5 text-xs sm:text-sm text-[#475569]">
                Pregled preko velikog ekrana (Android TV / Google TV, samo gledanje i slušanje).
              </p>
            </div>
          </button>

          {/* Quick secondary consumer buttons */}
          <div className="grid grid-cols-3 gap-3">
            <button
              type="button"
              onClick={() => onNavigate('pairing')}
              className="flex items-center justify-center gap-2 rounded-2xl bg-white px-3 py-3 text-xs font-semibold text-[#0F172A] ring-1 ring-[#0F172A]/10 hover:bg-[#F5EFE6] transition-colors min-h-[46px]"
            >
              <QrCode className="h-4 w-4 text-[#3B6FD8] shrink-0" />
              <span className="truncate">Poveži</span>
            </button>
            <button
              type="button"
              onClick={() => onNavigate('history')}
              className="flex items-center justify-center gap-2 rounded-2xl bg-white px-3 py-3 text-xs font-semibold text-[#0F172A] ring-1 ring-[#0F172A]/10 hover:bg-[#F5EFE6] transition-colors min-h-[46px]"
            >
              <History className="h-4 w-4 text-[#3B6FD8] shrink-0" />
              <span className="truncate">Istorija</span>
            </button>
            <button
              type="button"
              onClick={() => onNavigate('settings')}
              className="flex items-center justify-center gap-2 rounded-2xl bg-white px-3 py-3 text-xs font-semibold text-[#0F172A] ring-1 ring-[#0F172A]/10 hover:bg-[#F5EFE6] transition-colors min-h-[46px]"
            >
              <Settings className="h-4 w-4 text-[#3B6FD8] shrink-0" />
              <span className="truncate">Podešavanja</span>
            </button>
          </div>
        </section>
      </div>

      {savedDevices.length > 0 && (
        <section className="mt-8 rounded-3xl bg-white p-5 sm:p-6 shadow-sm ring-1 ring-[#0F172A]/8">
          <div className="flex flex-wrap items-center justify-between gap-4 border-b border-[#0F172A]/8 pb-3">
            <div>
              <h3 className="font-display text-lg font-semibold text-[#0F172A]">
                Pouzdane kamere
              </h3>
              <p className="text-xs text-[#64748B]">Brzo povezivanje jednim dodirom.</p>
            </div>
            <button
              type="button"
              onClick={() => onNavigate('pairing')}
              className="text-xs font-semibold text-[#3B6FD8] hover:underline"
            >
              Upravljaj uređajima
            </button>
          </div>
          <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {savedDevices.map((dev) => (
              <div
                key={dev.roomCode}
                className="flex items-center justify-between gap-3 rounded-2xl bg-[#FAF8F4] p-4"
              >
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-[#0F172A]">{dev.deviceName}</p>
                  <p className="font-mono text-xs text-[#64748B] tabular-nums">{dev.roomCode}</p>
                </div>
                <button
                  type="button"
                  onClick={() => onStartParent(dev)}
                  className="rounded-xl bg-[#0F172A] px-4 py-2.5 text-xs font-semibold text-white hover:bg-[#1E293B] shrink-0 min-h-[42px]"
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
