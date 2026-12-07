import React, { useState } from 'react';
import { Check, Shield, Lock, RotateCcw } from 'lucide-react';
import { DeviceRole, MonitorSettings } from '../types/monitor';
import { clearRegisteredDeviceRole, saveSettings } from '../utils/storage';

interface SettingsViewProps {
  settings: MonitorSettings;
  rememberedRole: DeviceRole | null;
  onUpdateSettings: (next: MonitorSettings) => void;
  onRoleReset: () => void;
  onOpenAdminPanel: (adminBearerToken: string) => void;
}

export const SettingsView: React.FC<SettingsViewProps> = ({
  settings,
  rememberedRole,
  onUpdateSettings,
  onRoleReset,
  onOpenAdminPanel,
}) => {
  const [draft, setDraft] = useState<MonitorSettings>(settings);
  const [saved, setSaved] = useState(false);

  // Hidden Admin PIN trigger (tap version footer 5 times)
  const [tapCount, setTapCount] = useState(0);
  const [showPinModal, setShowPinModal] = useState(false);
  const [pinMode, setPinMode] = useState<'verify' | 'claim'>('verify');
  const [pinInput, setPinInput] = useState('');
  const [pinError, setPinError] = useState<string | null>(null);
  const [pinBusy, setPinBusy] = useState(false);

  function handleSave(e: React.FormEvent) {
    e.preventDefault();
    saveSettings(draft);
    onUpdateSettings(draft);
    setSaved(true);
    setTimeout(() => setSaved(false), 2500);
  }

  async function handleSecretVersionTap() {
    const next = tapCount + 1;
    if (next < 5) {
      setTapCount(next);
      return;
    }
    setTapCount(0);
    setPinError(null);
    setPinInput('');
    try {
      const res = await fetch('/api/admin/status');
      const data = await res.json();
      setPinMode(data.pinConfigured ? 'verify' : 'claim');
    } catch {
      setPinMode('verify');
    }
    setShowPinModal(true);
  }

  async function submitAdminPin(e: React.FormEvent) {
    e.preventDefault();
    setPinError(null);
    setPinBusy(true);
    try {
      const endpoint = pinMode === 'claim' ? '/api/admin/claim' : '/api/admin/verify';
      const res = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: pinInput }),
      });
      const data = await res.json();
      if (!res.ok || !data.token) {
        setPinError(data.error || 'Neispravan PIN.');
        setPinBusy(false);
        return;
      }
      setShowPinModal(false);
      setPinInput('');
      onOpenAdminPanel(data.token);
    } catch {
      setPinError('Provera trenutno nije dostupna.');
    } finally {
      setPinBusy(false);
    }
  }

  return (
    <main className="mx-auto max-w-3xl px-5 py-7 sm:px-6 sm:py-8">
      <div className="mb-7">
        <h1 className="font-display text-2xl sm:text-3xl font-bold tracking-tight text-[#0B172A] dark:text-white">
          Podešavanja
        </h1>
        <p className="mt-1.5 text-sm text-[#526581] dark:text-[#94AACD]">
          Prilagodite obaveštenja za zvuk, pokret i rad kamere u dečijoj sobi.
        </p>
      </div>

      <form onSubmit={handleSave} className="space-y-6">
        <section className="rounded-[26px] bg-white dark:bg-[#0D172B] p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_12px_34px_-14px_rgba(11,23,42,0.08)] space-y-5">
          <h2 className="font-display text-lg font-semibold text-[#0B172A] dark:text-white">Zvuk i pokret</h2>

          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0B172A] dark:text-white">Obaveštenja za zvuk</p>
              <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                Javite kada se beba probudi ili zaplače u sobi.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.soundAlertsEnabled}
              onChange={(e) => setDraft({ ...draft, soundAlertsEnabled: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#285EC7]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#526581] dark:text-[#94AACD] mb-1.5">
              <span>Osetljivost mikrofona</span>
              <span className="font-mono tabular-nums">{draft.soundSensitivity}%</span>
            </div>
            <input
              type="range"
              min={10}
              max={95}
              value={draft.soundSensitivity}
              onChange={(e) => setDraft({ ...draft, soundSensitivity: Number(e.target.value) })}
              className="w-full accent-[#285EC7]"
            />
          </div>

          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0B172A] dark:text-white">Prepoznavanje plača</p>
              <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                Lokalna analiza glasa na samom telefonu bez slanja snimaka na internet.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.localCryDetectionEnabled}
              onChange={(e) =>
                setDraft({ ...draft, localCryDetectionEnabled: e.target.checked })
              }
              className="h-5 w-5 shrink-0 accent-[#285EC7]"
            />
          </div>

          <div className="flex items-center justify-between gap-4 border-t border-[#E8EEF6] dark:border-[#1C2C4A] pt-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0B172A] dark:text-white">Obaveštenja za pokret</p>
              <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                Ignoriše promene svetla u sobi kako ne bi bilo lažnih alarma.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.motionAlertsEnabled}
              onChange={(e) => setDraft({ ...draft, motionAlertsEnabled: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#285EC7]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#526581] dark:text-[#94AACD] mb-1.5">
              <span>Osetljivost pokreta</span>
              <span className="font-mono tabular-nums">{draft.motionSensitivity}%</span>
            </div>
            <input
              type="range"
              min={10}
              max={95}
              value={draft.motionSensitivity}
              onChange={(e) => setDraft({ ...draft, motionSensitivity: Number(e.target.value) })}
              className="w-full accent-[#285EC7]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#526581] dark:text-[#94AACD] mb-1.5">
              <span>Minimalna pauza između obaveštenja</span>
              <span className="font-mono tabular-nums">{draft.alertCooldownSec} s</span>
            </div>
            <input
              type="range"
              min={5}
              max={60}
              step={5}
              value={draft.alertCooldownSec}
              onChange={(e) => setDraft({ ...draft, alertCooldownSec: Number(e.target.value) })}
              className="w-full accent-[#285EC7]"
            />
          </div>

          <div className="flex items-center justify-between gap-4 border-t border-[#E8EEF6] dark:border-[#1C2C4A] pt-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0B172A] dark:text-white">Zatamni ekran kamere noću</p>
              <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                Štedi bateriju i ne osvetljava sobu dok beba spava.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.autoDimCameraScreen}
              onChange={(e) => setDraft({ ...draft, autoDimCameraScreen: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#285EC7]"
            />
          </div>
        </section>

        {rememberedRole && rememberedRole !== 'PARENT_TV' && (
          <section className="rounded-[26px] bg-white dark:bg-[#0D172B] p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-sm flex flex-wrap items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-semibold text-[#0B172A] dark:text-white">
                Uloga ovog telefona:{' '}
                {rememberedRole === 'CAMERA' ? 'Kamera u sobi' : 'Roditeljski telefon'}
              </p>
              <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                Možete promeniti ulogu ako želite da ovaj telefon koristite na drugi način.
              </p>
            </div>
            <button
              type="button"
              onClick={() => {
                clearRegisteredDeviceRole();
                onRoleReset();
              }}
              className="inline-flex items-center gap-2 rounded-xl bg-[#F4F7FC] dark:bg-[#132240] px-4 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#E7EFFD] dark:hover:bg-[#1B315C] min-h-[42px]"
            >
              <RotateCcw className="h-4 w-4" />
              Promeni ulogu
            </button>
          </section>
        )}

        <section className="rounded-[24px] bg-[#EBF2FE]/70 dark:bg-[#0F1B33] p-6 border border-[#C8DAF7] dark:border-[#223760] space-y-2 text-xs text-[#4F6380] dark:text-[#A4B9DA]">
          <div className="flex items-center gap-2 text-sm font-semibold text-[#0B172A] dark:text-white">
            <Shield className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
            Privatnost vaše porodice na prvom mestu
          </div>
          <p>
            Slika i zvuk se prenose direktno šifrovanom vezom i nikada se ne snimaju niti čuvaju u oblaku.
          </p>
        </section>

        <button
          type="submit"
          className="flex w-full items-center justify-center gap-2 rounded-2xl bg-[#0B1930] dark:bg-[#9AC2FF] py-3.5 text-sm font-semibold text-white dark:text-[#071122] shadow-sm hover:bg-[#152B4F] dark:hover:bg-[#B8D5FF] min-h-[48px] transition-colors"
        >
          {saved ? <Check className="h-4 w-4 text-[#A8C7FA] dark:text-[#071122]" /> : null}
          {saved ? 'Podešavanja su sačuvana' : 'Sačuvaj podešavanja'}
        </button>
      </form>

      {/* Quiet consumer footer — 5 taps unlocks hidden Administrator PIN gate */}
      <div className="mt-10 text-center">
        <button
          type="button"
          onClick={handleSecretVersionTap}
          className="text-xs text-[#647794] dark:text-[#7E96BD] hover:text-[#0B172A] dark:hover:text-white select-none py-2 px-4"
        >
          MakiBaby Sleep · Verzija 1.0
        </button>
      </div>

      {showPinModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4 backdrop-blur-sm">
          <div className="w-full max-w-sm rounded-[26px] bg-white dark:bg-[#0D172B] border border-[#DCE4F0] dark:border-[#223760] p-6 shadow-xl">
            <div className="flex items-center gap-2.5 text-[#0B172A] dark:text-white">
              <Lock className="h-5 w-5 text-[#285EC7] dark:text-[#9AC2FF]" />
              <h2 className="font-display text-lg font-bold">
                {pinMode === 'claim'
                  ? 'Postavite Administrator PIN'
                  : 'Administrator pristup'}
              </h2>
            </div>
            <p className="mt-1.5 text-xs text-[#526581] dark:text-[#94AACD]">
              {pinMode === 'claim'
                ? 'Prvi put otvarate napredna podešavanja. Unesite željeni PIN (najmanje 4 karaktera).'
                : 'Unesite administrator PIN za naprednu dijagnostiku i podešavanja infrastrukture.'}
            </p>
            <form onSubmit={submitAdminPin} className="mt-4 space-y-3">
              <input
                type="password"
                value={pinInput}
                onChange={(e) => setPinInput(e.target.value)}
                placeholder="Unesite PIN"
                autoFocus
                className="w-full rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-[#F4F7FC] dark:bg-[#091325] px-3.5 py-2.5 text-sm text-[#0B172A] dark:text-white"
              />
              {pinError && <p className="text-xs text-rose-600 dark:text-rose-400">{pinError}</p>}
              <div className="flex gap-2.5 pt-1">
                <button
                  type="button"
                  onClick={() => setShowPinModal(false)}
                  className="flex-1 rounded-xl bg-[#F4F7FC] dark:bg-[#132240] py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white"
                >
                  Otkaži
                </button>
                <button
                  type="submit"
                  disabled={pinBusy || pinInput.length < 4}
                  className="flex-1 rounded-xl bg-[#0B1930] dark:bg-[#9AC2FF] py-2.5 text-xs font-semibold text-white dark:text-[#071122] disabled:opacity-50"
                >
                  {pinBusy ? 'Provera...' : 'Otključaj'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </main>
  );
};
