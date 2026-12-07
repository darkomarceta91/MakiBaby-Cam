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

interface TrustedDeviceRecord {
  deviceId: string;
  secretHash: string | null;
  role: DeviceRole;
  deviceName: string;
  pairedAt: number;
  lastSeen: number;
  revoked: boolean;
}

interface RoomPeer {
  id: string;
  deviceId: string;
  role: DeviceRole;
  deviceName: string;
  ws: WebSocket;
  joinedAt: number;
}

interface RoomState {
  roomCode: string;
  tokenHash: string;
  cameraPeer: RoomPeer | null;
  parentPeers: Map<string, RoomPeer>;
  trustedDevices: Map<string, TrustedDeviceRecord>;
  revokedDeviceIds: Set<string>;
  createdAt: number;
  lastActivity: number;
}

interface CastSessionRecord {
  roomCode: string;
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

const rooms = new Map<string, RoomState>();
const castSessions = new Map<string, CastSessionRecord>();
const ADMIN_STATE_FILE =
  process.env.ADMIN_STATE_FILE || path.join(__dirname, '.data', 'admin-pin.json');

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
    const dir = path.dirname(ADMIN_STATE_FILE);
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    fs.writeFileSync(ADMIN_STATE_FILE, JSON.stringify(rec), { mode: 0o600 });
  } catch {
    // Keep in-memory fallback if filesystem is read-only
  }
}

let claimedAdminPinRecord: { salt: string; hash: string } | null = loadClaimedAdminPin();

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

