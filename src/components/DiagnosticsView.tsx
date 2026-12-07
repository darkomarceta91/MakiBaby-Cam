import React, { useEffect, useState } from 'react';
import { CheckCircle2, AlertTriangle, XCircle, RefreshCw } from 'lucide-react';
import { AppView, MonitorSettings } from '../types/monitor';
import { runWebDiagnostics, WebDiagnosticReport } from '../utils/diagnostics';

interface DiagnosticsViewProps {
  settings: MonitorSettings;
  onNavigate?: (view: AppView) => void;
}

export const DiagnosticsView: React.FC<DiagnosticsViewProps> = ({ settings }) => {
  const [testing, setTesting] = useState(false);
  const [report, setReport] = useState<WebDiagnosticReport | null>(null);

  async function executeDiagnostics() {
    setTesting(true);
    const res = await runWebDiagnostics(settings);
    setReport(res);
    setTesting(false);
  }

  useEffect(() => {
    executeDiagnostics();
  }, []);

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="min-w-0">
          <h2 className="font-display text-xl font-bold text-[#0F172A]">Dijagnostika infrastrukture</h2>
          <p className="mt-1 text-xs text-[#475569]">
            Provera signalnog servera, STUN/TURN konekcije, dozvola i spremnosti za 4G/5G mreže.
          </p>
        </div>

        <button
          type="button"
          onClick={executeDiagnostics}
          disabled={testing}
          className="inline-flex items-center gap-2 rounded-2xl bg-[#0F172A] px-5 py-3 text-xs font-semibold text-white hover:bg-[#1E293B] disabled:opacity-60 min-h-[44px]"
        >
          <RefreshCw className={`h-4 w-4 ${testing ? 'animate-spin' : ''}`} />
          {testing ? 'Testiranje u toku...' : 'Testiraj vezu'}
        </button>
      </div>

      {report && (
        <div className="rounded-3xl bg-[#F5EFE6] p-5 ring-1 ring-[#0F172A]/8">
          <h3 className="font-display text-base font-bold text-[#0F172A]">
            {report.readyForCellular
              ? 'Sistem je spreman za Wi-Fi i udaljene 4G/5G mreže'
              : report.readyForWifi
                ? 'Spremno za Wi-Fi · Nedostaje TURN za 4G/5G mreže'
                : 'Potrebno je podešavanje infrastrukture'}
          </h3>
          <p className="mt-1 text-xs text-[#475569]">
            Testirano {new Date(report.testedAt).toLocaleTimeString('sr-Latn')}
          </p>
        </div>
      )}

      <div className="space-y-3">
        {report?.items.map((item) => {
          const Icon =
            item.status === 'PASS'
              ? CheckCircle2
              : item.status === 'WARN'
                ? AlertTriangle
                : XCircle;
          const color =
            item.status === 'PASS'
              ? 'text-emerald-700'
              : item.status === 'WARN'
                ? 'text-amber-600'
                : 'text-rose-700';

          return (
            <div
              key={item.id}
              className="flex items-start gap-4 rounded-2xl bg-white p-5 shadow-sm ring-1 ring-[#0F172A]/8"
            >
              <Icon className={`h-5 w-5 shrink-0 mt-0.5 ${color}`} />
              <div className="min-w-0 flex-1">
                <h4 className="text-sm font-semibold text-[#0F172A]">{item.title}</h4>
                <p className="mt-1 text-xs leading-relaxed text-[#475569]">{item.detail}</p>
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
};
