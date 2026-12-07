import React, { useEffect, useRef, useState } from 'react';
import {
  Battery,
  Maximize2,
  Minimize2,
  Mic,
  Moon,
  PhoneOff,
  RefreshCw,
  Volume2,
  VolumeX,
  Bell,
  Cast,
} from 'lucide-react';
import {
  AlertItem,
  MonitorSettings,
  PairedDevice,
  QualityPreset,
  RemoteBackendConfig,
  SleepSession,
  TelemetryPayload,
} from '../types/monitor';
import {
  getOrCreateDeviceIdentity,
  getOrCreatePeerId,
  removePairedDevice,
  upsertSleepSession,
} from '../utils/storage';
import {
  fetchEphemeralIceServers,
  fetchRemoteBackendConfig,
  getWebSocketUrl,
  inspectPeerMetrics,
  playSoftAlertChime,
} from '../utils/webrtc';

interface ParentViewProps {
  device: PairedDevice;
  settings: MonitorSettings;
  onExit: () => void;
  onDeviceRevoked: () => void;
  onRoomRenamed?: (roomId: string, newRoomName: string) => void;
}

export const ParentView: React.FC<ParentViewProps> = ({
  device,
  settings,
  onExit,
  onDeviceRevoked,
  onRoomRenamed,
}) => {
  const [peerId] = useState(() => getOrCreatePeerId());
  const [identity] = useState(() => getOrCreateDeviceIdentity());
  const [roomName, setRoomName] = useState(device.roomName);
  const [wsStatus, setWsStatus] = useState<'connecting' | 'connected' | 'reconnecting'>('connecting');
  const [approvalState, setApprovalState] = useState<'connecting' | 'pending' | 'approved' | 'denied'>(
    'connecting'
  );
  const [cameraOnline, setCameraOnline] = useState(false);
  const [streamConnected, setStreamConnected] = useState(false);
  const [statusNotice, setStatusNotice] = useState<string | null>(null);
  const [remoteConfig, setRemoteConfig] = useState<RemoteBackendConfig | null>(null);
  const [castNotice, setCastNotice] = useState<string | null>(null);
  const [castBusy, setCastBusy] = useState(false);

  const [telemetry, setTelemetry] = useState<TelemetryPayload>({
    batteryPercent: null,
    isCharging: null,
    networkType: 'Aktivna',
    soundLevel: 0,
    motionLevel: 0,
    nightMode: false,
    quality: settings.defaultQuality,
    cryingDetected: false,
  });

  const [speakerVolume, setSpeakerVolume] = useState(0.85);
  const [speakerMuted, setSpeakerMuted] = useState(false);
  const [isTalking, setIsTalking] = useState(false);
  const [micPermissionError, setMicPermissionError] = useState<string | null>(null);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [alerts, setAlerts] = useState<AlertItem[]>([]);
  const [notifPermission, setNotifPermission] = useState<NotificationPermission>(
    typeof Notification !== 'undefined' ? Notification.permission : 'denied'
  );

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const audioRef = useRef<HTMLAudioElement | null>(null);
  const videoContainerRef = useRef<HTMLDivElement | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const pcRef = useRef<RTCPeerConnection | null>(null);
  const iceServersRef = useRef<RTCIceServer[] | null>(null);
  const talkStreamRef = useRef<MediaStream | null>(null);
  const talkSenderRef = useRef<RTCRtpSender | null>(null);
  const prevBytesMapRef = useRef<Map<string, { bytes: number; ts: number }>>(new Map());
  const reconnectTimerRef = useRef<number | null>(null);
  const unmountedRef = useRef(false);

  const sessionRef = useRef<SleepSession>({
    id: `par-${Date.now()}`,
    startTime: Date.now(),
    endTime: null,
    role: 'parent',
    deviceName: device.roomName,
    soundAlerts: 0,
    motionAlerts: 0,
    interruptions: 0,
    startBattery: null,
    endBattery: null,
  });

  useEffect(() => {
    setRoomName(device.roomName);
  }, [device.roomName]);

  useEffect(() => {
    fetchRemoteBackendConfig().then((cfg) => {
      if (cfg) setRemoteConfig(cfg);
    });
  }, []);

  useEffect(() => {
    upsertSleepSession(sessionRef.current);
    const interval = window.setInterval(() => {
      upsertSleepSession({ ...sessionRef.current });
    }, 15000);
    return () => {
      clearInterval(interval);
      sessionRef.current.endTime = Date.now();
      upsertSleepSession({ ...sessionRef.current });
    };
  }, []);

  useEffect(() => {
    if (audioRef.current) {
      audioRef.current.volume = speakerMuted ? 0 : speakerVolume;
      audioRef.current.muted = speakerMuted;
    }
  }, [speakerVolume, speakerMuted]);

  function sendWs(payload: Record<string, unknown>) {
    if (wsRef.current?.readyState === WebSocket.OPEN) {
      wsRef.current.send(JSON.stringify(payload));
    }
  }

  useEffect(() => {
    unmountedRef.current = false;
    let attempt = 0;

    async function ensureIceServers(): Promise<RTCIceServer[]> {
      if (iceServersRef.current) return iceServersRef.current;
      const servers = await fetchEphemeralIceServers(settings, {
        roomId: device.roomId,
        roomName: device.roomName,
        deviceId: identity.deviceId,
        deviceSecret: identity.deviceSecret,
      });
      iceServersRef.current = servers;
      return servers;
    }

    async function createPeerConnection(): Promise<RTCPeerConnection> {
      pcRef.current?.close();
      const iceServers = await ensureIceServers();
      const pc = new RTCPeerConnection({ iceServers });
      pcRef.current = pc;

      const transceiver = pc.addTransceiver('audio', { direction: 'sendrecv' });
      talkSenderRef.current = transceiver.sender;

      pc.onicecandidate = (e) => {
        if (e.candidate) {
          sendWs({
            type: 'ice-candidate',
            candidate: e.candidate,
          });
        }
      };

      pc.ontrack = (e) => {
        if (e.track.kind === 'video' && videoRef.current) {
          videoRef.current.srcObject = e.streams[0] || new MediaStream([e.track]);
          videoRef.current.play().catch(() => {});
          setStreamConnected(true);
        }
        if (e.track.kind === 'audio' && audioRef.current) {
          audioRef.current.srcObject = e.streams[0] || new MediaStream([e.track]);
          audioRef.current.play().catch(() => {});
        }
      };

      pc.oniceconnectionstatechange = () => {
        if (pc.iceConnectionState === 'connected' || pc.iceConnectionState === 'completed') {
          setStreamConnected(true);
        } else if (pc.iceConnectionState === 'disconnected' || pc.iceConnectionState === 'failed') {
          setStreamConnected(false);
          sessionRef.current.interruptions += 1;
          sendWs({ type: 'request-offer' });
        }
      };

      return pc;
    }

    async function connectWs() {
      if (unmountedRef.current) return;
      setWsStatus(attempt > 0 ? 'reconnecting' : 'connecting');

      let wsEndpoint = getWebSocketUrl(settings.signalingUrl);
      if (!settings.signalingUrl.trim()) {
        const remote = await fetchRemoteBackendConfig();
        if (remote?.signalingWsUrl) {
          wsEndpoint = remote.signalingWsUrl;
        }
      }

      if (unmountedRef.current) return;
      const ws = new WebSocket(wsEndpoint);
      wsRef.current = ws;

      ws.onopen = () => {
        attempt = 0;
        setWsStatus('connected');
        sendWs({
          type: 'join',
          roomId: device.roomId,
          roomName: device.roomName,
          role: 'PARENT_MOBILE',
          peerId,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          deviceType: 'WEB_BROWSER',
          capabilities: { isTv: false },
          deviceName: 'Roditeljski telefon',
        });
      };

      ws.onmessage = async (event) => {
        const msg = JSON.parse(event.data);

        if (msg.type === 'access-pending') {
          setApprovalState('pending');
          setStatusNotice(
            String(msg.message || 'Zahtev je poslat kameri. Čeka se odobrenje vlasnika sobe.')
          );
          if (msg.roomName) setRoomName(String(msg.roomName));
        } else if (msg.type === 'joined' || msg.type === 'access-approved') {
          setApprovalState('approved');
          setStatusNotice(null);
          if (msg.roomName) setRoomName(String(msg.roomName));
          await ensureIceServers();
          setCameraOnline(Boolean(msg.cameraOnline));
          if (msg.cameraOnline) sendWs({ type: 'request-offer' });
        } else if (msg.type === 'access-rejected' || msg.code === 'ACCESS_REJECTED') {
          unmountedRef.current = true;
          setApprovalState('denied');
          setStatusNotice(String(msg.message || 'Vlasnik sobe je odbio zahtev za pristup.'));
          removePairedDevice(device.roomId || device.roomName);
        } else if (msg.type === 'device-blocked' || msg.code === 'DEVICE_BLOCKED') {
          unmountedRef.current = true;
          setApprovalState('denied');
          setStatusNotice(
            String(msg.message || 'Ovaj uređaj je blokiran od strane vlasnika sobe.')
          );
          removePairedDevice(device.roomId || device.roomName);
          setTimeout(() => onDeviceRevoked(), 1600);
        } else if (msg.type === 'device-revoked' || msg.code === 'DEVICE_REVOKED') {
          unmountedRef.current = true;
          setApprovalState('denied');
          setStatusNotice(String(msg.message || 'Pristup ovom uređaju je uklonjen.'));
          removePairedDevice(device.roomId || device.roomName);
          setTimeout(() => onDeviceRevoked(), 1400);
        } else if (msg.type === 'room-renamed' && msg.roomName) {
          const nextName = String(msg.roomName);
          setRoomName(nextName);
          onRoomRenamed?.(String(msg.roomId || device.roomId), nextName);
        } else if (msg.type === 'error') {
          if (msg.message) setStatusNotice(String(msg.message));
        } else if (msg.type === 'camera-online') {
          setCameraOnline(true);
          sendWs({ type: 'request-offer' });
        } else if (msg.type === 'camera-offline') {
          setCameraOnline(false);
          setStreamConnected(false);
        } else if (msg.type === 'offer') {
          setCameraOnline(true);
          setApprovalState('approved');
          const pc = await createPeerConnection();
          await pc.setRemoteDescription(new RTCSessionDescription(msg.sdp));
          const answer = await pc.createAnswer();
          await pc.setLocalDescription(answer);
          sendWs({
            type: 'answer',
            sdp: pc.localDescription,
          });
        } else if (msg.type === 'ice-candidate') {
          if (pcRef.current && msg.candidate) {
            await pcRef.current.addIceCandidate(new RTCIceCandidate(msg.candidate)).catch(() => {});
          }
        } else if (msg.type === 'telemetry') {
          setTelemetry({
            batteryPercent: msg.batteryPercent ?? null,
            isCharging: msg.isCharging ?? null,
            networkType: 'Aktivna',
            soundLevel: Number(msg.soundLevel || 0),
            motionLevel: Number(msg.motionLevel || 0),
            nightMode: Boolean(msg.nightMode),
            quality: msg.quality || 'AUTO',
            cryingDetected: Boolean(msg.cryingDetected),
          });
          if (typeof msg.batteryPercent === 'number') {
            if (sessionRef.current.startBattery === null) {
              sessionRef.current.startBattery = msg.batteryPercent;
            }
            sessionRef.current.endBattery = msg.batteryPercent;
          }
        } else if (msg.type === 'alert') {
          const kind = msg.alertKind as AlertItem['kind'];
          if (kind === 'MOTION') sessionRef.current.motionAlerts += 1;
          else sessionRef.current.soundAlerts += 1;
          upsertSleepSession({ ...sessionRef.current });

          const item: AlertItem = {
            id: `${Date.now()}-${Math.random()}`,
            kind,
            message: String(msg.message || 'Novo obaveštenje iz bebine sobe.'),
            timestamp: Number(msg.timestamp || Date.now()),
          };
          setAlerts((prev) => [item, ...prev].slice(0, 15));
          playSoftAlertChime();

          if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
            new Notification('MakiBaby Sleep', { body: item.message });
          }
        }
      };

      ws.onclose = (ev) => {
        if (unmountedRef.current) return;
        if (ev.code === 4003 || ev.code === 4004 || ev.code === 4005) {
          unmountedRef.current = true;
          setApprovalState('denied');
          removePairedDevice(device.roomId || device.roomName);
          if (ev.code === 4004) {
            setStatusNotice('Ovaj uređaj je blokiran od strane vlasnika sobe.');
          } else if (ev.code === 4005) {
            setStatusNotice('Vlasnik sobe je odbio zahtev za pristup.');
          } else {
            setStatusNotice('Pristup ovom uređaju je uklonjen.');
          }
          setTimeout(() => onDeviceRevoked(), 1500);
          return;
        }
        sessionRef.current.interruptions += 1;
        setWsStatus('reconnecting');
        const delay = Math.min(12000, 1000 * Math.pow(2, Math.min(attempt, 3)));
        attempt++;
        reconnectTimerRef.current = window.setTimeout(connectWs, delay);
      };
    }

    connectWs();

    const statsTimer = window.setInterval(async () => {
      if (!pcRef.current) return;
      const m = await inspectPeerMetrics(pcRef.current, prevBytesMapRef.current, 'camera');
      setStreamConnected(m.route === 'DIRECT_P2P' || m.route === 'TURN_RELAY');
    }, 2500);

    const onOnline = () => {
      if (wsRef.current?.readyState !== WebSocket.OPEN) connectWs();
      else sendWs({ type: 'request-offer' });
    };
    window.addEventListener('online', onOnline);

    return () => {
      unmountedRef.current = true;
      window.removeEventListener('online', onOnline);
      clearInterval(statsTimer);
      if (reconnectTimerRef.current !== null) clearTimeout(reconnectTimerRef.current);
      talkStreamRef.current?.getTracks().forEach((t) => t.stop());
      pcRef.current?.close();
      wsRef.current?.close();
    };
  }, [device.roomId, device.roomName, peerId, identity.deviceId, identity.deviceSecret]);

  async function startTalking() {
    setMicPermissionError(null);
    try {
      if (!talkStreamRef.current) {
        talkStreamRef.current = await navigator.mediaDevices.getUserMedia({
          audio: {
            echoCancellation: true,
            noiseSuppression: true,
            autoGainControl: true,
          },
          video: false,
        });
      }
      const track = talkStreamRef.current.getAudioTracks()[0];
      if (track && talkSenderRef.current) {
        track.enabled = true;
        await talkSenderRef.current.replaceTrack(track);
      }
      setIsTalking(true);
    } catch {
      setMicPermissionError('Odobrite mikrofon da biste pričali sa bebom.');
    }
  }

  function stopTalking() {
    if (talkStreamRef.current) {
      talkStreamRef.current.getAudioTracks().forEach((t) => {
        t.enabled = false;
      });
    }
    setIsTalking(false);
  }

  function toggleFullscreen() {
    const el = videoContainerRef.current;
    if (!el) return;
    if (!document.fullscreenElement) {
      el.requestFullscreen?.().then(() => setIsFullscreen(true)).catch(() => {});
    } else {
      document.exitFullscreen?.().then(() => setIsFullscreen(false)).catch(() => {});
    }
  }

  function requestNotifications() {
    if (typeof Notification !== 'undefined') {
      Notification.requestPermission().then(setNotifPermission).catch(() => {});
    }
  }

  async function handleStartGoogleCast() {
    if (!remoteConfig?.castEnabled || !remoteConfig.castAppId) return;
    setCastBusy(true);
    setCastNotice(null);
    try {
      const res = await fetch('/api/cast/session', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          roomId: device.roomId,
          roomName,
          actorDeviceId: identity.deviceId,
          actorSecret: identity.deviceSecret,
        }),
      });
      const data = await res.json();
      if (!res.ok) {
        setCastNotice(data.error || 'Nije moguće pokrenuti Cast sesiju.');
        return;
      }

      const castWin = window as unknown as {
        cast?: {
          framework?: {
            CastContext: {
              getInstance: () => {
                setOptions: (o: Record<string, unknown>) => void;
                requestSession: () => Promise<void>;
                getCurrentSession: () => {
                  sendMessage: (ns: string, msg: Record<string, unknown>) => Promise<void>;
                } | null;
              };
            };
          };
        };
      };

      const ctx = castWin.cast?.framework?.CastContext?.getInstance();
      if (ctx) {
        ctx.setOptions({ receiverApplicationId: remoteConfig.castAppId });
        await ctx.requestSession();
        const session = ctx.getCurrentSession();
        if (session) {
          await session.sendMessage('urn:x-cast:com.makibaby.sleep', {
            type: 'START_CAST_MONITOR',
            castToken: data.castToken,
            signalingWsUrl: data.signalingWsUrl,
            iceEndpoint: data.iceEndpoint,
            cameraName: roomName,
          });
          setCastNotice('Slika je poslata na vaš TV uređaj.');
          return;
        }
      }

      setCastNotice(
        'Cast sesija je spremna. Za direktan izbor TV uređaja koristite Chrome ili Android aplikaciju na istoj Wi-Fi mreži.'
      );
    } catch {
      setCastNotice('Povezivanje sa Google Cast uređajem nije uspelo.');
    } finally {
      setCastBusy(false);
    }
  }

  const connectionTitle = statusNotice
    ? statusNotice
    : approvalState === 'pending'
      ? 'Čeka se odobrenje vlasnika sobe...'
      : cameraOnline && streamConnected
        ? 'Veza sa bebom je aktivna'
        : wsStatus === 'reconnecting'
          ? 'Ponovno povezivanje...'
          : cameraOnline
            ? 'Povezivanje slike i zvuka...'
            : 'Čekanje kamere u sobi...';

  return (
    <main className="mx-auto max-w-7xl px-4 py-6 sm:px-6">
      <audio ref={audioRef} autoPlay playsInline className="hidden" />

      {/* Top Status Strip */}
      <div className="mb-6 flex flex-wrap items-center justify-between gap-4 rounded-3xl bg-white p-5 shadow-sm ring-1 ring-[#0F172A]/8">
        <div className="min-w-0">
          <div className="flex items-center gap-2.5">
            <span
              className={`h-2.5 w-2.5 rounded-full ${
                approvalState === 'denied'
                  ? 'bg-rose-600'
                  : cameraOnline && streamConnected
                    ? 'bg-emerald-600'
                    : 'bg-amber-500'
              }`}
            />
            <h1 className="font-display text-xl font-bold text-[#0F172A]">{connectionTitle}</h1>
          </div>
          <p className="mt-1 text-xs text-[#475569]">
            Soba: {roomName} · Šifrovana veza
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          {remoteConfig?.castEnabled && remoteConfig.castAppId && approvalState === 'approved' && (
            <button
              type="button"
              disabled={castBusy}
              onClick={handleStartGoogleCast}
              className="inline-flex items-center gap-2 rounded-xl bg-[#0F172A] px-3.5 py-2 text-xs font-semibold text-[#FAF8F4] hover:bg-[#1E293B] min-h-[40px] disabled:opacity-60"
            >
              <Cast className="h-4 w-4 text-[#A8C7FA]" />
              {castBusy ? 'Povezivanje TV-a...' : 'Prikaži na TV-u'}
            </button>
          )}
          {notifPermission !== 'granted' && typeof Notification !== 'undefined' && (
            <button
              type="button"
              onClick={requestNotifications}
              className="inline-flex items-center gap-2 rounded-xl bg-[#F5EFE6] px-3.5 py-2 text-xs font-semibold text-[#0F172A] hover:bg-[#e9dfd0] min-h-[40px]"
            >
              <Bell className="h-4 w-4" />
              Uključi obaveštenja
            </button>
          )}
          <button
            type="button"
            onClick={onExit}
            className="inline-flex items-center gap-2 rounded-xl bg-rose-700 px-4 py-2 text-xs font-semibold text-white hover:bg-rose-800 min-h-[40px]"
          >
            <PhoneOff className="h-4 w-4" />
            Prekini vezu
          </button>
        </div>
      </div>

      {castNotice && (
        <div className="mb-5 rounded-2xl bg-[#1E293B] px-4 py-3 text-xs text-[#FAF8F4]">
          {castNotice}
        </div>
      )}

      {/* Main Dashboard Grid */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Left: Live Video Stream + Two-Way Audio */}
        <section className="lg:col-span-8 space-y-5">
          <div
            ref={videoContainerRef}
            className="relative overflow-hidden rounded-3xl bg-[#0F172A] aspect-video shadow-md ring-1 ring-[#0F172A]/10"
          >
            <video ref={videoRef} playsInline autoPlay muted className="h-full w-full object-cover" />

            {(!cameraOnline || !streamConnected || approvalState !== 'approved') && (
              <div className="absolute inset-0 flex flex-col items-center justify-center bg-[#0F172A]/85 px-6 text-center">
                <p className="font-display text-lg font-semibold text-[#F5EFE6]">
                  {statusNotice
                    ? statusNotice
                    : approvalState === 'pending'
                      ? 'Čeka se odobrenje vlasnika sobe'
                      : cameraOnline
                        ? 'Povezivanje slike iz bebine sobe...'
                        : 'Kamera u bebinoj sobi trenutno nije uključena.'}
                </p>
                <p className="mt-1.5 text-xs text-[#94A3B8]">
                  {approvalState === 'pending'
                    ? 'Otvorite ekran kamere u bebinoj sobi i dodirnite „Odobri” pored ovog uređaja.'
                    : 'Otvorite MakiBaby Sleep na telefonu u sobi i izaberite „Bebina soba”.'}
                </p>
              </div>
            )}

            <button
              type="button"
              onClick={toggleFullscreen}
              className="absolute top-4 right-4 flex h-11 w-11 items-center justify-center rounded-xl bg-black/55 text-white backdrop-blur-sm hover:bg-black/75"
              title="Ceo ekran"
            >
              {isFullscreen ? <Minimize2 className="h-5 w-5" /> : <Maximize2 className="h-5 w-5" />}
            </button>
          </div>

          {/* Audio Controls & Push-to-Talk */}
          <div className="rounded-3xl bg-white p-5 sm:p-6 shadow-sm ring-1 ring-[#0F172A]/8 space-y-5">
            <div className="flex flex-wrap items-center gap-4">
              <button
                type="button"
                onClick={() => setSpeakerMuted((m) => !m)}
                className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-[#FAF8F4] text-[#0F172A] ring-1 ring-[#0F172A]/10"
                title={speakerMuted ? 'Uključi zvuk' : 'Utišaj zvuk'}
              >
                {speakerMuted ? (
                  <VolumeX className="h-5 w-5 text-rose-700" />
                ) : (
                  <Volume2 className="h-5 w-5" />
                )}
              </button>
              <div className="flex-1 min-w-[160px]">
                <div className="flex items-center justify-between text-xs text-[#475569] mb-1">
                  <span>Jačina zvuka iz sobe</span>
                  <span className="font-mono tabular-nums">
                    {speakerMuted ? '0%' : `${Math.round(speakerVolume * 100)}%`}
                  </span>
                </div>
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={speakerMuted ? 0 : speakerVolume}
                  onChange={(e) => {
                    setSpeakerMuted(false);
                    setSpeakerVolume(parseFloat(e.target.value));
                  }}
                  className="w-full accent-[#0F172A]"
                />
              </div>
            </div>

            {/* Push to Talk */}
            <div>
              <button
                type="button"
                disabled={approvalState !== 'approved'}
                onMouseDown={startTalking}
                onMouseUp={stopTalking}
                onMouseLeave={() => isTalking && stopTalking()}
                onTouchStart={(e) => {
                  e.preventDefault();
                  startTalking();
                }}
                onTouchEnd={stopTalking}
                className={`flex w-full items-center justify-center gap-3 rounded-2xl py-4 text-sm font-semibold transition-colors min-h-[54px] select-none disabled:opacity-50 ${
                  isTalking
                    ? 'bg-[#0F172A] text-[#A8C7FA]'
                    : 'bg-[#F5EFE6] text-[#0F172A] hover:bg-[#ebe1d2]'
                }`}
              >
                <Mic className="h-5 w-5" />
                {isTalking
                  ? 'Mikrofon aktivan — govorite bebi...'
                  : 'Dvosmerni razgovor (držite za govor)'}
              </button>
              {micPermissionError && (
                <p className="mt-2 text-xs text-rose-700">{micPermissionError}</p>
              )}
            </div>
          </div>
        </section>

        {/* Right: Status, Controls & Alerts (Strictly NO viewer-list or owner management UI) */}
        <aside className="lg:col-span-4 space-y-5">
          {/* Status */}
          <div className="rounded-3xl bg-white p-5 shadow-sm ring-1 ring-[#0F172A]/8 space-y-4">
            <h2 className="font-display text-base font-semibold text-[#0F172A]">
              Stanje u bebinoj sobi
            </h2>

            {telemetry.batteryPercent !== null && (
              <div className="flex items-center justify-between py-1 text-sm">
                <span className="inline-flex items-center gap-2 text-[#475569]">
                  <Battery className="h-4 w-4 text-[#3B6FD8]" />
                  Baterija kamere
                </span>
                <span className="font-mono font-semibold text-[#0F172A] tabular-nums">
                  {telemetry.batteryPercent}%{telemetry.isCharging ? ' (Punjenje)' : ''}
                </span>
              </div>
            )}

            <div className="space-y-3 pt-1">
              <div>
                <div className="flex justify-between text-xs text-[#475569]">
                  <span>Zvuk u sobi</span>
                  <span className="font-mono tabular-nums">
                    {Math.round(telemetry.soundLevel * 100)}%
                    {telemetry.cryingDetected ? ' · Plač' : ''}
                  </span>
                </div>
                <div className="mt-1.5 h-2 w-full rounded-full bg-[#FAF8F4] overflow-hidden">
                  <div
                    className={`h-full transition-all ${
                      telemetry.cryingDetected ? 'bg-amber-500' : 'bg-[#3B6FD8]'
                    }`}
                    style={{ width: `${Math.round(telemetry.soundLevel * 100)}%` }}
                  />
                </div>
              </div>

              <div>
                <div className="flex justify-between text-xs text-[#475569]">
                  <span>Pokret u sobi</span>
                  <span className="font-mono tabular-nums">{telemetry.motionLevel}%</span>
                </div>
                <div className="mt-1.5 h-2 w-full rounded-full bg-[#FAF8F4] overflow-hidden">
                  <div
                    className="h-full bg-[#0F172A] transition-all"
                    style={{ width: `${telemetry.motionLevel}%` }}
                  />
                </div>
              </div>
            </div>
          </div>

          {/* Remote Controls */}
          <div className="rounded-3xl bg-white p-5 shadow-sm ring-1 ring-[#0F172A]/8 space-y-4">
            <h2 className="font-display text-base font-semibold text-[#0F172A]">
              Podešavanje kamere
            </h2>

            <div className="grid grid-cols-4 gap-1.5 rounded-xl bg-[#FAF8F4] p-1">
              {(['HIGH', 'MEDIUM', 'LOW', 'AUTO'] as QualityPreset[]).map((q) => {
                const labels: Record<QualityPreset, string> = {
                  HIGH: 'Visok',
                  MEDIUM: 'Srednji',
                  LOW: 'Nizak',
                  AUTO: 'Auto',
                };
                return (
                  <button
                    key={q}
                    type="button"
                    disabled={approvalState !== 'approved'}
                    onClick={() => {
                      setTelemetry((t) => ({ ...t, quality: q }));
                      sendWs({ type: 'control', command: 'QUALITY', value: q });
                    }}
                    className={`rounded-lg py-2 text-xs font-semibold transition-colors whitespace-nowrap disabled:opacity-50 ${
                      telemetry.quality === q
                        ? 'bg-[#0F172A] text-white'
                        : 'text-[#475569] hover:text-[#0F172A]'
                    }`}
                  >
                    {labels[q]}
                  </button>
                );
              })}
            </div>

            <div className="grid grid-cols-2 gap-2.5">
              <button
                type="button"
                disabled={approvalState !== 'approved'}
                onClick={() => {
                  const next = !telemetry.nightMode;
                  setTelemetry((t) => ({ ...t, nightMode: next }));
                  sendWs({ type: 'control', command: 'NIGHT_MODE', enabled: next });
                }}
                className={`flex items-center justify-center gap-2 rounded-xl px-3 py-2.5 text-xs font-semibold min-h-[44px] disabled:opacity-50 ${
                  telemetry.nightMode
                    ? 'bg-[#0F172A] text-[#A8C7FA]'
                    : 'bg-[#FAF8F4] text-[#0F172A] ring-1 ring-[#0F172A]/10'
                }`}
              >
                <Moon className="h-4 w-4" />
                Noćni režim
              </button>

              <button
                type="button"
                disabled={approvalState !== 'approved'}
                onClick={() => sendWs({ type: 'control', command: 'SWITCH_CAMERA' })}
                className="flex items-center justify-center gap-2 rounded-xl bg-[#FAF8F4] px-3 py-2.5 text-xs font-semibold text-[#0F172A] ring-1 ring-[#0F172A]/10 min-h-[44px] disabled:opacity-50"
              >
                <RefreshCw className="h-4 w-4" />
                Okreni kameru
              </button>
            </div>
          </div>

          {/* Live Alerts Log */}
          <div className="rounded-3xl bg-white p-5 shadow-sm ring-1 ring-[#0F172A]/8">
            <h2 className="font-display text-base font-semibold text-[#0F172A] mb-3">
              Obaveštenja u sesiji
            </h2>
            {alerts.length === 0 ? (
              <p className="text-xs text-[#64748B]">
                U sobi je mirno. Ovde će se pojaviti obaveštenja za zvuk i pokret.
              </p>
            ) : (
              <div className="space-y-2.5 max-h-52 overflow-y-auto pr-1">
                {alerts.map((a) => (
                  <div key={a.id} className="rounded-xl bg-[#FAF8F4] p-3 text-xs">
                    <div className="flex justify-between font-semibold text-[#0F172A]">
                      <span>{a.kind === 'MOTION' ? 'Pokret' : 'Zvuk'}</span>
                      <span className="font-mono text-[#64748B]">
                        {new Date(a.timestamp).toLocaleTimeString('sr-Latn')}
                      </span>
                    </div>
                    <p className="mt-1 text-[#475569]">{a.message}</p>
                  </div>
                ))}
              </div>
            )}
          </div>
        </aside>
      </div>
    </main>
  );
};
