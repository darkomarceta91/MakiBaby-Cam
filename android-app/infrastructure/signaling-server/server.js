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
const DEFAULT_STUN_SERVERS = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun1.l.google.com:19302' },
];

const roomsById = new Map(); // roomId -> room
const roomKeyToId = new Map(); // normalized roomKey -> roomId
const castSessions = new Map();

const DATA_DIR = process.env.DATA_DIR || path.join(__dirname, '.data');
const ADMIN_STATE_FILE = process.env.ADMIN_STATE_FILE || path.join(DATA_DIR, 'admin-pin.json');
const ROOMS_STATE_FILE = process.env.ROOMS_STATE_FILE || path.join(DATA_DIR, 'rooms-state.json');

function loadClaimedAdminPin() {
  try {
    if (!fs.existsSync(ADMIN_STATE_FILE)) return null;
    const raw = JSON.parse(fs.readFileSync(ADMIN_STATE_FILE, 'utf8'));
    if (typeof raw?.salt === 'string' && typeof raw?.hash === 'string') {
      return { salt: raw.salt, hash: raw.hash };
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

      if (body.castToken) {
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
          // Preflight diagnostics before room creation requires a valid device identity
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

  // Admin PIN lifecycle (first-run claim or env ADMIN_PIN)
  if (urlPath === '/api/admin/status' && req.method === 'GET') {
    const envConfigured = Boolean((process.env.ADMIN_PIN || '').trim());
    return sendJson(res, 200, {
      pinConfigured: envConfigured || Boolean(claimedAdminPinRecord),
      source: envConfigured ? 'env' : claimedAdminPinRecord ? 'claimed' : 'unclaimed',
    });
  }

  if (urlPath === '/api/admin/claim' && req.method === 'POST') {
    try {
      if ((process.env.ADMIN_PIN || '').trim() || claimedAdminPinRecord) {
        return sendJson(res, 409, { error: 'Administrator PIN je već podešen.' });
      }
      const body = await readJsonBody(req);
      const pin = String(body.pin || '').trim();
      if (pin.length < 4 || pin.length > 32) {
        return sendJson(res, 400, { error: 'PIN mora imati između 4 i 32 karaktera.' });
      }
      claimedAdminPinRecord = hashPinWithScrypt(pin);
      saveClaimedAdminPin(claimedAdminPinRecord);
      const token = signToken({ admin: true, exp: Date.now() + 4 * 3600 * 1000 });
      return sendJson(res, 200, { ok: true, token });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/admin/verify' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const pin = String(body.pin || '').trim();
      const envPin = (process.env.ADMIN_PIN || '').trim();
      let valid = false;
      if (envPin) {
        valid = timingSafeStrEqual(pin, envPin);
      } else if (claimedAdminPinRecord) {
        const check = hashPinWithScrypt(pin, claimedAdminPinRecord.salt);
        valid = timingSafeStrEqual(check.hash, claimedAdminPinRecord.hash);
      }
      if (!valid) {
        return sendJson(res, 401, { error: 'Pogrešan administrator PIN.' });
      }
      const token = signToken({ admin: true, exp: Date.now() + 4 * 3600 * 1000 });
      return sendJson(res, 200, { ok: true, token });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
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
  let isAlive = true;

  ws.on('pong', () => {
    isAlive = true;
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
      safeSend(ws, { type: 'pong', ts: Date.now() });
      return;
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

    // Remote camera media controls (Night mode, Quality, Switch camera): STRICTLY PARENT_MOBILE only!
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
        if (room.camera) safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId, deviceId: boundDeviceId });
        notifyOwnerRoomDevices(room);
      }
    }
  });

  ws.on('close', () => {
    if (!boundRoomId) return;
    const room = roomsById.get(boundRoomId);
    if (!room) return;
    if (boundRole === 'CAMERA' && room.camera?.id === boundPeerId) {
      room.camera = null;
      for (const p of room.parents.values()) safeSend(p.ws, { type: 'camera-offline', cameraPeerId: boundPeerId });
      notifyOwnerRoomDevices(room);
    } else {
      const wasOnlineParent = boundPeerId ? room.parents.delete(boundPeerId) : false;
      const pending = boundDeviceId ? room.pendingRequests.get(boundDeviceId) : null;
      let removedPending = false;
      if (pending && pending.ws === ws && boundDeviceId) {
        removedPending = room.pendingRequests.delete(boundDeviceId);
      }
      if (wasOnlineParent && boundApproved && room.camera) {
        safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId, deviceId: boundDeviceId });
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
