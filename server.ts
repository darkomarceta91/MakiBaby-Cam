import 'dotenv/config';
import express from 'express';
import http from 'http';
import path from 'path';
import fs from 'fs';
import crypto from 'crypto';
import { fileURLToPath } from 'url';
import { WebSocketServer, WebSocket } from 'ws';
import JSZip from 'jszip';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT || 3000);
const IS_PROD = process.env.NODE_ENV === 'production';
const SESSION_SIGNING_SECRET =
  process.env.SESSION_SIGNING_SECRET || crypto.randomBytes(32).toString('hex');

type DeviceRole = 'CAMERA' | 'PARENT_MOBILE' | 'PARENT_TV' | 'CAST_RECEIVER';

interface ApprovedDeviceRecord {
  deviceId: string;
  secretHash: string | null;
  role: DeviceRole;
  deviceName: string;
  deviceType: string;
  approvedAt: number;
  lastSeen: number;
}

interface BlockedDeviceRecord {
  deviceId: string;
  role: DeviceRole;
  deviceName: string;
  deviceType: string;
  blockedAt: number;
}

interface PendingRequestRecord {
  deviceId: string;
  secretHash: string;
  role: DeviceRole;
  deviceName: string;
  deviceType: string;
  peerId: string;
  ws: WebSocket;
  requestedAt: number;
  onApproved: () => void;
}

interface RoomPeer {
  id: string;
  deviceId: string;
  deviceName: string;
  deviceType: string;
  role: DeviceRole;
  ws: WebSocket;
  joinedAt: number;
  connectedAt: number;
}

interface RoomState {
  roomId: string;
  roomName: string;
  roomKey: string;
  ownerDeviceId: string;
  ownerSecretHash: string;
  ownerDeviceName: string;
  camera: RoomPeer | null;
  parents: Map<string, RoomPeer>;
  pendingRequests: Map<string, PendingRequestRecord>;
  approvedDevices: Map<string, ApprovedDeviceRecord>;
  blockedDevices: Map<string, BlockedDeviceRecord>;
  createdAt: number;
  lastActivity: number;
}

interface CastSessionRecord {
  roomId: string;
  roomName: string;
  issuedByDeviceId: string;
  exp: number;
}

const VALID_ROLES = new Set<DeviceRole>([
  'CAMERA',
  'PARENT_MOBILE',
  'PARENT_TV',
  'CAST_RECEIVER',
]);

const DEFAULT_STUN_SERVERS = [
  { urls: 'stun:stun.l.google.com:19302' },
  { urls: 'stun:stun1.l.google.com:19302' },
];

const roomsById = new Map<string, RoomState>();
const roomKeyToId = new Map<string, string>();
const castSessions = new Map<string, CastSessionRecord>();

const DATA_DIR = process.env.DATA_DIR || path.join(__dirname, '.data');
const ADMIN_STATE_FILE = process.env.ADMIN_STATE_FILE || path.join(DATA_DIR, 'admin-pin.json');
const ROOMS_STATE_FILE = process.env.ROOMS_STATE_FILE || path.join(DATA_DIR, 'rooms-state.json');

