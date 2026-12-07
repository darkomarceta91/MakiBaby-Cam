import {
  CameraRoomIdentity,
  DeviceRole,
  MonitorSettings,
  PairedDevice,
  SleepSession,
} from '../types/monitor';

const KEYS = {
  PEER_ID: 'makibaby_peer_id',
  DEVICE_ID: 'makibaby_device_id',
  DEVICE_SECRET: 'makibaby_device_secret',
  REGISTERED_ROLE: 'makibaby_registered_role',
  CAMERA_CREDS: 'makibaby_camera_creds',
  PAIRED_DEVICES: 'makibaby_paired_devices',
  SETTINGS: 'makibaby_settings',
  SESSIONS: 'makibaby_sleep_sessions',
};

export const DEFAULT_SETTINGS: MonitorSettings = {
  signalingUrl: '',
  stunUrl: 'stun:stun.l.google.com:19302',
  turnUrl: '',
  turnUsername: '',
  turnPassword: '',
  soundSensitivity: 55,
  motionSensitivity: 50,
  alertCooldownSec: 20,
  soundAlertsEnabled: true,
  motionAlertsEnabled: true,
  localCryDetectionEnabled: true,
  autoDimCameraScreen: true,
  defaultQuality: 'AUTO',
};

function randomHex(bytes: number): string {
  const arr = new Uint8Array(bytes);
  crypto.getRandomValues(arr);
  return Array.from(arr, (b) => b.toString(16).padStart(2, '0')).join('');
}

function generateUuid(): string {
  return crypto.randomUUID ? crypto.randomUUID() : `room-${Date.now()}-${randomHex(8)}`;
}

export function normalizeRoomKey(name: string): string {
  return name.trim().replace(/\s+/g, ' ').toUpperCase();
}

export function sanitizeRoomName(name: string): string {
  return name.trim().replace(/\s+/g, ' ').slice(0, 48);
}

export function generateCameraRoomName(): string {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let suffix = '';
  const arr = new Uint8Array(6);
  crypto.getRandomValues(arr);
  for (let i = 0; i < 6; i++) {
    suffix += chars[arr[i] % chars.length];
  }
  return `SOBA-${suffix}`;
}

export function getOrCreatePeerId(): string {
  let id = localStorage.getItem(KEYS.PEER_ID);
  if (!id) {
    id = crypto.randomUUID ? crypto.randomUUID() : `peer-${Date.now()}-${randomHex(4)}`;
    localStorage.setItem(KEYS.PEER_ID, id);
  }
  return id;
}

export function getOrCreateDeviceIdentity(): { deviceId: string; deviceSecret: string } {
  let deviceId = localStorage.getItem(KEYS.DEVICE_ID);
  if (!deviceId) {
    deviceId = `web-${randomHex(8)}`;
    localStorage.setItem(KEYS.DEVICE_ID, deviceId);
  }
  let deviceSecret = localStorage.getItem(KEYS.DEVICE_SECRET);
  if (!deviceSecret) {
    deviceSecret = randomHex(24);
    localStorage.setItem(KEYS.DEVICE_SECRET, deviceSecret);
  }
  return { deviceId, deviceSecret };
}

export function detectBrowserTvCapabilities(): { isTv: boolean } {
  const ua = navigator.userAgent || '';
  const queryTv = new URLSearchParams(window.location.search).get('mode') === 'tv';
  const tvUa = /GoogleTV|Android TV|BRAVIA|AFTB|AFTS|AFTM|Tizen|Web0S/i.test(ua);
  return { isTv: queryTv || tvUa };
}

export function getRegisteredDeviceRole(): DeviceRole | null {
  if (detectBrowserTvCapabilities().isTv) return 'PARENT_TV';
  const stored = localStorage.getItem(KEYS.REGISTERED_ROLE);
  if (stored === 'CAMERA' || stored === 'PARENT_MOBILE') {
    return stored;
  }
  if (stored === 'PARENT_TV') {
    localStorage.removeItem(KEYS.REGISTERED_ROLE);
  }
  return null;
}

export function saveRegisteredDeviceRole(role: DeviceRole): DeviceRole {
  const effectiveRole: DeviceRole = detectBrowserTvCapabilities().isTv
    ? 'PARENT_TV'
    : role === 'PARENT_TV'
      ? 'PARENT_MOBILE'
      : role;
  localStorage.setItem(KEYS.REGISTERED_ROLE, effectiveRole);
  return effectiveRole;
}

export function clearRegisteredDeviceRole(): void {
  if (detectBrowserTvCapabilities().isTv) return;
  localStorage.removeItem(KEYS.REGISTERED_ROLE);
}

export function rotateCameraRoom(): CameraRoomIdentity {
  const room: CameraRoomIdentity = {
    roomId: generateUuid(),
    roomName: generateCameraRoomName(),
  };
  localStorage.setItem(KEYS.CAMERA_CREDS, JSON.stringify(room));
  return room;
}

