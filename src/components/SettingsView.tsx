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
    <main className="mx-auto max-w-3xl px-4 py-8 sm:px-6">
      <div className="mb-8">
        <h1 className="font-display text-3xl font-bold text-[#0F172A]">Podešavanja</h1>
        <p className="mt-1 text-sm text-[#475569]">
          Prilagodite obaveštenja za zvuk, pokret i rad kamere u dečijoj sobi.
        </p>
      </div>

      <form onSubmit={handleSave} className="space-y-6">
        <section className="rounded-3xl bg-white p-6 shadow-sm ring-1 ring-[#0F172A]/8 space-y-5">
          <h2 className="font-display text-lg font-semibold text-[#0F172A]">Zvuk i pokret</h2>

          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0F172A]">Obaveštenja za zvuk</p>
              <p className="text-xs text-[#64748B]">
                Javite kada se beba probudi ili zaplače u sobi.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.soundAlertsEnabled}
              onChange={(e) => setDraft({ ...draft, soundAlertsEnabled: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#0F172A]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#475569] mb-1.5">
              <span>Osetljivost mikrofona</span>
              <span className="font-mono tabular-nums">{draft.soundSensitivity}%</span>
            </div>
            <input
              type="range"
              min={10}
              max={95}
              value={draft.soundSensitivity}
              onChange={(e) => setDraft({ ...draft, soundSensitivity: Number(e.target.value) })}
              className="w-full accent-[#0F172A]"
            />
          </div>

          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0F172A]">Prepoznavanje plača</p>
              <p className="text-xs text-[#64748B]">
                Lokalna analiza glasa na samom telefonu bez slanja snimaka na internet.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.localCryDetectionEnabled}
              onChange={(e) =>
                setDraft({ ...draft, localCryDetectionEnabled: e.target.checked })
              }
              className="h-5 w-5 shrink-0 accent-[#0F172A]"
            />
          </div>

          <div className="flex items-center justify-between gap-4 border-t border-[#0F172A]/8 pt-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0F172A]">Obaveštenja za pokret</p>
              <p className="text-xs text-[#64748B]">
                Ignoriše promene svetla u sobi kako ne bi bilo lažnih alarma.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.motionAlertsEnabled}
              onChange={(e) => setDraft({ ...draft, motionAlertsEnabled: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#0F172A]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#475569] mb-1.5">
              <span>Osetljivost pokreta</span>
              <span className="font-mono tabular-nums">{draft.motionSensitivity}%</span>
            </div>
            <input
              type="range"
              min={10}
              max={95}
              value={draft.motionSensitivity}
              onChange={(e) => setDraft({ ...draft, motionSensitivity: Number(e.target.value) })}
              className="w-full accent-[#0F172A]"
            />
          </div>

          <div>
            <div className="flex justify-between text-xs font-medium text-[#475569] mb-1.5">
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
              className="w-full accent-[#0F172A]"
            />
          </div>

          <div className="flex items-center justify-between gap-4 border-t border-[#0F172A]/8 pt-4">
            <div className="min-w-0">
              <p className="text-sm font-medium text-[#0F172A]">Zatamni ekran kamere noću</p>
              <p className="text-xs text-[#64748B]">
                Štedi bateriju i ne osvetljava sobu dok beba spava.
              </p>
            </div>
            <input
              type="checkbox"
              checked={draft.autoDimCameraScreen}
              onChange={(e) => setDraft({ ...draft, autoDimCameraScreen: e.target.checked })}
              className="h-5 w-5 shrink-0 accent-[#0F172A]"
            />
          </div>
        </section>

        {rememberedRole && rememberedRole !== 'PARENT_TV' && (
          <section className="rounded-3xl bg-white p-6 shadow-sm ring-1 ring-[#0F172A]/8 flex flex-wrap items-center justify-between gap-4">
            <div className="min-w-0">
              <p className="text-sm font-semibold text-[#0F172A]">
                Uloga ovog telefona:{' '}
                {rememberedRole === 'CAMERA' ? 'Kamera u sobi' : 'Roditeljski telefon'}
              </p>
              <p className="text-xs text-[#64748B]">
                Možete promeniti ulogu ako želite da ovaj telefon koristite na drugi način.
              </p>
            </div>
            <button
              type="button"
              onClick={() => {
                clearRegisteredDeviceRole();
                onRoleReset();
              }}
              className="inline-flex items-center gap-2 rounded-xl bg-[#FAF8F4] px-4 py-2.5 text-xs font-semibold text-[#0F172A] ring-1 ring-[#0F172A]/12 hover:bg-[#F5EFE6] min-h-[42px]"
            >
              <RotateCcw className="h-4 w-4" />
              Promeni ulogu
            </button>
          </section>
        )}

        <section className="rounded-3xl bg-[#F5EFE6] p-6 ring-1 ring-[#0F172A]/8 space-y-2 text-xs text-[#475569]">
          <div className="flex items-center gap-2 text-sm font-semibold text-[#0F172A]">
            <Shield className="h-4 w-4 text-[#3B6FD8] shrink-0" />
            Privatnost vaše porodice na prvom mestu
          </div>
          <p>
            Slika i zvuk se prenose direktno šifrovanom vezom i nikada se ne snimaju niti čuvaju u oblaku.
          </p>
        </section>

        <button
          type="submit"
          className="flex w-full items-center justify-center gap-2 rounded-2xl bg-[#0F172A] py-3.5 text-sm font-semibold text-white hover:bg-[#1E293B] min-h-[48px]"
        >
          {saved ? <Check className="h-4 w-4 text-[#A8C7FA]" /> : null}
          {saved ? 'Podešavanja su sačuvana' : 'Sačuvaj podešavanja'}
        </button>
      </form>

      {/* Quiet consumer footer — 5 taps unlocks hidden Administrator PIN gate */}
      <div className="mt-10 text-center">
        <button
          type="button"
          onClick={handleSecretVersionTap}
          className="text-xs text-[#94A3B8] hover:text-[#64748B] select-none py-2 px-4"
        >
          MakiBaby Sleep · Verzija 1.0
        </button>
      </div>

      {showPinModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-sm">
          <div className="w-full max-w-sm rounded-3xl bg-white p-6 shadow-xl">
            <div className="flex items-center gap-2.5 text-[#0F172A]">
              <Lock className="h-5 w-5 text-[#3B6FD8]" />
              <h2 className="font-display text-lg font-bold">
                {pinMode === 'claim'
                  ? 'Postavite Administrator PIN'
                  : 'Administrator pristup'}
              </h2>
            </div>
            <p className="mt-1.5 text-xs text-[#475569]">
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
                className="w-full rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 text-sm text-[#0F172A]"
              />
              {pinError && <p className="text-xs text-rose-700">{pinError}</p>}
              <div className="flex gap-2.5 pt-1">
                <button
                  type="button"
                  onClick={() => setShowPinModal(false)}
                  className="flex-1 rounded-xl bg-[#FAF8F4] py-2.5 text-xs font-semibold text-[#0F172A]"
                >
                  Otkaži
                </button>
                <button
                  type="submit"
                  disabled={pinBusy || pinInput.length < 4}
                  className="flex-1 rounded-xl bg-[#0F172A] py-2.5 text-xs font-semibold text-white disabled:opacity-50"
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
