import {
  ConnectionMetrics,
  ConnectionRoute,
  MonitorSettings,
  QualityPreset,
  RemoteBackendConfig,
} from '../types/monitor';
import { detectBrowserNetworkLabel } from './storage';

const DEFAULT_STUN: RTCIceServer[] = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun1.l.google.com:19302' },
];

export async function fetchRemoteBackendConfig(): Promise<RemoteBackendConfig | null> {
  try {
    const res = await fetch('/api/config');
    if (!res.ok) return null;
    return (await res.json()) as RemoteBackendConfig;
  } catch {
    return null;
  }
}

export async function fetchEphemeralIceServers(
  settings: MonitorSettings,
  auth: { roomId?: string; roomName: string; deviceId: string; deviceSecret: string }
): Promise<RTCIceServer[]> {
  try {
    const res = await fetch('/api/ice-credentials', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(auth),
    });
    if (res.ok) {
      const data = await res.json();
      if (Array.isArray(data.iceServers) && data.iceServers.length > 0) {
        return data.iceServers as RTCIceServer[];
      }
    }
  } catch {
    // Fallback to admin override or STUN
  }
  return buildIceServers(settings);
}

export function buildIceServers(settings: MonitorSettings): RTCIceServer[] {
  const stun = settings.stunUrl?.trim() || 'stun:stun.l.google.com:19302';
  const servers: RTCIceServer[] = [{ urls: stun }, DEFAULT_STUN[1]];

  if (settings.turnUrl.trim()) {
    servers.push({
      urls: settings.turnUrl.trim(),
      username: settings.turnUsername.trim() || undefined,
      credential: settings.turnPassword.trim() || undefined,
    });
  }

  return servers;
}

export function qualityToBitrateKbps(quality: QualityPreset): number {
  switch (quality) {
    case 'HIGH':
      return 1600;
    case 'MEDIUM':
      return 750;
    case 'LOW':
      return 280;
    case 'AUTO':
    default:
      return 950;
  }
}

export function qualityToConstraints(
  quality: QualityPreset
): { width: number; height: number; frameRate: number } {
  switch (quality) {
    case 'HIGH':
      return { width: 1280, height: 720, frameRate: 24 };
    case 'MEDIUM':
      return { width: 854, height: 480, frameRate: 20 };
    case 'LOW':
      return { width: 426, height: 240, frameRate: 15 };
    case 'AUTO':
    default:
      return { width: 854, height: 480, frameRate: 20 };
  }
}

export async function applySenderQuality(
  pc: RTCPeerConnection,
  quality: QualityPreset
): Promise<void> {
  const maxBitrateBps = qualityToBitrateKbps(quality) * 1000;
  for (const sender of pc.getSenders()) {
    if (sender.track?.kind === 'video') {
      const params = sender.getParameters();
      if (!params.encodings || params.encodings.length === 0) {
        params.encodings = [{}];
      }
      params.encodings[0].maxBitrate = maxBitrateBps;
      try {
        await sender.setParameters(params);
      } catch {
        // ignore pre-negotiation rejection
      }
    }
  }
}

export async function inspectPeerMetrics(
  pc: RTCPeerConnection,
  prevBytesMap: Map<string, { bytes: number; ts: number }>,
  peerKey: string
): Promise<ConnectionMetrics> {
  const localNetwork = detectBrowserNetworkLabel();
  if (pc.iceConnectionState === 'failed' || pc.iceConnectionState === 'disconnected') {
    return { route: 'RECONNECTING', rttMs: null, bitrateKbps: null, localNetwork };
  }
  if (pc.iceConnectionState === 'closed') {
    return { route: 'DISCONNECTED', rttMs: null, bitrateKbps: null, localNetwork };
  }

  try {
    const stats = await pc.getStats();
    let route: ConnectionRoute = 'CONNECTING';
    let rttMs: number | null = null;
    let totalBytes = 0;
    let latestTs = 0;

    let activePair: Record<string, unknown> | null = null;
    const candidates = new Map<string, Record<string, unknown>>();

    stats.forEach((report) => {
      if (report.type === 'local-candidate' || report.type === 'remote-candidate') {
        candidates.set(report.id, report as unknown as Record<string, unknown>);
      } else if (report.type === 'candidate-pair') {
        const pair = report as unknown as Record<string, unknown>;
        if (pair.nominated || pair.state === 'succeeded') {
          activePair = pair;
        }
      } else if (report.type === 'inbound-rtp' || report.type === 'outbound-rtp') {
        const rtp = report as unknown as Record<string, unknown>;
        const bytes = Number(rtp.bytesReceived || rtp.bytesSent || 0);
        if (bytes > 0) {
          totalBytes += bytes;
          latestTs = Math.max(latestTs, Number(rtp.timestamp || Date.now()));
        }
      }
    });

    if (activePair) {
      const pair = activePair as Record<string, unknown>;
      const rttSec =
        typeof pair.currentRoundTripTime === 'number' ? pair.currentRoundTripTime : null;
      if (rttSec !== null) rttMs = Math.round(rttSec * 1000);
      const localCand = candidates.get(String(pair.localCandidateId || ''));
      const remoteCand = candidates.get(String(pair.remoteCandidateId || ''));
      const localType = String(localCand?.candidateType || '');
      const remoteType = String(remoteCand?.candidateType || '');
      route = localType === 'relay' || remoteType === 'relay' ? 'TURN_RELAY' : 'DIRECT_P2P';
    }

    let bitrateKbps: number | null = null;
    if (totalBytes > 0 && latestTs > 0) {
      const prev = prevBytesMap.get(peerKey);
      if (prev && latestTs > prev.ts) {
        const deltaBytes = totalBytes - prev.bytes;
        const deltaSec = (latestTs - prev.ts) / 1000;
        if (deltaBytes >= 0 && deltaSec > 0.2) {
          bitrateKbps = Math.round((deltaBytes * 8) / deltaSec / 1000);
        }
      }
      prevBytesMap.set(peerKey, { bytes: totalBytes, ts: latestTs });
    }

    return { route, rttMs, bitrateKbps, localNetwork };
  } catch {
    return { route: 'CONNECTING', rttMs: null, bitrateKbps: null, localNetwork };
  }
}

export function getWebSocketUrl(customUrl?: string): string {
  if (customUrl && customUrl.trim()) {
    return customUrl.trim();
  }
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}/ws`;
}

export function playSoftAlertChime(): void {
  try {
    const AudioCtx =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    const ctx = new AudioCtx();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(587.33, ctx.currentTime);
    osc.frequency.exponentialRampToValueAtTime(880, ctx.currentTime + 0.18);
    gain.gain.setValueAtTime(0.08, ctx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.45);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + 0.46);
    setTimeout(() => ctx.close().catch(() => {}), 600);
  } catch {
    // ignore autoplay restriction
  }
}
