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

const rooms = new Map();
const castSessions = new Map();
const ADMIN_STATE_FILE = process.env.ADMIN_STATE_FILE || path.join(__dirname, '.data', 'admin-pin.json');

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

let claimedAdminPinRecord = loadClaimedAdminPin(); // { salt, hash }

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

function getOrCreateRoom(roomCode, tokenHash, allowCreate = true) {
  let room = rooms.get(roomCode);
  if (!room && allowCreate) {
    room = {
      roomCode,
      tokenHash,
      camera: null,
      parents: new Map(), // peerId -> { id, deviceId, deviceName, role, ws, joinedAt }
      trustedDevices: new Map(), // deviceId -> { deviceId, secretHash, role, deviceName, pairedAt, lastSeen, revoked }
      revokedDeviceIds: new Set(),
      createdAt: Date.now(),
      lastActivity: Date.now(),
    };
    rooms.set(roomCode, room);
  }
  return room;
}

function listTrustedDevicesSummary(room) {
  return Array.from(room.trustedDevices.values()).map((d) => ({
    deviceId: d.deviceId,
    deviceName: d.deviceName,
    role: d.role,
    pairedAt: d.pairedAt,
    lastSeen: d.lastSeen,
    revoked: d.revoked,
    online:
      (room.camera?.deviceId === d.deviceId) ||
      Array.from(room.parents.values()).some((p) => p.deviceId === d.deviceId),
  }));
}

function broadcastTrustedDevices(room) {
  const list = listTrustedDevicesSummary(room);
  if (room.camera) {
    safeSend(room.camera.ws, { type: 'trusted-devices', devices: list });
  }
  for (const p of room.parents.values()) {
    if (p.role === 'PARENT_MOBILE') {
      safeSend(p.ws, { type: 'trusted-devices', devices: list });
    }
  }
}

function authorizeAndRegisterDevice(room, { deviceId, deviceSecret, requestedRole, deviceName, capabilities }) {
  if (!deviceId || deviceId.length < 6) {
    return { ok: false, code: 'INVALID_DEVICE', message: 'Nedostaje identifikator uređaja.' };
  }
  if (room.revokedDeviceIds.has(deviceId)) {
    return { ok: false, code: 'DEVICE_REVOKED', message: 'Ovaj uređaj je uklonjen i nema više pristup kameri.' };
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
    // Strict security invariant: TV device can NEVER escalate to CAMERA or PARENT_MOBILE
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
        message: 'Uloga ovog uređaja je zaključana. Uklonite uređaj pa ga ponovo uparite za drugu ulogu.',
      };
    }
    existing.lastSeen = Date.now();
    if (deviceName) existing.deviceName = deviceName.slice(0, 60);
    return { ok: true, role: existing.role, device: existing };
  }

  const record = {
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

function revokeDeviceInRoom(room, targetDeviceId) {
  room.revokedDeviceIds.add(targetDeviceId);
  const rec = room.trustedDevices.get(targetDeviceId);
  if (rec) rec.revoked = true;

  for (const [pid, parent] of room.parents.entries()) {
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
      room.parents.delete(pid);
      if (room.camera) {
        safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: pid });
      }
    }
  }

  if (room.camera && room.camera.deviceId === targetDeviceId) {
    safeSend(room.camera.ws, {
      type: 'device-revoked',
      message: 'Pristup ovom kamera uređaju je uklonjen.',
    });
    try {
      room.camera.ws.close(4003, 'Device revoked');
    } catch {
      // ignore
    }
    room.camera = null;
  }

  for (const [tokenId, cs] of castSessions.entries()) {
    if (cs.roomCode === room.roomCode && cs.issuedByDeviceId === targetDeviceId) {
      castSessions.delete(tokenId);
    }
  }

  broadcastTrustedDevices(room);
}

// Serve static Google Cast Web Receiver if bundled next to server or in ../../cast-receiver
function resolveCastReceiverDir() {
  const candidates = [
    path.join(__dirname, 'cast-receiver'),
    path.resolve(__dirname, '../../../cast-receiver'),
  ];
  return candidates.find((p) => fs.existsSync(path.join(p, 'index.html'))) || null;
}

