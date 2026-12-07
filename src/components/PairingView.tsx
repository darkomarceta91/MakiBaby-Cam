import React, { useEffect, useRef, useState } from 'react';
import QRCode from 'qrcode';
import jsQR from 'jsqr';
import { QrCode, RefreshCw, ScanLine, Trash2, Copy, Check, ArrowRight } from 'lucide-react';
import { PairedDevice } from '../types/monitor';
import {
  getOrCreateCameraRoom,
  getOrCreateDeviceIdentity,
  removePairedDevice,
  renameCameraRoom,
  rotateCameraRoom,
  sanitizeRoomName,
  savePairedDevice,
  saveRegisteredDeviceRole,
} from '../utils/storage';

interface PairingViewProps {
  initialTab?: 'camera' | 'parent';
  savedDevices: PairedDevice[];
  onDevicesChanged: (devices: PairedDevice[]) => void;
  onConnectAsParent: (device: PairedDevice) => void;
  onStartAsCamera: () => void;
}

export const PairingView: React.FC<PairingViewProps> = ({
  initialTab = 'camera',
  savedDevices,
  onDevicesChanged,
  onConnectAsParent,
  onStartAsCamera,
}) => {
  const [roleTab, setRoleTab] = useState<'camera' | 'parent'>(initialTab);
  const [room, setRoom] = useState(() => getOrCreateCameraRoom());
  const [editableRoomName, setEditableRoomName] = useState(room.roomName);
  const [renameFeedback, setRenameFeedback] = useState<string | null>(null);
  const [qrDataUrl, setQrDataUrl] = useState<string>('');
  const [copied, setCopied] = useState(false);

  const [manualRoomName, setManualRoomName] = useState('');
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const [scanning, setScanning] = useState(false);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const rafRef = useRef<number | null>(null);

  useEffect(() => {
    setRoleTab(initialTab);
  }, [initialTab]);

  useEffect(() => {
    setEditableRoomName(room.roomName);
    const payload = JSON.stringify({
      app: 'makibaby-sleep',
      v: 3,
      roomId: room.roomId,
      roomName: room.roomName,
      deviceName: room.roomName,
    });
    QRCode.toDataURL(payload, {
      width: 240,
      margin: 2,
      color: { dark: '#0F172A', light: '#FFFFFF' },
    })
      .then(setQrDataUrl)
      .catch(() => {});
  }, [room]);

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

  async function completeParentPairing(roomNameInput: string, roomIdInput = '', displayName = '') {
    const cleanName = sanitizeRoomName(roomNameInput);
    if (cleanName.length < 3) {
      setErrorMsg('Unesite naziv sobe (najmanje 3 znaka).');
      return;
    }
    setErrorMsg(null);
    setBusy(true);
    const identity = getOrCreateDeviceIdentity();
    saveRegisteredDeviceRole('PARENT_MOBILE');
    let resolvedRoomId = roomIdInput;
    let resolvedRoomName = cleanName;

    try {
      const res = await fetch('/api/devices/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          roomId: roomIdInput || undefined,
          roomName: cleanName,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          role: 'PARENT_MOBILE',
          deviceName: 'Roditeljski telefon',
          deviceType: 'WEB_BROWSER',
          capabilities: { isTv: false },
        }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        setBusy(false);
        setErrorMsg(data.error || 'Soba nije pronađena ili pristup nije dozvoljen.');
        return;
      }
      if (data.roomId) resolvedRoomId = String(data.roomId);
      if (data.roomName) resolvedRoomName = String(data.roomName);
    } catch {
      setBusy(false);
      setErrorMsg('Veza sa serverom nije dostupna. Pokušajte ponovo.');
      return;
    }

    setBusy(false);
    const device: PairedDevice = {
      roomId: resolvedRoomId,
      roomName: resolvedRoomName,
      deviceName: displayName.trim() || resolvedRoomName,
      pairedAt: Date.now(),
    };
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
      setErrorMsg('Kamera za skeniranje nije dostupna. Unesite naziv sobe ispod.');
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
            const qrRoomName = sanitizeRoomName(String(parsed.roomName || parsed.roomCode || ''));
            if (parsed.app === 'makibaby-sleep' && qrRoomName.length >= 3) {
              stopScanner();
              completeParentPairing(
                qrRoomName,
                String(parsed.roomId || '').trim(),
                String(parsed.deviceName || qrRoomName)
              );
              return;
            }
          } catch {
            // ignore non-JSON frames
          }
        }
      }
    }
    rafRef.current = requestAnimationFrame(scanFrameLoop);
  }

  function handleSaveRoomName(e: React.FormEvent) {
    e.preventDefault();
    const clean = sanitizeRoomName(editableRoomName);
    if (clean.length < 3) {
      setRenameFeedback('Naziv sobe mora imati najmanje 3 znaka.');
      return;
    }
    const updated = renameCameraRoom(clean);
    setRoom(updated);
    setRenameFeedback('Naziv sobe je sačuvan.');
    setTimeout(() => setRenameFeedback(null), 2500);
  }

  function handleCopyRoomName() {
    navigator.clipboard?.writeText(room.roomName).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    });
  }

  function handleManualJoin(e: React.FormEvent) {
    e.preventDefault();
    completeParentPairing(manualRoomName);
  }

  return (
    <main className="mx-auto max-w-4xl px-5 py-7 sm:px-6 sm:py-8">
      <div className="mb-6">
        <h1 className="font-display text-2xl sm:text-3xl font-bold tracking-tight text-[#0B172A] dark:text-white">
          Poveži uređaje
        </h1>
        <p className="mt-1.5 text-sm text-[#526581] dark:text-[#94AACD]">
          Roditelji se pridružuju samo unosom naziva sobe ili QR kodom, a kamera u sobi odobrava svaki novi uređaj.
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
          Bebina soba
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
          Roditelj
        </button>
      </div>

      {roleTab === 'camera' ? (
        <section className="rounded-[28px] bg-white dark:bg-[#0D172B] p-6 sm:p-8 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-[0_12px_34px_-14px_rgba(11,23,42,0.1)]">
          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <h2 className="font-display text-xl font-semibold text-[#0B172A] dark:text-white">
                Naziv sobe i QR kod
              </h2>
              <p className="mt-1 text-sm text-[#526581] dark:text-[#94AACD]">
                Pokažite ovaj QR kod ili podelite naziv sobe. Svaki novi gledalac čeka vaše odobrenje na kameri.
              </p>
            </div>
            <QrCode className="h-6 w-6 text-[#285EC7] dark:text-[#9AC2FF] shrink-0" />
          </div>

          <div className="mt-6 flex flex-col items-center rounded-2xl bg-[#F4F7FC] dark:bg-[#132240] border border-[#E2EAF6] dark:border-[#223760] p-6">
            {qrDataUrl ? (
              <img
                src={qrDataUrl}
                alt="QR kod za ulazak u sobu"
                className="h-52 w-52 rounded-2xl bg-white p-2.5 shadow-sm"
              />
            ) : (
              <div className="flex h-52 w-52 items-center justify-center rounded-2xl bg-white text-xs text-[#64748B]">
                Generisanje QR koda...
              </div>
            )}

            <form onSubmit={handleSaveRoomName} className="mt-5 w-full max-w-md space-y-2.5">
              <label className="block text-xs font-medium text-[#526581] dark:text-[#94AACD]">
                Naziv sobe
              </label>
              <div className="flex gap-2">
                <input
                  type="text"
                  value={editableRoomName}
                  onChange={(e) => setEditableRoomName(e.target.value)}
                  maxLength={48}
                  placeholder="npr. SOBA-4K9P2M ili Lukina soba"
                  className="flex-1 rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-white dark:bg-[#091325] px-3.5 py-2.5 text-sm font-semibold text-[#0B172A] dark:text-white focus:outline-none focus:ring-2 focus:ring-[#285EC7]"
                />
                <button
                  type="submit"
                  className="rounded-xl bg-[#0B1930] dark:bg-[#9AC2FF] px-4 py-2.5 text-xs font-semibold text-white dark:text-[#071122] hover:bg-[#152B4F] shrink-0"
                >
                  Sačuvaj ime
                </button>
              </div>
              {renameFeedback && (
                <p className="text-xs font-medium text-[#285EC7] dark:text-[#9AC2FF]">{renameFeedback}</p>
              )}
            </form>

            <div className="mt-4 flex flex-wrap items-center justify-center gap-3">
              <button
                type="button"
                onClick={handleCopyRoomName}
                className="inline-flex items-center gap-2 rounded-xl bg-white dark:bg-[#0D172B] px-4 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#EDF3FD] dark:hover:bg-[#182B50] min-h-[42px]"
              >
                {copied ? <Check className="h-4 w-4 text-emerald-600 dark:text-emerald-400" /> : <Copy className="h-4 w-4" />}
                {copied ? 'Kopirano' : 'Kopiraj naziv'}
              </button>
              <button
                type="button"
                onClick={() => setRoom(rotateCameraRoom())}
                className="inline-flex items-center gap-2 rounded-xl bg-white dark:bg-[#0D172B] px-4 py-2.5 text-xs font-semibold text-[#0B172A] dark:text-white border border-[#DCE4F0] dark:border-[#27406F] hover:bg-[#EDF3FD] dark:hover:bg-[#182B50] min-h-[42px]"
              >
                <RefreshCw className="h-4 w-4" />
                Novo ime
              </button>
            </div>
          </div>

          <button
            type="button"
            onClick={onStartAsCamera}
            className="mt-5 flex w-full items-center justify-center gap-2 rounded-2xl bg-[#0B1930] dark:bg-[#9AC2FF] px-5 py-4 text-base font-semibold text-white dark:text-[#071122] shadow-sm hover:bg-[#152B4F] dark:hover:bg-[#B8D5FF] transition-colors min-h-[54px]"
          >
            Pokreni Bebinu sobu
            <ArrowRight className="h-5 w-5" />
          </button>
        </section>
      ) : (
        <section className="rounded-[28px] bg-gradient-to-br from-white via-white to-[#EDF3FD] dark:from-[#0F1B33] dark:to-[#162749] p-6 sm:p-8 border border-[#C8DAF7] dark:border-[#27406F] shadow-[0_12px_34px_-14px_rgba(40,94,199,0.16)]">
          <div className="flex items-center justify-between gap-4">
            <div className="min-w-0">
              <h2 className="font-display text-xl font-semibold text-[#0B172A] dark:text-white">
                Pridružite se sobi
              </h2>
              <p className="mt-1 text-sm text-[#526581] dark:text-[#A4B9DA]">
                Skenirajte QR kod ili unesite samo naziv sobe — kamera u sobi će odobriti vaš uređaj.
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

          <form onSubmit={handleManualJoin} className="mt-6 space-y-3.5 border-t border-[#DCE4F0] dark:border-[#223760] pt-5">
            <p className="text-sm font-semibold text-[#0B172A] dark:text-white">Ili unesite naziv sobe:</p>
            <div>
              <label className="block text-xs text-[#526581] dark:text-[#94AACD] mb-1">Naziv sobe</label>
              <input
                type="text"
                value={manualRoomName}
                onChange={(e) => setManualRoomName(e.target.value)}
                placeholder="npr. SOBA-4K9P2M ili Lukina soba"
                className="w-full rounded-xl border border-[#DCE4F0] dark:border-[#27406F] bg-white dark:bg-[#091325] px-3.5 py-3 text-sm text-[#0B172A] dark:text-white focus:outline-none focus:ring-2 focus:ring-[#285EC7]"
              />
            </div>

            {errorMsg && <p className="text-xs font-medium text-rose-600 dark:text-rose-400">{errorMsg}</p>}

            <button
              type="submit"
              disabled={busy}
              className="w-full rounded-2xl bg-[#0B1930] dark:bg-[#9AC2FF] py-3.5 text-sm font-semibold text-white dark:text-[#071122] hover:bg-[#152B4F] min-h-[48px] disabled:opacity-60"
            >
              {busy ? 'Povezivanje...' : 'Zatraži pristup sobi'}
            </button>
          </form>
        </section>
      )}

      {savedDevices.length > 0 && (
        <section className="mt-8 rounded-[26px] bg-white dark:bg-[#0D172B] p-6 border border-[#DCE4F0] dark:border-[#1E2F52] shadow-sm">
          <h2 className="font-display text-lg font-semibold text-[#0B172A] dark:text-white">
            Sačuvane sobe ({savedDevices.length})
          </h2>
          <div className="mt-4 divide-y divide-[#E8EEF6] dark:divide-[#1C2C4A]">
            {savedDevices.map((dev) => (
              <div key={dev.roomId || dev.roomName} className="flex flex-wrap items-center justify-between gap-4 py-3.5">
                <div className="min-w-0">
                  <p className="text-sm font-semibold text-[#0B172A] dark:text-white truncate">{dev.roomName}</p>
                  <p className="text-xs text-[#647794] dark:text-[#94AACD]">
                    {dev.deviceName} · Sačuvano {new Date(dev.pairedAt).toLocaleDateString('sr-Latn')}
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
                    onClick={() => onDevicesChanged(removePairedDevice(dev.roomId || dev.roomName))}
                    className="inline-flex h-10 w-10 items-center justify-center rounded-xl text-rose-600 dark:text-rose-400 hover:bg-rose-50 dark:hover:bg-rose-950/40"
                    title="Ukloni sobu"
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
