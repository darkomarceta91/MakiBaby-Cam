import React, { useEffect, useRef, useState } from 'react';
import { Tv, Maximize2, Volume2, VolumeX, ArrowLeft } from 'lucide-react';
import { MonitorSettings, PairedDevice } from '../types/monitor';
import {
  getOrCreateDeviceIdentity,
  getOrCreatePeerId,
  removePairedDevice,
  sanitizeRoomName,
  savePairedDevice,
  saveRegisteredDeviceRole,
  updatePairedRoomName,
} from '../utils/storage';
import { fetchEphemeralIceServers, getWebSocketUrl } from '../utils/webrtc';

interface TvMonitorViewProps {
  savedDevices: PairedDevice[];
  settings: MonitorSettings;
  isNativeTvLocked: boolean;
  onDevicesChanged?: (devices: PairedDevice[]) => void;
  onExit: () => void;
}

export const TvMonitorView: React.FC<TvMonitorViewProps> = ({
  savedDevices,
  settings,
  isNativeTvLocked,
  onDevicesChanged,
  onExit,
}) => {
  const [selectedDevice, setSelectedDevice] = useState<PairedDevice | null>(
    () => savedDevices[0] ?? null
  );
  const [manualRoomName, setManualRoomName] = useState('');
  const [showRoomForm, setShowRoomForm] = useState(() => savedDevices.length === 0);
  const [joinError, setJoinError] = useState<string | null>(null);
  const [joinBusy, setJoinBusy] = useState(false);

  const [statusMessage, setStatusMessage] = useState('Povezivanje sa bebinom kamerom...');
  const [liveConnected, setLiveConnected] = useState(false);
  const [revokedReason, setRevokedReason] = useState<string | null>(null);
  const [muted, setMuted] = useState(false);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const audioRef = useRef<HTMLAudioElement | null>(null);
  const stageRef = useRef<HTMLDivElement | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const pcRef = useRef<RTCPeerConnection | null>(null);

  const [peerId] = useState(() => getOrCreatePeerId());
  const [identity] = useState(() => getOrCreateDeviceIdentity());

  useEffect(() => {
    saveRegisteredDeviceRole('PARENT_TV');
  }, []);

  useEffect(() => {
    if (audioRef.current) {
      audioRef.current.muted = muted;
    }
  }, [muted]);

  async function handleJoinRoomByName(e: React.FormEvent) {
    e.preventDefault();
    const clean = sanitizeRoomName(manualRoomName);
    if (clean.length < 3) {
      setJoinError('Unesite naziv sobe (najmanje 3 znaka).');
      return;
    }
    setJoinError(null);
    setJoinBusy(true);
    try {
      const res = await fetch('/api/devices/register', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          roomName: clean,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          role: 'PARENT_TV',
          deviceName: 'Roditeljski TV',
          deviceType: 'ANDROID_TV',
          capabilities: { isTv: true },
        }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        setJoinError(data.error || 'Soba nije pronađena ili je uređaj blokiran.');
        setJoinBusy(false);
        return;
      }
      const nextDev: PairedDevice = {
        roomId: String(data.roomId || ''),
        roomName: String(data.roomName || clean),
        deviceName: String(data.roomName || clean),
        pairedAt: Date.now(),
      };
      const updated = savePairedDevice(nextDev);
      onDevicesChanged?.(updated);
      setRevokedReason(null);
      setSelectedDevice(nextDev);
      setShowRoomForm(false);
      setManualRoomName('');
    } catch {
      setJoinError('Veza sa serverom trenutno nije dostupna.');
    } finally {
      setJoinBusy(false);
    }
  }

  useEffect(() => {
    if (!selectedDevice) return;
    let active = true;
    let reconnectTimer: number | null = null;
    let iceServersCache: RTCIceServer[] | null = null;

    async function ensureIce() {
      if (iceServersCache) return iceServersCache;
      iceServersCache = await fetchEphemeralIceServers(settings, {
        roomId: selectedDevice!.roomId,
        roomName: selectedDevice!.roomName,
        deviceId: identity.deviceId,
        deviceSecret: identity.deviceSecret,
      });
      return iceServersCache;
    }

    function sendWs(payload: Record<string, unknown>) {
      if (wsRef.current?.readyState === WebSocket.OPEN) {
        wsRef.current.send(JSON.stringify(payload));
      }
    }

    async function setupPc(): Promise<RTCPeerConnection> {
      pcRef.current?.close();
      const iceServers = await ensureIce();
      const pc = new RTCPeerConnection({ iceServers });
      pcRef.current = pc;

      // Strictly view-only on TV (recvonly — no microphone or talkback)
      pc.addTransceiver('video', { direction: 'recvonly' });
      pc.addTransceiver('audio', { direction: 'recvonly' });

      pc.onicecandidate = (e) => {
        if (e.candidate) sendWs({ type: 'ice-candidate', candidate: e.candidate });
      };

      pc.ontrack = (e) => {
        if (e.track.kind === 'video' && videoRef.current) {
          videoRef.current.srcObject = e.streams[0] || new MediaStream([e.track]);
          videoRef.current.play().catch(() => {});
          setLiveConnected(true);
          setStatusMessage('Veza aktivna');
        }
        if (e.track.kind === 'audio' && audioRef.current) {
          audioRef.current.srcObject = e.streams[0] || new MediaStream([e.track]);
          audioRef.current.play().catch(() => {});
        }
      };

      pc.oniceconnectionstatechange = () => {
        if (pc.iceConnectionState === 'disconnected' || pc.iceConnectionState === 'failed') {
          setLiveConnected(false);
          setStatusMessage('Ponovno povezivanje...');
          sendWs({ type: 'request-offer' });
        }
      };

      return pc;
    }

    function connect() {
      if (!active) return;
      setLiveConnected(false);
      setRevokedReason(null);
      setStatusMessage('Povezivanje...');
      const ws = new WebSocket(getWebSocketUrl(settings.signalingUrl));
      wsRef.current = ws;

      ws.onopen = () => {
        sendWs({
          type: 'join',
          roomId: selectedDevice!.roomId,
          roomName: selectedDevice!.roomName,
          role: 'PARENT_TV',
          peerId,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          deviceName: 'Roditeljski TV',
          deviceType: 'ANDROID_TV',
          capabilities: { isTv: true },
        });
      };

      ws.onmessage = async (ev) => {
        const msg = JSON.parse(ev.data);
        if (msg.type === 'access-pending') {
          setStatusMessage('Čeka se odobrenje vlasnika sobe na kameri...');
        } else if (msg.type === 'joined' || msg.type === 'access-approved') {
          await ensureIce();
          if (msg.cameraOnline) {
            setStatusMessage('Uspostavljanje slike...');
            sendWs({ type: 'request-offer' });
          } else {
            setStatusMessage('Čekanje da kamera u sobi bude uključena...');
          }
        } else if (msg.type === 'camera-online') {
          sendWs({ type: 'request-offer' });
        } else if (msg.type === 'camera-offline') {
          setLiveConnected(false);
          setStatusMessage('Kamera u sobi trenutno nije aktivna');
        } else if (msg.type === 'room-renamed' && msg.roomName) {
          const newName = String(msg.roomName);
          const updated = updatePairedRoomName(String(msg.roomId || selectedDevice!.roomId), newName);
          onDevicesChanged?.(updated);
          setSelectedDevice((prev) => (prev ? { ...prev, roomName: newName, deviceName: newName } : prev));
        } else if (
          msg.type === 'device-revoked' ||
          msg.type === 'device-blocked' ||
          msg.type === 'access-rejected' ||
          msg.type === 'room-closed'
        ) {
          setRevokedReason(String(msg.message || msg.reason || 'Pristup ovom TV uređaju je uklonjen.'));
          setLiveConnected(false);
          active = false;
          if (msg.type === 'device-blocked' || msg.type === 'device-revoked' || msg.type === 'access-rejected') {
            const updated = removePairedDevice(selectedDevice!.roomId || selectedDevice!.roomName);
            onDevicesChanged?.(updated);
          }
          ws.close();
        } else if (msg.type === 'error') {
          setStatusMessage(String(msg.message || 'Greška u povezivanju.'));
        } else if (msg.type === 'offer') {
          const pc = await setupPc();
          await pc.setRemoteDescription(new RTCSessionDescription(msg.sdp));
          const answer = await pc.createAnswer();
          await pc.setLocalDescription(answer);
          sendWs({ type: 'answer', sdp: pc.localDescription });
        } else if (msg.type === 'ice-candidate' && pcRef.current && msg.candidate) {
          await pcRef.current.addIceCandidate(new RTCIceCandidate(msg.candidate)).catch(() => {});
        }
      };

      ws.onclose = (ev) => {
        if (!active) return;
        if (ev.code === 4003 || ev.code === 4004 || ev.code === 4005) {
          active = false;
          setLiveConnected(false);
          setRevokedReason(
            ev.code === 4004
              ? 'Ovaj TV uređaj je blokiran od strane vlasnika sobe.'
              : ev.code === 4005
                ? 'Vlasnik sobe je odbio zahtev za pristup.'
                : 'Pristup ovom TV uređaju je uklonjen.'
          );
          return;
        }
        setLiveConnected(false);
        setStatusMessage('Ponovno povezivanje...');
        reconnectTimer = window.setTimeout(connect, 3500);
      };
    }

    connect();

    return () => {
      active = false;
      if (reconnectTimer !== null) clearTimeout(reconnectTimer);
      pcRef.current?.close();
      wsRef.current?.close();
    };
  }, [selectedDevice?.roomId, selectedDevice?.roomName, identity.deviceId, identity.deviceSecret, peerId, settings.signalingUrl]);

  return (
    <main className="min-h-screen w-full bg-[#090E1A] text-[#FAF8F4] flex flex-col p-6 lg:p-10">
      <audio ref={audioRef} autoPlay playsInline className="hidden" />

      {/* Top 10-foot TV Header Bar */}
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-4">
          {!isNativeTvLocked && (
            <button
              type="button"
              onClick={onExit}
              className="inline-flex h-12 w-12 items-center justify-center rounded-2xl bg-[#1E293B] text-[#FAF8F4] focus:ring-4 focus:ring-[#A8C7FA]"
            >
              <ArrowLeft className="h-6 w-6" />
            </button>
          )}
          <div>
            <div className="flex items-center gap-3">
              <Tv className="h-6 w-6 text-[#A8C7FA]" />
              <h1 className="font-display text-2xl lg:text-3xl font-bold text-[#F5EFE6]">
                MakiBaby Sleep TV
              </h1>
            </div>
            <p className="mt-1 text-sm lg:text-base text-[#94A3B8]">
              {selectedDevice ? selectedDevice.roomName : 'Izaberite sobu'}
              <span aria-hidden="true"> · </span>
              <span className={liveConnected ? 'text-emerald-400 font-semibold' : 'text-[#A8C7FA]'}>
                {revokedReason || statusMessage}
              </span>
            </p>
          </div>
        </div>

        {/* Remote-friendly large focusable TV buttons (strictly view-only, no camera/mic/viewer management) */}
        <div className="flex flex-wrap items-center gap-3">
          {savedDevices.length > 1 && (
            <div className="flex items-center gap-2 rounded-2xl bg-[#1E293B] p-1.5">
              {savedDevices.map((dev) => (
                <button
                  key={dev.roomId || dev.roomName}
                  type="button"
                  onClick={() => {
                    setSelectedDevice(dev);
                    setShowRoomForm(false);
                  }}
                  className={`rounded-xl px-4 py-2.5 text-sm font-semibold focus:ring-4 focus:ring-[#A8C7FA] ${
                    (selectedDevice?.roomId || selectedDevice?.roomName) === (dev.roomId || dev.roomName)
                      ? 'bg-[#A8C7FA] text-[#0F172A]'
                      : 'text-[#FAF8F4] hover:bg-white/10'
                  }`}
                >
                  {dev.roomName}
                </button>
              ))}
            </div>
          )}

          <button
            type="button"
            onClick={() => setShowRoomForm((v) => !v)}
            className="inline-flex items-center gap-2 rounded-2xl bg-[#1E293B] px-5 py-3 text-sm font-semibold text-[#FAF8F4] focus:ring-4 focus:ring-[#A8C7FA] min-h-[48px]"
          >
            {showRoomForm ? 'Zatvori unos' : 'Druga soba'}
          </button>

          <button
            type="button"
            onClick={() => setMuted((m) => !m)}
            className="inline-flex items-center gap-2 rounded-2xl bg-[#1E293B] px-5 py-3 text-sm font-semibold text-[#FAF8F4] focus:ring-4 focus:ring-[#A8C7FA] min-h-[48px]"
          >
            {muted ? <VolumeX className="h-5 w-5 text-rose-400" /> : <Volume2 className="h-5 w-5 text-[#A8C7FA]" />}
            {muted ? 'Zvuk isključen' : 'Zvuk uključen'}
          </button>

          <button
            type="button"
            onClick={() => stageRef.current?.requestFullscreen?.().catch(() => {})}
            className="inline-flex items-center gap-2 rounded-2xl bg-[#A8C7FA] px-5 py-3 text-sm font-bold text-[#0F172A] focus:ring-4 focus:ring-white min-h-[48px]"
          >
            <Maximize2 className="h-5 w-5" />
            Ceo ekran
          </button>
        </div>
      </div>

      {/* Main 10-foot Video Stage */}
      <div
        ref={stageRef}
        className="relative flex-1 min-h-[420px] overflow-hidden rounded-3xl bg-black ring-1 ring-white/10 flex items-center justify-center"
      >
        {selectedDevice && !showRoomForm ? (
          <>
            <video ref={videoRef} playsInline autoPlay muted className="h-full w-full object-contain" />
            {!liveConnected && (
              <div className="absolute inset-0 flex flex-col items-center justify-center bg-[#090E1A]/85 px-8 text-center">
                <p className="font-display text-2xl lg:text-3xl font-bold text-[#F5EFE6]">
                  {revokedReason || statusMessage}
                </p>
                <p className="mt-3 text-sm lg:text-base text-[#94A3B8]">
                  TV prikaz je podešen isključivo za gledanje i slušanje bebine sobe.
                </p>
              </div>
            )}
          </>
        ) : (
          <form onSubmit={handleJoinRoomByName} className="w-full max-w-md px-8 py-10 text-center space-y-4">
            <p className="font-display text-2xl font-bold text-[#F5EFE6]">
              Pridružite se sobi sa TV-a
            </p>
            <p className="text-sm text-[#94A3B8]">
              Unesite samo naziv sobe. Kamera u bebinoj sobi će odobriti ovaj TV uređaj.
            </p>
            <input
              type="text"
              value={manualRoomName}
              onChange={(e) => setManualRoomName(e.target.value)}
              placeholder="npr. SOBA-4K9P2M ili Lukina soba"
              autoFocus
              className="w-full rounded-2xl border border-white/15 bg-[#1E293B] px-4 py-3.5 text-base text-white focus:outline-none focus:ring-4 focus:ring-[#A8C7FA]"
            />
            {joinError && <p className="text-sm text-rose-400">{joinError}</p>}
            <button
              type="submit"
              disabled={joinBusy}
              className="w-full rounded-2xl bg-[#A8C7FA] py-3.5 text-base font-bold text-[#0F172A] focus:ring-4 focus:ring-white disabled:opacity-60"
            >
              {joinBusy ? 'Povezivanje...' : 'Zatraži pristup'}
            </button>
          </form>
        )}
      </div>
    </main>
  );
};
