import React, { useEffect, useRef, useState } from 'react';
import QRCode from 'qrcode';
import {
  Camera,
  Mic,
  MicOff,
  Moon,
  RefreshCw,
  SunMoon,
  Volume2,
  Activity,
  PhoneOff,
  QrCode,
  MonitorSmartphone,
  ShieldCheck,
  ShieldAlert,
  Ban,
  Check,
  X,
  Pencil,
  Trash2,
  Tv,
  Smartphone,
  Cast,
  Globe,
} from 'lucide-react';
import {
  BlockedRoomDevice,
  MonitorSettings,
  PendingAccessRequest,
  QualityPreset,
  RoomViewerDevice,
  SleepSession,
} from '../types/monitor';
import {
  getOrCreateCameraRoom,
  getOrCreateDeviceIdentity,
  getOrCreatePeerId,
  readBatteryInfo,
  renameCameraRoom,
  sanitizeRoomName,
  upsertSleepSession,
} from '../utils/storage';
import { LocalMotionAnalyzer, LocalSoundAnalyzer } from '../utils/audioMotion';
import {
  applySenderQuality,
  fetchEphemeralIceServers,
  fetchRemoteBackendConfig,
  getWebSocketUrl,
  inspectPeerMetrics,
  qualityToConstraints,
} from '../utils/webrtc';

interface CameraViewProps {
  settings: MonitorSettings;
  onExit: () => void;
}

function formatDeviceTypeLabel(deviceType: string, role: string): string {
  const t = deviceType.toUpperCase();
  if (role === 'CAST_RECEIVER' || t.includes('CAST')) return 'Google Cast';
  if (role === 'PARENT_TV' || t.includes('TV')) return 'Android TV';
  if (t.includes('WEB') || t.includes('BROWSER')) return 'Web pregledač';
  return 'Android telefon';
}

function renderDeviceIcon(role: string, deviceType: string) {
  const t = deviceType.toUpperCase();
  if (role === 'CAST_RECEIVER' || t.includes('CAST')) {
    return <Cast className="h-4 w-4 text-[#A8C7FA] shrink-0" />;
  }
  if (role === 'PARENT_TV' || t.includes('TV')) {
    return <Tv className="h-4 w-4 text-[#A8C7FA] shrink-0" />;
  }
  if (t.includes('WEB') || t.includes('BROWSER')) {
    return <Globe className="h-4 w-4 text-[#A8C7FA] shrink-0" />;
  }
  return <Smartphone className="h-4 w-4 text-[#A8C7FA] shrink-0" />;
}