function loadClaimedAdminPin(): { salt: string; hash: string } | null {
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

function saveClaimedAdminPin(rec: { salt: string; hash: string }): void {
  try {
    fs.mkdirSync(path.dirname(ADMIN_STATE_FILE), { recursive: true, mode: 0o700 });
    fs.writeFileSync(ADMIN_STATE_FILE, JSON.stringify(rec), { mode: 0o600 });
  } catch {
    // Keep in-memory fallback if filesystem is read-only
  }
}

let claimedAdminPinRecord: { salt: string; hash: string } | null = loadClaimedAdminPin();

function normalizeRoomKey(name: unknown): string {
  return String(name || '')
    .trim()
    .replace(/\s+/g, ' ')
    .toUpperCase();
}

function sanitizeRoomDisplayName(name: unknown): string {
  return String(name || '')
    .trim()
    .replace(/\s+/g, ' ')
    .slice(0, 48);
}

function normalizeDeviceType(
  rawType: unknown,
  role: DeviceRole | null,
  capabilities?: { isTv?: boolean }
): string {
  const upper = String(rawType || '').trim().toUpperCase();
  if (upper) return upper.slice(0, 32);
  if (role === 'CAST_RECEIVER') return 'CAST_RECEIVER';
  if (role === 'PARENT_TV' || capabilities?.isTv === true) return 'ANDROID_TV';
  if (role === 'CAMERA') return 'CAMERA_DEVICE';
  return 'ANDROID_PHONE';
}

function loadRoomsState(): void {
  try {
    if (!fs.existsSync(ROOMS_STATE_FILE)) return;
    const raw = JSON.parse(fs.readFileSync(ROOMS_STATE_FILE, 'utf8'));
    if (!Array.isArray(raw?.rooms)) return;

    for (const r of raw.rooms) {
      if (!r?.roomId || !r?.roomName || !r?.ownerDeviceId || !r?.ownerSecretHash) continue;
      const roomKey = normalizeRoomKey(r.roomName);
      if (!roomKey) continue;

      const approvedDevices = new Map<string, ApprovedDeviceRecord>();
      if (Array.isArray(r.approvedDevices)) {
        for (const d of r.approvedDevices) {
          if (d?.deviceId) {
            approvedDevices.set(d.deviceId, {
              deviceId: d.deviceId,
              secretHash: d.secretHash || null,
              role: (d.role as DeviceRole) || 'PARENT_MOBILE',
              deviceName: String(d.deviceName || 'Uređaj').slice(0, 60),
              deviceType: String(d.deviceType || 'ANDROID_PHONE').slice(0, 32),
              approvedAt: Number(d.approvedAt || Date.now()),
              lastSeen: Number(d.lastSeen || Date.now()),
            });
          }
        }
      }

      const blockedDevices = new Map<string, BlockedDeviceRecord>();
      if (Array.isArray(r.blockedDevices)) {
        for (const b of r.blockedDevices) {
          if (b?.deviceId) {
            blockedDevices.set(b.deviceId, {
              deviceId: b.deviceId,
              role: (b.role as DeviceRole) || 'PARENT_MOBILE',
              deviceName: String(b.deviceName || 'Blokirani uređaj').slice(0, 60),
              deviceType: String(b.deviceType || 'ANDROID_PHONE').slice(0, 32),
              blockedAt: Number(b.blockedAt || Date.now()),
            });
          }
        }
      }

      const room: RoomState = {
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

function saveRoomsState(): void {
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

function hashSecret(val: string): string {
  return crypto.createHash('sha256').update(val).digest('hex');
}

function timingSafeStrEqual(a: string, b: string): boolean {
  const bufA = Buffer.from(a);
  const bufB = Buffer.from(b);
  if (bufA.length !== bufB.length) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function hashPinWithScrypt(pin: string, saltHex?: string): { salt: string; hash: string } {
  const salt = saltHex || crypto.randomBytes(16).toString('hex');
  const hash = crypto.scryptSync(pin, salt, 64).toString('hex');
  return { salt, hash };
}

function signToken(payload: Record<string, unknown>): string {
  const encoded = Buffer.from(JSON.stringify(payload)).toString('base64url');
  const sig = crypto
    .createHmac('sha256', SESSION_SIGNING_SECRET)
    .update(encoded)
    .digest('base64url');
  return `${encoded}.${sig}`;
}

function verifySignedToken(token: string): Record<string, unknown> | null {
  if (!token || !token.includes('.')) return null;
  const [encoded, sig] = token.split('.');
  const expectedSig = crypto
    .createHmac('sha256', SESSION_SIGNING_SECRET)
    .update(encoded)
    .digest('base64url');
  if (!timingSafeStrEqual(sig, expectedSig)) return null;
  try {
    const data = JSON.parse(Buffer.from(encoded, 'base64url').toString('utf8')) as Record<
      string,
      unknown
    >;
    if (typeof data.exp === 'number' && Date.now() > data.exp) return null;
    return data;
  } catch {
    return null;
  }
}

function normalizeRole(
  rawRole: unknown,
  capabilities?: { isTv?: boolean }
): DeviceRole | null {
  const upper = String(rawRole || '').trim().toUpperCase();
  if (capabilities?.isTv === true || upper === 'PARENT_TV' || upper === 'TV') {
    return 'PARENT_TV';
  }
  if (upper === 'CAMERA') return 'CAMERA';
  if (upper === 'PARENT' || upper === 'PARENT_MOBILE') return 'PARENT_MOBILE';
  if (upper === 'CAST_RECEIVER') return 'CAST_RECEIVER';
  return null;
}

function safeSend(ws: WebSocket | undefined | null, payload: Record<string, unknown>): void {
  if (!ws || ws.readyState !== WebSocket.OPEN) return;
  try {
    ws.send(JSON.stringify(payload));
  } catch {
    // Ignore transient closed socket write
  }
}

function isTurnConfigured(): boolean {
  return Boolean(
    (process.env.METERED_APP_DOMAIN && process.env.METERED_API_KEY) ||
      (process.env.COTURN_HOST && process.env.COTURN_SECRET)
  );
}

async function fetchShortLivedIceServers() {
  const meteredDomainRaw = (process.env.METERED_APP_DOMAIN || '').trim();
  const meteredKey = (process.env.METERED_API_KEY || '').trim();

  if (meteredDomainRaw && meteredKey && /^[a-zA-Z0-9.-]+$/.test(meteredDomainRaw)) {
    const domain = meteredDomainRaw.includes('.')
      ? meteredDomainRaw
      : `${meteredDomainRaw}.metered.live`;
    const url = `https://${domain}/api/v1/turn/credentials?apiKey=${encodeURIComponent(meteredKey)}`;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 7000);
    try {
      const resp = await fetch(url, { signal: controller.signal });
      clearTimeout(timer);
      if (resp.ok) {
        const list = (await resp.json()) as unknown[];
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

function findRoom(params: { roomId?: unknown; roomName?: unknown; roomCode?: unknown }): RoomState | null {
  const id = String(params.roomId || '').trim();
  if (id && roomsById.has(id)) {
    return roomsById.get(id) || null;
  }
  const key = normalizeRoomKey(params.roomName || params.roomCode || '');
  if (key && roomKeyToId.has(key)) {
    const mappedId = roomKeyToId.get(key);
    return mappedId ? roomsById.get(mappedId) || null : null;
  }
  return null;
}

function buildOwnerRoomDevicesPayload(room: RoomState) {
  const activeParentByDeviceId = new Map<string, RoomPeer>();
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

// Strictly send room management & viewer state to CAMERA owner ONLY
function notifyOwnerRoomDevices(room: RoomState): void {
  if (room.camera && room.camera.deviceId === room.ownerDeviceId) {
    safeSend(room.camera.ws, buildOwnerRoomDevicesPayload(room));
  }
}

function disconnectActivePeersForDevice(
  room: RoomState,
  targetDeviceId: string,
  message: string,
  wsCloseCode: number,
  eventType: 'device-revoked' | 'device-blocked'
): void {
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
        safeSend(room.camera.ws, {
          type: 'parent-left',
          parentPeerId: pid,
          deviceId: targetDeviceId,
        });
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

function revokeDeviceInRoom(room: RoomState, targetDeviceId: string): boolean {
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

function blockDeviceInRoom(room: RoomState, targetDeviceId: string): boolean {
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

function unblockDeviceInRoom(room: RoomState, targetDeviceId: string): boolean {
  if (!targetDeviceId) return false;
  const removed = room.blockedDevices.delete(targetDeviceId);
  if (removed) {
    saveRoomsState();
    notifyOwnerRoomDevices(room);
  }
  return removed;
}

function promotePendingViewerToApproved(
  room: RoomState,
  targetDeviceId: string
): ApprovedDeviceRecord | null {
  const pending = room.pendingRequests.get(targetDeviceId);
  if (!pending) return null;

  const approvedRecord: ApprovedDeviceRecord = {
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
    for (const [pid, existingPeer] of room.parents.entries()) {
      if (existingPeer.deviceId === pending.deviceId) {
        room.parents.delete(pid);
      }
    }

    const peer: RoomPeer = {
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
    pending.onApproved();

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

function rejectPendingViewer(room: RoomState, targetDeviceId: string): boolean {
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

function cleanupStaleRooms(): void {
  const now = Date.now();
  const maxIdleMs = 1000 * 60 * 60 * 24;
  let changed = false;
  for (const [rid, room] of roomsById.entries()) {
    const noPeers = !room.camera && room.parents.size === 0 && room.pendingRequests.size === 0;
    const noAccessLists = room.approvedDevices.size === 0 && room.blockedDevices.size === 0;
    if (noPeers && noAccessLists && now - room.lastActivity > maxIdleMs) {
      roomsById.delete(rid);
      roomKeyToId.delete(room.roomKey);
      changed = true;
    }
  }
  for (const [cid, cs] of castSessions.entries()) {
    if (now > cs.exp) castSessions.delete(cid);
  }
  if (changed) saveRoomsState();
}
setInterval(cleanupStaleRooms, 1000 * 60 * 10);

function collectAndroidFiles(
  dir: string,
  baseDir: string
): Array<{ path: string; content: string; isBinary: boolean }> {
  if (!fs.existsSync(dir)) return [];
  const entries = fs.readdirSync(dir, { withFileTypes: true });
  const results: Array<{ path: string; content: string; isBinary: boolean }> = [];

  for (const entry of entries) {
    if (
      entry.name.startsWith('.gradle') ||
      entry.name === 'build' ||
      entry.name === 'node_modules'
    ) {
      continue;
    }
    const fullPath = path.join(dir, entry.name);
    const relPath = path.relative(baseDir, fullPath).replace(/\\/g, '/');
    if (entry.isDirectory()) {
      results.push(...collectAndroidFiles(fullPath, baseDir));
    } else {
      const ext = path.extname(entry.name).toLowerCase();
      const isBinary = ['.png', '.jpg', '.jpeg', '.webp', '.keystore', '.jar'].includes(ext);
      if (isBinary) {
        results.push({
          path: relPath,
          content: fs.readFileSync(fullPath).toString('base64'),
          isBinary: true,
        });
      } else {
        results.push({
          path: relPath,
          content: fs.readFileSync(fullPath, 'utf-8'),
          isBinary: false,
        });
      }
    }
  }
  return results.sort((a, b) => a.path.localeCompare(b.path));
}

function getBaseUrlFromReq(req: express.Request): string {
  const configured = (
    process.env.PUBLIC_BACKEND_URL ||
    process.env.RENDER_EXTERNAL_URL ||
    process.env.APP_URL ||
    ''
  )
    .trim()
    .replace(/\/+$/, '');
  if (configured) return configured;
  const proto = String(req.headers['x-forwarded-proto'] || req.protocol || 'https')
    .split(',')[0]
    .trim();
  const host = String(req.headers['x-forwarded-host'] || req.headers.host || `127.0.0.1:${PORT}`)
    .split(',')[0]
    .trim();
  return `${proto}://${host}`;
}

function requireAdminBearer(req: express.Request, res: express.Response, next: express.NextFunction) {
  const auth = String(req.headers.authorization || '');
  const token = auth.startsWith('Bearer ') ? auth.slice(7).trim() : '';
  const claims = verifySignedToken(token);
  if (!claims || claims.admin !== true) {
    res.status(401).json({ error: 'Potrebna je administratorska prijava.' });
    return;
  }
  next();
}

async function startServer() {
  const app = express();
  app.use(express.json());

  app.get('/health', (_req, res) => {
    res.json({
      status: 'ok',
      service: 'makibaby-sleep-signaling',
      rooms: roomsById.size,
      turnConfigured: isTurnConfigured(),
      castConfigured: Boolean((process.env.CAST_RECEIVER_APP_ID || '').trim()),
      uptimeSec: Math.round(process.uptime()),
      timestamp: Date.now(),
    });
  });

  app.get('/api/health', (_req, res) => {
    res.json({
      status: 'ok',
      activeRooms: roomsById.size,
      turnConfigured: isTurnConfigured(),
      castConfigured: Boolean((process.env.CAST_RECEIVER_APP_ID || '').trim()),
      timestamp: Date.now(),
    });
  });

  app.get('/api/config', (req, res) => {
    const base = getBaseUrlFromReq(req);
    const castAppId = (process.env.CAST_RECEIVER_APP_ID || '').trim();
    const signalingWsUrl = base.replace(/^https:/i, 'wss:').replace(/^http:/i, 'ws:') + '/ws';
    res.json({
      signalingWsUrl,
      apiBaseUrl: base,
      iceEndpoint: `${base}/api/ice-credentials`,
      castAppId,
      castEnabled: Boolean(castAppId),
      castReceiverUrl: `${base}/cast-receiver/`,
      turnConfigured: isTurnConfigured(),
      minSupportedVersionCode: 1,
      serverTime: Date.now(),
    });
  });

  app.post('/api/ice-credentials', async (req, res) => {
    const body = req.body || {};
    let authorized = false;

    if (typeof body.castToken === 'string' && body.castToken) {
      const claims = verifySignedToken(body.castToken);
      if (
        claims &&
        claims.role === 'CAST_RECEIVER' &&
        typeof claims.castSessionId === 'string' &&
        castSessions.has(claims.castSessionId)
      ) {
        const room = typeof claims.roomId === 'string' ? roomsById.get(claims.roomId) : null;
        const castDeviceId = `cast-${claims.castSessionId}`;
        if (
          !room ||
          (!room.blockedDevices.has(String(claims.issuedByDeviceId || '')) &&
            !room.blockedDevices.has(castDeviceId))
        ) {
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
      res.status(403).json({ error: 'Neovlašćen zahtev za TURN kredencijale.' });
      return;
    }

    const ice = await fetchShortLivedIceServers();
    res.json(ice);
  });

  app.post('/api/devices/register', (req, res) => {
    const body = req.body || {};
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
      res.status(400).json({ error: 'Nepoznata uloga uređaja.' });
      return;
    }
    if (deviceId.length < 6 || deviceSecret.length < 8) {
      res.status(400).json({ error: 'Nedostaje identifikator ili potpis uređaja.' });
      return;
    }
    if (roomKey.length < 3 && !roomId) {
      res.status(400).json({ error: 'Unesite naziv sobe (najmanje 3 znaka).' });
      return;
    }

    const secretHash = hashSecret(deviceSecret);
    let room = findRoom({ roomId, roomName });

    if (requestedRole === 'CAMERA') {
      if (room) {
        if (room.ownerDeviceId !== deviceId || !timingSafeStrEqual(room.ownerSecretHash, secretHash)) {
          res.status(403).json({
            error: 'Soba sa tim imenom već pripada drugom uređaju.',
            code: 'ROOM_NAME_TAKEN',
          });
          return;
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
      res.json({
        ok: true,
        role: 'CAMERA',
        status: 'owner',
        roomId: room.roomId,
        roomName: room.roomName,
      });
      return;
    }

    if (!room) {
      res.status(404).json({
        error: 'Soba nije pronađena. Proverite naziv sobe ili pokrenite kameru u bebinoj sobi.',
        code: 'ROOM_NOT_FOUND',
      });
      return;
    }

    if (room.blockedDevices.has(deviceId)) {
      res.status(403).json({
        error: 'Ovaj uređaj je blokiran od strane vlasnika sobe.',
        code: 'DEVICE_BLOCKED',
      });
      return;
    }

    const approved = room.approvedDevices.get(deviceId);
    if (approved) {
      if (approved.secretHash && !timingSafeStrEqual(approved.secretHash, secretHash)) {
        res.status(403).json({ error: 'Neispravan potpis uređaja.', code: 'DEVICE_IMPERSONATION' });
        return;
      }
      if (approved.role === 'PARENT_TV' && requestedRole !== 'PARENT_TV') {
        res.status(403).json({
          error: 'TV uređaj može raditi isključivo u režimu roditeljskog pregleda.',
          code: 'ROLE_ESCALATION_FORBIDDEN',
        });
        return;
      }
      if (approved.role !== requestedRole) {
        res.status(403).json({ error: 'Uloga ovog uređaja je zaključana.', code: 'ROLE_MISMATCH' });
        return;
      }
      approved.lastSeen = Date.now();
      if (deviceName) approved.deviceName = deviceName;
      approved.deviceType = deviceType;
      saveRoomsState();
      res.json({
        ok: true,
        role: approved.role,
        status: 'approved',
        roomId: room.roomId,
        roomName: room.roomName,
      });
      return;
    }

    res.json({
      ok: true,
      role: requestedRole,
      status: 'pending',
      roomId: room.roomId,
      roomName: room.roomName,
    });
  });

  app.post('/api/devices/revoke', (req, res) => {
    const body = req.body || {};
    const actorDeviceId = String(body.actorDeviceId || '').trim();
    const actorSecret = String(body.actorSecret || '').trim();
    const targetDeviceId = String(body.targetDeviceId || '').trim();

    const room = findRoom({
      roomId: body.roomId,
      roomName: body.roomName,
      roomCode: body.roomCode,
    });
    if (!room) {
      res.status(404).json({ error: 'Soba nije pronađena.' });
      return;
    }
    if (
      room.ownerDeviceId !== actorDeviceId ||
      !actorSecret ||
      !timingSafeStrEqual(room.ownerSecretHash, hashSecret(actorSecret))
    ) {
      res.status(403).json({ error: 'Samo vlasnik kamere može upravljati uređajima.' });
      return;
    }
    revokeDeviceInRoom(room, targetDeviceId);
    res.json({ ok: true });
  });

  app.post('/api/cast/session', (req, res) => {
    const body = req.body || {};
    const actorDeviceId = String(body.actorDeviceId || '').trim();
    const actorSecret = String(body.actorSecret || '').trim();

    const room = findRoom({
      roomId: body.roomId,
      roomName: body.roomName,
      roomCode: body.roomCode,
    });
    if (!room) {
      res.status(404).json({ error: 'Soba nije pronađena.' });
      return;
    }
    if (room.blockedDevices.has(actorDeviceId)) {
      res.status(403).json({ error: 'Ovaj uređaj je blokiran.' });
      return;
    }
    const actor = room.approvedDevices.get(actorDeviceId);
    if (
      !actor ||
      actor.role !== 'PARENT_MOBILE' ||
      (actor.secretHash &&
        (!actorSecret || !timingSafeStrEqual(actor.secretHash, hashSecret(actorSecret))))
    ) {
      res.status(403).json({ error: 'Samo odobreni roditeljski telefon može pokrenuti Google Cast.' });
      return;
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
    const base = getBaseUrlFromReq(req);
    const signalingWsUrl = base.replace(/^https:/i, 'wss:').replace(/^http:/i, 'ws:') + '/ws';

    res.json({
      castToken,
      castSessionId,
      roomId: room.roomId,
      roomCode: room.roomName,
      roomName: room.roomName,
      signalingWsUrl,
      iceEndpoint: `${base}/api/ice-credentials`,
      expiresAt: exp,
    });
  });

  // Admin PIN lifecycle (first-run claim or env ADMIN_PIN)
  app.get('/api/admin/status', (_req, res) => {
    const envConfigured = Boolean((process.env.ADMIN_PIN || '').trim());
    res.json({
      pinConfigured: envConfigured || Boolean(claimedAdminPinRecord),
      source: envConfigured ? 'env' : claimedAdminPinRecord ? 'claimed' : 'unclaimed',
    });
  });

  app.post('/api/admin/claim', (req, res) => {
    if ((process.env.ADMIN_PIN || '').trim() || claimedAdminPinRecord) {
      res.status(409).json({ error: 'Administrator PIN je već podešen.' });
      return;
    }
    const pin = String(req.body?.pin || '').trim();
    if (pin.length < 4 || pin.length > 32) {
      res.status(400).json({ error: 'PIN mora imati između 4 i 32 karaktera.' });
      return;
    }
    claimedAdminPinRecord = hashPinWithScrypt(pin);
    saveClaimedAdminPin(claimedAdminPinRecord);
    const token = signToken({ admin: true, exp: Date.now() + 4 * 3600 * 1000 });
    res.json({ ok: true, token });
  });

  app.post('/api/admin/verify', (req, res) => {
    const pin = String(req.body?.pin || '').trim();
    const envPin = (process.env.ADMIN_PIN || '').trim();
    let valid = false;
    if (envPin) {
      valid = timingSafeStrEqual(pin, envPin);
    } else if (claimedAdminPinRecord) {
      const check = hashPinWithScrypt(pin, claimedAdminPinRecord.salt);
      valid = timingSafeStrEqual(check.hash, claimedAdminPinRecord.hash);
    }
    if (!valid) {
      res.status(401).json({ error: 'Pogrešan administrator PIN.' });
      return;
    }
    const token = signToken({ admin: true, exp: Date.now() + 4 * 3600 * 1000 });
    res.json({ ok: true, token });
  });

  app.get('/api/admin/diagnostics', requireAdminBearer, (_req, res) => {
    res.json({
      activeRooms: roomsById.size,
      castSessions: castSessions.size,
      turnConfigured: isTurnConfigured(),
      turnMode: process.env.METERED_API_KEY
        ? 'Metered Open Relay (ephemeral)'
        : process.env.COTURN_SECRET
          ? 'Self-hosted Coturn (ephemeral)'
          : 'STUN only (TURN env nisu podešene)',
      castConfigured: Boolean((process.env.CAST_RECEIVER_APP_ID || '').trim()),
      uptimeSec: Math.round(process.uptime()),
    });
  });

  app.get('/api/android-files', requireAdminBearer, (_req, res) => {
    const androidDir = path.join(__dirname, 'android-app');
    const files = collectAndroidFiles(androidDir, androidDir).filter((f) => !f.isBinary);
    res.json({ files });
  });

  app.get('/api/android-project.zip', requireAdminBearer, async (_req, res) => {
    try {
      const androidDir = path.join(__dirname, 'android-app');
      if (!fs.existsSync(androidDir)) {
        res.status(404).json({ error: 'Android project directory not found' });
        return;
      }
      const zip = new JSZip();
      const rootFolder = zip.folder('MakiBabySleep-Android');
      const files = collectAndroidFiles(androidDir, androidDir);

      for (const file of files) {
        if (file.isBinary) {
          rootFolder?.file(file.path, file.content, { base64: true });
        } else {
          rootFolder?.file(file.path, file.content);
        }
      }

      const imagesDir = path.join(__dirname, 'src', 'assets', 'images');
      if (fs.existsSync(imagesDir)) {
        const imgs = fs.readdirSync(imagesDir).filter((name) => name.startsWith('makibaby_app_icon'));
        if (imgs.length > 0) {
          const iconBytes = fs.readFileSync(path.join(imagesDir, imgs[0]));
          rootFolder?.file('app/src/main/res/drawable-nodpi/makibaby_icon_preview.jpg', iconBytes);
        }
      }

      const buffer = await zip.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE' });
      res.setHeader('Content-Type', 'application/zip');
      res.setHeader('Content-Disposition', 'attachment; filename="MakiBabySleep-Android.zip"');
      res.send(buffer);
    } catch {
      res.status(500).json({ error: 'Failed to package Android project ZIP' });
    }
  });

  const castDir = path.join(__dirname, 'cast-receiver');
  if (fs.existsSync(castDir)) {
    app.use('/cast-receiver', express.static(castDir));
  }

  const server = http.createServer(app);
  const wss = new WebSocketServer({ server, path: '/ws' });

  wss.on('connection', (ws) => {
    let boundRoomId: string | null = null;
    let boundPeerId: string | null = null;
    let boundDeviceId: string | null = null;
    let boundRole: DeviceRole | null = null;
    let boundApproved = false;
    let isAlive = true;

    ws.on('pong', () => {
      isAlive = true;
    });

    ws.on('message', (raw) => {
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(raw.toString());
      } catch {
        safeSend(ws, {
          type: 'error',
          code: 'INVALID_JSON',
          message: 'Neispravan format poruke.',
        });
        return;
      }

      const type = String(msg.type || '');

      if (type === 'ping') {
        safeSend(ws, { type: 'pong', ts: Date.now() });
        return;
      }

      if (type === 'join') {
        const castToken = String(msg.castToken || '').trim();
        const peerId = String(msg.peerId || crypto.randomUUID());
        const deviceId = String(msg.deviceId || '').trim();
        const deviceSecret = String(msg.deviceSecret || '').trim();
        const capabilities =
          msg.capabilities && typeof msg.capabilities === 'object'
            ? (msg.capabilities as { isTv?: boolean })
            : {};
        const deviceName = String(msg.deviceName || 'MakiBaby uređaj').trim().slice(0, 60) || 'MakiBaby uređaj';

        if (castToken) {
          const claims = verifySignedToken(castToken);
          const castSessionId = typeof claims?.castSessionId === 'string' ? claims.castSessionId : '';
          if (!claims || claims.role !== 'CAST_RECEIVER' || !castSessions.has(castSessionId)) {
            safeSend(ws, {
              type: 'error',
              code: 'UNAUTHORIZED',
              message: 'Cast sesija je istekla ili nije važeća.',
            });
            return;
          }
          const room = typeof claims.roomId === 'string' ? roomsById.get(claims.roomId) : undefined;
          const castDeviceId = `cast-${castSessionId}`;
          if (
            !room ||
            room.blockedDevices.has(String(claims.issuedByDeviceId || '')) ||
            room.blockedDevices.has(castDeviceId)
          ) {
            safeSend(ws, {
              type: 'error',
              code: 'ROOM_NOT_FOUND',
              message: 'Kamera trenutno nije povezana.',
            });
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
            connectedAt: Date.now(),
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
            safeSend(ws, { type: 'error', code: 'ROLE_MISMATCH', message: 'Uloga ovog uređaja je zaključana.' });
            return;
          }

          approved.lastSeen = Date.now();
          if (deviceName) approved.deviceName = deviceName;
          approved.deviceType = deviceType;
          boundApproved = true;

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

        boundApproved = false;
        const existingPending = room.pendingRequests.get(deviceId);
        if (existingPending && existingPending.ws !== ws) {
          try {
            existingPending.ws.close(1000, 'Superseded by newer request');
          } catch {
            // ignore
          }
        }

        const pendingEntry: PendingRequestRecord = {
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

      if (boundRole !== 'CAMERA' && !boundApproved) {
        safeSend(ws, {
          type: 'error',
          code: 'APPROVAL_REQUIRED',
          message: 'Pristup još nije odobren od strane vlasnika sobe.',
        });
        return;
      }

      room.lastActivity = Date.now();

      if (type === 'offer' || type === 'answer' || type === 'ice-candidate') {
        if (type === 'offer' && boundRole !== 'CAMERA') {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'Samo kamera može inicirati video tok.',
          });
          return;
        }
        const targetPeerId = typeof msg.targetPeerId === 'string' ? msg.targetPeerId : null;
        const payload = {
          type,
          fromPeerId: boundPeerId,
          fromRole: boundRole,
          sdp: msg.sdp,
          candidate: msg.candidate,
        };

        if (boundRole === 'CAMERA') {
          if (targetPeerId && room.parents.has(targetPeerId)) {
            safeSend(room.parents.get(targetPeerId)?.ws, payload);
          } else {
            for (const p of room.parents.values()) {
              safeSend(p.ws, payload);
            }
          }
        } else {
          safeSend(room.camera?.ws, payload);
        }
        return;
      }

      if (type === 'telemetry' || type === 'alert' || type === 'camera-status') {
        if (boundRole !== 'CAMERA') {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'Samo kamera uređaj može slati telemetriju.',
          });
          return;
        }
        for (const p of room.parents.values()) {
          safeSend(p.ws, {
            ...msg,
            fromPeerId: boundPeerId,
          });
        }
        return;
      }

      if (type === 'request-offer') {
        if (boundRole === 'CAMERA') {
          safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Nedozvoljena akcija.' });
          return;
        }
        safeSend(room.camera?.ws, {
          type: 'request-offer',
          fromPeerId: boundPeerId,
          fromRole: boundRole,
        });
        return;
      }

      if (type === 'control') {
        if (boundRole !== 'PARENT_MOBILE') {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'Ovaj uređaj ima samo dozvolu za gledanje i ne može menjati podešavanja kamere.',
          });
          return;
        }
        safeSend(room.camera?.ws, {
          type: 'control',
          command: msg.command,
          enabled: msg.enabled,
          value: msg.value,
          muted: msg.muted,
          payload: msg.payload,
          fromPeerId: boundPeerId,
        });
        return;
      }

      const isCameraOwner = boundRole === 'CAMERA' && boundDeviceId === room.ownerDeviceId;

      if (
        type === 'list-room-devices' ||
        type === 'list-trusted-devices' ||
        type === 'approve-viewer' ||
        type === 'reject-viewer' ||
        type === 'revoke-device' ||
        type === 'block-device' ||
        type === 'unblock-device' ||
        type === 'rename-room'
      ) {
        if (!isCameraOwner) {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'Samo vlasnik kamere može upravljati sobom i uređajima.',
          });
          return;
        }

        if (type === 'list-room-devices' || type === 'list-trusted-devices') {
          safeSend(ws, buildOwnerRoomDevicesPayload(room));
          return;
        }

        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (type === 'approve-viewer' && targetDeviceId) {
          promotePendingViewerToApproved(room, targetDeviceId);
          return;
        }
        if (type === 'reject-viewer' && targetDeviceId) {
          rejectPendingViewer(room, targetDeviceId);
          return;
        }
        if (type === 'revoke-device' && targetDeviceId) {
          revokeDeviceInRoom(room, targetDeviceId);
          return;
        }
        if (type === 'block-device' && targetDeviceId) {
          blockDeviceInRoom(room, targetDeviceId);
          return;
        }
        if (type === 'unblock-device' && targetDeviceId) {
          unblockDeviceInRoom(room, targetDeviceId);
          return;
        }

        if (type === 'rename-room') {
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

      if (type === 'unpair') {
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
          safeSend(room.camera?.ws, {
            type: 'parent-left',
            parentPeerId: boundPeerId,
            deviceId: boundDeviceId,
          });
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
        for (const p of room.parents.values()) {
          safeSend(p.ws, { type: 'camera-offline', cameraPeerId: boundPeerId });
        }
        notifyOwnerRoomDevices(room);
      } else {
        const wasOnlineParent = boundPeerId ? room.parents.delete(boundPeerId) : false;
        const pending = boundDeviceId ? room.pendingRequests.get(boundDeviceId) : null;
        let removedPending = false;
        if (pending && pending.ws === ws && boundDeviceId) {
          removedPending = room.pendingRequests.delete(boundDeviceId);
        }
        if (wasOnlineParent && boundApproved && room.camera) {
          safeSend(room.camera.ws, {
            type: 'parent-left',
            parentPeerId: boundPeerId,
            deviceId: boundDeviceId,
          });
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
      if (ws.readyState === WebSocket.OPEN) {
        ws.ping();
      }
    }, 25000);

    ws.on('close', () => clearInterval(interval));
  });

  if (IS_PROD) {
    const distPath = path.join(__dirname, 'dist');
    app.use(express.static(distPath));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distPath, 'index.html'));
    });
  } else {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  }

  server.listen(PORT, '0.0.0.0', () => {
    console.log(`MakiBaby Sleep server listening on http://0.0.0.0:${PORT}`);
  });
}

startServer();
