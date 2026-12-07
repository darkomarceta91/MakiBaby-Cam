import React, { useState } from 'react';
import { ArrowLeft, Check, Download, Server, Activity, Code2 } from 'lucide-react';
import { MonitorSettings } from '../types/monitor';
import { saveSettings } from '../utils/storage';
import { DiagnosticsView } from './DiagnosticsView';
import { AndroidCodeView } from './AndroidCodeView';

interface AdminViewProps {
  adminToken: string;
  settings: MonitorSettings;
  onUpdateSettings: (next: MonitorSettings) => void;
  onExitAdmin: () => void;
}

export const AdminView: React.FC<AdminViewProps> = ({
  adminToken,
  settings,
  onUpdateSettings,
  onExitAdmin,
}) => {
  const [tab, setTab] = useState<'infra' | 'diagnostics' | 'android'>('infra');
  const [draft, setDraft] = useState<MonitorSettings>(settings);
  const [saved, setSaved] = useState(false);
  const [importJson, setImportJson] = useState('');
  const [importError, setImportError] = useState<string | null>(null);

  function handleSaveInfra(e: React.FormEvent) {
    e.preventDefault();
    saveSettings(draft);
    onUpdateSettings(draft);
    setSaved(true);
    setTimeout(() => setSaved(false), 2000);
  }

  function exportConfig() {
    const data = JSON.stringify(draft, null, 2);
    const blob = new Blob([data], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'makibaby-config.json';
    a.click();
    URL.revokeObjectURL(url);
  }

  function handleImport() {
    setImportError(null);
    try {
      const parsed = JSON.parse(importJson);
      const merged = { ...draft, ...parsed };
      setDraft(merged);
      saveSettings(merged);
      onUpdateSettings(merged);
      setImportJson('');
    } catch {
      setImportError('Neispravan JSON format.');
    }
  }

  return (
    <main className="mx-auto max-w-6xl px-4 py-6 sm:px-6">
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={onExitAdmin}
            className="inline-flex h-10 w-10 items-center justify-center rounded-xl bg-white ring-1 ring-[#0F172A]/10 hover:bg-[#F5EFE6]"
          >
            <ArrowLeft className="h-4 w-4" />
          </button>
          <div>
            <h1 className="font-display text-2xl font-bold text-[#0F172A]">
              Administrator podešavanja
            </h1>
            <p className="text-xs text-[#64748B]">
              Napredna infrastruktura, dijagnostika i Android Studio projekat.
            </p>
          </div>
        </div>

        <div className="flex items-center gap-1 rounded-xl bg-[#F5EFE6] p-1">
          <button
            type="button"
            onClick={() => setTab('infra')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold ${
              tab === 'infra' ? 'bg-[#0F172A] text-white' : 'text-[#0F172A]'
            }`}
          >
            <Server className="h-3.5 w-3.5" />
            Serveri
          </button>
          <button
            type="button"
            onClick={() => setTab('diagnostics')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold ${
              tab === 'diagnostics' ? 'bg-[#0F172A] text-white' : 'text-[#0F172A]'
            }`}
          >
            <Activity className="h-3.5 w-3.5" />
            Dijagnostika
          </button>
          <button
            type="button"
            onClick={() => setTab('android')}
            className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs font-semibold ${
              tab === 'android' ? 'bg-[#0F172A] text-white' : 'text-[#0F172A]'
            }`}
          >
            <Code2 className="h-3.5 w-3.5" />
            Android projekat
          </button>
        </div>
      </div>

      {tab === 'infra' && (
        <div className="space-y-6">
          <form
            onSubmit={handleSaveInfra}
            className="rounded-3xl bg-white p-6 shadow-sm ring-1 ring-[#0F172A]/8 space-y-4"
          >
            <h2 className="font-display text-lg font-semibold text-[#0F172A]">
              Signaling & STUN/TURN Override
            </h2>
            <p className="text-xs text-[#475569]">
              U normalnom radu ova polja ostaju prazna jer aplikacija automatski preuzima udaljene konfiguracije i privremene TURN kredencijale sa servera.
            </p>
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label className="block text-xs text-[#475569] mb-1">WebSocket Signaling URL</label>
                <input
                  type="text"
                  value={draft.signalingUrl}
                  onChange={(e) => setDraft({ ...draft, signalingUrl: e.target.value })}
                  placeholder="Prazno = podrazumevani /ws"
                  className="w-full rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 font-mono text-xs"
                />
              </div>
              <div>
                <label className="block text-xs text-[#475569] mb-1">STUN URL</label>
                <input
                  type="text"
                  value={draft.stunUrl}
                  onChange={(e) => setDraft({ ...draft, stunUrl: e.target.value })}
                  className="w-full rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 font-mono text-xs"
                />
              </div>
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <input
                type="text"
                value={draft.turnUrl}
                onChange={(e) => setDraft({ ...draft, turnUrl: e.target.value })}
                placeholder="TURN override URL"
                className="rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 font-mono text-xs"
              />
              <input
                type="text"
                value={draft.turnUsername}
                onChange={(e) => setDraft({ ...draft, turnUsername: e.target.value })}
                placeholder="TURN username"
                className="rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 font-mono text-xs"
              />
              <input
                type="password"
                value={draft.turnPassword}
                onChange={(e) => setDraft({ ...draft, turnPassword: e.target.value })}
                placeholder="TURN password"
                className="rounded-xl border border-[#0F172A]/15 px-3.5 py-2.5 font-mono text-xs"
              />
            </div>

            <div className="flex flex-wrap gap-3">
              <button
                type="submit"
                className="inline-flex items-center gap-2 rounded-xl bg-[#0F172A] px-5 py-2.5 text-xs font-semibold text-white"
              >
                {saved && <Check className="h-4 w-4 text-[#A8C7FA]" />}
                {saved ? 'Sačuvano' : 'Sačuvaj override'}
              </button>
              <button
                type="button"
                onClick={exportConfig}
                className="inline-flex items-center gap-2 rounded-xl bg-[#F5EFE6] px-4 py-2.5 text-xs font-semibold text-[#0F172A]"
              >
                <Download className="h-4 w-4" />
                Izvezi JSON konfiguraciju
              </button>
            </div>
          </form>

          <div className="rounded-3xl bg-white p-6 shadow-sm ring-1 ring-[#0F172A]/8 space-y-3">
            <h3 className="font-display text-base font-semibold text-[#0F172A]">
              Uvoz konfiguracije (JSON)
            </h3>
            <textarea
              rows={3}
              value={importJson}
              onChange={(e) => setImportJson(e.target.value)}
              placeholder='{"signalingUrl": "wss://..."}'
              className="w-full rounded-xl border border-[#0F172A]/15 p-3 font-mono text-xs"
            />
            {importError && <p className="text-xs text-rose-700">{importError}</p>}
            <button
              type="button"
              onClick={handleImport}
              className="rounded-xl bg-[#0F172A] px-4 py-2 text-xs font-semibold text-white"
            >
              Primeni JSON
            </button>
          </div>
        </div>
      )}

      {tab === 'diagnostics' && <DiagnosticsView settings={draft} onNavigate={() => {}} />}

      {tab === 'android' && <AndroidCodeView adminToken={adminToken} />}
    </main>
  );
};
