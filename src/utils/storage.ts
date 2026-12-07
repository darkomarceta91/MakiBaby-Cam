import { DeviceRole, MonitorSettings, PairedDevice, SleepSession } from '../types/monitor';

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
  if (stored === 'CAMERA' || stored === 'PARENT_MOBILE' || stored === 'PARENT_TV') {
    return stored;
  }
  return null;
}

export function saveRegisteredDeviceRole(role: DeviceRole): DeviceRole {
  const lockedRole: DeviceRole =
    detectBrowserTvCapabilities().isTv || getRegisteredDeviceRole() === 'PARENT_TV'
      ? 'PARENT_TV'
      : role;
  localStorage.setItem(KEYS.REGISTERED_ROLE, lockedRole);
  return lockedRole;
}

export function clearRegisteredDeviceRole(): void {
  if (detectBrowserTvCapabilities().isTv) return;
  localStorage.removeItem(KEYS.REGISTERED_ROLE);
}

export function generateCameraCredentials(): { roomCode: string; authToken: string } {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let suffix = '';
  const arr = new Uint8Array(6);
  crypto.getRandomValues(arr);
  for (let i = 0; i < 6; i++) {
    suffix += chars[arr[i] % chars.length];
  }
  const creds = { roomCode: `MAKI-${suffix}`, authToken: randomHex(16) };
  localStorage.setItem(KEYS.CAMERA_CREDS, JSON.stringify(creds));
  return creds;
}

export function getOrCreateCameraCredentials(): { roomCode: string; authToken: string } {
  try {
    const raw = localStorage.getItem(KEYS.CAMERA_CREDS);
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed.roomCode && parsed.authToken) return parsed;
    }
  } catch {
    // regenerate below
  }
  return generateCameraCredentials();
}

export function getPairedDevices(): PairedDevice[] {
  try {
    const raw = localStorage.getItem(KEYS.PAIRED_DEVICES);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

export function savePairedDevice(device: PairedDevice): PairedDevice[] {
  const current = getPairedDevices().filter((d) => d.roomCode !== device.roomCode);
  const updated = [device, ...current];
  localStorage.setItem(KEYS.PAIRED_DEVICES, JSON.stringify(updated));
  return updated;
}

export function removePairedDevice(roomCode: string): PairedDevice[] {
  const updated = getPairedDevices().filter((d) => d.roomCode !== roomCode);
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