export function getOrCreateCameraRoom(): CameraRoomIdentity {
  try {
    const raw = localStorage.getItem(KEYS.CAMERA_CREDS);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<CameraRoomIdentity & { roomCode?: string }>;
      const name = sanitizeRoomName(parsed.roomName || parsed.roomCode || '');
      if (name.length >= 3) {
        const room: CameraRoomIdentity = {
          roomId: parsed.roomId && String(parsed.roomId).trim() ? String(parsed.roomId).trim() : generateUuid(),
          roomName: name,
        };
        localStorage.setItem(KEYS.CAMERA_CREDS, JSON.stringify(room));
        return room;
      }
    }
  } catch {
    // regenerate below
  }
  return rotateCameraRoom();
}

export function renameCameraRoom(newName: string): CameraRoomIdentity {
  const current = getOrCreateCameraRoom();
  const clean = sanitizeRoomName(newName);
  if (clean.length < 3) return current;
  const updated: CameraRoomIdentity = {
    roomId: current.roomId,
    roomName: clean,
  };
  localStorage.setItem(KEYS.CAMERA_CREDS, JSON.stringify(updated));
  return updated;
}

export function getPairedDevices(): PairedDevice[] {
  try {
    const raw = localStorage.getItem(KEYS.PAIRED_DEVICES);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .map((item) => {
        const roomName = sanitizeRoomName(item?.roomName || item?.roomCode || '');
        if (!roomName) return null;
        return {
          roomId: String(item?.roomId || '').trim(),
          roomName,
          deviceName: String(item?.deviceName || roomName).trim() || roomName,
          pairedAt: Number(item?.pairedAt || Date.now()),
        } satisfies PairedDevice;
      })
      .filter((x): x is PairedDevice => x !== null);
  } catch {
    return [];
  }
}

export function savePairedDevice(device: PairedDevice): PairedDevice[] {
  const cleanName = sanitizeRoomName(device.roomName);
  const cleanKey = normalizeRoomKey(cleanName);
  const current = getPairedDevices().filter((d) => {
    if (device.roomId && d.roomId) return d.roomId !== device.roomId;
    return normalizeRoomKey(d.roomName) !== cleanKey;
  });
  const normalized: PairedDevice = {
    roomId: device.roomId || '',
    roomName: cleanName,
    deviceName: device.deviceName.trim() || cleanName,
    pairedAt: device.pairedAt || Date.now(),
  };
  const updated = [normalized, ...current];
  localStorage.setItem(KEYS.PAIRED_DEVICES, JSON.stringify(updated));
  return updated;
}

export function updatePairedRoomName(roomId: string, newRoomName: string): PairedDevice[] {
  const cleanName = sanitizeRoomName(newRoomName);
  if (!cleanName) return getPairedDevices();
  const updated = getPairedDevices().map((d) => {
    if (roomId && d.roomId === roomId) {
      return {
        ...d,
        roomName: cleanName,
        deviceName: d.deviceName === d.roomName || !d.deviceName ? cleanName : d.deviceName,
      };
    }
    return d;
  });
  localStorage.setItem(KEYS.PAIRED_DEVICES, JSON.stringify(updated));
  return updated;
}

export function removePairedDevice(roomIdOrName: string): PairedDevice[] {
  const targetKey = normalizeRoomKey(roomIdOrName);
  const updated = getPairedDevices().filter(
    (d) => d.roomId !== roomIdOrName && normalizeRoomKey(d.roomName) !== targetKey
  );
  localStorage.setItem(KEYS.PAIRED_DEVICES, JSON.stringify(updated));
  return updated;
}

export function getSettings(): MonitorSettings {
  try {
    const raw = localStorage.getItem(KEYS.SETTINGS);
    if (!raw) return DEFAULT_SETTINGS;
    return { ...DEFAULT_SETTINGS, ...JSON.parse(raw) };
  } catch {
    return DEFAULT_SETTINGS;
  }
}

export function saveSettings(settings: MonitorSettings): void {
  localStorage.setItem(KEYS.SETTINGS, JSON.stringify(settings));
}

export function getSleepSessions(): SleepSession[] {
  try {
    const raw = localStorage.getItem(KEYS.SESSIONS);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function upsertSleepSession(session: SleepSession): SleepSession[] {
  const current = getSleepSessions().filter((s) => s.id !== session.id);
  const updated = [session, ...current].slice(0, 100);
  localStorage.setItem(KEYS.SESSIONS, JSON.stringify(updated));
  return updated;
}

export function clearSleepSessions(): void {
  localStorage.removeItem(KEYS.SESSIONS);
}

export function detectBrowserNetworkLabel(): string {
  const nav = navigator as Navigator & {
    connection?: { type?: string; effectiveType?: string };
  };
  if (!navigator.onLine) return 'Nema interneta';
  const conn = nav.connection;
  if (!conn) return 'Mreža aktivna';
  if (conn.type === 'wifi') return 'Wi-Fi';
  if (conn.type === 'cellular') return 'Mobilni internet';
  return 'Internet aktivan';
}

export async function readBatteryInfo(): Promise<{ percent: number | null; charging: boolean | null }> {
  try {
    const nav = navigator as Navigator & {
      getBattery?: () => Promise<{ level: number; charging: boolean }>;
    };
    if (!nav.getBattery) return { percent: null, charging: null };
    const bat = await nav.getBattery();
    return {
      percent: Math.round(bat.level * 100),
      charging: Boolean(bat.charging),
    };
  } catch {
    return { percent: null, charging: null };
  }
}
