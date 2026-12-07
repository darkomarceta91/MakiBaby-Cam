import React, { useEffect, useRef, useState } from 'react';
import QRCode from 'qrcode';
import jsQR from 'jsqr';
import { QrCode, RefreshCw, ScanLine, Trash2, Copy, Check, ArrowRight } from 'lucide-react';
import { PairedDevice } from '../types/monitor';
import {
  generateCameraCredentials,
  getOrCreateCameraCredentials,
  getOrCreateDeviceIdentity,
  removePairedDevice,
  savePairedDevice,
  saveRegisteredDeviceRole,
} from '../utils/storage';

interface PairingViewProps {
  savedDevices: PairedDevice[];
  onDevicesChanged: (devices: PairedDevice[]) => void;
  onConnectAsParent: (device: PairedDevice) => void;
  onStartAsCamera: () => void;
}

export const PairingView: React.FC<PairingViewProps> = ({
  savedDevices,
  onDevicesChanged,
  onConnectAsParent,
  onStartAsCamera,
}) => {
  const [roleTab, setRoleTab] = useState<'camera' | 'parent'>('camera');
  const [creds, setCreds] = useState(() => getOrCreateCameraCredentials());
  const [qrDataUrl, setQrDataUrl] = useState<string>('');
  const [copied, setCopied] = useState(false);

  const [manualCode, setManualCode] = useState('');
  const [manualToken, setManualToken] = useState('');
  const [manualName, setManualName] = useState('Bebina soba');
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const [scanning, setScanning] = useState(false);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const rafRef = useRef<number | null>(null);

  useEffect(() => {
    const payload = JSON.stringify({
      app: 'makibaby-sleep',
      v: 2,
      roomCode: creds.roomCode,
      authToken: creds.authToken,
      deviceName: 'Bebina soba',
    });
    QRCode.toDataURL(payload, {
      width: 240,
      margin: 2,
      color: { dark: '#0F172A', light: '#FFFFFF' },
    })
      .then(setQrDataUrl)
      .catch(() => {});
  }, [creds]);

  useEffect(() => {
    return () => {
      stopScanner();
    };
  }, []);

  function stopScanner() {
    if (rafRef.current !== null) {
      cancelAnimationFrame(rafRef.current);
      rafRef.current = null;
    }
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    }
    setScanning(false);
  }

  async function completeParentPairing(device: PairedDevice) {
    const identity = getOrCreateDeviceIdentity();
    saveRegisteredDeviceRole('PARENT_MOBILE');
    try {
      const res = await fetch('/api/devices/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          roomCode: device.roomCode,
          authToken: device.authToken,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          role: 'PARENT_MOBILE',
          deviceName: 'Roditeljski telefon',
          capabilities: { isTv: false },
        }),
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({}));
        setErrorMsg(err.error || 'Uparivanje nije uspelo. Proverite kod i pokušajte ponovo.');
        return;
      }
    } catch {
      // Offline / transient network recovery will re-register over WebSocket join
    }
    const updated = savePairedDevice(device);
    onDevicesChanged(updated);
    onConnectAsParent(device);
  }

  async function startScanner() {
    setErrorMsg(null);
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: 'environment' } },
        audio: false,
      });
      streamRef.current = stream;
      setScanning(true);

      setTimeout(() => {
        if (videoRef.current) {
          videoRef.current.srcObject = stream;
          videoRef.current.play().catch(() => {});
          scanFrameLoop();
        }
      }, 100);
    } catch {
      setErrorMsg('Kamera za skeniranje nije dostupna. Unesite kod ručno ispod.');
    }
  }

  function scanFrameLoop() {
    const video = videoRef.current;
    if (!video || !streamRef.current) return;

    if (video.readyState >= 2 && video.videoWidth > 0) {
      const canvas = document.createElement('canvas');
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      const ctx = canvas.getContext('2d');
      if (ctx) {
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const imageData = ctx.getImageData(0, 0, canvas.width, canvas.height);
        const code = jsQR(imageData.data, imageData.width, imageData.height);
        if (code?.data) {
          try {
            const parsed = JSON.parse(code.data);
            if (parsed.app === 'makibaby-sleep' && parsed.roomCode && parsed.authToken) {
              stopScanner();
              const newDevice: PairedDevice = {
                roomCode: String(parsed.roomCode).trim().toUpperCase(),
                authToken: String(parsed.authToken).trim(),
                deviceName: String(parsed.deviceName || 'Bebina soba'),
                pairedAt: Date.now(),
              };
              completeParentPairing(newDevice);
              return;
            }
          } catch {
            // ignore
          }
        }
      }
    }
    rafRef.current = requestAnimationFrame(scanFrameLoop);
  }

  function handleCopyCreds() {
    const text = `Kod sobe: ${creds.roomCode}\nSigurnosni ključ: ${creds.authToken}`;
    navigator.clipboard?.writeText(text).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    });
  }

  function handleManualPair(e: React.FormEvent) {
    e.preventDefault();
    setErrorMsg(null);
    const cleanCode = manualCode.trim().toUpperCase();
    const cleanToken = manualToken.trim();
    if (cleanCode.length < 4 || cleanToken.length < 8) {
      setErrorMsg('Unesite kod sobe (npr. MAKI-XXXXXX) i sigurnosni ključ.');
      return;
    }
    const newDevice: PairedDevice = {
      roomCode: cleanCode,
      authToken: cleanToken,
      deviceName: manualName.trim() || `Kamera ${cleanCode}`,
      pairedAt: Date.now(),
    };
    completeParentPairing(newDevice);
  }

  return (
    <main className="mx-auto max-w-4xl px-5 py-7 sm:px-6 sm:py-8">
      <div className="mb-6">
        <h1 className="font-display text-2xl sm:text-3xl font-bold tracking-tight text-[#0B172A] dark:text-white">
          Poveži uređaje
        </h1>
        <p className="mt-1.5 text-sm text-[#526581] dark:text-[#94AACD]">
          Uparivanje se radi samo jednom — aplikacija zauvek pamti pouzdane uređaje.
        </p>
      </div>

      <div className="mb-6 grid grid-cols-2 gap-2 rounded-2xl bg-white dark:bg-[#0D172B] border border-[#DCE4F0] dark:border-[#1E2F52] p-1.5 shadow-sm">
        <button
          type="button"
          onClick={() => {
            stopScanner();
            setRoleTab('camera');
          }}
          className={`rounded-xl py-3 px-3 text-xs sm:text-sm font-semibold transition-all min-h-[46px] ${
            roleTab === 'camera'
              ? 'bg-[#0B1930] dark:bg-[#9AC2FF] text-white dark:text-[#071122] shadow-sm'
              : 'text-[#526581] dark:text-[#94AACD] hover:text-[#0B172A] dark:hover:text-white'
          }`}
        >
          Telefon u bebinoj sobi
        </button>
        <button
          type="button"
          onClick={() => setRoleTab('parent')}
          className={`rounded-xl py-3 px-3 text-xs sm:text-sm font-semibold transition-all min-h-[46px] ${
            roleTab === 'parent'
              ? 'bg-[#0B1930] dark:bg-[#9AC2FF] text-white dark:text-[#071122] shadow-sm'
              : 'text-[#526581] dark:text-[#94AACD] hover:text-[#0B172A] dark:hover:text-white'
          }`}
        >
          Roditeljski telefon
        </button>
      </div>

      {roleTab === 'camera' ? (
        <section className="rounded-[28px] bg-white dark:bg-[#0D172B] p-6 sm:p-8 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_12px_34px_-14px_rgba(11,23,42,0.1)]">
          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <h2 className="font-display text-xl font-semibold text-[#0B172A] dark:text-white">
                Pokažite ovaj QR kod drugom telefonu ili TV-u
              </h2>
              <p className="mt-1 text-sm text-[#526581] dark:text-[#94AACD]">
                Nakon skeniranja dodirnite dugme na dnu da pokrenete kameru u sobi.
              </p>
            </div>
            <QrCode className="h-6 w-6 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
          </div>

          <div className="mt-6 flex flex-col items-center rounded-2xl bg-[#F4F7FC] dark:bg-[#132240] border border-[#E2EAF6] dark:border-[#223760] p-6">
            {qrDataUrl ? (
              <img
                src={qrDataUrl}
                alt="QR kod za uparivanje kamere"
                className="h-52 w-52 rounded-2xl bg-white p-2.5 shadow-sm"
              />
            ) : (
              <div className="flex h-52 w-52 items-center justify-center rounded-2xl bg-white text-xs text-[#64748B]">
                Generisanje QR koda...
              </div>
            )}

            <div className="mt-4 w-full space-y-1.5 text-center">
              <p className="font-mono text-lg font-bold tracking-wider text-[#0B172A] dark:text-white tabular-nums">
                {creds.roomCode}
              </p>
              <p className="font-mono text-xs text-[#647794] dark:text-[#94AACD] break-all">
                Ključ: {creds.authToken}
              </p>
            </div>

            <div className="mt-5 flex flex-wrap items-center justify-center gap-3">
              <button
                type="button"
                onClick={handleCopyCreds}
                className="inline-flex items-center gap-2 rounded-xl bg-white dark:bg-[#0D172B] px-4 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#EDF3FD] dark:hover:bg-[#182B50] min-h-[42px]"
              >
                {copied ? <Check className="h-4 w-4 text-emerald-600 dark:text-emerald-400" /> : <Copy className="h-4 w-4" />}
                {copied ? 'Kopirano' : 'Kopiraj kod'}
              </button>
              <button
                type="button"
                onClick={() => setCreds(generateCameraCredentials())}
                className="inline-flex items-center gap-2 rounded-xl bg-white dark:bg-[#0D172B] px-4 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#EDF3FD] dark:hover:bg-[#182B50] min-h-[42px]"
              >
                <RefreshCw className="h-4 w-4" />
                Novi kod
              </button>
            </div>
          </div>

          <button
            type="button"
            onClick={onStartAsCamera}
            className="mt-5 flex w-full items-center justify-center gap-2 rounded-2xl bg-[#0B1930] dark:bg-[#9AC2FF] px-5 py-4 text-base font-semibold text-white dark:text-[#071122] shadow-sm hover:bg-[#152B4F] dark:hover:bg-[#B8D5FF] transition-colors min-h-[54px]"
          >
            Pokreni kameru u sobi
            <ArrowRight className="h-5 w-5" />
          </button>
        </section>
      ) : (
        <section className="rounded-[28px] bg-gradient-to-br from-white via-white to-[#EDF3FD] dark:from-[#0F1B33] dark:to-[#162749] p-6 sm:p-8 border border-[#C8DAF7] dark:border-[#27406F] shadow-[0_12px_34px_-14px_rgba(40,94,199,0.16)]">
          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <h2 className="font-display text-xl font-semibold text-[#0B172A] dark:text-white">
                Skenirajte QR kod sa telefona kod bebe
              </h2>
              <p className="mt-1 text-sm text-[#526581] dark:text-[#A4B9DA]">
                Uperite kameru u QR kod da povežete uređaje.
              </p>
            </div>
            <ScanLine className="h-6 w-6 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
          </div>

          <div className="mt-5">
            {!scanning ? (
              <button
                type="button"
                onClick={startScanner}
                className="flex w-full items-center justify-center gap-2 rounded-2xl bg-gradient-to-r from-[#1C4794] to-[#2F68C4] px-5 py-4 text-base font-semibold text-white shadow-[0_10px_24px_-8px_rgba(40,94,199,0.5)] hover:brightness-110 transition-all min-h-[54px]"
              >
                <ScanLine className="h-5 w-5 text-[#CFE0FF]" />
                Skeniraj QR kod kamerom
              </button>
            ) : (
              <div className="space-y-3">
                <div className="relative overflow-hidden rounded-2xl bg-black aspect-video">
                  <video ref={videoRef} playsInline muted className="h-full w-full object-cover" />
                </div>
                <button
                  type="button"
                  onClick={stopScanner}
                  className="w-full rounded-xl bg-white dark:bg-[#0D172B] py-3 text-sm font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F]"
                >
                  Zatvori skener
                </button>
              </div>
            )}
          </div>

          <form onSubmit={handleManualPair} className="mt-6 space-y-3.5 border-t border-[#DCE4F0] dark:border-[#223760] pt-5">
            <p className="text-sm font-semibold text-[#0B172A] dark:text-white">Ili unesite kod ručno:</p>
            <div>
              <label className="block text-xs text-[#526581] dark:text-[#94AACD] mb-1">Naziv sobe</label>
              <input
                type="text"
                value={manualName}
                onChange={(e) => setManualName(e.target.value)}
                placeholder="Bebina soba"
                className="w-full rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-white dark:bg-[#091325] px-3.5 py-3 text-sm text-[#0B172A] dark:text-white focus:outline-none focus:ring-2 focus:ring-[#285EC7]"
              />
            </div>
            <div>
              <label className="block text-xs text-[#526581] dark:text-[#94AACD] mb-1">Kod sobe</label>
              <input
                type="text"
                value={manualCode}
                onChange={(e) => setManualCode(e.target.value.toUpperCase())}
                placeholder="MAKI-XXXXXX"
                className="w-full rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-white dark:bg-[#091325] px-3.5 py-3 font-mono text-sm text-[#0B172A] dark:text-white focus:outline-none focus:ring-2 focus:ring-[#285EC7]"
              />
            </div>
            <div>
              <label className="block text-xs text-[#526581] dark:text-[#94AACD] mb-1">Sigurnosni ključ</label>
              <input
                type="text"
                value={manualToken}
                onChange={(e) => setManualToken(e.target.value)}
                placeholder="Nalepite ključ sa kamere"
                className="w-full rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-white dark:bg-[#091325] px-3.5 py-3 font-mono text-sm text-[#0B172A] dark:text-white focus:outline-none focus:ring-2 focus:ring-[#285EC7]"
              />
            </div>

            {errorMsg && <p className="text-xs font-medium text-rose-600 dark:text-rose-400">{errorMsg}</p>}

            <button
              type="submit"
              className="w-full rounded-2xl bg-white dark:bg-[#0D172B] py-3.5 text-sm font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#F3F7FE] dark:hover:bg-[#162749] min-h-[48px]"
            >
              Poveži uređaj
            </button>
          </form>
        </section>
      )}

      {savedDevices.length > 0 && (
        <section className="mt-8 rounded-[26px] bg-white dark:bg-[#0D172B] p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-sm">
          <h2 className="font-display text-lg font-semibold text-[#0B172A] dark:text-white">
            Sačuvane kamere ({savedDevices.length})
          </h2>
          <div className="mt-4 divide-y divide-[#E8EEF6] dark:divide-[#1C2C4A]">
            {savedDevices.map((dev) => (
              <div key={dev.roomCode} className="flex flex-wrap items-center justify-between gap-4 py-3.5">
                <div className="min-w-0">
                  <p className="text-sm font-semibold text-[#0B172A] dark:text-white truncate">{dev.deviceName}</p>
                  <p className="font-mono text-xs text-[#647794] dark:text-[#94AACD]">
                    {dev.roomCode} · Povezano {new Date(dev.pairedAt).toLocaleDateString('sr-Latn')}
                  </p>
                </div>
                <div className="flex items-center gap-2 shrink-0">
                  <button
                    type="button"
                    onClick={() => onConnectAsParent(dev)}
                    className="rounded-xl bg-[#0B1930] dark:bg-[#9AC2FF] px-4 py-2 text-xs font-semibold text-white dark:text-[#071122] hover:bg-[#152B4F] min-h-[42px]"
                  >
                    Otvori prenos
                  </button>
                  <button
                    type="button"
                    onClick={() => onDevicesChanged(removePairedDevice(dev.roomCode))}
                    className="inline-flex h-10 w-10 items-center justify-center rounded-xl text-rose-600 dark:text-rose-400 hover:bg-rose-50 dark:hover:bg-rose-950/40"
                    title="Ukloni kameru"
                  >
                    <Trash2 className="h-4 w-4" />
                  </button>
                </div>
              </div>
            ))}
          </div>
        </section>
      )}
    </main>
  );
};