function safeSend(ws: WebSocket | undefined | null, payload: Record<string, unknown>) {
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

function getOrCreateRoom(roomCode: string, tokenHash: string): RoomState {
  let room = rooms.get(roomCode);
  if (!room) {
    room = {
      roomCode,
      tokenHash,
      cameraPeer: null,
      parentPeers: new Map(),
      trustedDevices: new Map(),
      revokedDeviceIds: new Set(),
      createdAt: Date.now(),
      lastActivity: Date.now(),
    };
    rooms.set(roomCode, room);
  }
  return room;
}

function listTrustedDevicesSummary(room: RoomState) {
  return Array.from(room.trustedDevices.values()).map((d) => ({
    deviceId: d.deviceId,
    deviceName: d.deviceName,
    role: d.role,
    pairedAt: d.pairedAt,
    lastSeen: d.lastSeen,
    revoked: d.revoked,
    online:
      room.cameraPeer?.deviceId === d.deviceId ||
      Array.from(room.parentPeers.values()).some((p) => p.deviceId === d.deviceId),
  }));
}

function broadcastTrustedDevices(room: RoomState) {
  const list = listTrustedDevicesSummary(room);
  if (room.cameraPeer) {
    safeSend(room.cameraPeer.ws, { type: 'trusted-devices', devices: list });
  }
  for (const p of room.parentPeers.values()) {
    if (p.role === 'PARENT_MOBILE') {
      safeSend(p.ws, { type: 'trusted-devices', devices: list });
    }
  }
}

function authorizeAndRegisterDevice(
  room: RoomState,
  params: {
    deviceId: string;
    deviceSecret: string;
    requestedRole: unknown;
    deviceName: string;
    capabilities?: { isTv?: boolean };
  }
): { ok: true; role: DeviceRole; device: TrustedDeviceRecord } | { ok: false; code: string; message: string } {
  const { deviceId, deviceSecret, requestedRole, deviceName, capabilities } = params;
  if (!deviceId || deviceId.length < 6) {
    return { ok: false, code: 'INVALID_DEVICE', message: 'Nedostaje identifikator uređaja.' };
  }
  if (room.revokedDeviceIds.has(deviceId)) {
    return {
      ok: false,
      code: 'DEVICE_REVOKED',
      message: 'Ovaj uređaj je uklonjen i nema više pristup kameri.',
    };
  }

  const normalizedRole = normalizeRole(requestedRole, capabilities);
  if (!normalizedRole || !VALID_ROLES.has(normalizedRole)) {
    return { ok: false, code: 'INVALID_ROLE', message: 'Nepoznata uloga uređaja.' };
  }

  const secretHash = deviceSecret ? hashSecret(deviceSecret) : null;
  const existing = room.trustedDevices.get(deviceId);

  if (existing) {
    if (existing.revoked) {
      return { ok: false, code: 'DEVICE_REVOKED', message: 'Pristup ovom uređaju je opozvan.' };
    }
    if (existing.secretHash && secretHash && existing.secretHash !== secretHash) {
      return { ok: false, code: 'DEVICE_IMPERSONATION', message: 'Neispravan potpis uređaja.' };
    }
    if (existing.role === 'PARENT_TV' && normalizedRole !== 'PARENT_TV') {
      return {
        ok: false,
        code: 'ROLE_ESCALATION_FORBIDDEN',
        message: 'TV uređaj može raditi isključivo u režimu roditeljskog pregleda.',
      };
    }
    if (existing.role !== normalizedRole) {
      return {
        ok: false,
        code: 'ROLE_MISMATCH',
        message:
          'Uloga ovog uređaja je zaključana. Uklonite uređaj pa ga ponovo uparite za drugu ulogu.',
      };
    }
    existing.lastSeen = Date.now();
    if (deviceName) existing.deviceName = deviceName.slice(0, 60);
    return { ok: true, role: existing.role, device: existing };
  }

  const record: TrustedDeviceRecord = {
    deviceId,
    secretHash,
    role: normalizedRole,
    deviceName: String(deviceName || normalizedRole).slice(0, 60),
    pairedAt: Date.now(),
    lastSeen: Date.now(),
    revoked: false,
  };
  room.trustedDevices.set(deviceId, record);
  return { ok: true, role: record.role, device: record };
}

function revokeDeviceInRoom(room: RoomState, targetDeviceId: string) {
  room.revokedDeviceIds.add(targetDeviceId);
  const rec = room.trustedDevices.get(targetDeviceId);
  if (rec) rec.revoked = true;

  for (const [pid, parent] of room.parentPeers.entries()) {
    if (parent.deviceId === targetDeviceId) {
      safeSend(parent.ws, {
        type: 'device-revoked',
        message: 'Roditelj je uklonio pristup ovom uređaju.',
      });
      try {
        parent.ws.close(4003, 'Device revoked');
      } catch {
        // ignore
      }
      room.parentPeers.delete(pid);
      safeSend(room.cameraPeer?.ws, { type: 'parent-left', parentPeerId: pid });
    }
  }

  if (room.cameraPeer && room.cameraPeer.deviceId === targetDeviceId) {
    safeSend(room.cameraPeer.ws, {
      type: 'device-revoked',
      message: 'Pristup ovom kamera uređaju je uklonjen.',
    });
    try {
      room.cameraPeer.ws.close(4003, 'Device revoked');
    } catch {
      // ignore
    }
    room.cameraPeer = null;
  }

  for (const [tokenId, cs] of castSessions.entries()) {
    if (cs.roomCode === room.roomCode && cs.issuedByDeviceId === targetDeviceId) {
      castSessions.delete(tokenId);
    }
  }

  broadcastTrustedDevices(room);
}

function cleanupStaleRooms() {
  const now = Date.now();
  const maxIdleMs = 1000 * 60 * 60 * 6;
  for (const [code, room] of rooms.entries()) {
    const noPeers = !room.cameraPeer && room.parentPeers.size === 0;
    if (noPeers && now - room.lastActivity > maxIdleMs) {
      rooms.delete(code);
    }
  }
  for (const [cid, cs] of castSessions.entries()) {
    if (now > cs.exp) castSessions.delete(cid);
  }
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
      rooms: rooms.size,
      turnConfigured: isTurnConfigured(),
      castConfigured: Boolean((process.env.CAST_RECEIVER_APP_ID || '').trim()),
      uptimeSec: Math.round(process.uptime()),
      timestamp: Date.now(),
    });
  });

  app.get('/api/health', (_req, res) => {
    res.json({
      status: 'ok',
      activeRooms: rooms.size,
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
        authorized = true;
      }
    } else {
      const roomCode = String(body.roomCode || '').trim().toUpperCase();
      const authToken = String(body.authToken || '').trim();
      const deviceId = String(body.deviceId || '').trim();
      if (roomCode.length >= 4 && authToken.length >= 8) {
        const room = rooms.get(roomCode);
        if (!room) {
          authorized = true;
        } else if (room.tokenHash === hashSecret(authToken) && !room.revokedDeviceIds.has(deviceId)) {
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
    const roomCode = String(body.roomCode || '').trim().toUpperCase();
    const authToken = String(body.authToken || '').trim();
    const deviceId = String(body.deviceId || '').trim();
    const deviceSecret = String(body.deviceSecret || '').trim();
    const deviceName = String(body.deviceName || '').trim();
    const capabilities = body.capabilities || {};

    if (roomCode.length < 4 || authToken.length < 8) {
      res.status(400).json({ error: 'Nedostaje kod sobe ili sigurnosni ključ.' });
      return;
    }

    const tokenHash = hashSecret(authToken);
    const room = getOrCreateRoom(roomCode, tokenHash);
    if (room.tokenHash !== tokenHash) {
      res.status(403).json({ error: 'Neispravan sigurnosni ključ za ovu sobu.' });
      return;
    }

    const reg = authorizeAndRegisterDevice(room, {
      deviceId,
      deviceSecret,
      requestedRole: body.role,
      deviceName,
      capabilities,
    });
    if (!reg.ok) {
      res.status(403).json({ error: reg.message, code: reg.code });
      return;
    }

    broadcastTrustedDevices(room);
    res.json({
      ok: true,
      role: reg.role,
      trustedDevices: reg.role === 'PARENT_TV' ? [] : listTrustedDevicesSummary(room),
    });
  });

  app.post('/api/devices/revoke', (req, res) => {
    const body = req.body || {};
    const roomCode = String(body.roomCode || '').trim().toUpperCase();
    const authToken = String(body.authToken || '').trim();
    const actorDeviceId = String(body.actorDeviceId || '').trim();
    const actorSecret = String(body.actorSecret || '').trim();
    const targetDeviceId = String(body.targetDeviceId || '').trim();

    const room = rooms.get(roomCode);
    if (!room || room.tokenHash !== hashSecret(authToken)) {
      res.status(403).json({ error: 'Pristup nije odobren.' });
      return;
    }
    const actor = room.trustedDevices.get(actorDeviceId);
    if (!actor || actor.revoked || (actor.secretHash && actor.secretHash !== hashSecret(actorSecret))) {
      res.status(403).json({ error: 'Uređaj nije autentifikovan.' });
      return;
    }
    if (actor.role !== 'PARENT_MOBILE' && actor.role !== 'CAMERA') {
      res.status(403).json({ error: 'TV uređaj ne može uklanjati druge uređaje.' });
      return;
    }
    revokeDeviceInRoom(room, targetDeviceId);
    res.json({ ok: true, trustedDevices: listTrustedDevicesSummary(room) });
  });

  app.post('/api/cast/session', (req, res) => {
    const body = req.body || {};
    const roomCode = String(body.roomCode || '').trim().toUpperCase();
    const authToken = String(body.authToken || '').trim();
    const actorDeviceId = String(body.actorDeviceId || '').trim();

    const room = rooms.get(roomCode);
    if (!room || room.tokenHash !== hashSecret(authToken)) {
      res.status(403).json({ error: 'Neovlašćen zahtev za Cast sesiju.' });
      return;
    }
    const actor = room.trustedDevices.get(actorDeviceId);
    if (!actor || actor.revoked || actor.role !== 'PARENT_MOBILE') {
      res.status(403).json({ error: 'Samo roditeljski telefon može pokrenuti Google Cast.' });
      return;
    }

    const castSessionId = crypto.randomUUID();
    const exp = Date.now() + 30 * 60 * 1000;
    const castToken = signToken({
      castSessionId,
      roomCode,
      role: 'CAST_RECEIVER',
      issuedByDeviceId: actorDeviceId,
      exp,
    });
    castSessions.set(castSessionId, { roomCode, issuedByDeviceId: actorDeviceId, exp });
    const base = getBaseUrlFromReq(req);
    const signalingWsUrl = base.replace(/^https:/i, 'wss:').replace(/^http:/i, 'ws:') + '/ws';

    res.json({
      castToken,
      castSessionId,
      roomCode,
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
      activeRooms: rooms.size,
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

  // Protected developer endpoints for Android Studio source & ZIP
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

  // Serve Google Cast Custom Web Receiver on /cast-receiver/
  const castDir = path.join(__dirname, 'cast-receiver');
  if (fs.existsSync(castDir)) {
    app.use('/cast-receiver', express.static(castDir));
  }

  const server = http.createServer(app);
  const wss = new WebSocketServer({ server, path: '/ws' });

  wss.on('connection', (ws) => {
    let boundRoomCode: string | null = null;
    let boundPeerId: string | null = null;
    let boundDeviceId: string | null = null;
    let boundRole: DeviceRole | null = null;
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
        let roomCode = String(msg.roomCode || '').trim().toUpperCase();
        const authToken = String(msg.authToken || '').trim();
        const castToken = String(msg.castToken || '').trim();
        const peerId = String(msg.peerId || crypto.randomUUID());
        const deviceId = String(msg.deviceId || peerId).trim();
        const deviceSecret = String(msg.deviceSecret || '').trim();
        const capabilities =
          msg.capabilities && typeof msg.capabilities === 'object'
            ? (msg.capabilities as { isTv?: boolean })
            : {};
        let deviceName = String(msg.deviceName || 'MakiBaby uređaj').slice(0, 60);

        let room: RoomState | undefined;
        let verifiedRole: DeviceRole;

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
          roomCode = String(claims.roomCode || '');
          room = rooms.get(roomCode);
          if (!room) {
            safeSend(ws, {
              type: 'error',
              code: 'ROOM_NOT_FOUND',
              message: 'Kamera trenutno nije povezana.',
            });
            return;
          }
          verifiedRole = 'CAST_RECEIVER';
          deviceName = 'TV (Google Cast)';
        } else {
          if (!roomCode || roomCode.length < 4 || !authToken || authToken.length < 8) {
            safeSend(ws, {
              type: 'error',
              code: 'INVALID_JOIN',
              message: 'Nedostaje kod sobe ili sigurnosni ključ.',
            });
            return;
          }

          const tokenHash = hashSecret(authToken);
          room = getOrCreateRoom(roomCode, tokenHash);

          if (room.tokenHash !== tokenHash) {
            const hasActivePeers = Boolean(room.cameraPeer) || room.parentPeers.size > 0;
            const reqNorm = normalizeRole(msg.role, capabilities);
            if (reqNorm === 'CAMERA' && !hasActivePeers) {
              room.tokenHash = tokenHash;
            } else {
              safeSend(ws, {
                type: 'error',
                code: 'UNAUTHORIZED',
                message: 'Neispravan sigurnosni ključ za ovu sobu.',
              });
              return;
            }
          }

          const authRes = authorizeAndRegisterDevice(room, {
            deviceId,
            deviceSecret,
            requestedRole: msg.role,
            deviceName,
            capabilities,
          });
          if (!authRes.ok) {
            safeSend(ws, { type: 'error', code: authRes.code, message: authRes.message });
            return;
          }
          verifiedRole = authRes.role;
        }

        room.lastActivity = Date.now();
        boundRoomCode = roomCode;
        boundPeerId = peerId;
        boundDeviceId = deviceId;
        boundRole = verifiedRole;

        const peer: RoomPeer = {
          id: peerId,
          deviceId,
          role: verifiedRole,
          deviceName,
          ws,
          joinedAt: Date.now(),
        };

        if (verifiedRole === 'CAMERA') {
          if (room.cameraPeer && room.cameraPeer.id !== peerId) {
            safeSend(room.cameraPeer.ws, {
              type: 'session-replaced',
              message: 'Druga sesija kamere je preuzela ovu sobu.',
            });
          }
          room.cameraPeer = peer;

          const activeParents = Array.from(room.parentPeers.values()).map((p) => ({
            peerId: p.id,
            deviceId: p.deviceId,
            deviceName: p.deviceName,
            role: p.role,
          }));

          safeSend(ws, {
            type: 'joined',
            roomCode,
            peerId,
            deviceId,
            role: verifiedRole,
            parents: activeParents,
            trustedDevices: listTrustedDevicesSummary(room),
          });

          for (const parent of room.parentPeers.values()) {
            safeSend(parent.ws, {
              type: 'camera-online',
              cameraPeerId: peerId,
              deviceName,
            });
          }
        } else {
          room.parentPeers.set(peerId, peer);
          safeSend(ws, {
            type: 'joined',
            roomCode,
            peerId,
            deviceId,
            role: verifiedRole,
            cameraOnline: Boolean(room.cameraPeer),
            cameraPeerId: room.cameraPeer?.id ?? null,
            cameraName: room.cameraPeer?.deviceName ?? null,
            trustedDevices: verifiedRole === 'PARENT_MOBILE' ? listTrustedDevicesSummary(room) : [],
          });

          if (room.cameraPeer) {
            safeSend(room.cameraPeer.ws, {
              type: 'parent-joined',
              parentPeerId: peerId,
              parentRole: verifiedRole,
              deviceName,
            });
          }
        }
        broadcastTrustedDevices(room);
        return;
      }

      if (!boundRoomCode || !boundPeerId || !boundRole) {
        safeSend(ws, { type: 'error', code: 'NOT_JOINED', message: 'Niste povezani sa sobom.' });
        return;
      }

      const room = rooms.get(boundRoomCode);
      if (!room) return;
      if (boundDeviceId && room.revokedDeviceIds.has(boundDeviceId)) {
        safeSend(ws, { type: 'device-revoked', message: 'Pristup ovom uređaju je uklonjen.' });
        ws.close(4003, 'Revoked');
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
          if (targetPeerId) {
            const target = room.parentPeers.get(targetPeerId);
            safeSend(target?.ws, payload);
          } else {
            for (const p of room.parentPeers.values()) {
              safeSend(p.ws, payload);
            }
          }
        } else {
          safeSend(room.cameraPeer?.ws, payload);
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
        for (const p of room.parentPeers.values()) {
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
        safeSend(room.cameraPeer?.ws, {
          type: 'request-offer',
          fromPeerId: boundPeerId,
          fromRole: boundRole,
        });
        return;
      }

      // Strictly enforce PARENT_MOBILE for privileged camera controls (TV & Cast blocked!)
      if (type === 'control') {
        if (boundRole !== 'PARENT_MOBILE') {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'Ovaj uređaj ima samo dozvolu za gledanje i ne može menjati podešavanja kamere.',
          });
          return;
        }
        safeSend(room.cameraPeer?.ws, {
          type: 'control',
          command: msg.command,
          enabled: msg.enabled,
          value: msg.value,
          muted: msg.muted,
          fromPeerId: boundPeerId,
        });
        return;
      }

      if (type === 'list-trusted-devices') {
        if (boundRole !== 'PARENT_MOBILE' && boundRole !== 'CAMERA') {
          safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Nedovoljne dozvole.' });
          return;
        }
        safeSend(ws, { type: 'trusted-devices', devices: listTrustedDevicesSummary(room) });
        return;
      }

      if (type === 'revoke-device') {
        if (boundRole !== 'PARENT_MOBILE' && boundRole !== 'CAMERA') {
          safeSend(ws, {
            type: 'error',
            code: 'FORBIDDEN_ROLE',
            message: 'TV uređaj ne može uklanjati druge uređaje.',
          });
          return;
        }
        const targetDeviceId = String(msg.targetDeviceId || '').trim();
        if (targetDeviceId) {
          revokeDeviceInRoom(room, targetDeviceId);
        }
        return;
      }

      if (type === 'unpair') {
        if (boundRole === 'CAMERA') {
          for (const p of room.parentPeers.values()) {
            safeSend(p.ws, { type: 'room-closed', reason: 'Kamera je uklonila uparene uređaje.' });
          }
          rooms.delete(boundRoomCode);
        } else if (boundRole === 'PARENT_MOBILE' || boundRole === 'PARENT_TV') {
          room.parentPeers.delete(boundPeerId);
          safeSend(room.cameraPeer?.ws, { type: 'parent-left', parentPeerId: boundPeerId });
          broadcastTrustedDevices(room);
        }
      }
    });

    ws.on('close', () => {
      if (!boundRoomCode || !boundPeerId || !boundRole) return;
      const room = rooms.get(boundRoomCode);
      if (!room) return;

      if (boundRole === 'CAMERA' && room.cameraPeer?.id === boundPeerId) {
        room.cameraPeer = null;
        for (const p of room.parentPeers.values()) {
          safeSend(p.ws, { type: 'camera-offline', cameraPeerId: boundPeerId });
        }
      } else {
        room.parentPeers.delete(boundPeerId);
        safeSend(room.cameraPeer?.ws, { type: 'parent-left', parentPeerId: boundPeerId });
      }
      broadcastTrustedDevices(room);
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