const cleanupTimer = setInterval(() => {
  const now = Date.now();
  for (const [code, room] of rooms.entries()) {
    if (!room.camera && room.parents.size === 0 && now - room.lastActivity > 6 * 3600 * 1000) {
      rooms.delete(code);
    }
  }
  for (const [cid, cs] of castSessions.entries()) {
    if (now > cs.exp) castSessions.delete(cid);
  }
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
        rooms: rooms.size,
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
          authorized = true;
        }
      } else {
        const roomCode = String(body.roomCode || '').trim().toUpperCase();
        const authToken = String(body.authToken || '').trim();
        const deviceId = String(body.deviceId || '').trim();
        if (roomCode.length >= 4 && authToken.length >= 8) {
          const room = rooms.get(roomCode);
          if (!room) {
            authorized = true; // Initial room join pre-flight
          } else if (room.tokenHash === hashSecret(authToken) && !room.revokedDeviceIds.has(deviceId)) {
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
      const roomCode = String(body.roomCode || '').trim().toUpperCase();
      const authToken = String(body.authToken || '').trim();
      const deviceId = String(body.deviceId || '').trim();
      const deviceSecret = String(body.deviceSecret || '').trim();
      const deviceName = String(body.deviceName || '').trim();
      const capabilities = body.capabilities || {};

      if (roomCode.length < 4 || authToken.length < 8) {
        return sendJson(res, 400, { error: 'Nedostaje kod sobe ili sigurnosni token.' });
      }
      const tokenHash = hashSecret(authToken);
      const room = getOrCreateRoom(roomCode, tokenHash, true);
      if (room.tokenHash !== tokenHash) {
        return sendJson(res, 403, { error: 'Neispravan sigurnosni token za ovu sobu.' });
      }
      const reg = authorizeAndRegisterDevice(room, {
        deviceId,
        deviceSecret,
        requestedRole: body.role,
        deviceName,
        capabilities,
      });
      if (!reg.ok) {
        return sendJson(res, 403, { error: reg.message, code: reg.code });
      }
      broadcastTrustedDevices(room);
      return sendJson(res, 200, {
        ok: true,
        role: reg.role,
        trustedDevices: reg.role === 'PARENT_TV' ? [] : listTrustedDevicesSummary(room),
      });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev za registraciju.' });
    }
  }

  if (urlPath === '/api/devices/revoke' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const roomCode = String(body.roomCode || '').trim().toUpperCase();
      const authToken = String(body.authToken || '').trim();
      const actorDeviceId = String(body.actorDeviceId || '').trim();
      const actorSecret = String(body.actorSecret || '').trim();
      const targetDeviceId = String(body.targetDeviceId || '').trim();

      const room = rooms.get(roomCode);
      if (!room || room.tokenHash !== hashSecret(authToken)) {
        return sendJson(res, 403, { error: 'Pristup nije odobren.' });
      }
      const actor = room.trustedDevices.get(actorDeviceId);
      if (!actor || actor.revoked || (actor.secretHash && actor.secretHash !== hashSecret(actorSecret))) {
        return sendJson(res, 403, { error: 'Uređaj nije autentifikovan.' });
      }
      if (actor.role !== 'PARENT_MOBILE' && actor.role !== 'CAMERA') {
        return sendJson(res, 403, { error: 'TV uređaj ne može upravljati drugim uređajima.' });
      }
      revokeDeviceInRoom(room, targetDeviceId);
      return sendJson(res, 200, { ok: true, trustedDevices: listTrustedDevicesSummary(room) });
    } catch {
      return sendJson(res, 400, { error: 'Neispravan zahtev.' });
    }
  }

  if (urlPath === '/api/cast/session' && req.method === 'POST') {
    try {
      const body = await readJsonBody(req);
      const roomCode = String(body.roomCode || '').trim().toUpperCase();
      const authToken = String(body.authToken || '').trim();
      const actorDeviceId = String(body.actorDeviceId || '').trim();
      const room = rooms.get(roomCode);
      if (!room || room.tokenHash !== hashSecret(authToken)) {
        return sendJson(res, 403, { error: 'Neovlašćen zahtev za Cast sesiju.' });
      }
      const actor = room.trustedDevices.get(actorDeviceId);
      if (!actor || actor.revoked || actor.role !== 'PARENT_MOBILE') {
        return sendJson(res, 403, { error: 'Samo roditeljski telefon može pokrenuti Google Cast.' });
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
      const base = getBaseUrl(req);
      return sendJson(res, 200, {
        castToken,
        castSessionId,
        roomCode,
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

  // Google Cast Web Receiver static hosting (/cast-receiver/*)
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
  let boundRoom = null;
  let boundPeerId = null;
  let boundDeviceId = null;
  let boundRole = null;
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
      let roomCode = String(msg.roomCode || '').trim().toUpperCase();
      const authToken = String(msg.authToken || '').trim();
      const castToken = String(msg.castToken || '').trim();
      const peerId = String(msg.peerId || crypto.randomUUID());
      const deviceId = String(msg.deviceId || peerId).trim();
      const deviceSecret = String(msg.deviceSecret || '').trim();
      const capabilities = msg.capabilities && typeof msg.capabilities === 'object' ? msg.capabilities : {};
      let deviceName = String(msg.deviceName || 'MakiBaby uređaj').slice(0, 60);

      let room = null;
      let verifiedRole = null;

      if (castToken) {
        const claims = verifySignedToken(castToken);
        if (!claims || claims.role !== 'CAST_RECEIVER' || !castSessions.has(claims.castSessionId)) {
          safeSend(ws, { type: 'error', code: 'UNAUTHORIZED', message: 'Cast sesija je istekla ili nije važeća.' });
          return;
        }
        roomCode = claims.roomCode;
        room = rooms.get(roomCode);
        if (!room) {
          safeSend(ws, { type: 'error', code: 'ROOM_NOT_FOUND', message: 'Kamera trenutno nije povezana.' });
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
        room = getOrCreateRoom(roomCode, tokenHash, true);

        if (room.tokenHash !== tokenHash) {
          const hasPeers = Boolean(room.camera) || room.parents.size > 0;
          const requestedNorm = normalizeRole(msg.role, capabilities);
          if (requestedNorm === 'CAMERA' && !hasPeers) {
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
      boundRoom = roomCode;
      boundPeerId = peerId;
      boundDeviceId = deviceId;
      boundRole = verifiedRole;

      if (verifiedRole === 'CAMERA') {
        if (room.camera && room.camera.id !== peerId) {
          safeSend(room.camera.ws, {
            type: 'session-replaced',
            message: 'Druga kamera sesija je preuzela ovu sobu.',
          });
        }
        room.camera = { id: peerId, deviceId, deviceName, role: 'CAMERA', ws, joinedAt: Date.now() };
        safeSend(ws, {
          type: 'joined',
          roomCode,
          peerId,
          deviceId,
          role: verifiedRole,
          parents: Array.from(room.parents.values()).map((p) => ({
            peerId: p.id,
            deviceId: p.deviceId,
            deviceName: p.deviceName,
            role: p.role,
          })),
          trustedDevices: listTrustedDevicesSummary(room),
        });
        for (const p of room.parents.values()) {
          safeSend(p.ws, { type: 'camera-online', cameraPeerId: peerId, deviceName });
        }
      } else {
        room.parents.set(peerId, {
          id: peerId,
          deviceId,
          deviceName,
          role: verifiedRole,
          ws,
          joinedAt: Date.now(),
        });
        safeSend(ws, {
          type: 'joined',
          roomCode,
          peerId,
          deviceId,
          role: verifiedRole,
          cameraOnline: Boolean(room.camera),
          cameraPeerId: room.camera?.id ?? null,
          cameraName: room.camera?.deviceName ?? null,
          trustedDevices: verifiedRole === 'PARENT_MOBILE' ? listTrustedDevicesSummary(room) : [],
        });
        if (room.camera) {
          safeSend(room.camera.ws, {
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

    if (!boundRoom || !boundPeerId || !boundRole) {
      safeSend(ws, { type: 'error', code: 'NOT_JOINED', message: 'Niste povezani sa sobom.' });
      return;
    }
    const room = rooms.get(boundRoom);
    if (!room) return;
    if (boundDeviceId && room.revokedDeviceIds.has(boundDeviceId)) {
      safeSend(ws, { type: 'device-revoked', message: 'Pristup ovom uređaju je uklonjen.' });
      ws.close(4003, 'Revoked');
      return;
    }
    room.lastActivity = Date.now();

    // WebRTC signaling forwarding with strict role validation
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

    // Request stream offer: allowed for PARENT_MOBILE, PARENT_TV, CAST_RECEIVER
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

    // Privileged camera commands: STRICTLY PARENT_MOBILE only! PARENT_TV & CAST_RECEIVER rejected.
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
          fromPeerId: boundPeerId,
        });
      }
      return;
    }

    // List or revoke trusted devices: STRICTLY CAMERA or PARENT_MOBILE (never PARENT_TV / CAST_RECEIVER)
    if (msg.type === 'list-trusted-devices') {
      if (boundRole !== 'PARENT_MOBILE' && boundRole !== 'CAMERA') {
        safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'Nedovoljne dozvole.' });
        return;
      }
      safeSend(ws, { type: 'trusted-devices', devices: listTrustedDevicesSummary(room) });
      return;
    }

    if (msg.type === 'revoke-device') {
      if (boundRole !== 'PARENT_MOBILE' && boundRole !== 'CAMERA') {
        safeSend(ws, { type: 'error', code: 'FORBIDDEN_ROLE', message: 'TV uređaj ne može uklanjati druge uređaje.' });
        return;
      }
      const targetDeviceId = String(msg.targetDeviceId || '').trim();
      if (targetDeviceId) {
        revokeDeviceInRoom(room, targetDeviceId);
      }
      return;
    }

    if (msg.type === 'unpair') {
      if (boundRole === 'CAMERA') {
        for (const p of room.parents.values()) {
          safeSend(p.ws, { type: 'room-closed', reason: 'Kamera je uklonila uparene uređaje.' });
        }
        rooms.delete(boundRoom);
      } else if (boundRole === 'PARENT_MOBILE' || boundRole === 'PARENT_TV') {
        room.parents.delete(boundPeerId);
        if (room.camera) safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId });
        broadcastTrustedDevices(room);
      }
    }
  });

  ws.on('close', () => {
    if (!boundRoom) return;
    const room = rooms.get(boundRoom);
    if (!room) return;
    if (boundRole === 'CAMERA' && room.camera?.id === boundPeerId) {
      room.camera = null;
      for (const p of room.parents.values()) safeSend(p.ws, { type: 'camera-offline', cameraPeerId: boundPeerId });
    } else {
      room.parents.delete(boundPeerId);
      if (room.camera) safeSend(room.camera.ws, { type: 'parent-left', parentPeerId: boundPeerId });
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
    if (ws.readyState === WebSocket.OPEN) ws.ping();
  }, 20000);

  ws.on('close', () => clearInterval(interval));
});

function shutdown() {
  clearInterval(cleanupTimer);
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
