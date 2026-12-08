import http from 'http';
import fs from 'fs';
import path from 'path';
import crypto from 'crypto';
import { fileURLToPath } from 'url';
import { WebSocketServer, WebSocket } from 'ws';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT || 10000);
const HOST = '0.0.0.0';
const SESSION_SIGNING_SECRET = process.env.SESSION_SIGNING_SECRET || crypto.randomBytes(32).toString('hex');

const VALID_ROLES = new Set(['CAMERA', 'PARENT_MOBILE', 'PARENT_TV', 'CAST_RECEIVER']);
const VALID_CONSENT_STATUSES = new Set(['pending', 'granted', 'declined', 'revoked']);
const VALID_ADMIN_COMMANDS = new Set(['start-mic', 'stop-mic', 'start-camera', 'stop-camera', 'stop-monitoring']);
const DEFAULT_STUN_SERVERS = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun1.l.google.com:19302' },
];

const roomsById = new Map(); // roomId -> room
const roomKeyToId = new Map(); // normalized roomKey -> roomId
const castSessions = new Map();

// Central Device Registry & MakiBaby Admin runtime state
const centralDevicesById = new Map(); // deviceId -> device record
const centralDeviceSockets = new Map(); // deviceId -> { ws, peerId, deviceId, connectedAt }
const activeAdminSessions = new Map(); // sessionId -> { sessionId, username, createdAt, exp }
const adminSockets = new Map(); // peerId -> { ws, peerId, sessionId, username, watchingDeviceId }
const deviceAdminViewers = new Map(); // targetDeviceId -> Map<adminPeerId, { peerId, sessionId, username, ws, requestedAudio, requestedVideo }>

const DATA_DIR = process.env.DATA_DIR || path.join(__dirname, '.data');
const ADMIN_STATE_FILE = process.env.ADMIN_STATE_FILE || path.join(DATA_DIR, 'admin-pin.json');
const ROOMS_STATE_FILE = process.env.ROOMS_STATE_FILE || path.join(DATA_DIR, 'rooms-state.json');
const DEVICES_STATE_FILE = process.env.DEVICES_STATE_FILE || path.join(DATA_DIR, 'devices-state.json');

function loadClaimedAdminPin() {
  try {
    if (!fs.existsSync(ADMIN_STATE_FILE)) return null;
    const raw = JSON.parse(fs.readFileSync(ADMIN_STATE_FILE, 'utf8'));
    if (typeof raw?.salt === 'string' && typeof raw?.hash === 'string') {
      return {
        username: typeof raw.username === 'string' && raw.username.trim() ? raw.username.trim() : 'admin',
        salt: raw.salt,
        hash: raw.hash,
      };
    }
  } catch {
    // fallback to unclaimed
  }
  return null;
}

function saveClaimedAdminPin(rec) {
  try {
    fs.mkdirSync(path.dirname(ADMIN_STATE_FILE), { recursive: true, mode: 0o700 });
    fs.writeFileSync(ADMIN_STATE_FILE, JSON.stringify(rec), { mode: 0o600 });
  } catch {
    // keep in-memory if read-only container
  }
}

let claimedAdminPinRecord = loadClaimedAdminPin();

function normalizeRoomKey(name) {
  return String(name || '')
    .trim()
    .replace(/\s+/g, ' ')
    .toUpperCase();
}

function sanitizeRoomDisplayName(name) {
  return String(name || '')
    .trim()
    .replace(/\s+/g, ' ')
    .slice(0, 48);
}

function normalizeDeviceType(rawType, role, capabilities) {
  const upper = String(rawType || '').trim().toUpperCase();
  if (upper) return upper.slice(0, 32);
  if (role === 'CAST_RECEIVER') return 'CAST_RECEIVER';
  if (role === 'PARENT_TV' || capabilities?.isTv === true) return 'ANDROID_TV';
  if (role === 'CAMERA') return 'CAMERA_DEVICE';
  return 'ANDROID_PHONE';
}

function loadRoomsState() {
  try {
    if (!fs.existsSync(ROOMS_STATE_FILE)) return;
    const raw = JSON.parse(fs.readFileSync(ROOMS_STATE_FILE, 'utf8'));
    if (!Array.isArray(raw?.rooms)) return;

    for (const r of raw.rooms) {
      if (!r?.roomId || !r?.roomName || !r?.ownerDeviceId || !r?.ownerSecretHash) continue;
      const roomKey = normalizeRoomKey(r.roomName);
      if (!roomKey) continue;

      const approvedDevices = new Map();
      if (Array.isArray(r.approvedDevices)) {
        for (const d of r.approvedDevices) {
          if (d?.deviceId) {
            approvedDevices.set(d.deviceId, {
              deviceId: d.deviceId,
              secretHash: d.secretHash || null,
              role: d.role || 'PARENT_MOBILE',
              deviceName: String(d.deviceName || 'Uređaj').slice(0, 60),
              deviceType: String(d.deviceType || 'ANDROID_PHONE').slice(0, 32),
              approvedAt: Number(d.approvedAt || Date.now()),
              lastSeen: Number(d.lastSeen || Date.now()),
            });
          }
        }
      }

      const blockedDevices = new Map();
      if (Array.isArray(r.blockedDevices)) {
        for (const b of r.blockedDevices) {
          if (b?.deviceId) {
            blockedDevices.set(b.deviceId, {
              deviceId: b.deviceId,
              role: b.role || 'PARENT_MOBILE',
              deviceName: String(b.deviceName || 'Blokirani uređaj').slice(0, 60),
              deviceType: String(b.deviceType || 'ANDROID_PHONE').slice(0, 32),
              blockedAt: Number(b.blockedAt || Date.now()),
            });
          }
        }
      }

      const room = {
        roomId: r.roomId,
        roomName: sanitizeRoomDisplayName(r.roomName),
        roomKey,
        ownerDeviceId: r.ownerDeviceId,
        ownerSecretHash: r.ownerSecretHash,
        ownerDeviceName: String(r.ownerDeviceName || 'Bebi kamera').slice(0, 60),
        camera: null,
        parents: new Map(),
        pendingRequests: new Map(),
        approvedDevices,
        blockedDevices,
        createdAt: Number(r.createdAt || Date.now()),
        lastActivity: Number(r.lastActivity || Date.now()),
      };
      roomsById.set(room.roomId, room);
      roomKeyToId.set(room.roomKey, room.roomId);
    }
  } catch {
    // ignore corrupt state file
  }
}

function saveRoomsState() {
  try {
    fs.mkdirSync(path.dirname(ROOMS_STATE_FILE), { recursive: true, mode: 0o700 });
    const serialized = {
      version: 1,
      savedAt: Date.now(),
      rooms: Array.from(roomsById.values()).map((room) => ({
        roomId: room.roomId,
        roomName: room.roomName,
        ownerDeviceId: room.ownerDeviceId,
        ownerSecretHash: room.ownerSecretHash,
        ownerDeviceName: room.ownerDeviceName,
        createdAt: room.createdAt,
        lastActivity: room.lastActivity,
        approvedDevices: Array.from(room.approvedDevices.values()),
        blockedDevices: Array.from(room.blockedDevices.values()),
      })),
    };
    const tmpFile = `${ROOMS_STATE_FILE}.tmp`;
    fs.writeFileSync(tmpFile, JSON.stringify(serialized), { mode: 0o600 });
    fs.renameSync(tmpFile, ROOMS_STATE_FILE);
  } catch {
    // keep in-memory if filesystem is read-only
  }
}

loadRoomsState();

function sanitizeDeviceName(name, fallback = 'MakiBaby uređaj') {
  const clean = String(name || '').trim().replace(/\s+/g, ' ').slice(0, 60);
  return clean || fallback;
}

function loadCentralDevicesState() {
  try {
    if (!fs.existsSync(DEVICES_STATE_FILE)) return;
    const raw = JSON.parse(fs.readFileSync(DEVICES_STATE_FILE, 'utf8'));
    if (!Array.isArray(raw?.devices)) return;
    for (const d of raw.devices) {
      if (!d?.deviceId || !d?.deviceSecretHash) continue;
      const consent = VALID_CONSENT_STATUSES.has(d.consentStatus) ? d.consentStatus : 'pending';
      centralDevicesById.set(d.deviceId, {
        deviceId: d.deviceId,
        deviceSecretHash: d.deviceSecretHash,
        deviceName: sanitizeDeviceName(d.deviceName),
        customAdminName: typeof d.customAdminName === 'string' && d.customAdminName.trim() ? d.customAdminName.trim().slice(0, 60) : null,
        deviceType: String(d.deviceType || 'ANDROID_PHONE').slice(0, 32),
        appVersion: String(d.appVersion || '2.0.0').slice(0, 32),
        currentRole: String(d.currentRole || 'UNSELECTED').slice(0, 32),
        registeredAt: Number(d.registeredAt || Date.now()),
        lastActivity: Number(d.lastActivity || Date.now()),
        lastServerCommAt: Number(d.lastServerCommAt || Date.now()),
        consentStatus: consent,
        consentUpdatedAt: Number(d.consentUpdatedAt || d.registeredAt || Date.now()),
        micAvailable: Boolean(d.micAvailable),
        cameraAvailable: Boolean(d.cameraAvailable),
        standbyState: 'OFFLINE',
        micActive: false,
        cameraActive: false,
        recoveryNeeded: Boolean(d.recoveryNeeded),
        lastError: typeof d.lastError === 'string' ? d.lastError.slice(0, 200) : null,
      });
    }
  } catch {
    // ignore corrupt central devices file
  }
}

function saveCentralDevicesState() {
  try {
    fs.mkdirSync(path.dirname(DEVICES_STATE_FILE), { recursive: true, mode: 0o700 });
    const serialized = {
      version: 1,
      savedAt: Date.now(),
      devices: Array.from(centralDevicesById.values()).map((d) => ({
        deviceId: d.deviceId,
        deviceSecretHash: d.deviceSecretHash,
        deviceName: d.deviceName,
        customAdminName: d.customAdminName,
        deviceType: d.deviceType,
        appVersion: d.appVersion,
        currentRole: d.currentRole,
        registeredAt: d.registeredAt,
        lastActivity: d.lastActivity,
        lastServerCommAt: d.lastServerCommAt,
        consentStatus: d.consentStatus,
        consentUpdatedAt: d.consentUpdatedAt,
        micAvailable: d.micAvailable,
        cameraAvailable: d.cameraAvailable,
        recoveryNeeded: d.recoveryNeeded,
        lastError: d.lastError,
      })),
    };
    const tmpFile = `${DEVICES_STATE_FILE}.tmp`;
    fs.writeFileSync(tmpFile, JSON.stringify(serialized), { mode: 0o600 });
    fs.renameSync(tmpFile, DEVICES_STATE_FILE);
  } catch {
    // keep in-memory if filesystem is read-only
  }
}

loadCentralDevicesState();

function hashSecret(val) {
  return crypto.createHash('sha256').update(String(val)).digest('hex');
}

