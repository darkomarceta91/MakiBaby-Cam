import { MonitorSettings } from '../types/monitor';
import { detectBrowserNetworkLabel } from './storage';
import { getWebSocketUrl } from './webrtc';

export type DiagnosticStatus = 'PASS' | 'WARN' | 'FAIL';

export interface DiagnosticCheckItem {
  id: string;
  title: string;
  status: DiagnosticStatus;
  detail: string;
}

export interface WebDiagnosticReport {
  items: DiagnosticCheckItem[];
  readyForWifi: boolean;
  readyForCellular: boolean;
  testedAt: number;
}

function testWebSocketPing(wsUrl: string): Promise<{ ok: boolean; detail: string }> {
  return new Promise((resolve) => {
    const start = Date.now();
    let settled = false;
    let ws: WebSocket;
    try {
      ws = new WebSocket(wsUrl);
    } catch {
      resolve({ ok: false, detail: `Neispravan WebSocket URL: ${wsUrl}` });
      return;
    }

    const timer = window.setTimeout(() => {
      if (!settled) {
        settled = true;
        try {
          ws.close();
        } catch {
          // ignore
        }
        resolve({ ok: false, detail: `Isteklo je vreme čekanja za ${wsUrl}` });
      }
    }, 35000);

    ws.onopen = () => {
      ws.send(JSON.stringify({ type: 'ping' }));
    };

    ws.onmessage = (e) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      const rtt = Date.now() - start;
      const isPong = String(e.data || '').includes('pong');
      ws.close();
      resolve({
        ok: true,
        detail: isPong
          ? `Signalni server (${wsUrl}) je dostupan i odgovorio je za ${rtt} ms.`
          : `Veza sa signalnim serverom uspostavljena (${rtt} ms).`,
      });
    };

    ws.onerror = () => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve({
        ok: false,
        detail: `Neuspešno povezivanje na ${wsUrl}. Proverite URL, port 443 i TLS sertifikat.`,
      });
    };
  });
}

function testIceGathering(
  iceServer: RTCIceServer,
  relayOnly: boolean,
  expectedType: 'srflx' | 'relay'
): Promise<boolean> {
  return new Promise((resolve) => {
    let settled = false;
    let pc: RTCPeerConnection;
    try {
      pc = new RTCPeerConnection({
        iceServers: [iceServer],
        iceTransportPolicy: relayOnly ? 'relay' : 'all',
      });
    } catch {
      resolve(false);
      return;
    }

    const done = (ok: boolean) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try {
        pc.close();
      } catch {
        // ignore
      }
      resolve(ok);
    };

    const timer = window.setTimeout(() => done(false), 5500);

    pc.onicecandidate = (e) => {
      if (e.candidate?.candidate?.includes(`typ ${expectedType}`)) {
        done(true);
      }
    };

    pc.onicegatheringstatechange = () => {
      if (pc.iceGatheringState === 'complete') {
        done(false);
      }
    };

    pc.createDataChannel('diag');
    pc.createOffer()
      .then((offer) => pc.setLocalDescription(offer))
      .catch(() => done(false));
  });
}

export async function runWebDiagnostics(settings: MonitorSettings): Promise<WebDiagnosticReport> {
  const items: DiagnosticCheckItem[] = [];

  // 1. Network
  const online = navigator.onLine;
  const netLabel = detectBrowserNetworkLabel();
  items.push({
    id: 'network',
    title: 'Mrežna veza uređaja',
    status: online ? 'PASS' : 'FAIL',
    detail: online ? `Uređaj je povezan (${netLabel}).` : 'Uređaj nema internet konekciju.',
  });

  // 2. Media devices
  const hasMedia = Boolean(navigator.mediaDevices?.getUserMedia);
  items.push({
    id: 'media',
    title: 'Pristup kameri i mikrofonu (WebRTC)',
    status: hasMedia ? 'PASS' : 'FAIL',
    detail: hasMedia
      ? 'Pregledač podržava getUserMedia i WebRTC prenos.'
      : 'Ovaj pregledač ili kontekst (nije HTTPS) ne podržava kameru/mikrofon.',
  });

  // 3. Signaling WebSocket test
  const wsUrl = getWebSocketUrl(settings.signalingUrl);
  const sigTest = await testWebSocketPing(wsUrl);
  items.push({
    id: 'signaling',
    title: 'WebSocket signalni server',
    status: sigTest.ok ? 'PASS' : 'FAIL',
    detail: sigTest.detail,
  });

  // 4. STUN test
  const stunUrl = settings.stunUrl?.trim() || 'stun:stun.l.google.com:19302';
  const stunOk = await testIceGathering({ urls: stunUrl }, false, 'srflx');
  items.push({
    id: 'stun',
    title: 'STUN server (otkrivanje javne IP adrese)',
    status: stunOk ? 'PASS' : 'WARN',
    detail: stunOk
      ? `STUN (${stunUrl}) uspešno vraća javnu IP adresu.`
      : `STUN (${stunUrl}) nije vratio srflx kandidata (moguća restriktivna mreža).`,
  });

  // 5. TURN relay test
  let turnOk = false;
  if (!settings.turnUrl.trim() || !settings.turnUsername.trim() || !settings.turnPassword.trim()) {
    items.push({
      id: 'turn',
      title: 'TURN relay server (za 4G/5G i različite mreže)',
      status: 'FAIL',
      detail:
        'TURN server i kredencijali nisu podešeni. Prenos može raditi na istom Wi-Fi-ju, ali za dve različite 4G/5G mreže neophodan je TURN.',
    });
  } else {
    turnOk = await testIceGathering(
      {
        urls: settings.turnUrl.trim(),
        username: settings.turnUsername.trim(),
        credential: settings.turnPassword,
      },
      true,
      'relay'
    );
    items.push({
      id: 'turn',
      title: 'TURN relay server (za 4G/5G i različite mreže)',
      status: turnOk ? 'PASS' : 'FAIL',
      detail: turnOk
        ? `TURN server (${settings.turnUrl.trim()}) uspešno dodeljuje relay kanal.`
        : `TURN server (${settings.turnUrl.trim()}) nije prihvatio kredencijale ili portovi 3478/49152-65535 nisu otvoreni.`,
    });
  }

  // 6. WakeLock & Background reality
  const hasWakeLock = 'wakeLock' in navigator;
  items.push({
    id: 'wakelock',
    title: 'Pozadinski rad sa zaključanim ekranom',
    status: 'WARN',
    detail: hasWakeLock
      ? 'Web pregledač podržava Screen Wake Lock (ekran prigušen), ali za rad kamere kada je ekran potpuno zaključan koristite nativnu Android aplikaciju (Foreground Service).'
      : 'Za rad sa zaključanim ekranom neophodna je nativna Android aplikacija iz kartice Android kod.',
  });

  return {
    items,
    readyForWifi: online && hasMedia && sigTest.ok,
    readyForCellular: online && hasMedia && sigTest.ok && turnOk,
    testedAt: Date.now(),
  };
}
