import React, { useEffect, useRef, useState } from 'react';
import { Tv, Maximize2, Volume2, VolumeX, ArrowLeft } from 'lucide-react';
import { MonitorSettings, PairedDevice } from '../types/monitor';
import {
  getOrCreateDeviceIdentity,
  getOrCreatePeerId,
  saveRegisteredDeviceRole,
} from '../utils/storage';
import { fetchEphemeralIceServers, getWebSocketUrl } from '../utils/webrtc';

interface TvMonitorViewProps {
  savedDevices: PairedDevice[];
  settings: MonitorSettings;
  isNativeTvLocked: boolean;
  onExit: () => void;
}

export const TvMonitorView: React.FC<TvMonitorViewProps> = ({
  savedDevices,
  settings,
  isNativeTvLocked,
  onExit,
}) => {
  const [selectedDevice, setSelectedDevice] = useState<PairedDevice | null>(
    () => savedDevices[0] ?? null
  );
  const [statusMessage, setStatusMessage] = useState('Povezivanje sa bebinoj kamerom...');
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

  useEffect(() => {
    if (!selectedDevice) return;
    let active = true;
    let reconnectTimer: number | null = null;
    let iceServersCache: RTCIceServer[] | null = null;

    async function ensureIce() {
      if (iceServersCache) return iceServersCache;
      iceServersCache = await fetchEphemeralIceServers(settings, {
        roomCode: selectedDevice!.roomCode,
        authToken: selectedDevice!.authToken,
        deviceId: identity.deviceId,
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
      setStatusMessage('Povezivanje...');
      const ws = new WebSocket(getWebSocketUrl(settings.signalingUrl));
      wsRef.current = ws;

      ws.onopen = () => {
        sendWs({
          type: 'join',
          roomCode: selectedDevice!.roomCode,
          authToken: selectedDevice!.authToken,
          role: 'PARENT_TV',
          peerId,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          deviceName: 'Roditeljski TV',
          capabilities: { isTv: true },
        });
      };

      ws.onmessage = async (ev) => {
        const msg = JSON.parse(ev.data);
        if (msg.type === 'joined') {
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
        } else if (msg.type === 'device-revoked' || msg.type === 'room-closed') {
          setRevokedReason(msg.message || 'Pristup ovom TV uređaju je uklonjen.');
          setLiveConnected(false);
          active = false;
          ws.close();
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

      ws.onclose = () => {
        if (active) {
          setLiveConnected(false);
          setStatusMessage('Ponovno povezivanje...');
          reconnectTimer = window.setTimeout(connect, 3500);
        }
      };
    }

    connect();

    return () => {
      active = false;
      if (reconnectTimer !== null) clearTimeout(reconnectTimer);
      pcRef.current?.close();
      wsRef.current?.close();
    };
  }, [selectedDevice?.roomCode, identity.deviceId, identity.deviceSecret, peerId, settings.signalingUrl]);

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
              {selectedDevice ? selectedDevice.deviceName : 'Nema povezanih kamera'}
              <span aria-hidden="true"> · </span>
              <span className={liveConnected ? 'text-emerald-400 font-semibold' : 'text-[#A8C7FA]'}>
                {revokedReason || statusMessage}
              </span>
            </p>
          </div>
        </div>

        {/* Remote-friendly large focusable TV buttons (no mic/settings/admin!) */}
        <div className="flex flex-wrap items-center gap-3">
          {savedDevices.length > 1 && (
            <div className="flex items-center gap-2 rounded-2xl bg-[#1E293B] p-1.5">
              {savedDevices.map((dev) => (
                <button
                  key={dev.roomCode}
                  type="button"
                  onClick={() => setSelectedDevice(dev)}
                  className={`rounded-xl px-4 py-2.5 text-sm font-semibold focus:ring-4 focus:ring-[#A8C7FA] ${
                    selectedDevice?.roomCode === dev.roomCode
                      ? 'bg-[#A8C7FA] text-[#0F172A]'
                      : 'text-[#FAF8F4] hover:bg-white/10'
                  }`}
                >
                  {dev.deviceName}
                </button>
              ))}
            </div>
          )}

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
        {selectedDevice ? (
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
          <div className="px-8 text-center">
            <p className="font-display text-2xl font-bold text-[#F5EFE6]">
              Nema povezane bebi kamere
            </p>
            <p className="mt-2 text-base text-[#94A3B8]">
              Najpre povežite kameru sa telefona roditelja kako bi se pojavila na TV ekranu.
            </p>
          </div>
        )}
      </div>
    </main>
  );
};