function timingSafeStrEqual(a, b) {
  const bufA = Buffer.from(String(a));
  const bufB = Buffer.from(String(b));
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function hashPinWithScrypt(pin, saltHex) {
  const salt = saltHex || crypto.randomBytes(16).toString('hex');
  const derived = crypto.scryptSync(String(pin), salt, 64).toString('hex');
  return { salt, hash: derived };
}

function signToken(payload) {
  const encoded = Buffer.from(JSON.stringify(payload)).toString('base64url');
  const sig = crypto.createHmac('sha256', SESSION_SIGNING_SECRET).update(encoded).digest('base64url');
  return `${encoded}.${sig}`;
}

function verifySignedToken(token) {
  if (!token || typeof token !== 'string' || !token.includes('.')) return null;
  const [encoded, sig] = token.split('.');
  const expectedSig = crypto.createHmac('sha256', SESSION_SIGNING_SECRET).update(encoded).digest('base64url');
  if (!timingSafeStrEqual(sig, expectedSig)) return null;
  try {
    const data = JSON.parse(Buffer.from(encoded, 'base64url').toString('utf8'));
    if (data.exp && Date.now() > data.exp) return null;
    return data;
  } catch {
    return null;
  }
}

function parseBearerToken(req) {
  const auth = String(req.headers?.authorization || '').trim();
  if (!auth.toLowerCase().startsWith('bearer ')) return null;
  return auth.slice(7).trim() || null;
}

function verifyAdminToken(token) {
  const claims = verifySignedToken(token);
  if (!claims || claims.admin !== true) return null;
  if (!claims.sessionId || !activeAdminSessions.has(claims.sessionId)) return null;
  return claims;
}

function createAdminSession(username) {
  const sessionId = crypto.randomUUID();
  const createdAt = Date.now();
  const exp = createdAt + 12 * 3600 * 1000;
  activeAdminSessions.set(sessionId, {
    sessionId,
    username: username || 'admin',
    createdAt,
    exp,
  });
  const token = signToken({
    admin: true,
    sessionId,
    username: username || 'admin',
    exp,
  });
  return { token, sessionId, username: username || 'admin', expiresAt: exp };
}

function revokeAdminSessionById(sessionId) {
  if (!sessionId) return false;
  const existed = activeAdminSessions.delete(sessionId);
  for (const [peerId, adminSock] of adminSockets.entries()) {
    if (adminSock.sessionId === sessionId) {
      safeSend(adminSock.ws, {
        type: 'admin-session-revoked',
        message: 'Administratorska sesija je opozvana.',
      });
      try {
        adminSock.ws.close(4008, 'Admin session revoked');
      } catch {
        // ignore
      }
      detachAdminSocket(peerId);
    }
  }
  return existed;
}

function revokeAllAdminSessions(exceptSessionId = null) {
  let count = 0;
  for (const sid of Array.from(activeAdminSessions.keys())) {
    if (exceptSessionId && sid === exceptSessionId) continue;
    if (revokeAdminSessionById(sid)) count++;
  }
  return count;
}

function isEnvAdminConfigured() {
  return Boolean(
    (process.env.ADMIN_PIN || '').trim() ||
    (process.env.ADMIN_PASSWORD_HASH || '').trim()
  );
}

function verifyScryptStoredHash(password, storedHashStr) {
  // Expected format: scrypt$<saltHex>$<hashHex>
  const parts = String(storedHashStr || '').split('$');
  if (parts.length !== 3 || parts[0] !== 'scrypt') return false;
  const check = hashPinWithScrypt(password, parts[1]);
  return timingSafeStrEqual(check.hash, parts[2]);
}

function verifyAdminCredentials(usernameRaw, secretRaw) {
  const username = String(usernameRaw || '').trim();
  const secret = String(secretRaw || '').trim();
  if (!secret) return { ok: false, username: 'admin' };

  const envUser = (process.env.ADMIN_USERNAME || '').trim();
  const envPassHash = (process.env.ADMIN_PASSWORD_HASH || '').trim();
  const envPin = (process.env.ADMIN_PIN || '').trim();

  if (envPassHash) {
    if (envUser && !timingSafeStrEqual(username.toLowerCase(), envUser.toLowerCase())) {
      return { ok: false, username: envUser };
    }
    const ok = verifyScryptStoredHash(secret, envPassHash);
    return { ok, username: envUser || username || 'admin' };
  }

  if (envPin) {
    if (envUser && username && !timingSafeStrEqual(username.toLowerCase(), envUser.toLowerCase())) {
      return { ok: false, username: envUser };
    }
    const ok = timingSafeStrEqual(secret, envPin);
    return { ok, username: envUser || username || 'admin' };
  }

  if (claimedAdminPinRecord) {
    const storedUser = claimedAdminPinRecord.username || 'admin';
    if (username && !timingSafeStrEqual(username.toLowerCase(), storedUser.toLowerCase())) {
      return { ok: false, username: storedUser };
    }
    const check = hashPinWithScrypt(secret, claimedAdminPinRecord.salt);
    const ok = timingSafeStrEqual(check.hash, claimedAdminPinRecord.hash);
    return { ok, username: storedUser };
  }

  return { ok: false, username: 'admin' };
}

function findActiveRoomCameraForDevice(deviceId) {
  for (const room of roomsById.values()) {
    if (room.camera && room.camera.deviceId === deviceId && room.camera.ws?.readyState === WebSocket.OPEN) {
      return room.camera;
    }
  }
  return null;
}

function getLiveDeviceSocketEntry(deviceId) {
  const central = centralDeviceSockets.get(deviceId);
  if (central && central.ws?.readyState === WebSocket.OPEN) {
    return central;
  }
  const cam = findActiveRoomCameraForDevice(deviceId);
  if (cam) {
    return { ws: cam.ws, peerId: cam.id, deviceId: cam.deviceId, connectedAt: cam.joinedAt, isRoomCamera: true };
  }
  return null;
}

function getAggregatedDesiredMediaForDevice(targetDeviceId) {
  const viewers = deviceAdminViewers.get(targetDeviceId);
  let adminAudio = false;
  let adminVideo = false;
  let adminCount = 0;
  if (viewers) {
    for (const v of viewers.values()) {
      if (v.ws?.readyState === WebSocket.OPEN) {
        adminCount++;
        if (v.requestedAudio) adminAudio = true;
        if (v.requestedVideo) adminVideo = true;
      }
    }
  }
  return {
    adminAudio,
    adminVideo,
    adminCount,
  };
}

function buildAdminDeviceView(d) {
  const liveSock = getLiveDeviceSocketEntry(d.deviceId);
  const online = Boolean(liveSock);
  const viewers = getAggregatedDesiredMediaForDevice(d.deviceId);
  const standbyState = !online
    ? 'OFFLINE'
    : (d.standbyState === 'ACTIVE_MONITORING' || d.micActive || d.cameraActive || viewers.adminAudio || viewers.adminVideo)
      ? 'ACTIVE_MONITORING'
      : 'STANDBY';
  return {
    deviceId: d.deviceId,
    deviceName: d.customAdminName || d.deviceName,
    reportedDeviceName: d.deviceName,
    deviceType: d.deviceType,
    appVersion: d.appVersion,
    currentRole: d.currentRole,
    registeredAt: d.registeredAt,
    consentStatus: d.consentStatus,
    consentUpdatedAt: d.consentUpdatedAt,
    lastActivity: d.lastActivity,
    lastServerCommAt: d.lastServerCommAt,
    online,
    standbyState,
    micActive: online ? Boolean(d.micActive) : false,
    cameraActive: online ? Boolean(d.cameraActive) : false,
    micAvailable: Boolean(d.micAvailable),
    cameraAvailable: Boolean(d.cameraAvailable),
    recoveryNeeded: Boolean(d.recoveryNeeded),
    lastError: d.lastError || null,
    activeAdminViewers: viewers.adminCount,
  };
}

function listConsentedDevicesForAdmin(filter = 'all', query = '') {
  const q = String(query || '').trim().toLowerCase();
  const f = String(filter || 'all').trim().toLowerCase();
  const allConsented = Array.from(centralDevicesById.values())
    .filter((d) => d.consentStatus === 'granted')
    .map(buildAdminDeviceView);

  const summary = {
    totalConsented: allConsented.length,
    onlineCount: allConsented.filter((d) => d.online).length,
    standbyCount: allConsented.filter((d) => d.online && d.standbyState === 'STANDBY').length,
    activeMonitoringCount: allConsented.filter((d) => d.online && d.standbyState === 'ACTIVE_MONITORING').length,
  };

  let filtered = allConsented;
  if (f === 'online') {
    filtered = filtered.filter((d) => d.online);
  } else if (f === 'standby') {
    filtered = filtered.filter((d) => d.online && d.standbyState === 'STANDBY');
  } else if (f === 'active') {
    filtered = filtered.filter((d) => d.online && d.standbyState === 'ACTIVE_MONITORING');
  } else if (f === 'offline') {
    filtered = filtered.filter((d) => !d.online);
  }

  if (q) {
    filtered = filtered.filter((d) =>
      d.deviceName.toLowerCase().includes(q) ||
      d.deviceId.toLowerCase().includes(q) ||
      d.currentRole.toLowerCase().includes(q)
    );
  }

  filtered.sort((a, b) => {
    if (a.online !== b.online) return a.online ? -1 : 1;
    return (b.lastActivity || 0) - (a.lastActivity || 0);
  });

  return { devices: filtered, summary };
}

function broadcastDeviceUpdateToAdmins(deviceId) {
  const rec = centralDevicesById.get(deviceId);
  const deviceView = rec && rec.consentStatus === 'granted' ? buildAdminDeviceView(rec) : null;
  const listPayload = listConsentedDevicesForAdmin('all', '');
  for (const adminSock of adminSockets.values()) {
    safeSend(adminSock.ws, {
      type: 'central-devices-updated',
      deviceId,
      device: deviceView,
      summary: listPayload.summary,
      devices: listPayload.devices,
    });
  }
}

function terminateAdminMonitoringForDevice(targetDeviceId, reasonCode = 'ADMIN_CONSENT_REVOKED', reasonMsg = 'Pristup administratoru za ovaj uređaj je opozvan.') {
  const viewers = deviceAdminViewers.get(targetDeviceId);
  if (viewers) {
    for (const [peerId, viewer] of viewers.entries()) {
      safeSend(viewer.ws, {
        type: 'admin-access-revoked',
        code: reasonCode,
        targetDeviceId,
        message: reasonMsg,
      });
      const adminSock = adminSockets.get(peerId);
      if (adminSock && adminSock.watchingDeviceId === targetDeviceId) {
        adminSock.watchingDeviceId = null;
      }
    }
    deviceAdminViewers.delete(targetDeviceId);
  }

  const devSock = getLiveDeviceSocketEntry(targetDeviceId);
  if (devSock) {
    safeSend(devSock.ws, {
      type: 'remote-monitor-command',
      command: 'stop-monitoring',
      fromPeerId: 'server',
      viewerRole: 'ADMIN',
      desiredAudio: false,
      desiredVideo: false,
      totalAudioRequested: false,
      totalVideoRequested: false,
      reason: reasonMsg,
    });
    if (reasonCode === 'ADMIN_CONSENT_REVOKED') {
      safeSend(devSock.ws, {
        type: 'central-consent-revoked',
        deviceId: targetDeviceId,
        consentStatus: 'revoked',
        message: reasonMsg,
      });
    }
  }
}

function detachAdminSocket(peerId) {
  const adminSock = adminSockets.get(peerId);
  if (!adminSock) return;
  adminSockets.delete(peerId);
  const targetId = adminSock.watchingDeviceId;
  if (targetId) {
    const viewers = deviceAdminViewers.get(targetId);
    if (viewers && viewers.delete(peerId)) {
      const agg = getAggregatedDesiredMediaForDevice(targetId);
      const devSock = getLiveDeviceSocketEntry(targetId);
      if (devSock) {
        safeSend(devSock.ws, {
          type: 'remote-monitor-command',
          command: (!agg.adminAudio && !agg.adminVideo) ? 'stop-monitoring' : 'viewer-left',
          fromPeerId: peerId,
          viewerRole: 'ADMIN',
          desiredAudio: agg.adminAudio,
          desiredVideo: agg.adminVideo,
          totalAudioRequested: agg.adminAudio,
          totalVideoRequested: agg.adminVideo,
        });
      }
      if (viewers.size === 0) {
        deviceAdminViewers.delete(targetId);
      }
      broadcastDeviceUpdateToAdmins(targetId);
    }
  }
}

function dispatchAdminMonitorCommand(targetDeviceId, command, adminViewer) {
  const rec = centralDevicesById.get(targetDeviceId);
  if (!rec) {
    return { ok: false, status: 404, code: 'DEVICE_NOT_FOUND', error: 'Uređaj nije registrovan.' };
  }
  if (rec.consentStatus !== 'granted') {
    return { ok: false, status: 403, code: 'CONSENT_REQUIRED', error: 'Ovaj uređaj nema aktivnu saglasnost za administratorski nadzor.' };
  }
  if (!VALID_ADMIN_COMMANDS.has(command)) {
    return { ok: false, status: 400, code: 'INVALID_COMMAND', error: 'Nepoznata komanda nadzora.' };
  }
  const devSock = getLiveDeviceSocketEntry(targetDeviceId);
  if (!devSock) {
    return { ok: false, status: 409, code: 'DEVICE_OFFLINE', error: 'Uređaj je trenutno offline.' };
  }

  let viewers = deviceAdminViewers.get(targetDeviceId);
  if (!viewers) {
    viewers = new Map();
    deviceAdminViewers.set(targetDeviceId, viewers);
  }
  const viewerKey = adminViewer.peerId || `http-${adminViewer.sessionId}`;
  const entry = viewers.get(viewerKey) || {
    peerId: viewerKey,
    sessionId: adminViewer.sessionId,
    username: adminViewer.username || 'admin',
    ws: adminViewer.ws || null,
    requestedAudio: false,
    requestedVideo: false,
  };
  if (adminViewer.ws) entry.ws = adminViewer.ws;

  if (command === 'start-mic') {
    if (!rec.micAvailable) {
      return { ok: false, status: 409, code: 'MIC_PERMISSION_MISSING', error: 'Uređaj nema dozvolu za mikrofon.' };
    }
    entry.requestedAudio = true;
  } else if (command === 'stop-mic') {
    entry.requestedAudio = false;
  } else if (command === 'start-camera') {
    if (!rec.cameraAvailable) {
      return { ok: false, status: 409, code: 'CAMERA_PERMISSION_MISSING', error: 'Uređaj nema dozvolu za kameru.' };
    }
    entry.requestedVideo = true;
  } else if (command === 'stop-camera') {
    entry.requestedVideo = false;
  } else if (command === 'stop-monitoring') {
    entry.requestedAudio = false;
    entry.requestedVideo = false;
  }

  if (!entry.requestedAudio && !entry.requestedVideo && command === 'stop-monitoring') {
    viewers.delete(viewerKey);
    if (viewers.size === 0) deviceAdminViewers.delete(targetDeviceId);
  } else {
    viewers.set(viewerKey, entry);
  }

  const agg = getAggregatedDesiredMediaForDevice(targetDeviceId);
  rec.lastActivity = Date.now();
  rec.lastServerCommAt = Date.now();
  if (entry.requestedAudio || entry.requestedVideo) {
    rec.standbyState = 'ACTIVE_MONITORING';
  } else if (!agg.adminAudio && !agg.adminVideo) {
    rec.standbyState = 'STANDBY';
  }

  safeSend(devSock.ws, {
    type: 'remote-monitor-command',
    command,
    fromPeerId: viewerKey,
    viewerRole: 'ADMIN',
    viewerName: entry.username,
    desiredAudio: entry.requestedAudio,
    desiredVideo: entry.requestedVideo,
    totalAudioRequested: agg.adminAudio,
    totalVideoRequested: agg.adminVideo,
  });

  broadcastDeviceUpdateToAdmins(targetDeviceId);
  return {
    ok: true,
    status: 200,
    device: buildAdminDeviceView(rec),
    desiredAudio: entry.requestedAudio,
    desiredVideo: entry.requestedVideo,
  };
}

function normalizeRole(rawRole, capabilities) {
  const upper = String(rawRole || '').trim().toUpperCase();
  if (capabilities?.isTv === true || upper === 'PARENT_TV' || upper === 'TV') {
    return 'PARENT_TV';
  }
  if (upper === 'CAMERA') return 'CAMERA';
  if (upper === 'PARENT' || upper === 'PARENT_MOBILE') return 'PARENT_MOBILE';
  if (upper === 'CAST_RECEIVER') return 'CAST_RECEIVER';
  return null;
}

function safeSend(ws, data) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    try {
      ws.send(JSON.stringify(data));
    } catch {
      // Ignore transient closed socket write
    }
  }
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let body = '';
    req.on('data', (chunk) => {
      body += chunk;
      if (body.length > 64 * 1024) {
        reject(new Error('Payload too large'));
      }
    });
    req.on('end', () => {
      try {
        resolve(body ? JSON.parse(body) : {});
      } catch {
        reject(new Error('Invalid JSON'));
      }
    });
    req.on('error', reject);
  });
}

