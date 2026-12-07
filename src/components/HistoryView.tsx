import React, { useState } from 'react';
import { Trash2, Clock, Bell, Activity, WifiOff, BatteryCharging } from 'lucide-react';
import { SleepSession } from '../types/monitor';
import { clearSleepSessions, getSleepSessions } from '../utils/storage';

export const HistoryView: React.FC = () => {
  const [sessions, setSessions] = useState<SleepSession[]>(() => getSleepSessions());

  function formatDuration(start: number, end: number | null): string {
    const endMs = end ?? Date.now();
    const totalMin = Math.max(1, Math.round((endMs - start) / 60000));
    const hours = Math.floor(totalMin / 60);
    const mins = totalMin % 60;
    return hours > 0 ? `${hours} h ${mins} min` : `${mins} min`;
  }

  return (
    <main className="mx-auto max-w-5xl px-5 py-7 sm:px-6 sm:py-8">
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-bold tracking-tight text-[#0B172A] dark:text-white">
            Istorija spavanja
          </h1>
          <p className="mt-1.5 text-sm text-[#526581] dark:text-[#94AACD]">
            Svi podaci o sesijama čuvaju se isključivo lokalno na ovom uređaju.
          </p>
        </div>

        {sessions.length > 0 && (
          <button
            type="button"
            onClick={() => {
              clearSleepSessions();
              setSessions([]);
            }}
            className="inline-flex items-center gap-2 rounded-xl bg-white dark:bg-[#0D172B] px-4 py-2 text-xs font-semibold text-rose-600 dark:text-rose-400 border border-rose-200 dark:border-rose-900/60 hover:bg-rose-50 dark:hover:bg-rose-950/40 min-h-[40px]"
          >
            <Trash2 className="h-4 w-4" />
            Obriši istoriju
          </button>
        )}
      </div>

      {sessions.length === 0 ? (
        <div className="rounded-[28px] bg-white dark:bg-[#0D172B] p-10 text-center border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_12px_34px_-14px_rgba(11,23,42,0.08)]">
          <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl bg-[#EBF2FE] dark:bg-[#162749] text-[#285EC7] dark:text-[#9AC2FF]">
            <Clock className="h-7 w-7" />
          </div>
          <h2 className="mt-4 font-display text-lg font-semibold text-[#0B172A] dark:text-white">
            Još nema zabeleženih sesija
          </h2>
          <p className="mx-auto mt-1.5 max-w-md text-sm text-[#526581] dark:text-[#94AACD]">
            Kada pokrenete režim Kamera ili Roditeljski telefon, trajanje, broj alarma i prekidi veze biće sačuvani ovde.
          </p>
        </div>
      ) : (
        <div className="space-y-4">
          {sessions.map((s) => {
            const batteryDiff =
              s.startBattery !== null && s.endBattery !== null
                ? s.startBattery - s.endBattery
                : null;
            return (
              <article
                key={s.id}
                className="rounded-[24px] bg-white dark:bg-[#0D172B] p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-sm"
              >
                <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#E8EEF6] dark:border-[#1C2C4A] pb-3.5">
                  <div>
                    <h2 className="font-display text-lg font-semibold text-[#0B172A] dark:text-white">
                      {s.deviceName}
                    </h2>
                    <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                      {s.role === 'camera' ? 'Režim: Kamera' : 'Režim: Roditeljski telefon'}
                      <span aria-hidden="true"> · </span>
                      Početak: {new Date(s.startTime).toLocaleString('sr-Latn')}
                    </p>
                  </div>
                  <span className="font-mono text-sm font-semibold text-[#285EC7] dark:text-[#9AC2FF] tabular-nums">
                    {formatDuration(s.startTime, s.endTime)}
                  </span>
                </div>

                <div className="mt-4 grid grid-cols-2 gap-4 sm:grid-cols-4 text-xs">
                  <div className="flex items-center gap-2 text-[#526581] dark:text-[#94AACD]">
                    <Bell className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF]" />
                    <span>
                      Zvuk: <strong className="text-[#0B172A] dark:text-white tabular-nums">{s.soundAlerts}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#526581] dark:text-[#94AACD]">
                    <Activity className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF]" />
                    <span>
                      Pokret: <strong className="text-[#0B172A] dark:text-white tabular-nums">{s.motionAlerts}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#526581] dark:text-[#94AACD]">
                    <WifiOff className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF]" />
                    <span>
                      Prekidi: <strong className="text-[#0B172A] dark:text-white tabular-nums">{s.interruptions}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#526581] dark:text-[#94AACD]">
                    <BatteryCharging className="h-4 w-4 text-[#285EC7] dark:text-[#9AC2FF]" />
                    <span>
                      Baterija:{' '}
                      <strong className="text-[#0B172A] dark:text-white tabular-nums">
                        {batteryDiff !== null
                          ? `${s.startBattery}% → ${s.endBattery}%`
                          : 'N/A'}
                      </strong>
                    </span>
                  </div>
                </div>
              </article>
            );
          })}
        </div>
      )}
    </main>
  );
};