export const CameraView: React.FC<CameraViewProps> = ({ settings, onExit }) => {
  const [room, setRoom] = useState(() => getOrCreateCameraRoom());
  const [peerId] = useState(() => getOrCreatePeerId());
  const [identity] = useState(() => getOrCreateDeviceIdentity());
  const [qrUrl, setQrUrl] = useState('');
  const [showQrModal, setShowQrModal] = useState(false);

  const [showRenameModal, setShowRenameModal] = useState(false);
  const [renameInput, setRenameInput] = useState(room.roomName);
  const [roomActionError, setRoomActionError] = useState<string | null>(null);

  const [facingMode, setFacingMode] = useState<'environment' | 'user'>('environment');
  const [portraitMode, setPortraitMode] = useState(false);
  const [quality, setQuality] = useState<QualityPreset>(settings.defaultQuality);
  const [micEnabled, setMicEnabled] = useState(true);
  const [nightMode, setNightMode] = useState(false);
  const [screenDimmed, setScreenDimmed] = useState(settings.autoDimCameraScreen);
  const [cameraError, setCameraError] = useState<string | null>(null);

  const [soundLevel, setSoundLevel] = useState(0);
  const [motionLevel, setMotionLevel] = useState(0);
  const [cryingPattern, setCryingPattern] = useState(false);
  const [connectedParents, setConnectedParents] = useState<string[]>([]);
  const [connectedViewers, setConnectedViewers] = useState<RoomViewerDevice[]>([]);
  const [pendingRequests, setPendingRequests] = useState<PendingAccessRequest[]>([]);
  const [blockedDevices, setBlockedDevices] = useState<BlockedRoomDevice[]>([]);
  const [wsStatus, setWsStatus] = useState<'connecting' | 'connected' | 'reconnecting'>('connecting');
  const [mediaActive, setMediaActive] = useState(false);
  const [batteryPercent, setBatteryPercent] = useState<number | null>(null);

  const rawVideoRef = useRef<HTMLVideoElement | null>(null);
  const nightCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const remoteAudioContainerRef = useRef<HTMLDivElement | null>(null);

  const rawStreamRef = useRef<MediaStream | null>(null);
  const outgoingStreamRef = useRef<MediaStream | null>(null);
  const nightRafRef = useRef<number | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const peerConnsRef = useRef<Map<string, RTCPeerConnection>>(new Map());
  const iceServersRef = useRef<RTCIceServer[] | null>(null);
  const prevBytesMapRef = useRef<Map<string, { bytes: number; ts: number }>>(new Map());
  const reconnectTimerRef = useRef<number | null>(null);
  const unmountedRef = useRef(false);
  const roomRef = useRef(room);
  roomRef.current = room;

  const soundAnalyzerRef = useRef<LocalSoundAnalyzer | null>(null);
  const motionAnalyzerRef = useRef<LocalMotionAnalyzer | null>(null);
  const lastSoundAlertRef = useRef(0);
  const lastMotionAlertRef = useRef(0);
  const sessionRef = useRef<SleepSession>({
    id: `cam-${Date.now()}`,
    startTime: Date.now(),
    endTime: null,
    role: 'camera',
    deviceName: `Kamera (${room.roomName})`,
    soundAlerts: 0,
    motionAlerts: 0,
    interruptions: 0,
    startBattery: null,
    endBattery: null,
  });

  const nightModeRef = useRef(nightMode);
  nightModeRef.current = nightMode;
  const settingsRef = useRef(settings);
  settingsRef.current = settings;
  const soundLevelRef = useRef(0);
  const motionLevelRef = useRef(0);
  const cryingRef = useRef(false);

  // Generate passwordless QR code for room entry
  useEffect(() => {
    const payload = JSON.stringify({
      app: 'makibaby-sleep',
      v: 3,
      roomId: room.roomId,
      roomName: room.roomName,
      deviceName: room.roomName,
    });
    QRCode.toDataURL(payload, { width: 220, margin: 1 }).then(setQrUrl).catch(() => {});
  }, [room.roomId, room.roomName]);

  // Screen Wake Lock
  useEffect(() => {
    let lock: WakeLockSentinel | null = null;
    async function acquireWakeLock() {
      try {
        if ('wakeLock' in navigator) {
          lock = await navigator.wakeLock.request('screen');
        }
      } catch {
        // Ignore if unsupported
      }
    }
    acquireWakeLock();
    const onVis = () => {
      if (document.visibilityState === 'visible') acquireWakeLock();
    };
    document.addEventListener('visibilitychange', onVis);
    return () => {
      document.removeEventListener('visibilitychange', onVis);
      lock?.release().catch(() => {});
    };
  }, []);

  // Battery & Sleep Session Tracking
  useEffect(() => {
    readBatteryInfo().then((b) => {
      setBatteryPercent(b.percent);
      sessionRef.current.startBattery = b.percent;
      sessionRef.current.endBattery = b.percent;
      upsertSleepSession(sessionRef.current);
    });

    const batInterval = window.setInterval(async () => {
      const b = await readBatteryInfo();
      setBatteryPercent(b.percent);
      sessionRef.current.endBattery = b.percent;
      upsertSleepSession({ ...sessionRef.current });
    }, 15000);

    return () => {
      clearInterval(batInterval);
      sessionRef.current.endTime = Date.now();
      upsertSleepSession({ ...sessionRef.current });
    };
  }, []);

  // Capture local camera + audio & start local analyzers
  useEffect(() => {
    let cancelled = false;

    async function initMedia() {
      setCameraError(null);
      try {
        if (rawStreamRef.current) {
          rawStreamRef.current.getTracks().forEach((t) => t.stop());
        }
        const dims = qualityToConstraints(quality);
        const stream = await navigator.mediaDevices.getUserMedia({
          video: {
            facingMode: { ideal: facingMode },
            width: { ideal: dims.width },
            height: { ideal: dims.height },
            frameRate: { ideal: dims.frameRate },
          },
          audio: {
            echoCancellation: true,
            noiseSuppression: true,
            autoGainControl: true,
          },
        });
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        rawStreamRef.current = stream;
        stream.getAudioTracks().forEach((t) => {
          t.enabled = micEnabled;
        });

        if (rawVideoRef.current) {
          rawVideoRef.current.srcObject = stream;
          await rawVideoRef.current.play().catch(() => {});
        }

        setupOutgoingVideoPipeline(stream);

        // Local Sound Detector
        soundAnalyzerRef.current?.stop();
        const soundAnalyzer = new LocalSoundAnalyzer();
        soundAnalyzerRef.current = soundAnalyzer;
        soundAnalyzer.start(stream, (lvl, crying) => {
          soundLevelRef.current = lvl;
          cryingRef.current = crying;
          setSoundLevel(lvl);
          setCryingPattern(crying);

          const curSettings = settingsRef.current;
          const threshold = 1 - curSettings.soundSensitivity / 112;
          const now = Date.now();
          if (
            curSettings.soundAlertsEnabled &&
            lvl >= threshold &&
            now - lastSoundAlertRef.current >= curSettings.alertCooldownSec * 1000
          ) {
            lastSoundAlertRef.current = now;
            sessionRef.current.soundAlerts += 1;
            upsertSleepSession({ ...sessionRef.current });
            sendAlert(
              crying && curSettings.localCryDetectionEnabled ? 'CRY_DETECTED' : 'SOUND',
              crying && curSettings.localCryDetectionEnabled
                ? 'Čuje se plač u bebinoj sobi.'
                : 'Zabeležen je jači zvuk u sobi.'
            );
          }
        });

        // Local Motion Detector
        motionAnalyzerRef.current?.stop();
        const motionAnalyzer = new LocalMotionAnalyzer();
        motionAnalyzerRef.current = motionAnalyzer;
        if (rawVideoRef.current) {
          motionAnalyzer.start(
            rawVideoRef.current,
            () => settingsRef.current.motionSensitivity,
            (score) => {
              motionLevelRef.current = score;
              setMotionLevel(score);
              const curSettings = settingsRef.current;
              const triggerPct = Math.max(
                6,
                Math.min(28, Math.round(28 - curSettings.motionSensitivity * 0.2))
              );
              const now = Date.now();
              if (
                curSettings.motionAlertsEnabled &&
                score >= triggerPct &&
                now - lastMotionAlertRef.current >= curSettings.alertCooldownSec * 1000
              ) {
                lastMotionAlertRef.current = now;
                sessionRef.current.motionAlerts += 1;
                upsertSleepSession({ ...sessionRef.current });
                sendAlert('MOTION', 'Beba se pomerila u krevecu.');
              }
            }
          );
        }
      } catch (err) {
        setCameraError(
          err instanceof Error && err.name === 'NotAllowedError'
            ? 'Molimo dozvolite pristup kameri i mikrofonu kako bi nadzor radio.'
            : 'Kamera se ne može pokrenuti. Proverite da li je druga aplikacija koristi.'
        );
      }
    }

    initMedia();

    return () => {
      cancelled = true;
      soundAnalyzerRef.current?.stop();
      motionAnalyzerRef.current?.stop();
      if (nightRafRef.current !== null) cancelAnimationFrame(nightRafRef.current);
      if (rawStreamRef.current) {
        rawStreamRef.current.getTracks().forEach((t) => t.stop());
      }
    };
  }, [facingMode]);

  // Apply mic mute toggle immediately
  useEffect(() => {
    rawStreamRef.current?.getAudioTracks().forEach((t) => {
      t.enabled = micEnabled;
    });
  }, [micEnabled]);

  // Apply quality changes dynamically without restarting camera
  useEffect(() => {
    const dims = qualityToConstraints(quality);
    const vTrack = rawStreamRef.current?.getVideoTracks()[0];
    if (vTrack) {
      vTrack
        .applyConstraints({
          width: { ideal: dims.width },
          height: { ideal: dims.height },
          frameRate: { ideal: dims.frameRate },
        })
        .catch(() => {});
    }
    peerConnsRef.current.forEach((pc) => {
      applySenderQuality(pc, quality);
    });
  }, [quality]);

  function setupOutgoingVideoPipeline(rawStream: MediaStream) {
    if (nightRafRef.current !== null) cancelAnimationFrame(nightRafRef.current);
    const canvas = nightCanvasRef.current;
    const video = rawVideoRef.current;

    if (!canvas || !video) {
      outgoingStreamRef.current = rawStream;
      return;
    }

    const ctx = canvas.getContext('2d');
    const drawFrame = () => {
      if (unmountedRef.current) return;
      if (video.readyState >= 2 && video.videoWidth > 0 && ctx) {
        if (canvas.width !== video.videoWidth || canvas.height !== video.videoHeight) {
          canvas.width = video.videoWidth;
          canvas.height = video.videoHeight;
        }
        ctx.filter = nightModeRef.current
          ? 'brightness(1.85) contrast(1.28) saturate(0.25)'
          : 'none';
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
      }
      nightRafRef.current = requestAnimationFrame(drawFrame);
    };
    nightRafRef.current = requestAnimationFrame(drawFrame);

    const canvasStream = canvas.captureStream(20);
    const combined = new MediaStream();
    const canvasVideoTrack = canvasStream.getVideoTracks()[0];
    if (canvasVideoTrack) combined.addTrack(canvasVideoTrack);
    rawStream.getAudioTracks().forEach((t) => combined.addTrack(t));
    outgoingStreamRef.current = combined;

    peerConnsRef.current.forEach((pc) => {
      pc.getSenders().forEach((sender) => {
        if (sender.track?.kind === 'video' && canvasVideoTrack) {
          sender.replaceTrack(canvasVideoTrack).catch(() => {});
        }
      });
    });
  }

  function sendWs(payload: Record<string, unknown>) {
    if (wsRef.current?.readyState === WebSocket.OPEN) {
      wsRef.current.send(JSON.stringify(payload));
    }
  }

  function sendAlert(kind: 'SOUND' | 'CRY_DETECTED' | 'MOTION', message: string) {
    sendWs({
      type: 'alert',
      alertKind: kind,
      message,
      timestamp: Date.now(),
    });
  }

  function approveViewer(targetDeviceId: string) {
    sendWs({ type: 'approve-viewer', targetDeviceId });
  }

  function rejectViewer(targetDeviceId: string) {
    sendWs({ type: 'reject-viewer', targetDeviceId });
  }

  function revokeTrustedDevice(targetDeviceId: string) {
    sendWs({ type: 'revoke-device', targetDeviceId });
  }

  function blockDevice(targetDeviceId: string) {
    sendWs({ type: 'block-device', targetDeviceId });
  }

  function unblockDevice(targetDeviceId: string) {
    sendWs({ type: 'unblock-device', targetDeviceId });
  }

  function submitRenameRoom(e: React.FormEvent) {
    e.preventDefault();
    const clean = sanitizeRoomName(renameInput);
    if (clean.length < 3) {
      setRoomActionError('Naziv sobe mora imati najmanje 3 znaka.');
      return;
    }
    setRoomActionError(null);
    sendWs({ type: 'rename-room', newRoomName: clean });
  }

  // Signaling & Multi-Parent Connection
  useEffect(() => {
    unmountedRef.current = false;
    let attempt = 0;

    async function ensureIceServers(): Promise<RTCIceServer[]> {
      if (iceServersRef.current) return iceServersRef.current;
      const curRoom = roomRef.current;
      const servers = await fetchEphemeralIceServers(settingsRef.current, {
        roomId: curRoom.roomId,
        roomName: curRoom.roomName,
        deviceId: identity.deviceId,
        deviceSecret: identity.deviceSecret,
      });
      iceServersRef.current = servers;
      return servers;
    }

    async function connectWs() {
      if (unmountedRef.current) return;
      setWsStatus(attempt > 0 ? 'reconnecting' : 'connecting');

      let wsEndpoint = getWebSocketUrl(settingsRef.current.signalingUrl);
      if (!settingsRef.current.signalingUrl.trim()) {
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
        const curRoom = roomRef.current;
        sendWs({
          type: 'join',
          roomId: curRoom.roomId,
          roomName: curRoom.roomName,
          role: 'CAMERA',
          peerId,
          deviceId: identity.deviceId,
          deviceSecret: identity.deviceSecret,
          deviceType: 'CAMERA_DEVICE',
          capabilities: { isTv: false },
          deviceName: 'Bebi kamera',
        });
      };

      ws.onmessage = async (event) => {
        const msg = JSON.parse(event.data);
        if (msg.type === 'joined') {
          if (msg.roomName) {
            const updated = renameCameraRoom(String(msg.roomName));
            setRoom(updated);
            sessionRef.current.deviceName = `Kamera (${updated.roomName})`;
          }
          await ensureIceServers();
          const parents: Array<{ peerId: string }> = msg.parents || [];
          setConnectedParents(parents.map((p) => p.peerId));
          if (Array.isArray(msg.connectedViewers)) {
            setConnectedViewers(msg.connectedViewers);
          }
          if (Array.isArray(msg.pendingRequests)) {
            setPendingRequests(msg.pendingRequests);
          }
          if (Array.isArray(msg.blockedDevices)) {
            setBlockedDevices(msg.blockedDevices);
          }
          for (const p of parents) {
            await createOfferForParent(p.peerId);
          }
        } else if (msg.type === 'room-devices') {
          if (Array.isArray(msg.connectedViewers)) setConnectedViewers(msg.connectedViewers);
          if (Array.isArray(msg.pendingRequests)) setPendingRequests(msg.pendingRequests);
          if (Array.isArray(msg.blockedDevices)) setBlockedDevices(msg.blockedDevices);
          if (msg.roomName) {
            const updated = renameCameraRoom(String(msg.roomName));
            setRoom(updated);
          }
        } else if (msg.type === 'access-request' && msg.request) {
          const req = msg.request as PendingAccessRequest;
          setPendingRequests((prev) => [
            req,
            ...prev.filter((p) => p.deviceId !== req.deviceId),
          ]);
        } else if (msg.type === 'room-renamed' && msg.roomName) {
          const updated = renameCameraRoom(String(msg.roomName));
          setRoom(updated);
          sessionRef.current.deviceName = `Kamera (${updated.roomName})`;
          setShowRenameModal(false);
          setRoomActionError(null);
        } else if (msg.type === 'error') {
          if (msg.message) setRoomActionError(String(msg.message));
        } else if (msg.type === 'parent-joined') {
          const pid = String(msg.parentPeerId);
          setConnectedParents((prev) => (prev.includes(pid) ? prev : [...prev, pid]));
          await createOfferForParent(pid);
        } else if (msg.type === 'parent-left') {
          const pid = String(msg.parentPeerId);
          peerConnsRef.current.get(pid)?.close();
          peerConnsRef.current.delete(pid);
          setConnectedParents((prev) => prev.filter((id) => id !== pid));
          if (peerConnsRef.current.size === 0) setMediaActive(false);
        } else if (msg.type === 'answer') {
          const pc = peerConnsRef.current.get(String(msg.fromPeerId));
          if (pc && msg.sdp) {
            await pc.setRemoteDescription(new RTCSessionDescription(msg.sdp));
          }
        } else if (msg.type === 'ice-candidate') {
          const pc = peerConnsRef.current.get(String(msg.fromPeerId));
          if (pc && msg.candidate) {
            await pc.addIceCandidate(new RTCIceCandidate(msg.candidate)).catch(() => {});
          }
        } else if (msg.type === 'request-offer') {
          await createOfferForParent(String(msg.fromPeerId), true);
        } else if (msg.type === 'control') {
          if (msg.command === 'NIGHT_MODE') setNightMode(Boolean(msg.enabled));
          if (msg.command === 'QUALITY') setQuality(msg.value as QualityPreset);
          if (msg.command === 'SWITCH_CAMERA') {
            setFacingMode((prev) => (prev === 'environment' ? 'user' : 'environment'));
          }
          if (msg.command === 'MIC_MUTE') setMicEnabled(!msg.muted);
        }
      };

      ws.onclose = () => {
        if (unmountedRef.current) return;
        sessionRef.current.interruptions += 1;
        setWsStatus('reconnecting');
        const delay = Math.min(12000, 1000 * Math.pow(2, Math.min(attempt, 3)));
        attempt++;
        reconnectTimerRef.current = window.setTimeout(connectWs, delay);
      };
    }

    async function createOfferForParent(parentPeerId: string, iceRestart = false) {
      let pc = peerConnsRef.current.get(parentPeerId);
      if (!pc) {
        const iceServers = await ensureIceServers();
        pc = new RTCPeerConnection({ iceServers });
        peerConnsRef.current.set(parentPeerId, pc);

        const stream = outgoingStreamRef.current || rawStreamRef.current;
        if (stream) {
          stream.getTracks().forEach((track) => pc!.addTrack(track, stream));
        }

        pc.onicecandidate = (e) => {
          if (e.candidate) {
            sendWs({
              type: 'ice-candidate',
              targetPeerId: parentPeerId,
              candidate: e.candidate,
            });
          }
        };

        pc.ontrack = (e) => {
          if (e.track.kind === 'audio' && remoteAudioContainerRef.current) {
            const existing = document.getElementById(
              `parent-audio-${parentPeerId}`
            ) as HTMLAudioElement | null;
            const audioEl = existing || document.createElement('audio');
            audioEl.id = `parent-audio-${parentPeerId}`;
            audioEl.autoplay = true;
            audioEl.srcObject = e.streams[0] || new MediaStream([e.track]);
            if (!existing) remoteAudioContainerRef.current.appendChild(audioEl);
            audioEl.play().catch(() => {});
          }
        };

        pc.oniceconnectionstatechange = () => {
          if (pc && (pc.iceConnectionState === 'connected' || pc.iceConnectionState === 'completed')) {
            setMediaActive(true);
          }
          if (pc && (pc.iceConnectionState === 'disconnected' || pc.iceConnectionState === 'failed')) {
            sessionRef.current.interruptions += 1;
            createOfferForParent(parentPeerId, true);
          }
        };
      }

      const offer = await pc.createOffer({ iceRestart });
      await pc.setLocalDescription(offer);
      await applySenderQuality(pc, quality);
      sendWs({
        type: 'offer',
        targetPeerId: parentPeerId,
        sdp: pc.localDescription,
      });
    }

    connectWs();

    const telemetryTimer = window.setInterval(async () => {
      const bat = await readBatteryInfo();
      setBatteryPercent(bat.percent);
      sendWs({
        type: 'telemetry',
        batteryPercent: bat.percent,
        isCharging: bat.charging,
        soundLevel: soundLevelRef.current,
        motionLevel: motionLevelRef.current,
        nightMode: nightModeRef.current,
        quality,
        cryingDetected: cryingRef.current,
      });

      const firstEntry = Array.from(peerConnsRef.current.entries())[0];
      if (firstEntry) {
        const m = await inspectPeerMetrics(firstEntry[1], prevBytesMapRef.current, firstEntry[0]);
        setMediaActive(m.route === 'DIRECT_P2P' || m.route === 'TURN_RELAY');
        if (quality === 'AUTO' && m.rttMs !== null && m.rttMs > 450) {
          applySenderQuality(firstEntry[1], 'LOW');
        }
      }
    }, 3000);

    const onOnline = () => {
      if (wsRef.current?.readyState !== WebSocket.OPEN) connectWs();
      peerConnsRef.current.forEach((_, pid) => createOfferForParent(pid, true));
    };
    window.addEventListener('online', onOnline);

    return () => {
      unmountedRef.current = true;
      window.removeEventListener('online', onOnline);
      clearInterval(telemetryTimer);
      if (reconnectTimerRef.current !== null) clearTimeout(reconnectTimerRef.current);
      peerConnsRef.current.forEach((pc) => pc.close());
      peerConnsRef.current.clear();
      wsRef.current?.close();
    };
  }, [room.roomId, peerId, identity.deviceId, identity.deviceSecret]);

  const statusText =
    connectedParents.length > 0 && mediaActive
      ? `Povezano sa roditeljima (${connectedParents.length})`
      : wsStatus === 'reconnecting'
        ? 'Ponovno povezivanje...'
        : 'Kamera je spremna — čeka gledaoce';

  return (
    <main className="min-h-screen md:min-h-[calc(100vh-64px)] bg-[#0F172A] text-[#FAF8F4] px-4 py-6 sm:px-6">
      <div ref={remoteAudioContainerRef} className="hidden" />
      <video ref={rawVideoRef} playsInline muted className="hidden" />

      <div className="mx-auto max-w-6xl space-y-5">
        {/* Status Header */}
        <div className="flex flex-wrap items-center justify-between gap-4 rounded-2xl bg-[#1E293B] px-5 py-4">
          <div className="min-w-0">
            <div className="flex items-center gap-2.5">
              <span
                className={`h-2.5 w-2.5 rounded-full ${
                  connectedParents.length > 0 && mediaActive ? 'bg-emerald-400' : 'bg-[#A8C7FA]'
                }`}
              />
              <h1 className="font-display text-lg font-bold text-[#F5EFE6]">{statusText}</h1>
            </div>
            <p className="mt-1 text-xs text-[#94A3B8]">
              Soba: <span className="font-semibold text-[#F5EFE6]">{room.roomName}</span>
              {batteryPercent !== null && ` · Baterija ${batteryPercent}%`}
              <span aria-hidden="true"> · </span>
              Šifrovana privatna veza
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-2.5">
            <button
              type="button"
              onClick={() => {
                setRenameInput(room.roomName);
                setRoomActionError(null);
                setShowRenameModal(true);
              }}
              className="inline-flex items-center gap-1.5 rounded-xl bg-[#0F172A] px-3.5 py-2 text-xs font-semibold text-[#F5EFE6] ring-1 ring-white/15 hover:bg-[#0F172A]/80 min-h-[40px]"
            >
              <Pencil className="h-3.5 w-3.5 text-[#A8C7FA]" />
              Preimenuj
            </button>
            <button
              type="button"
              onClick={() => setShowQrModal((v) => !v)}
              className="inline-flex items-center gap-2 rounded-xl bg-[#0F172A] px-3.5 py-2 text-xs font-semibold text-[#F5EFE6] ring-1 ring-white/15 hover:bg-[#0F172A]/80 min-h-[40px]"
            >
              <QrCode className="h-4 w-4 text-[#A8C7FA]" />
              QR kod
            </button>
            <button
              type="button"
              onClick={onExit}
              className="inline-flex items-center gap-2 rounded-xl bg-rose-700 px-4 py-2 text-xs font-semibold text-white hover:bg-rose-800 min-h-[40px]"
            >
              <PhoneOff className="h-4 w-4" />
              Zaustavi kameru
            </button>
          </div>
        </div>

        {roomActionError && (
          <div className="rounded-2xl bg-rose-950/80 px-4 py-3 text-xs text-rose-100 ring-1 ring-rose-500/40">
            {roomActionError}
          </div>
        )}

        {showQrModal && (
          <div className="flex flex-wrap items-center gap-6 rounded-2xl bg-white p-5 text-[#0F172A]">
            {qrUrl && <img src={qrUrl} alt="QR kod sobe" className="h-36 w-36 rounded-lg" />}
            <div className="space-y-1.5 text-sm">
              <p className="font-bold">Skenirajte sa roditeljskog telefona</p>
              <p className="text-xs text-[#475569]">
                Novi uređaji traže pristup, a vi ih ovde jednim dodirom odobravate ili odbijate.
              </p>
              <p className="font-semibold text-xs text-[#0F172A]">Naziv sobe: {room.roomName}</p>
            </div>
          </div>
        )}

        {cameraError && (
          <div className="rounded-2xl bg-rose-950/80 p-4 text-sm text-rose-100 ring-1 ring-rose-500/40">
            {cameraError}
          </div>
        )}

        {/* Main Preview + Controls Grid */}
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          <div className="lg:col-span-8">
            <div
              className={`relative overflow-hidden rounded-3xl bg-black ring-1 ring-white/10 ${
                portraitMode ? 'mx-auto max-w-sm aspect-[9/16]' : 'aspect-video w-full'
              }`}
            >
              <canvas ref={nightCanvasRef} className="h-full w-full object-cover" />
              {nightMode && (
                <div className="absolute bottom-3 left-3 rounded-lg bg-black/70 px-3 py-1.5 text-[11px] text-[#A8C7FA]">
                  Noćni režim uključen
                </div>
              )}
            </div>
          </div>

          <div className="lg:col-span-4 space-y-4">
            {/* Zahtevi za gledanje */}
            {pendingRequests.length > 0 && (
              <div className="rounded-2xl bg-[#162749] p-4 ring-1 ring-[#6FA6FF]/50 space-y-3">
                <div className="flex items-center gap-2 text-xs font-semibold text-[#F5EFE6]">
                  <ShieldAlert className="h-4 w-4 text-amber-400 shrink-0" />
                  Zahtevi za gledanje ({pendingRequests.length})
                </div>
                <div className="space-y-2.5">
                  {pendingRequests.map((req) => (
                    <div
                      key={req.deviceId}
                      className="rounded-xl bg-[#0F172A] p-3 space-y-2.5 text-xs"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="flex items-center gap-2 min-w-0">
                          {renderDeviceIcon(req.role, req.deviceType)}
                          <div className="min-w-0">
                            <p className="truncate font-semibold text-[#F5EFE6]">{req.deviceName}</p>
                            <p className="text-[11px] text-[#94A3B8]">
                              {formatDeviceTypeLabel(req.deviceType, req.role)} · Čeka odobrenje
                            </p>
                          </div>
                        </div>
                      </div>
                      <div className="flex gap-2">
                        <button
                          type="button"
                          onClick={() => approveViewer(req.deviceId)}
                          className="flex-1 inline-flex items-center justify-center gap-1 rounded-lg bg-emerald-600 px-3 py-1.5 text-[11px] font-semibold text-white hover:bg-emerald-500"
                        >
                          <Check className="h-3.5 w-3.5" />
                          Odobri
                        </button>
                        <button
                          type="button"
                          onClick={() => rejectViewer(req.deviceId)}
                          className="flex-1 inline-flex items-center justify-center gap-1 rounded-lg bg-rose-700/80 px-3 py-1.5 text-[11px] font-semibold text-white hover:bg-rose-600"
                        >
                          <X className="h-3.5 w-3.5" />
                          Odbij
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* Ko gleda / Povezani uređaji */}
            <div className="rounded-2xl bg-[#1E293B] p-4 space-y-3">
              <div className="flex items-center justify-between text-xs font-semibold text-[#F5EFE6]">
                <span className="inline-flex items-center gap-2">
                  <ShieldCheck className="h-4 w-4 text-[#A8C7FA]" />
                  Ko gleda / Povezani uređaji ({connectedViewers.length})
                </span>
              </div>

              {connectedViewers.length === 0 ? (
                <p className="text-xs text-[#94A3B8]">
                  Trenutno nema odobrenih roditeljskih uređaja za ovu sobu.
                </p>
              ) : (
                <div className="space-y-2.5 max-h-64 overflow-y-auto pr-0.5">
                  {connectedViewers.map((dev) => {
                    const timeLabel = dev.connectedAt
                      ? new Date(dev.connectedAt).toLocaleTimeString('sr-Latn', {
                          hour: '2-digit',
                          minute: '2-digit',
                        })
                      : new Date(dev.lastSeen).toLocaleTimeString('sr-Latn', {
                          hour: '2-digit',
                          minute: '2-digit',
                        });
                    return (
                      <div
                        key={dev.deviceId}
                        className="rounded-xl bg-[#0F172A] p-3 space-y-2 text-xs"
                      >
                        <div className="flex items-start justify-between gap-2">
                          <div className="flex items-center gap-2 min-w-0">
                            {renderDeviceIcon(dev.role, dev.deviceType)}
                            <div className="min-w-0">
                              <p className="truncate font-semibold text-[#F5EFE6]">
                                {dev.deviceName}
                              </p>
                              <p className="text-[11px] text-[#94A3B8]">
                                {formatDeviceTypeLabel(dev.deviceType, dev.role)} ·{' '}
                                <span
                                  className={
                                    dev.watching || dev.online
                                      ? 'text-emerald-400 font-medium'
                                      : 'text-[#64748B]'
                                  }
                                >
                                  {dev.watching || dev.online ? 'Gleda uživo' : 'Nije na mreži'}
                                </span>{' '}
                                · {timeLabel}
                              </p>
                            </div>
                          </div>
                        </div>

                        <div className="flex gap-2">
                          <button
                            type="button"
                            onClick={() => revokeTrustedDevice(dev.deviceId)}
                            className="flex-1 inline-flex items-center justify-center gap-1 rounded-lg bg-[#1E293B] px-2.5 py-1.5 text-[11px] font-semibold text-[#CBD5E1] hover:bg-[#334155]"
                          >
                            <Trash2 className="h-3 w-3" />
                            Ukloni
                          </button>
                          <button
                            type="button"
                            onClick={() => blockDevice(dev.deviceId)}
                            className="flex-1 inline-flex items-center justify-center gap-1 rounded-lg bg-rose-900/70 px-2.5 py-1.5 text-[11px] font-semibold text-rose-100 hover:bg-rose-800"
                          >
                            <Ban className="h-3 w-3" />
                            Blokiraj
                          </button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}

              {blockedDevices.length > 0 && (
                <div className="border-t border-white/10 pt-3 space-y-2">
                  <p className="text-[11px] font-semibold text-rose-300">
                    Blokirani uređaji ({blockedDevices.length})
                  </p>
                  {blockedDevices.map((b) => (
                    <div
                      key={b.deviceId}
                      className="flex items-center justify-between gap-2 rounded-xl bg-rose-950/35 px-3 py-2 text-xs"
                    >
                      <div className="min-w-0">
                        <p className="truncate font-medium text-rose-100">{b.deviceName}</p>
                        <p className="text-[11px] text-rose-300/80">
                          {formatDeviceTypeLabel(b.deviceType, b.role)}
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => unblockDevice(b.deviceId)}
                        className="rounded-lg bg-white/10 px-2.5 py-1 text-[11px] font-semibold text-white hover:bg-white/20 shrink-0"
                      >
                        Odblokiraj
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Zvuk & Pokret Meters */}
            <div className="rounded-2xl bg-[#1E293B] p-5 space-y-4">
              <div>
                <div className="flex items-center justify-between text-xs">
                  <span className="inline-flex items-center gap-1.5 font-semibold text-[#F5EFE6]">
                    <Volume2 className="h-4 w-4 text-[#A8C7FA]" />
                    Zvuk u sobi
                  </span>
                  <span className="font-mono text-[#94A3B8] tabular-nums">
                    {Math.round(soundLevel * 100)}% {cryingPattern ? '· Moguć plač' : ''}
                  </span>
                </div>
                <div className="mt-2 h-2.5 w-full overflow-hidden rounded-full bg-[#0F172A]">
                  <div
                    className={`h-full transition-all duration-150 ${
                      cryingPattern ? 'bg-amber-400' : 'bg-[#A8C7FA]'
                    }`}
                    style={{ width: `${Math.round(soundLevel * 100)}%` }}
                  />
                </div>
              </div>

              <div>
                <div className="flex items-center justify-between text-xs">
                  <span className="inline-flex items-center gap-1.5 font-semibold text-[#F5EFE6]">
                    <Activity className="h-4 w-4 text-[#A8C7FA]" />
                    Pokret
                  </span>
                  <span className="font-mono text-[#94A3B8] tabular-nums">{motionLevel}%</span>
                </div>
                <div className="mt-2 h-2.5 w-full overflow-hidden rounded-full bg-[#0F172A]">
                  <div
                    className="h-full bg-[#F5EFE6] transition-all duration-200"
                    style={{ width: `${motionLevel}%` }}
                  />
                </div>
              </div>
            </div>

            {/* Kvalitet slike */}
            <div className="rounded-2xl bg-[#1E293B] p-5">
              <p className="text-xs font-semibold text-[#F5EFE6] mb-3">Kvalitet videa</p>
              <div className="grid grid-cols-4 gap-1.5 rounded-xl bg-[#0F172A] p-1">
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
                      onClick={() => setQuality(q)}
                      className={`rounded-lg py-2 text-xs font-semibold transition-colors whitespace-nowrap ${
                        quality === q
                          ? 'bg-[#A8C7FA] text-[#0F172A]'
                          : 'text-[#CBD5E1] hover:text-white'
                      }`}
                    >
                      {labels[q]}
                    </button>
                  );
                })}
              </div>
            </div>

            {/* Kamera akcije */}
            <div className="grid grid-cols-2 gap-2.5">
              <button
                type="button"
                onClick={() => setFacingMode((m) => (m === 'environment' ? 'user' : 'environment'))}
                className="flex items-center justify-center gap-2 rounded-2xl bg-[#1E293B] px-3 py-3 text-xs font-semibold hover:bg-[#283548] min-h-[44px]"
              >
                <RefreshCw className="h-4 w-4 text-[#A8C7FA]" />
                {facingMode === 'environment' ? 'Zadnja kamera' : 'Prednja kamera'}
              </button>

              <button
                type="button"
                onClick={() => setMicEnabled((v) => !v)}
                className="flex items-center justify-center gap-2 rounded-2xl bg-[#1E293B] px-3 py-3 text-xs font-semibold hover:bg-[#283548] min-h-[44px]"
              >
                {micEnabled ? (
                  <Mic className="h-4 w-4 text-[#A8C7FA]" />
                ) : (
                  <MicOff className="h-4 w-4 text-rose-400" />
                )}
                {micEnabled ? 'Mikrofon uklj.' : 'Mikrofon isklj.'}
              </button>

              <button
                type="button"
                onClick={() => setNightMode((v) => !v)}
                className={`flex items-center justify-center gap-2 rounded-2xl px-3 py-3 text-xs font-semibold min-h-[44px] ${
                  nightMode ? 'bg-[#A8C7FA] text-[#0F172A]' : 'bg-[#1E293B] hover:bg-[#283548]'
                }`}
              >
                <Moon className="h-4 w-4" />
                Noćni režim
              </button>

              <button
                type="button"
                onClick={() => setPortraitMode((v) => !v)}
                className="flex items-center justify-center gap-2 rounded-2xl bg-[#1E293B] px-3 py-3 text-xs font-semibold hover:bg-[#283548] min-h-[44px]"
              >
                <MonitorSmartphone className="h-4 w-4 text-[#A8C7FA]" />
                {portraitMode ? 'Portret' : 'Pejzaž'}
              </button>

              <button
                type="button"
                onClick={() => setScreenDimmed(true)}
                className="col-span-2 flex items-center justify-center gap-2 rounded-2xl bg-[#1E293B] px-3 py-3 text-xs font-semibold hover:bg-[#283548] min-h-[44px]"
              >
                <SunMoon className="h-4 w-4 text-[#F5EFE6]" />
                Zatamni ekran radi uštede baterije
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Rename Room Modal */}
      {showRenameModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/65 p-4 backdrop-blur-sm">
          <form
            onSubmit={submitRenameRoom}
            className="w-full max-w-sm rounded-3xl bg-[#1E293B] p-6 ring-1 ring-white/15 space-y-4"
          >
            <h2 className="font-display text-lg font-bold text-[#F5EFE6]">Preimenuj sobu</h2>
            <p className="text-xs text-[#94A3B8]">
              Roditelji će odmah videti novi naziv sobe bez ponovnog odobravanja.
            </p>
            <input
              type="text"
              value={renameInput}
              onChange={(e) => setRenameInput(e.target.value)}
              maxLength={48}
              autoFocus
              className="w-full rounded-xl border border-white/15 bg-[#0F172A] px-3.5 py-2.5 text-sm text-white focus:outline-none focus:ring-2 focus:ring-[#A8C7FA]"
            />
            {roomActionError && <p className="text-xs text-rose-400">{roomActionError}</p>}
            <div className="flex gap-2.5 pt-1">
              <button
                type="button"
                onClick={() => setShowRenameModal(false)}
                className="flex-1 rounded-xl bg-[#0F172A] py-2.5 text-xs font-semibold text-[#CBD5E1]"
              >
                Otkaži
              </button>
              <button
                type="submit"
                className="flex-1 rounded-xl bg-[#A8C7FA] py-2.5 text-xs font-semibold text-[#0F172A]"
              >
                Sačuvaj
              </button>
            </div>
          </form>
        </div>
      )}

      {/* Dimmed Battery-Saver Overlay */}
      {screenDimmed && (
        <div
          onClick={() => setScreenDimmed(false)}
          className="fixed inset-0 z-50 flex cursor-pointer flex-col items-center justify-center bg-black/95 text-center px-6"
        >
          <Camera className="h-8 w-8 text-[#334155] mb-3" />
          <p className="text-sm font-medium text-[#64748B]">
            Ekran je prigušen radi uštede baterije. Kamera i nadzor rade neprekidno.
          </p>
          <p className="mt-2 text-xs text-[#475569]">Dodirnite bilo gde za povratak slike</p>
        </div>
      )}
    </main>
  );
};