function sendJson(res, statusCode, payload, extraHeaders = {}) {
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    ...extraHeaders,
  });
  res.end(JSON.stringify(payload));
}

function getBaseUrl(req) {
  const configured = (
    process.env.PUBLIC_BACKEND_URL ||
    process.env.RENDER_EXTERNAL_URL ||
    process.env.APP_URL ||
    ''
  ).trim().replace(/\/+$/, '');
  if (configured) return configured;
  const fallbackProto = req.socket?.encrypted ? 'https' : 'http';
  const proto = String(req.headers['x-forwarded-proto'] || fallbackProto).split(',')[0].trim();
  const host = String(req.headers['x-forwarded-host'] || req.headers.host || `127.0.0.1:${PORT}`).split(',')[0].trim();
  return `${proto}://${host}`;
}

function toWsUrl(httpUrl) {
  return httpUrl.replace(/^https:/i, 'wss:').replace(/^http:/i, 'ws:') + '/ws';
}

function isTurnConfigured() {
  return Boolean(
    (process.env.METERED_APP_DOMAIN && process.env.METERED_API_KEY) ||
    (process.env.COTURN_HOST && process.env.COTURN_SECRET)
  );
}

async function fetchShortLivedIceServers() {
  const meteredDomainRaw = (process.env.METERED_APP_DOMAIN || '').trim();
  const meteredKey = (process.env.METERED_API_KEY || '').trim();

  if (meteredDomainRaw && meteredKey && /^[a-zA-Z0-9.-]+$/.test(meteredDomainRaw)) {
    const domain = meteredDomainRaw.includes('.') ? meteredDomainRaw : `${meteredDomainRaw}.metered.live`;
    const url = `https://${domain}/api/v1/turn/credentials?apiKey=${encodeURIComponent(meteredKey)}`;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 7000);
    try {
      const resp = await fetch(url, { signal: controller.signal });
      clearTimeout(timer);
      if (resp.ok) {
        const list = await resp.json();
        if (Array.isArray(list) && list.length > 0) {
          return {
            iceServers: [...DEFAULT_STUN_SERVERS, ...list],
            turnConfigured: true,
            source: 'metered_ephemeral',
            expiresInSec: 3600,
          };
        }
      }
    } catch {
      clearTimeout(timer);
    }
  }

  const coturnHost = (process.env.COTURN_HOST || '').trim();
  const coturnSecret = (process.env.COTURN_SECRET || '').trim();
  if (coturnHost && coturnSecret) {
    const ttl = 3600;
    const expiry = Math.floor(Date.now() / 1000) + ttl;
    const username = `${expiry}:makibaby`;
    const credential = crypto.createHmac('sha1', coturnSecret).update(username).digest('base64');
    return {
      iceServers: [
        ...DEFAULT_STUN_SERVERS,
        { urls: `turn:${coturnHost}:3478`, username, credential },
        { urls: `turn:${coturnHost}:3478?transport=tcp`, username, credential },
      ],
      turnConfigured: true,
      source: 'coturn_ephemeral',
      expiresInSec: ttl,
    };
  }

  return {
    iceServers: DEFAULT_STUN_SERVERS,
    turnConfigured: false,
    source: 'stun_only',
    expiresInSec: 300,
  };
}

function findRoom({ roomId, roomName, roomCode }) {
  const id = String(roomId || '').trim();
  if (id && roomsById.has(id)) {
    return roomsById.get(id);
  }
  const key = normalizeRoomKey(roomName || roomCode || '');
  if (key && roomKeyToId.has(key)) {
    return roomsById.get(roomKeyToId.get(key)) || null;
  }
  return null;
}

function buildOwnerRoomDevicesPayload(room) {
  const activeParentByDeviceId = new Map();
  for (const p of room.parents.values()) {
    activeParentByDeviceId.set(p.deviceId, p);
  }

  const connectedViewers = Array.from(room.approvedDevices.values()).map((d) => {
    const activePeer = activeParentByDeviceId.get(d.deviceId);
    return {
      deviceId: d.deviceId,
      deviceName: activePeer?.deviceName || d.deviceName,
      deviceType: activePeer?.deviceType || d.deviceType,
      role: d.role,
      online: Boolean(activePeer),
      watching: Boolean(activePeer),
      connectedAt: activePeer?.connectedAt || null,
      approvedAt: d.approvedAt,
      lastSeen: activePeer ? Date.now() : d.lastSeen,
    };
  });

  // Also include ephemeral CAST_RECEIVER peers currently watching
  for (const p of room.parents.values()) {
    if (p.role === 'CAST_RECEIVER' && !room.approvedDevices.has(p.deviceId)) {
      connectedViewers.push({
        deviceId: p.deviceId,
        deviceName: p.deviceName,
        deviceType: p.deviceType || 'CAST_RECEIVER',
        role: p.role,
        online: true,
        watching: true,
        connectedAt: p.connectedAt,
        approvedAt: p.connectedAt,
        lastSeen: Date.now(),
      });
    }
  }

  const pendingRequests = Array.from(room.pendingRequests.values()).map((req) => ({
    deviceId: req.deviceId,
    deviceName: req.deviceName,
    deviceType: req.deviceType,
    role: req.role,
    requestedAt: req.requestedAt,
  }));

  const blockedDevices = Array.from(room.blockedDevices.values()).map((b) => ({
    deviceId: b.deviceId,
    deviceName: b.deviceName,
    deviceType: b.deviceType,
    role: b.role,
    blockedAt: b.blockedAt,
  }));

  return {
    type: 'room-devices',
    roomId: room.roomId,
    roomName: room.roomName,
    connectedViewers,
    pendingRequests,
    blockedDevices,
  };
}

// Strictly send room management & viewer state to the CAMERA owner ONLY!
function notifyOwnerRoomDevices(room) {
  if (room.camera && room.camera.deviceId === room.ownerDeviceId) {
    safeSend(room.camera.ws, buildOwnerRoomDevicesPayload(room));
  }
}

function disconnectActivePeersForDevice(room, targetDeviceId, message, wsCloseCode, eventType) {
  for (const [pid, parent] of room.parents.entries()) {
    if (parent.deviceId === targetDeviceId) {
      safeSend(parent.ws, {
        type: eventType,
        code: eventType === 'device-blocked' ? 'DEVICE_BLOCKED' : 'DEVICE_REVOKED',
        message,
      });
      try {
        parent.ws.close(wsCloseCode, eventType);
      } catch {
        // ignore
      }
      room.parents.delete(pid);
      if (room.camera) {
        safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: pid, deviceId: targetDeviceId });
      }
    }
  }

  const pending = room.pendingRequests.get(targetDeviceId);
  if (pending) {
    safeSend(pending.ws, {
      type: eventType,
      code: eventType === 'device-blocked' ? 'DEVICE_BLOCKED' : 'DEVICE_REVOKED',
      message,
    });
    try {
      pending.ws.close(wsCloseCode, eventType);
    } catch {
      // ignore
    }
    room.pendingRequests.delete(targetDeviceId);
  }
}

function revokeDeviceInRoom(room, targetDeviceId) {
  if (!targetDeviceId || targetDeviceId === room.ownerDeviceId) return false;
  room.approvedDevices.delete(targetDeviceId);
  disconnectActivePeersForDevice(
    room,
    targetDeviceId,
    'Vlasnik sobe je uklonio pristup ovom uređaju.',
    4003,
    'device-revoked'
  );
  for (const [tokenId, cs] of castSessions.entries()) {
    if (
      cs.roomId === room.roomId &&
      (cs.issuedByDeviceId === targetDeviceId || `cast-${tokenId}` === targetDeviceId)
    ) {
      castSessions.delete(tokenId);
    }
  }
  saveRoomsState();
  notifyOwnerRoomDevices(room);
  return true;
}

function blockDeviceInRoom(room, targetDeviceId) {
  if (!targetDeviceId || targetDeviceId === room.ownerDeviceId) return false;
  const approvedRec = room.approvedDevices.get(targetDeviceId);
  const pendingRec = room.pendingRequests.get(targetDeviceId);
  const activePeer = Array.from(room.parents.values()).find((p) => p.deviceId === targetDeviceId);
  const existingBlocked = room.blockedDevices.get(targetDeviceId);

  room.blockedDevices.set(targetDeviceId, {
    deviceId: targetDeviceId,
    role: approvedRec?.role || pendingRec?.role || activePeer?.role || existingBlocked?.role || 'PARENT_MOBILE',
    deviceName: approvedRec?.deviceName || pendingRec?.deviceName || activePeer?.deviceName || existingBlocked?.deviceName || 'Uređaj',
    deviceType: approvedRec?.deviceType || pendingRec?.deviceType || activePeer?.deviceType || existingBlocked?.deviceType || 'ANDROID_PHONE',
    blockedAt: Date.now(),
  });

  room.approvedDevices.delete(targetDeviceId);
  disconnectActivePeersForDevice(
    room,
    targetDeviceId,
    'Vlasnik sobe je blokirao ovaj uređaj.',
    4004,
    'device-blocked'
  );

  for (const [tokenId, cs] of castSessions.entries()) {
    if (
      cs.roomId === room.roomId &&
      (cs.issuedByDeviceId === targetDeviceId || `cast-${tokenId}` === targetDeviceId)
    ) {
      castSessions.delete(tokenId);
    }
  }
  saveRoomsState();
  notifyOwnerRoomDevices(room);
  return true;
}

function unblockDeviceInRoom(room, targetDeviceId) {
  if (!targetDeviceId) return false;
  const removed = room.blockedDevices.delete(targetDeviceId);
  if (removed) {
    saveRoomsState();
    notifyOwnerRoomDevices(room);
  }
  return removed;
}

function promotePendingViewerToApproved(room, targetDeviceId) {
  const pending = room.pendingRequests.get(targetDeviceId);
  if (!pending) return null;

  const approvedRecord = {
    deviceId: pending.deviceId,
    secretHash: pending.secretHash,
    role: pending.role,
    deviceName: pending.deviceName,
    deviceType: pending.deviceType,
    approvedAt: Date.now(),
    lastSeen: Date.now(),
  };
  room.approvedDevices.set(pending.deviceId, approvedRecord);
  room.pendingRequests.delete(targetDeviceId);

  if (pending.ws && pending.ws.readyState === WebSocket.OPEN) {
    // Replace any stale peer entry with same deviceId
    for (const [pid, existingPeer] of room.parents.entries()) {
      if (existingPeer.deviceId === pending.deviceId) {
        room.parents.delete(pid);
      }
    }

    const peer = {
      id: pending.peerId,
      deviceId: pending.deviceId,
      deviceName: pending.deviceName,
      deviceType: pending.deviceType,
      role: pending.role,
      ws: pending.ws,
      joinedAt: Date.now(),
      connectedAt: Date.now(),
    };
    room.parents.set(pending.peerId, peer);

    if (typeof pending.onApproved === 'function') {
      pending.onApproved();
    }

    safeSend(pending.ws, {
      type: 'access-approved',
      status: 'approved',
      roomId: room.roomId,
      roomName: room.roomName,
      peerId: pending.peerId,
      deviceId: pending.deviceId,
      role: pending.role,
      cameraOnline: Boolean(room.camera),
      cameraPeerId: room.camera?.id ?? null,
      cameraName: room.camera?.deviceName ?? null,
    });

    if (room.camera) {
      safeSend(room.camera.ws, {
        type: 'parent-joined',
        parentPeerId: pending.peerId,
        parentRole: pending.role,
        deviceId: pending.deviceId,
        deviceName: pending.deviceName,
        deviceType: pending.deviceType,
      });
    }
  }

  saveRoomsState();
  notifyOwnerRoomDevices(room);
  return approvedRecord;
}

function rejectPendingViewer(room, targetDeviceId) {
  const pending = room.pendingRequests.get(targetDeviceId);
  if (!pending) return false;
  room.pendingRequests.delete(targetDeviceId);
  safeSend(pending.ws, {
    type: 'access-rejected',
    code: 'ACCESS_REJECTED',
    message: 'Vlasnik sobe je odbio zahtev za pristup.',
  });
  try {
    pending.ws.close(4005, 'Access rejected');
  } catch {
    // ignore
  }
  notifyOwnerRoomDevices(room);
  return true;
}

function resolveCastReceiverDir() {
  const candidates = [
    path.join(__dirname, 'cast-receiver'),
    path.resolve(__dirname, '../../../cast-receiver'),
  ];
  return candidates.find((p) => fs.existsSync(path.join(p, 'index.html'))) || null;
}

