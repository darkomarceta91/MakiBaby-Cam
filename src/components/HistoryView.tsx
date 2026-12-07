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
    <main className="mx-auto max-w-5xl px-4 py-8 sm:px-6">
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="font-display text-3xl font-bold text-[#0F172A]">Istorija spavanja</h1>
          <p className="mt-1 text-sm text-[#475569]">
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
            className="inline-flex items-center gap-2 rounded-xl bg-white px-4 py-2 text-xs font-semibold text-rose-700 ring-1 ring-rose-200 hover:bg-rose-50 min-h-[40px]"
          >
            <Trash2 className="h-4 w-4" />
            Obriši istoriju
          </button>
        )}
      </div>

      {sessions.length === 0 ? (
        <div className="rounded-3xl bg-white p-10 text-center shadow-sm ring-1 ring-[#0F172A]/8">
          <Clock className="mx-auto h-10 w-10 text-[#94A3B8]" />
          <h2 className="mt-4 font-display text-lg font-semibold text-[#0F172A]">
            Još nema zabeleženih sesija
          </h2>
          <p className="mt-1.5 text-sm text-[#64748B]">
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
                className="rounded-3xl bg-white p-6 shadow-sm ring-1 ring-[#0F172A]/8"
              >
                <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#0F172A]/8 pb-3">
                  <div>
                    <h2 className="font-display text-lg font-semibold text-[#0F172A]">
                      {s.deviceName}
                    </h2>
                    <p className="text-xs text-[#64748B]">
                      {s.role === 'camera' ? 'Režim: Kamera' : 'Režim: Roditeljski telefon'}
                      <span aria-hidden="true"> · </span>
                      Početak: {new Date(s.startTime).toLocaleString('sr-Latn')}
                    </p>
                  </div>
                  <span className="font-mono text-sm font-semibold text-[#0F172A] tabular-nums">
                    {formatDuration(s.startTime, s.endTime)}
                  </span>
                </div>

                <div className="mt-4 grid grid-cols-2 gap-4 sm:grid-cols-4 text-xs">
                  <div className="flex items-center gap-2 text-[#475569]">
                    <Bell className="h-4 w-4 text-[#3B6FD8]" />
                    <span>
                      Zvuk: <strong className="text-[#0F172A] tabular-nums">{s.soundAlerts}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#475569]">
                    <Activity className="h-4 w-4 text-[#3B6FD8]" />
                    <span>
                      Pokret: <strong className="text-[#0F172A] tabular-nums">{s.motionAlerts}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#475569]">
                    <WifiOff className="h-4 w-4 text-[#3B6FD8]" />
                    <span>
                      Prekidi: <strong className="text-[#0F172A] tabular-nums">{s.interruptions}</strong>
                    </span>
                  </div>
                  <div className="flex items-center gap-2 text-[#475569]">
                    <BatteryCharging className="h-4 w-4 text-[#3B6FD8]" />
                    <span>
                      Baterija:{' '}
                      <strong className="text-[#0F172A] tabular-nums">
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