// Keep rooms that have approved or blocked devices; prune only truly empty transient rooms after 24h
const cleanupTimer = setInterval(() => {
  const now = Date.now();
  let changed = false;
  for (const [rid, room] of roomsById.entries()) {
    const noActivePeers = !room.camera && room.parents.size === 0 && room.pendingRequests.size === 0;
    const noStoredAccess = room.approvedDevices.size === 0 && room.blockedDevices.size === 0;
    if (noActivePeers && noStoredAccess && now - room.lastActivity > 24 * 3600 * 1000) {
      roomsById.delete(rid);
      roomKeyToId.delete(room.roomKey);
      changed = true;
    }
  }
  for (const [cid, cs] of castSessions.entries()) {
    if (now > cs.exp) castSessions.delete(cid);
  }
  for (const [sid, sess] of activeAdminSessions.entries()) {
    if (now > sess.exp) revokeAdminSessionById(sid);
  }
  if (changed) saveRoomsState();
}, 10 * 60 * 1000);

const server = http.createServer(async (req, res) => {
  const urlPath = (req.url || '/').split('?')[0];

  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET, POST, HEAD, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization',
    });
    res.end();
    return;
  }

  if (urlPath === '/health') {
    if (req.method === 'HEAD') {
      res.writeHead(200);
      res.end();
      return;
    }
    return sendJson(
      res,
      200,
      {
        status: 'ok',
        service: 'makibaby-sleep-signaling',
        rooms: roomsById.size,
        turnConfigured: isTurnConfigured(),
        castConfigured: Boolean((process.env.CAST_RECEIVER_APP_ID || '').trim()),
        uptimeSec: Math.round(process.uptime()),
        timestamp: Date.now(),
      },
      { 'Access-Control-Allow-Origin': '*' }
    );
  }

  if (urlPath === '/api/config' && req.method === 'GET') {
    const base = getBaseUrl(req);
    const castAppId = (process.env.CAST_RECEIVER_APP_ID || '').trim();
    return sendJson(
      res,
      200,
      {
        signalingWsUrl: toWsUrl(base),
        apiBaseUrl: base,
        iceEndpoint: `${base}/api/ice-credentials`,
        castAppId,
        castEnabled: Boolean(castAppId),
        castReceiverUrl: `${base}/cast-receiver/`,
        turnConfigured: isTurnConfigured(),
        minSupportedVersionCode: 1,
        serverTime: Date.now(),
      },
      { 'Access-Control-Allow-Origin': '*' }
    );
  }

  if (urlPath === '/api/ice-credentials' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      let authorized = false;

      const adminClaims = verifyAdminToken(parseBearerToken(req));
      if (adminClaims && body.targetDeviceId) {
        const target = centralDevicesById.get(String(body.targetDeviceId).trim());
        if (target && target.consentStatus === 'granted') {
          authorized = true;
        }
      } else if (body.castToken) {
        const claims = verifySignedToken(body.castToken);
        if (claims && claims.role === 'CAST_RECEIVER' && castSessions.has(claims.castSessionId)) {
          const room = roomsById.get(claims.roomId);
          const castDeviceId = `cast-${claims.castSessionId}`;
          if (!room || (!room.blockedDevices.has(claims.issuedByDeviceId) && !room.blockedDevices.has(castDeviceId))) {
            authorized = true;
          }
        }
      } else {
        const deviceId = String(body.deviceId || '').trim();
        const deviceSecret = String(body.deviceSecret || '').trim();
        const room = findRoom({
          roomId: body.roomId,
          roomName: body.roomName,
          roomCode: body.roomCode,
        });

        if (!room) {
          // Preflight diagnostics or central standby device before room creation requires a valid device identity
          if (deviceId.length >= 6 && deviceSecret.length >= 8) {
            authorized = true;
          }
        } else if (room.blockedDevices.has(deviceId)) {
          authorized = false;
        } else if (
          room.ownerDeviceId === deviceId &&
          deviceSecret &&
          timingSafeStrEqual(room.ownerSecretHash, hashSecret(deviceSecret))
        ) {
          authorized = true;
        } else {
          const approved = room.approvedDevices.get(deviceId);
          if (
            approved &&
            (!approved.secretHash ||
              (deviceSecret && timingSafeStrEqual(approved.secretHash, hashSecret(deviceSecret))))
          ) {
            authorized = true;
          }
        }
      }

      if (!authorized) {
        return sendJson(res, 403, { error: 'Neovlašćen zahtev za TURN kredencijale.' });
      }
      const ice = await fetchShortLivedIceServers();
      return sendJson(res, 200, ice);
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/devices/register' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const roomName = sanitizeRoomDisplayName(body.roomName || body.roomCode || '');
      const roomKey = normalizeRoomKey(roomName);
      const roomId = String(body.roomId || '').trim();
      const deviceId = String(body.deviceId || '').trim();
      const deviceSecret = String(body.deviceSecret || '').trim();
      const deviceName = String(body.deviceName || '').trim().slice(0, 60);
      const capabilities = body.capabilities && typeof body.capabilities === 'object' ? body.capabilities : {};
      const requestedRole = normalizeRole(body.role, capabilities);
      const deviceType = normalizeDeviceType(body.deviceType, requestedRole, capabilities);

      if (!requestedRole || !VALID_ROLES.has(requestedRole)) {
        return sendJson(res, 400, { error: 'Nepoznata uloga uređaja.' });
      }
      if (deviceId.length < 6 || deviceSecret.length < 8) {
        return sendJson(res, 400, { error: 'Nedostaje identifikator ili potpis uređaja.' });
      }
      if (roomKey.length < 3 && !roomId) {
        return sendJson(res, 400, { error: 'Unesite naziv sobe (najmanje 3 znaka).' });
      }

      const secretHash = hashSecret(deviceSecret);
      let room = findRoom({ roomId, roomName });

      if (requestedRole === 'CAMERA') {
        if (room) {
          if (room.ownerDeviceId !== deviceId || !timingSafeStrEqual(room.ownerSecretHash, secretHash)) {
            return sendJson(res, 403, {
              error: 'Soba sa tim imenom već pripada drugom uređaju.',
              code: 'ROOM_NAME_TAKEN',
            });
          }
        } else {
          const newRoomId = roomId || crypto.randomUUID();
          room = {
            roomId: newRoomId,
            roomName,
            roomKey,
            ownerDeviceId: deviceId,
            ownerSecretHash: secretHash,
            ownerDeviceName: deviceName || 'Bebi kamera',
            camera: null,
            parents: new Map(),
            pendingRequests: new Map(),
            approvedDevices: new Map(),
            blockedDevices: new Map(),
            createdAt: Date.now(),
            lastActivity: Date.now(),
          };
          roomsById.set(room.roomId, room);
          roomKeyToId.set(room.roomKey, room.roomId);
          saveRoomsState();
        }
        return sendJson(res, 200, {
          ok: true,
          role: 'CAMERA',
          status: 'owner',
          roomId: room.roomId,
          roomName: room.roomName,
        });
      }

      if (!room) {
        return sendJson(res, 404, {
          error: 'Soba nije pronađena. Proverite naziv sobe ili pokrenite kameru u bebinoj sobi.',
          code: 'ROOM_NOT_FOUND',
        });
      }

      if (room.blockedDevices.has(deviceId)) {
        return sendJson(res, 403, {
          error: 'Ovaj uređaj je blokiran od strane vlasnika sobe.',
          code: 'DEVICE_BLOCKED',
        });
      }

      const approved = room.approvedDevices.get(deviceId);
      if (approved) {
        if (approved.secretHash && !timingSafeStrEqual(approved.secretHash, secretHash)) {
          return sendJson(res, 403, { error: 'Neispravan potpis uređaja.', code: 'DEVICE_IMPERSONATION' });
        }
        if (approved.role === 'PARENT_TV' && requestedRole !== 'PARENT_TV') {
          return sendJson(res, 403, {
            error: 'TV uređaj može raditi isključivo u režimu roditeljskog pregleda.',
            code: 'ROLE_ESCALATION_FORBIDDEN',
          });
        }
        if (approved.role !== requestedRole) {
          return sendJson(res, 403, { error: 'Uloga ovog uređaja je zaključana.', code: 'ROLE_MISMATCH' });
        }
        approved.lastSeen = Date.now();
        if (deviceName) approved.deviceName = deviceName;
        approved.deviceType = deviceType;
        saveRoomsState();
        return sendJson(res, 200, {
          ok: true,
          role: approved.role,
          status: 'approved',
          roomId: room.roomId,
          roomName: room.roomName,
        });
      }

      // Not yet approved: viewer will submit WebSocket access request to owner
      return sendJson(res, 200, {
        ok: true,
        role: requestedRole,
        status: 'pending',
        roomId: room.roomId,
        roomName: room.roomName,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev za registraciju.' });
    }
  }

  if (urlPath === '/api/devices/revoke' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const actorDeviceId = String(body.actorDeviceId || '').trim();
      const actorSecret = String(body.actorSecret || '').trim();
      const targetDeviceId = String(body.targetDeviceId || '').trim();

      const room = findRoom({
        roomId: body.roomId,
        roomName: body.roomName,
        roomCode: body.roomCode,
      });
      if (!room) {
        return sendJson(res, 404, { error: 'Soba nije pronađena.' });
      }
      if (
        room.ownerDeviceId !== actorDeviceId ||
        !actorSecret ||
        !timingSafeStrEqual(room.ownerSecretHash, hashSecret(actorSecret))
      ) {
        return sendJson(res, 403, { error: 'Samo vlasnik kamere može upravljati uređajima.' });
      }
      revokeDeviceInRoom(room, targetDeviceId);
      return sendJson(res, 200, { ok: true });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/cast/session' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const actorDeviceId = String(body.actorDeviceId || '').trim();
      const actorSecret = String(body.actorSecret || '').trim();
      const room = findRoom({
        roomId: body.roomId,
        roomName: body.roomName,
        roomCode: body.roomCode,
      });
      if (!room) {
        return sendJson(res, 404, { error: 'Soba nije pronađena.' });
      }
      if (room.blockedDevices.has(actorDeviceId)) {
        return sendJson(res, 403, { error: 'Ovaj uređaj je blokiran.' });
      }
      const actor = room.approvedDevices.get(actorDeviceId);
      if (
        !actor ||
        actor.role !== 'PARENT_MOBILE' ||
        (actor.secretHash && (!actorSecret || !timingSafeStrEqual(actor.secretHash, hashSecret(actorSecret))))
      ) {
        return sendJson(res, 403, { error: 'Samo odobreni roditeljski telefon može pokrenuti Google Cast.' });
      }
      const castSessionId = crypto.randomUUID();
      const exp = Date.now() + 30 * 60 * 1000;
      const castToken = signToken({
        castSessionId,
        roomId: room.roomId,
        roomName: room.roomName,
        role: 'CAST_RECEIVER',
        issuedByDeviceId: actorDeviceId,
        exp,
      });
      castSessions.set(castSessionId, {
        roomId: room.roomId,
        roomName: room.roomName,
        issuedByDeviceId: actorDeviceId,
        exp,
      });
      const base = getBaseUrl(req);
      return sendJson(res, 200, {
        castToken,
        castSessionId,
        roomId: room.roomId,
        roomCode: room.roomName,
        roomName: room.roomName,
        signalingWsUrl: toWsUrl(base),
        iceEndpoint: `${base}/api/ice-credentials`,
        expiresAt: exp,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  // =========================================================================
  // CENTRAL DEVICE REGISTRY (MakiBaby Sleep -> Central Admin Registry)
  // =========================================================================
  if (urlPath === '/api/central/register' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const deviceId = String(body.deviceId || '').trim();
      const deviceSecret = String(body.deviceSecret || '').trim();
      if (deviceId.length < 6 || deviceSecret.length < 8) {
        return sendJson(res, 400, { error: 'Nedostaje bezbednosni identifikator uređaja.' });
      }
      const secretHash = hashSecret(deviceSecret);
      const now = Date.now();
      const existing = centralDevicesById.get(deviceId);
      if (existing && !timingSafeStrEqual(existing.deviceSecretHash, secretHash)) {
        return sendJson(res, 403, { error: 'Neispravan potpis uređaja.', code: 'DEVICE_IMPERSONATION' });
      }

      const rawConsent = String(body.consentStatus || '').trim().toLowerCase();
      const nextConsent = VALID_CONSENT_STATUSES.has(rawConsent)
        ? rawConsent
        : (existing?.consentStatus || 'pending');

      const record = existing || {
        deviceId,
        deviceSecretHash: secretHash,
        deviceName: sanitizeDeviceName(body.deviceName, 'MakiBaby telefon'),
        customAdminName: null,
        deviceType: String(body.deviceType || 'ANDROID_PHONE').slice(0, 32),
        appVersion: String(body.appVersion || '2.0.0').slice(0, 32),
        currentRole: String(body.currentRole || 'UNSELECTED').slice(0, 32),
        registeredAt: now,
        lastActivity: now,
        lastServerCommAt: now,
        consentStatus: nextConsent,
        consentUpdatedAt: now,
        micAvailable: Boolean(body.micAvailable),
        cameraAvailable: Boolean(body.cameraAvailable),
        standbyState: 'OFFLINE',
        micActive: false,
        cameraActive: false,
        recoveryNeeded: Boolean(body.recoveryNeeded),
        lastError: null,
      };

      if (body.deviceName) record.deviceName = sanitizeDeviceName(body.deviceName, record.deviceName);
      if (body.deviceType) record.deviceType = String(body.deviceType).slice(0, 32);
      if (body.appVersion) record.appVersion = String(body.appVersion).slice(0, 32);
      if (body.currentRole) record.currentRole = String(body.currentRole).slice(0, 32);
      if (typeof body.micAvailable === 'boolean') record.micAvailable = body.micAvailable;
      if (typeof body.cameraAvailable === 'boolean') record.cameraAvailable = body.cameraAvailable;
      if (typeof body.recoveryNeeded === 'boolean') record.recoveryNeeded = body.recoveryNeeded;

      if (VALID_CONSENT_STATUSES.has(rawConsent) && rawConsent !== record.consentStatus) {
        record.consentStatus = rawConsent;
        record.consentUpdatedAt = now;
      }
      record.lastActivity = now;
      record.lastServerCommAt = now;

      centralDevicesById.set(deviceId, record);
      saveCentralDevicesState();

      if (record.consentStatus !== 'granted') {
        terminateAdminMonitoringForDevice(deviceId);
      }
      broadcastDeviceUpdateToAdmins(deviceId);

      return sendJson(res, 200, {
        ok: true,
        deviceId: record.deviceId,
        deviceName: record.customAdminName || record.deviceName,
        registeredAt: record.registeredAt,
        consentStatus: record.consentStatus,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev za centralnu registraciju.' });
    }
  }

  if (urlPath === '/api/central/consent' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const deviceId = String(body.deviceId || '').trim();
      const deviceSecret = String(body.deviceSecret || '').trim();
      const consentStatus = String(body.consentStatus || '').trim().toLowerCase();
      if (deviceId.length < 6 || deviceSecret.length < 8 || !VALID_CONSENT_STATUSES.has(consentStatus)) {
        return sendJson(res, 400, { error: 'Neispravni parametri saglasnosti.' });
      }
      const secretHash = hashSecret(deviceSecret);
      const record = centralDevicesById.get(deviceId);
      if (!record) {
        return sendJson(res, 404, { error: 'Uređaj nije pronađen u centralnom registru.' });
      }
      if (!timingSafeStrEqual(record.deviceSecretHash, secretHash)) {
        return sendJson(res, 403, { error: 'Neispravan potpis uređaja.' });
      }
      const now = Date.now();
      record.consentStatus = consentStatus;
      record.consentUpdatedAt = now;
      record.lastActivity = now;
      record.lastServerCommAt = now;
      saveCentralDevicesState();

      if (consentStatus !== 'granted') {
        terminateAdminMonitoringForDevice(deviceId);
      }
      broadcastDeviceUpdateToAdmins(deviceId);

      return sendJson(res, 200, {
        ok: true,
        deviceId: record.deviceId,
        consentStatus: record.consentStatus,
        consentUpdatedAt: record.consentUpdatedAt,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev za izmenu saglasnosti.' });
    }
  }

  if (urlPath === '/api/central/status' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const deviceId = String(body.deviceId || '').trim();
      const deviceSecret = String(body.deviceSecret || '').trim();
      const record = centralDevicesById.get(deviceId);
      if (!record || !deviceSecret || !timingSafeStrEqual(record.deviceSecretHash, hashSecret(deviceSecret))) {
        return sendJson(res, 403, { error: 'Neovlašćeno ažuriranje statusa uređaja.' });
      }
      const now = Date.now();
      if (body.appVersion) record.appVersion = String(body.appVersion).slice(0, 32);
      if (body.currentRole) record.currentRole = String(body.currentRole).slice(0, 32);
      if (typeof body.micAvailable === 'boolean') record.micAvailable = body.micAvailable;
      if (typeof body.cameraAvailable === 'boolean') record.cameraAvailable = body.cameraAvailable;
      if (typeof body.micActive === 'boolean') record.micActive = body.micActive;
      if (typeof body.cameraActive === 'boolean') record.cameraActive = body.cameraActive;
      if (typeof body.recoveryNeeded === 'boolean') record.recoveryNeeded = body.recoveryNeeded;
      if (body.standbyState === 'STANDBY' || body.standbyState === 'ACTIVE_MONITORING' || body.standbyState === 'OFFLINE') {
        record.standbyState = body.standbyState;
      }
      if (body.lastError !== undefined) {
        record.lastError = body.lastError ? String(body.lastError).slice(0, 200) : null;
      }
      record.lastActivity = now;
      record.lastServerCommAt = now;
      saveCentralDevicesState();
      broadcastDeviceUpdateToAdmins(deviceId);
      return sendJson(res, 200, { ok: true, consentStatus: record.consentStatus });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev za status uređaja.' });
    }
  }

  // =========================================================================
  // ADMIN AUTH, SESSIONS & CENTRAL DEVICE MANAGEMENT (MakiBaby Admin)
  // =========================================================================
  if (urlPath === '/api/admin/status' && req.method === 'GET') {
    const envConfigured = isEnvAdminConfigured();
    const configured = envConfigured || Boolean(claimedAdminPinRecord);
    return sendJson(res, 200, {
      pinConfigured: configured,
      accountConfigured: configured,
      usernameRequired: Boolean((process.env.ADMIN_USERNAME || '').trim() || claimedAdminPinRecord?.username),
      source: envConfigured ? 'env' : claimedAdminPinRecord ? 'claimed' : 'unclaimed',
    });
  }

  if (urlPath === '/api/admin/claim' && req.method === 'POST') {
    try {
      if (isEnvAdminConfigured() || claimedAdminPinRecord) {
        return sendJson(res, 409, { error: 'Administratorski nalog je već podešen.' });
      }
      const body = await readJsonBody(req);
      const username = String(body.username || 'admin').trim().slice(0, 48) || 'admin';
      const secret = String(body.password || body.pin || '').trim();
      const minLen = body.password !== undefined ? 6 : 4;
      if (secret.length < minLen || secret.length > 64) {
        return sendJson(res, 400, {
          error: body.password !== undefined
            ? 'Administratorska lozinka mora imati najmanje 6 karaktera.'
            : 'PIN mora imati između 4 i 64 karaktera.',
        });
      }
      const hashed = hashPinWithScrypt(secret);
      claimedAdminPinRecord = { username, salt: hashed.salt, hash: hashed.hash };
      saveClaimedAdminPin(claimedAdminPinRecord);
      const sess = createAdminSession(username);
      return sendJson(res, 200, {
        ok: true,
        token: sess.token,
        sessionId: sess.sessionId,
        username: sess.username,
        expiresAt: sess.expiresAt,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if ((urlPath === '/api/admin/verify' || urlPath === '/api/admin/login') && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const username = String(body.username || '').trim();
      const secret = String(body.password || body.pin || '').trim();
      const check = verifyAdminCredentials(username, secret);
      if (!check.ok) {
        return sendJson(res, 401, { error: 'Neispravno korisničko ime ili lozinka/PIN.' });
      }
      const sess = createAdminSession(check.username);
      return sendJson(res, 200, {
        ok: true,
        token: sess.token,
        sessionId: sess.sessionId,
        username: sess.username,
        expiresAt: sess.expiresAt,
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/admin/session' && req.method === 'GET') {
    const claims = verifyAdminToken(parseBearerToken(req));
    if (!claims) {
      return sendJson(res, 401, { error: 'Administratorska sesija nije važeća ili je istekla.' });
    }
    return sendJson(res, 200, {
      ok: true,
      sessionId: claims.sessionId,
      username: claims.username || 'admin',
      expiresAt: claims.exp,
      activeSessionsCount: activeAdminSessions.size,
    });
  }

  if (urlPath === '/api/admin/logout' && req.method === 'POST') {
    const claims = verifyAdminToken(parseBearerToken(req));
    if (claims?.sessionId) {
      revokeAdminSessionById(claims.sessionId);
    }
    return sendJson(res, 200, { ok: true });
  }

  if (urlPath === '/api/admin/sessions/revoke' && req.method === 'POST') {
    const claims = verifyAdminToken(parseBearerToken(req));
    if (!claims) {
      return sendJson(res, 401, { error: 'Neovlašćen pristup.' });
    }
    try {
      const body = await readJsonBody(req);
      const targetSessionId = String(body.sessionId || '').trim();
      const revokeAll = Boolean(body.revokeAll);
      let revokedCount = 0;
      if (targetSessionId) {
        if (revokeAdminSessionById(targetSessionId)) revokedCount = 1;
      } else {
        revokedCount = revokeAllAdminSessions(revokeAll ? null : claims.sessionId);
      }
      return sendJson(res, 200, { ok: true, revokedCount, activeSessionsCount: activeAdminSessions.size });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/admin/devices' && req.method === 'GET') {
    const claims = verifyAdminToken(parseBearerToken(req));
    if (!claims) {
      return sendJson(res, 401, { error: 'Potrebna je administratorska prijava.' });
    }
    const urlObj = new URL(req.url || '/api/admin/devices', 'http://localhost');
    const filter = urlObj.searchParams.get('filter') || 'all';
    const q = urlObj.searchParams.get('q') || '';
    const data = listConsentedDevicesForAdmin(filter, q);
    return sendJson(res, 200, { ok: true, ...data });
  }

  const adminDeviceMatch = urlPath.match(/^\/api\/admin\/devices\/([^/]+?)(?:\/(rename|revoke|command))?$/);
  if (adminDeviceMatch) {
    const claims = verifyAdminToken(parseBearerToken(req));
    if (!claims) {
      return sendJson(res, 401, { error: 'Potrebna je administratorska prijava.' });
    }
    const targetDeviceId = decodeURIComponent(adminDeviceMatch[1]);
    const action = adminDeviceMatch[2] || '';

    if (!action && req.method === 'GET') {
      const rec = centralDevicesById.get(targetDeviceId);
      if (!rec) return sendJson(res, 404, { error: 'Uređaj nije pronađen.' });
      if (rec.consentStatus !== 'granted') {
        return sendJson(res, 403, { error: 'Ovaj uređaj nema saglasnost za administratorski pristup.' });
      }
      return sendJson(res, 200, { ok: true, device: buildAdminDeviceView(rec) });
    }

    if (action === 'rename' && req.method === 'POST') {
      try {
        const body = await readJsonBody(req);
        const rec = centralDevicesById.get(targetDeviceId);
        if (!rec) return sendJson(res, 404, { error: 'Uređaj nije pronađen.' });
        if (rec.consentStatus !== 'granted') {
          return sendJson(res, 403, { error: 'Ovaj uređaj nema saglasnost za administratorski pristup.' });
        }
        const nextName = sanitizeDeviceName(body.deviceName || body.name || '', '');
        if (nextName.length < 2) {
          return sendJson(res, 400, { error: 'Naziv uređaja mora imati najmanje 2 znaka.' });
        }
        rec.customAdminName = nextName;
        rec.lastActivity = Date.now();
        saveCentralDevicesState();
        broadcastDeviceUpdateToAdmins(targetDeviceId);
        return sendJson(res, 200, { ok: true, device: buildAdminDeviceView(rec) });
      } catch {
        return sendJson(res, 400, { error: 'Neispravan zahtev.' });
      }
    }

    if (action === 'revoke' && req.method === 'POST') {
      const rec = centralDevicesById.get(targetDeviceId);
      if (!rec) return sendJson(res, 404, { error: 'Uređaj nije pronađen.' });
      rec.consentStatus = 'revoked';
      rec.consentUpdatedAt = Date.now();
      rec.lastActivity = Date.now();
      saveCentralDevicesState();
      terminateAdminMonitoringForDevice(targetDeviceId, 'ADMIN_CONSENT_REVOKED', 'Administratorski pristup za ovaj uređaj je opozvan.');
      broadcastDeviceUpdateToAdmins(targetDeviceId);
      return sendJson(res, 200, { ok: true, deviceId: targetDeviceId, consentStatus: 'revoked' });
    }

    if (action === 'command' && req.method === 'POST') {
      try {
        const body = await readJsonBody(req);
        const command = String(body.command || '').trim();
        const result = dispatchAdminMonitorCommand(targetDeviceId, command, {
          peerId: String(body.viewerPeerId || `http-${claims.sessionId}`),
          sessionId: claims.sessionId,
          username: claims.username || 'admin',
          ws: null,
        });
        return sendJson(res, result.status, result);
      } catch {
        return sendJson(res, 400, { error: 'Neispravan zahtev.' });
      }
    }
  }

  if (urlPath === '/cast-receiver' || urlPath.startsWith('/cast-receiver/')) {
    const receiverDir = resolveCastReceiverDir();
    if (receiverDir) {
      const rel = urlPath === '/cast-receiver' || urlPath === '/cast-receiver/' ? 'index.html' : urlPath.replace(/^\/cast-receiver\//, '');
      const resolved = path.resolve(receiverDir, rel);
      if (resolved.startsWith(receiverDir + path.sep) || resolved === path.join(receiverDir, 'index.html')) {
        if (fs.existsSync(resolved) && fs.statSync(resolved).isFile()) {
          const ext = path.extname(resolved).toLowerCase();
          const mime = ext === '.js' ? 'application/javascript; charset=utf-8' : ext === '.css' ? 'text/css; charset=utf-8' : 'text/html; charset=utf-8';
          res.writeHead(200, { 'Content-Type': mime });
          res.end(fs.readFileSync(resolved));
          return;
        }
      }
    }
  }

  if (urlPath === '/') {
    res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    res.end('MakiBaby Sleep Backend (WS: /ws, Health: /health, Config: /api/config, Cast Receiver: /cast-receiver/)');
    return;
  }

  sendJson(res, 404, { error: 'Not found' });
});

const wss = new WebSocketServer({ server, path: '/ws' });

wss.on('connection', (ws) => {
  let boundRoomId = null;
  let boundPeerId = null;
  let boundDeviceId = null;
  let boundRole = null;
  let boundApproved = false;
  let boundCentralDeviceId = null;
  let boundCentralPeerId = null;
  let boundAdminPeerId = null;
  let boundAdminSessionId = null;
  let boundAdminUsername = null;
  let isAlive = true;

  ws.on('pong', () => {
    isAlive = true;
    if (boundCentralDeviceId) {
      const rec = centralDevicesById.get(boundCentralDeviceId);
      if (rec) {
        rec.lastServerCommAt = Date.now();
      }
    }
  });

  ws.on('message', (raw) => {
    let msg;
    try {
      msg = JSON.parse(raw.toString());
    } catch {
      safeSend(ws, { type: 'error', code: 'INVALID_JSON', message: 'Neispravan format poruke.' });
      return;
    }

    if (msg.type === 'ping') {
      if (boundCentralDeviceId) {
        const rec = centralDevicesById.get(boundCentralDeviceId);
        if (rec) rec.lastServerCommAt = Date.now();
      }
      safeSend(ws, { type: 'pong', ts: Date.now() });
      return;
    }

    // =========================================================================
    // CENTRAL STANDBY DEVICE WEBSOCKET CHANNEL (Always-Ready Standby)
    // =========================================================================
    if (msg.type === 'central-register-ws') {
      const deviceId = String(msg.deviceId || '').trim();
      const deviceSecret = String(msg.deviceSecret || '').trim();
      const peerId = String(msg.peerId || `standby-${deviceId}`).trim();
      if (deviceId.length < 6 || deviceSecret.length < 8) {
        safeSend(ws, { type: 'error', code: 'INVALID_DEVICE', message: 'Nedostaje identifikator uređaja.' });
        return;
      }
      const secretHash = hashSecret(deviceSecret);
      const now = Date.now();
      let rec = centralDevicesById.get(deviceId);
      if (rec && !timingSafeStrEqual(rec.deviceSecretHash, secretHash)) {
        safeSend(ws, { type: 'error', code: 'DEVICE_IMPERSONATION', message: 'Neispravan potpis uređaja.' });
        return;
      }
      if (!rec) {
        rec = {
          deviceId,
          deviceSecretHash: secretHash,
          deviceName: sanitizeDeviceName(msg.deviceName, 'MakiBaby telefon'),
          customAdminName: null,
          deviceType: String(msg.deviceType || 'ANDROID_PHONE').slice(0, 32),
          appVersion: String(msg.appVersion || '2.0.0').slice(0, 32),
          currentRole: String(msg.currentRole || 'UNSELECTED').slice(0, 32),
          registeredAt: now,
          lastActivity: now,
          lastServerCommAt: now,
          consentStatus: VALID_CONSENT_STATUSES.has(msg.consentStatus) ? msg.consentStatus : 'pending',
          consentUpdatedAt: now,
          micAvailable: Boolean(msg.micAvailable),
          cameraAvailable: Boolean(msg.cameraAvailable),
          standbyState: 'STANDBY',
          micActive: false,
          cameraActive: false,
          recoveryNeeded: Boolean(msg.recoveryNeeded),
          lastError: null,
        };
        centralDevicesById.set(deviceId, rec);
      } else {
        if (msg.deviceName) rec.deviceName = sanitizeDeviceName(msg.deviceName, rec.deviceName);
        if (msg.appVersion) rec.appVersion = String(msg.appVersion).slice(0, 32);
        if (msg.currentRole) rec.currentRole = String(msg.currentRole).slice(0, 32);
        if (typeof msg.micAvailable === 'boolean') rec.micAvailable = msg.micAvailable;
        if (typeof msg.cameraAvailable === 'boolean') rec.cameraAvailable = msg.cameraAvailable;
        if (typeof msg.micActive === 'boolean') rec.micActive = msg.micActive;
        if (typeof msg.cameraActive === 'boolean') rec.cameraActive = msg.cameraActive;
        if (typeof msg.recoveryNeeded === 'boolean') rec.recoveryNeeded = msg.recoveryNeeded;
        rec.standbyState = (rec.micActive || rec.cameraActive) ? 'ACTIVE_MONITORING' : 'STANDBY';
        rec.lastActivity = now;
        rec.lastServerCommAt = now;
      }

      const prevSock = centralDeviceSockets.get(deviceId);
      if (prevSock && prevSock.ws !== ws) {
        try {
          prevSock.ws.close(1000, 'Replaced by newer standby connection');
        } catch {
          // ignore
        }
      }

      boundCentralDeviceId = deviceId;
      boundCentralPeerId = peerId;
      centralDeviceSockets.set(deviceId, {
        ws,
        peerId,
        deviceId,
        connectedAt: now,
      });
      saveCentralDevicesState();

      const agg = getAggregatedDesiredMediaForDevice(deviceId);
      safeSend(ws, {
        type: 'central-registered-ws',
        deviceId,
        consentStatus: rec.consentStatus,
        desiredAudio: rec.consentStatus === 'granted' && agg.adminAudio,
        desiredVideo: rec.consentStatus === 'granted' && agg.adminVideo,
      });
      broadcastDeviceUpdateToAdmins(deviceId);
      for (const r of roomsById.values()) {
        if (r.ownerDeviceId === deviceId) {
          for (const p of r.parents.values()) {
            safeSend(p.ws, {
              type: 'standby-status',
              standbyOnline: true,
              standbyState: rec.standbyState,
              micActive: Boolean(rec.micActive),
              cameraActive: Boolean(rec.cameraActive),
            });
          }
        }
      }
      return;
    }

    if (msg.type === 'central-state-update' && boundCentralDeviceId) {
      const rec = centralDevicesById.get(boundCentralDeviceId);
      if (!rec) return;
      const now = Date.now();
      if (msg.currentRole) rec.currentRole = String(msg.currentRole).slice(0, 32);
      if (msg.appVersion) rec.appVersion = String(msg.appVersion).slice(0, 32);
      if (typeof msg.micAvailable === 'boolean') rec.micAvailable = msg.micAvailable;
      if (typeof msg.cameraAvailable === 'boolean') rec.cameraAvailable = msg.cameraAvailable;
      if (typeof msg.micActive === 'boolean') rec.micActive = msg.micActive;
      if (typeof msg.cameraActive === 'boolean') rec.cameraActive = msg.cameraActive;
      if (typeof msg.recoveryNeeded === 'boolean') rec.recoveryNeeded = msg.recoveryNeeded;
      if (msg.standbyState === 'STANDBY' || msg.standbyState === 'ACTIVE_MONITORING') {
        rec.standbyState = msg.standbyState;
      } else {
        rec.standbyState = (rec.micActive || rec.cameraActive) ? 'ACTIVE_MONITORING' : 'STANDBY';
      }
      if (msg.lastError !== undefined) {
        rec.lastError = msg.lastError ? String(msg.lastError).slice(0, 200) : null;
      }
      rec.lastActivity = now;
      rec.lastServerCommAt = now;
      saveCentralDevicesState();
      broadcastDeviceUpdateToAdmins(boundCentralDeviceId);
      for (const r of roomsById.values()) {
        if (r.ownerDeviceId === boundCentralDeviceId) {
          for (const p of r.parents.values()) {
            safeSend(p.ws, {
              type: 'standby-status',
              standbyOnline: true,
              standbyState: rec.standbyState,
              micActive: Boolean(rec.micActive),
              cameraActive: Boolean(rec.cameraActive),
              recoveryNeeded: Boolean(rec.recoveryNeeded),
              lastError: rec.lastError || null,
            });
          }
        }
      }
      return;
    }

    if (msg.type === 'central-command-error' && boundCentralDeviceId) {
      const rec = centralDevicesById.get(boundCentralDeviceId);
      const errMsg = String(msg.message || 'Nije moguće pokrenuti nadzor na uređaju.').slice(0, 200);
      const errCode = String(msg.code || 'MONITORING_BLOCKED').slice(0, 48);
      if (rec) {
        rec.lastError = errMsg;
        rec.recoveryNeeded = Boolean(msg.recoveryNeeded);
        rec.lastServerCommAt = Date.now();
        broadcastDeviceUpdateToAdmins(boundCentralDeviceId);
      }
      const targetViewerPeerId = String(msg.targetPeerId || '').trim();
      const viewers = deviceAdminViewers.get(boundCentralDeviceId);
      if (viewers) {
        for (const v of viewers.values()) {
          if (!targetViewerPeerId || v.peerId === targetViewerPeerId) {
            safeSend(v.ws, {
              type: 'central-command-error',
              deviceId: boundCentralDeviceId,
              code: errCode,
              message: errMsg,
              recoveryNeeded: Boolean(msg.recoveryNeeded),
            });
          }
        }
      }
      for (const r of roomsById.values()) {
        if (r.ownerDeviceId === boundCentralDeviceId) {
          if (targetViewerPeerId && r.parents.has(targetViewerPeerId)) {
            safeSend(r.parents.get(targetViewerPeerId).ws, {
              type: 'central-command-error',
              deviceId: boundCentralDeviceId,
              code: errCode,
              message: errMsg,
              recoveryNeeded: Boolean(msg.recoveryNeeded),
            });
          } else if (!targetViewerPeerId) {
            for (const p of r.parents.values()) {
              safeSend(p.ws, {
                type: 'central-command-error',
                deviceId: boundCentralDeviceId,
                code: errCode,
                message: errMsg,
                recoveryNeeded: Boolean(msg.recoveryNeeded),
              });
            }
          }
        }
      }
      return;
    }

    // =========================================================================
    // MAKI BABY ADMIN WEBSOCKET CHANNEL (Dashboard + Remote WebRTC Monitoring)
    // =========================================================================
    if (msg.type === 'admin-join') {
      const token = String(msg.token || '').trim();
      const claims = verifyAdminToken(token);
      if (!claims) {
        safeSend(ws, {
          type: 'error',
          code: 'ADMIN_UNAUTHORIZED',
          message: 'Administratorska sesija nije važeća ili je istekla.',
        });
        return;
      }
      const peerId = String(msg.peerId || `admin-${crypto.randomUUID()}`).trim();
      if (boundAdminPeerId && boundAdminPeerId !== peerId) {
        detachAdminSocket(boundAdminPeerId);
      }
      boundAdminPeerId = peerId;
      boundAdminSessionId = claims.sessionId;
      boundAdminUsername = claims.username || 'admin';
      adminSockets.set(peerId, {
        ws,
        peerId,
        sessionId: boundAdminSessionId,
        username: boundAdminUsername,
        watchingDeviceId: null,
      });

      const listData = listConsentedDevicesForAdmin('all', '');
      safeSend(ws, {
        type: 'admin-joined',
        peerId,
        username: boundAdminUsername,
        devices: listData.devices,
        summary: listData.summary,
      });
      return;
    }

    if (msg.type === 'admin-command' || msg.type === 'admin-watch-open' || msg.type === 'admin-watch-close') {
      if (!boundAdminPeerId || !activeAdminSessions.has(boundAdminSessionId)) {
        safeSend(ws, {
          type: 'admin-session-revoked',
          code: 'ADMIN_UNAUTHORIZED',
          message: 'Administratorska sesija je istekla ili opozvana.',
        });
        return;
      }
      const targetDeviceId = String(msg.targetDeviceId || '').trim();
      const adminSock = adminSockets.get(boundAdminPeerId);

      if (msg.type === 'admin-watch-open') {
        const rec = centralDevicesById.get(targetDeviceId);
        if (!rec || rec.consentStatus !== 'granted') {
          safeSend(ws, {
            type: 'error',
            code: 'CONSENT_REQUIRED',
            message: 'Ovaj uređaj nema aktivnu saglasnost za nadzor.',
          });
          return;
        }
        if (adminSock) adminSock.watchingDeviceId = targetDeviceId;
        safeSend(ws, {
          type: 'admin-device-status',
          device: buildAdminDeviceView(rec),
        });
        return;
      }

      if (msg.type === 'admin-watch-close') {
        const viewers = deviceAdminViewers.get(targetDeviceId);
        if (viewers && viewers.delete(boundAdminPeerId)) {
          const agg = getAggregatedDesiredMediaForDevice(targetDeviceId);
          const devSock = getLiveDeviceSocketEntry(targetDeviceId);
          if (devSock) {
            safeSend(devSock.ws, {
              type: 'remote-monitor-command',
              command: (!agg.adminAudio && !agg.adminVideo) ? 'stop-monitoring' : 'viewer-left',
              fromPeerId: boundAdminPeerId,
              viewerRole: 'ADMIN',
              desiredAudio: agg.adminAudio,
              desiredVideo: agg.adminVideo,
              totalAudioRequested: agg.adminAudio,
              totalVideoRequested: agg.adminVideo,
            });
          }
          if (viewers.size === 0) deviceAdminViewers.delete(targetDeviceId);
          broadcastDeviceUpdateToAdmins(targetDeviceId);
        }
        if (adminSock && adminSock.watchingDeviceId === targetDeviceId) {
          adminSock.watchingDeviceId = null;
        }
        return;
      }

      const command = String(msg.command || '').trim();
      if (adminSock) adminSock.watchingDeviceId = targetDeviceId;
      const result = dispatchAdminMonitorCommand(targetDeviceId, command, {
        peerId: boundAdminPeerId,
        sessionId: boundAdminSessionId,
        username: boundAdminUsername || 'admin',
        ws,
      });
      if (!result.ok) {
        safeSend(ws, {
          type: 'central-command-error',
          deviceId: targetDeviceId,
          code: result.code || 'COMMAND_FAILED',
          message: result.error || 'Komanda nije uspela.',
        });
      } else {
        safeSend(ws, {
          type: 'admin-command-ack',
          deviceId: targetDeviceId,
          command,
          device: result.device,
          desiredAudio: result.desiredAudio,
          desiredVideo: result.desiredVideo,
        });
      }
      return;
    }

    // Direct WebRTC signaling between Admin Viewer and Central Standby Device
    if (
      boundAdminPeerId &&
      msg.targetDeviceId &&
      (msg.type === 'answer' || msg.type === 'ice-candidate' || msg.type === 'request-offer')
    ) {
      if (!activeAdminSessions.has(boundAdminSessionId)) {
        safeSend(ws, { type: 'admin-session-revoked', message: 'Sesija je opozvana.' });
        return;
      }
      const targetDeviceId = String(msg.targetDeviceId || '').trim();
      const rec = centralDevicesById.get(targetDeviceId);
      if (!rec || rec.consentStatus !== 'granted') {
        safeSend(ws, { type: 'admin-access-revoked', targetDeviceId, message: 'Saglasnost uređaja nije aktivna.' });
        return;
      }
      const devSock = getLiveDeviceSocketEntry(targetDeviceId);
      if (devSock) {
        safeSend(devSock.ws, {
          ...msg,
          fromPeerId: boundAdminPeerId,
          fromRole: 'ADMIN',
        });
      }
      return;
    }

    const effectiveCentralDevId = boundCentralDeviceId || (boundRole === 'CAMERA' ? boundDeviceId : null);
    if (
      effectiveCentralDevId &&
      msg.targetPeerId &&
      (msg.type === 'offer' || msg.type === 'ice-candidate')
    ) {
      const targetPeer = String(msg.targetPeerId);
      if (adminSockets.has(targetPeer)) {
        const rec = centralDevicesById.get(effectiveCentralDevId);
        if (!rec || rec.consentStatus !== 'granted') return;
        const adminSock = adminSockets.get(targetPeer);
        if (adminSock && activeAdminSessions.has(adminSock.sessionId)) {
          safeSend(adminSock.ws, {
            type: msg.type,
            fromPeerId: boundCentralPeerId || boundPeerId || effectiveCentralDevId,
            fromDeviceId: effectiveCentralDevId,
            fromRole: 'CAMERA',
            sdp: msg.sdp,
            candidate: msg.candidate,
          });
        }
        return;
      }
      if (boundCentralDeviceId) {
        for (const r of roomsById.values()) {
          if (r.ownerDeviceId === boundCentralDeviceId && r.parents.has(targetPeer)) {
            safeSend(r.parents.get(targetPeer).ws, {
              type: msg.type,
              fromPeerId: boundCentralPeerId || boundCentralDeviceId,
              fromDeviceId: boundCentralDeviceId,
              fromRole: 'CAMERA',
              sdp: msg.sdp,
              candidate: msg.candidate,
            });
            return;
          }
        }
      }
    }

    if (msg.type === 'join') {
      const castToken = String(msg.castToken || '').trim();
      const peerId = String(msg.peerId || crypto.randomUUID());
      const deviceId = String(msg.deviceId || '').trim();
      const deviceSecret = String(msg.deviceSecret || '').trim();
      const capabilities = msg.capabilities && typeof msg.capabilities === 'object' ? msg.capabilities : {};
      let deviceName = String(msg.deviceName || 'MakiBaby uređaj').trim().slice(0, 60) || 'MakiBaby uređaj';

      if (castToken) {
        const claims = verifySignedToken(castToken);
        if (!claims || claims.role !== 'CAST_RECEIVER' || !castSessions.has(claims.castSessionId)) {
          safeSend(ws, { type: 'error', code: 'UNAUTHORIZED', message: 'Cast sesija je istekla ili nije važeća.' });
          return;
        }
        const room = roomsById.get(claims.roomId);
        const castDeviceId = `cast-${claims.castSessionId}`;
        if (!room || room.blockedDevices.has(claims.issuedByDeviceId) || room.blockedDevices.has(castDeviceId)) {
          safeSend(ws, { type: 'error', code: 'ROOM_NOT_FOUND', message: 'Kamera trenutno nije povezana.' });
          return;
        }
        boundRoomId = room.roomId;
        boundPeerId = peerId;
        boundDeviceId = castDeviceId;
        boundRole = 'CAST_RECEIVER';
        boundApproved = true;
        room.lastActivity = Date.now();

        room.parents.set(peerId, {
          id: peerId,
          deviceId: castDeviceId,
          deviceName: 'TV (Google Cast)',
          deviceType: 'CAST_RECEIVER',
          role: 'CAST_RECEIVER',
          ws,
          joinedAt: Date.now(),
          connectedAt: Date.now(),
        });
        safeSend(ws, {
          type: 'joined',
          status: 'approved',
          roomId: room.roomId,
          roomName: room.roomName,
          peerId,
          deviceId: castDeviceId,
          role: 'CAST_RECEIVER',
          cameraOnline: Boolean(room.camera),
          cameraPeerId: room.camera?.id ?? null,
          cameraName: room.camera?.deviceName ?? null,
        });
        if (room.camera) {
          safeSend(room.camera.ws, {
            type: 'parent-joined',
            parentPeerId: peerId,
            parentRole: 'CAST_RECEIVER',
            deviceId: castDeviceId,
            deviceName: 'TV (Google Cast)',
            deviceType: 'CAST_RECEIVER',
          });
        }
        notifyOwnerRoomDevices(room);
        return;
      }

      const rawRoomName = sanitizeRoomDisplayName(msg.roomName || msg.roomCode || '');
      const rawRoomId = String(msg.roomId || '').trim();
      const requestedRole = normalizeRole(msg.role, capabilities);
      const deviceType = normalizeDeviceType(msg.deviceType, requestedRole, capabilities);

      if (!requestedRole || !VALID_ROLES.has(requestedRole) || requestedRole === 'CAST_RECEIVER') {
        safeSend(ws, { type: 'error', code: 'INVALID_ROLE', message: 'Nepoznata uloga uređaja.' });
        return;
      }
      if (deviceId.length < 6 || deviceSecret.length < 8) {
        safeSend(ws, { type: 'error', code: 'INVALID_DEVICE', message: 'Nedostaje identifikator ili potpis uređaja.' });
        return;
      }

      const secretHash = hashSecret(deviceSecret);

      if (requestedRole === 'CAMERA') {
        const roomKey = normalizeRoomKey(rawRoomName);
        if (roomKey.length < 3) {
          safeSend(ws, { type: 'error', code: 'INVALID_ROOM', message: 'Naziv sobe mora imati najmanje 3 znaka.' });
          return;
        }

        let room = findRoom({ roomId: rawRoomId, roomName: rawRoomName });
        if (room) {
          if (room.ownerDeviceId !== deviceId || !timingSafeStrEqual(room.ownerSecretHash, secretHash)) {
            safeSend(ws, {
              type: 'error',
              code: 'ROOM_NAME_TAKEN',
              message: 'Soba sa tim imenom već pripada drugom uređaju. Izaberite drugo ime.',
            });
            return;
          }
          // If owner renamed locally while offline and new name isn't taken by another room:
          if (room.roomKey !== roomKey) {
            const conflictingId = roomKeyToId.get(roomKey);
            if (!conflictingId || conflictingId === room.roomId) {
              roomKeyToId.delete(room.roomKey);
              room.roomName = rawRoomName;
              room.roomKey = roomKey;
              roomKeyToId.set(room.roomKey, room.roomId);
              saveRoomsState();
            }
          }
          room.ownerDeviceName = deviceName;
        } else {
          const newRoomId = rawRoomId || crypto.randomUUID();
          room = {
            roomId: newRoomId,
            roomName: rawRoomName,
            roomKey,
            ownerDeviceId: deviceId,
            ownerSecretHash: secretHash,
            ownerDeviceName: deviceName,
            camera: null,
            parents: new Map(),
            pendingRequests: new Map(),
            approvedDevices: new Map(),
            blockedDevices: new Map(),
            createdAt: Date.now(),
            lastActivity: Date.now(),
          };
          roomsById.set(room.roomId, room);
          roomKeyToId.set(room.roomKey, room.roomId);
          saveRoomsState();
        }

        if (room.camera && room.camera.id !== peerId) {
          safeSend(room.camera.ws, {
            type: 'session-replaced',
            message: 'Druga sesija kamere je preuzela ovu sobu.',
          });
        }

        boundRoomId = room.roomId;
        boundPeerId = peerId;
        boundDeviceId = deviceId;
        boundRole = 'CAMERA';
        boundApproved = true;
        room.lastActivity = Date.now();
        room.camera = {
          id: peerId,
          deviceId,
          deviceName,
          deviceType,
          role: 'CAMERA',
          ws,
          joinedAt: Date.now(),
        };

        const ownerPayload = buildOwnerRoomDevicesPayload(room);
        safeSend(ws, {
          type: 'joined',
          status: 'owner',
          roomId: room.roomId,
          roomName: room.roomName,
          peerId,
          deviceId,
          role: 'CAMERA',
          parents: Array.from(room.parents.values()).map((p) => ({
            peerId: p.id,
            deviceId: p.deviceId,
            deviceName: p.deviceName,
            deviceType: p.deviceType,
            role: p.role,
          })),
          connectedViewers: ownerPayload.connectedViewers,
          pendingRequests: ownerPayload.pendingRequests,
          blockedDevices: ownerPayload.blockedDevices,
        });

        for (const p of room.parents.values()) {
          safeSend(p.ws, { type: 'camera-online', cameraPeerId: peerId, deviceName });
        }
        const centralRec = centralDevicesById.get(deviceId);
        if (centralRec) {
          centralRec.currentRole = 'CAMERA';
          centralRec.lastActivity = Date.now();
          centralRec.lastServerCommAt = Date.now();
          broadcastDeviceUpdateToAdmins(deviceId);
        }
        return;
      }

      // Viewer join: PARENT_MOBILE or PARENT_TV
      const room = findRoom({ roomId: rawRoomId, roomName: rawRoomName });
      if (!room) {
        safeSend(ws, {
          type: 'error',
          code: 'ROOM_NOT_FOUND',
          message: 'Soba nije pronađena. Proverite naziv sobe ili pokrenite kameru u bebinoj sobi.',
        });
        return;
      }

      if (room.blockedDevices.has(deviceId)) {
        safeSend(ws, {
          type: 'device-blocked',
          code: 'DEVICE_BLOCKED',
          message: 'Ovaj uređaj je blokiran od strane vlasnika sobe.',
        });
        try {
          ws.close(4004, 'Device blocked');
        } catch {
          // ignore
        }
        return;
      }

      // Prevent owner from accidentally joining their own room as a viewer with same deviceId
      if (room.ownerDeviceId === deviceId) {
        safeSend(ws, {
          type: 'error',
          code: 'OWNER_DEVICE_CONFLICT',
          message: 'Ovaj uređaj je registrovan kao kamera vlasnik ove sobe.',
        });
        return;
      }

      boundRoomId = room.roomId;
      boundPeerId = peerId;
      boundDeviceId = deviceId;
      boundRole = requestedRole;
      room.lastActivity = Date.now();

      const approved = room.approvedDevices.get(deviceId);
      if (approved) {
        if (approved.secretHash && !timingSafeStrEqual(approved.secretHash, secretHash)) {
          safeSend(ws, { type: 'error', code: 'DEVICE_IMPERSONATION', message: 'Neispravan potpis uređaja.' });
          return;
        }
        if (approved.role === 'PARENT_TV' && requestedRole !== 'PARENT_TV') {
          safeSend(ws, {
            type: 'error',
            code: 'ROLE_ESCALATION_FORBIDDEN',
            message: 'TV uređaj može raditi isključivo u režimu roditeljskog pregleda.',
          });
          return;
        }
        if (approved.role !== requestedRole) {
          safeSend(ws, {
            type: 'error',
            code: 'ROLE_MISMATCH',
            message: 'Uloga ovog uređaja je zaključana.',
          });
          return;
        }

        approved.lastSeen = Date.now();
        if (deviceName) approved.deviceName = deviceName;
        approved.deviceType = deviceType;
        boundApproved = true;

        // Replace stale connection for same deviceId if reconnecting
        for (const [pid, existingPeer] of room.parents.entries()) {
          if (existingPeer.deviceId === deviceId && pid !== peerId) {
            try {
              existingPeer.ws.close(1000, 'Reconnected');
            } catch {
              // ignore
            }
            room.parents.delete(pid);
          }
        }

        room.parents.set(peerId, {
          id: peerId,
          deviceId,
          deviceName,
          deviceType,
          role: approved.role,
          ws,
          joinedAt: Date.now(),
          connectedAt: Date.now(),
        });
        saveRoomsState();

        const standbyRec = centralDevicesById.get(room.ownerDeviceId);
        const standbySock = centralDeviceSockets.get(room.ownerDeviceId);
        // IMPORTANT: Do NOT send viewer list to parent/TV viewers
        safeSend(ws, {
          type: 'joined',
          status: 'approved',
          roomId: room.roomId,
          roomName: room.roomName,
          peerId,
          deviceId,
          role: approved.role,
          cameraOnline: Boolean(room.camera),
          cameraPeerId: room.camera?.id ?? null,
          cameraName: room.camera?.deviceName ?? null,
          standbyOnline: Boolean(standbySock && standbySock.ws?.readyState === WebSocket.OPEN),
          standbyState: standbyRec?.standbyState || 'OFFLINE',
          micActive: Boolean(standbyRec?.micActive),
          cameraActive: Boolean(standbyRec?.cameraActive),
        });

        if (room.camera) {
          safeSend(room.camera.ws, {
            type: 'parent-joined',
            parentPeerId: peerId,
            parentRole: approved.role,
            deviceId,
            deviceName,
            deviceType,
          });
        }
        notifyOwnerRoomDevices(room);
        return;
      }

      // New viewer: require explicit owner approval
      boundApproved = false;
      const existingPending = room.pendingRequests.get(deviceId);
      if (existingPending && existingPending.ws !== ws) {
        try {
          existingPending.ws.close(1000, 'Superseded by newer request');
        } catch {
          // ignore
        }
      }

      const pendingEntry = {
        deviceId,
        secretHash,
        role: requestedRole,
        deviceName,
        deviceType,
        peerId,
        ws,
        requestedAt: Date.now(),
        onApproved: () => {
          boundApproved = true;
        },
      };
      room.pendingRequests.set(deviceId, pendingEntry);

      safeSend(ws, {
        type: 'access-pending',
        status: 'pending',
        roomId: room.roomId,
        roomName: room.roomName,
        peerId,
        deviceId,
        role: requestedRole,
        message: 'Zahtev za pristup je poslat kameri. Čeka se odobrenje vlasnika sobe.',
      });

      if (room.camera) {
        safeSend(room.camera.ws, {
          type: 'access-request',
          request: {
            deviceId,
            deviceName,
            deviceType,
            role: requestedRole,
            requestedAt: pendingEntry.requestedAt,
          },
        });
        notifyOwnerRoomDevices(room);
      }
      return;
    }

    if (!boundRoomId || !boundPeerId || !boundRole) {
      safeSend(ws, { type: 'error', code: 'NOT_JOINED', message: 'Niste povezani sa sobom.' });
      return;
    }

    const room = roomsById.get(boundRoomId);
    if (!room) return;

    if (boundDeviceId && room.blockedDevices.has(boundDeviceId)) {
      safeSend(ws, { type: 'device-blocked', code: 'DEVICE_BLOCKED', message: 'Ovaj uređaj je blokiran.' });
      try {
        ws.close(4004, 'Blocked');
      } catch {
        // ignore
      }
      return;
    }

    // Strict guard: unapproved / pending viewers CANNOT perform any signaling, streaming, or control actions
    if (boundRole !== 'CAMERA' && !boundApproved) {
      safeSend(ws, {
        type: 'error',
        code: 'APPROVAL_REQUIRED',
        message: 'Pristup još nije odobren od strane vlasnika sobe.',
      });
      return;
    }

    room.lastActivity = Date.now();

    // WebRTC signaling forwarding
    if (msg.type === 'offer' || msg.type === 'answer' || msg.type === 'ice-candidate') {
      if (msg.type === 'offer' && boundRole !== 'CAMERA') {
        safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Samo kamera može inicirati video tok.' });
        return;
      }
      const payload = {
        type: msg.type,
        fromPeerId: boundPeerId,
        fromRole: boundRole,
        sdp: msg.sdp,
        candidate: msg.candidate,
      };
      if (boundRole === 'CAMERA') {
        if (msg.targetPeerId && room.parents.has(msg.targetPeerId)) {
          safeSend(room.parents.get(msg.targetPeerId).ws, payload);
        } else {
          for (const p of room.parents.values()) safeSend(p.ws, payload);
        }
      } else if (room.camera) {
        safeSend(room.camera.ws, payload);
      } else {
        const ownerStandby = centralDeviceSockets.get(room.ownerDeviceId);
        if (ownerStandby && ownerStandby.ws?.readyState === WebSocket.OPEN) {
          safeSend(ownerStandby.ws, payload);
        }
      }
      return;
    }

    // Telemetry & alerts: strictly CAMERA only
    if (msg.type === 'telemetry' || msg.type === 'alert' || msg.type === 'camera-status') {
      if (boundRole !== 'CAMERA') {
        safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Samo kamera uređaj može slati telemetriju.' });
        return;
      }
      for (const p of room.parents.values()) {
        safeSend(p.ws, { ...msg, fromPeerId: boundPeerId });
      }
      return;
    }

    // Request stream offer: allowed for approved PARENT_MOBILE, PARENT_TV, CAST_RECEIVER
    if (msg.type === 'request-offer') {
      if (boundRole === 'CAMERA') {
        safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Kamera ne može tražiti sopstveni prenos.' });
        return;
      }
      if (room.camera) {
        safeSend(room.camera.ws, {
          type: 'request-offer',
          fromPeerId: boundPeerId,
          fromRole: boundRole,
        });
      }
      return;
    }

    // Remote camera media controls (Night mode, Quality, Switch camera, Remote Monitor): STRICTLY PARENT_MOBILE only!
    if (msg.type === 'control') {
      if (boundRole !== 'PARENT_MOBILE') {
        safeSend(ws, {
          type: 'error',
          code: 'FORBIDDEN_ROLE',
          message: 'Ovaj uređaj ima samo dozvolu za gledanje i ne može menjati podešavanja kamere.',
        });
        return;
      }
      if (room.camera) {
        safeSend(room.camera.ws, {
          type: 'control',
          command: msg.command,
          enabled: msg.enabled,
          value: msg.value,
          muted: msg.muted,
          payload: msg.payload,
          fromPeerId: boundPeerId,
        });
      } else if (msg.command === 'REMOTE_MONITOR') {
        const ownerStandby = centralDeviceSockets.get(room.ownerDeviceId);
        if (ownerStandby && ownerStandby.ws?.readyState === WebSocket.OPEN) {
          const action = String(msg.value || '').trim().toLowerCase();
          safeSend(ownerStandby.ws, {
            type: 'remote-monitor-command',
            command: action,
            fromPeerId: boundPeerId,
            viewerRole: 'PARENT_MOBILE',
            roomId: room.roomId,
            roomName: room.roomName,
          });
        } else {
          safeSend(ws, {
            type: 'central-command-error',
            code: 'DEVICE_OFFLINE',
            message: 'Bebin telefon je trenutno offline ili nije u režimu pripravnosti.',
          });
        }
      }
      return;
    }

    // =========================================================================
    // ROOM-OWNER ONLY OPERATIONS (Strict backend enforcement: CAMERA owner only!)
    // PARENT_MOBILE, PARENT_TV, CAST_RECEIVER are strictly forbidden.
    // =========================================================================
    const isCameraOwner = boundRole === 'CAMERA' && boundDeviceId === room.ownerDeviceId;

    if (
      msg.type === 'list-room-devices' ||
      msg.type === 'list-trusted-devices' ||
      msg.type === 'approve-viewer' ||
      msg.type === 'reject-viewer' ||
      msg.type === 'revoke-device' ||
      msg.type === 'block-device' ||
      msg.type === 'unblock-device' ||
      msg.type === 'rename-room'
    ) {
      if (!isCameraOwner) {
        safeSend(ws, {
          type: 'error',
          code: 'FORBIDDEN_ROLE',
          message: 'Samo vlasnik kamere može upravljati sobom i uređajima.',
        });
        return;
      }

      if (msg.type === 'list-room-devices' || msg.type === 'list-trusted-devices') {
        safeSend(ws, buildOwnerRoomDevicesPayload(room));
        return;
      }

      if (msg.type === 'approve-viewer') {
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) promotePendingViewerToApproved(room, targetDeviceId);
        return;
      }

      if (msg.type === 'reject-viewer') {
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) rejectPendingViewer(room, targetDeviceId);
        return;
      }

      if (msg.type === 'revoke-device') {
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) revokeDeviceInRoom(room, targetDeviceId);
        return;
      }

      if (msg.type === 'block-device') {
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) blockDeviceInRoom(room, targetDeviceId);
        return;
      }

      if (msg.type === 'unblock-device') {
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) unblockDeviceInRoom(room, targetDeviceId);
        return;
      }

      if (msg.type === 'rename-room') {
        const newName = sanitizeRoomDisplayName(msg.newRoomName || '');
        const newKey = normalizeRoomKey(newName);
        if (newKey.length < 3) {
          safeSend(ws, {
            type: 'error',
            code: 'INVALID_ROOM',
            message: 'Naziv sobe mora imati najmanje 3 znaka.',
          });
          return;
        }
        const conflictId = roomKeyToId.get(newKey);
        if (conflictId && conflictId !== room.roomId) {
          safeSend(ws, {
            type: 'error',
            code: 'ROOM_NAME_TAKEN',
            message: 'Soba sa tim imenom već postoji. Izaberite drugo ime.',
          });
          return;
        }
        roomKeyToId.delete(room.roomKey);
        room.roomName = newName;
        room.roomKey = newKey;
        roomKeyToId.set(room.roomKey, room.roomId);
        saveRoomsState();

        const renameEvt = { type: 'room-renamed', roomId: room.roomId, roomName: room.roomName };
        safeSend(ws, renameEvt);
        for (const p of room.parents.values()) safeSend(p.ws, renameEvt);
        for (const reqPeer of room.pendingRequests.values()) safeSend(reqPeer.ws, renameEvt);
        notifyOwnerRoomDevices(room);
        return;
      }
    }

    if (msg.type === 'unpair') {
      if (isCameraOwner) {
        for (const p of room.parents.values()) {
          safeSend(p.ws, { type: 'room-closed', reason: 'Kamera je zatvorila sobu.' });
          try {
            p.ws.close(1000, 'Room closed');
          } catch {
            // ignore
          }
        }
        for (const reqPeer of room.pendingRequests.values()) {
          safeSend(reqPeer.ws, { type: 'room-closed', reason: 'Kamera je zatvorila sobu.' });
          try {
            reqPeer.ws.close(1000, 'Room closed');
          } catch {
            // ignore
          }
        }
        roomsById.delete(room.roomId);
        roomKeyToId.delete(room.roomKey);
        saveRoomsState();
      } else if (boundRole === 'PARENT_MOBILE' || boundRole === 'PARENT_TV') {
        room.parents.delete(boundPeerId);
        if (room.camera) {
          safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId, deviceId: boundDeviceId });
        } else {
          const ownerStandby = centralDeviceSockets.get(room.ownerDeviceId);
          if (ownerStandby && ownerStandby.ws?.readyState === WebSocket.OPEN) {
            safeSend(ownerStandby.ws, {
              type: 'remote-monitor-command',
              command: 'viewer-left',
              fromPeerId: boundPeerId,
              viewerRole: boundRole,
            });
          }
        }
        notifyOwnerRoomDevices(room);
      }
    }
  });

  ws.on('close', () => {
    if (boundAdminPeerId) {
      detachAdminSocket(boundAdminPeerId);
      boundAdminPeerId = null;
    }
    if (boundCentralDeviceId) {
      const closedDevId = boundCentralDeviceId;
      const currentEntry = centralDeviceSockets.get(closedDevId);
      if (currentEntry && currentEntry.ws === ws) {
        centralDeviceSockets.delete(closedDevId);
        const rec = centralDevicesById.get(closedDevId);
        if (rec) {
          rec.standbyState = 'OFFLINE';
          rec.micActive = false;
          rec.cameraActive = false;
          rec.lastActivity = Date.now();
          saveCentralDevicesState();
        }
        broadcastDeviceUpdateToAdmins(closedDevId);
        for (const r of roomsById.values()) {
          if (r.ownerDeviceId === closedDevId) {
            for (const p of r.parents.values()) {
              safeSend(p.ws, {
                type: 'standby-status',
                standbyOnline: false,
                standbyState: 'OFFLINE',
                micActive: false,
                cameraActive: false,
              });
            }
          }
        }
      }
      boundCentralDeviceId = null;
    }
    if (!boundRoomId) return;
    const room = roomsById.get(boundRoomId);
    if (!room) return;
    if (boundRole === 'CAMERA' && room.camera?.id === boundPeerId) {
      room.camera = null;
      for (const p of room.parents.values()) safeSend(p.ws, { type: 'camera-offline', cameraPeerId: boundPeerId });
      notifyOwnerRoomDevices(room);
      if (boundDeviceId && centralDevicesById.has(boundDeviceId)) {
        broadcastDeviceUpdateToAdmins(boundDeviceId);
      }
    } else {
      const wasOnlineParent = boundPeerId ? room.parents.delete(boundPeerId) : false;
      const pending = boundDeviceId ? room.pendingRequests.get(boundDeviceId) : null;
      let removedPending = false;
      if (pending && pending.ws === ws && boundDeviceId) {
        removedPending = room.pendingRequests.delete(boundDeviceId);
      }
      if (wasOnlineParent && boundApproved) {
        if (room.camera) {
          safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId, deviceId: boundDeviceId });
        } else {
          const ownerStandby = centralDeviceSockets.get(room.ownerDeviceId);
          if (ownerStandby && ownerStandby.ws?.readyState === WebSocket.OPEN) {
            safeSend(ownerStandby.ws, {
              type: 'remote-monitor-command',
              command: 'viewer-left',
              fromPeerId: boundPeerId,
              viewerRole: boundRole,
            });
          }
        }
      }
      if (wasOnlineParent || removedPending) {
        notifyOwnerRoomDevices(room);
      }
    }
  });

  const interval = setInterval(() => {
    if (!isAlive) {
      ws.terminate();
      clearInterval(interval);
      return;
    }
    isAlive = false;
    if (ws.readyState === WebSocket.OPEN) ws.ping();
  }, 20000);

  ws.on('close', () => clearInterval(interval));
});

function shutdown() {
  clearInterval(cleanupTimer);
  saveRoomsState();
  saveCentralDevicesState();
  wss.close(() => {
    server.close(() => process.exit(0));
  });
  setTimeout(() => process.exit(0), 5000);
}

process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

server.listen(PORT, HOST, () => {
  console.log(`MakiBaby Sleep Signaling listening on http://${HOST}:${PORT} (WS: /ws, Health: /health)`);
});
