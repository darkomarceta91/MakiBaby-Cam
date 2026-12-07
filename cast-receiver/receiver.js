/* MakiBaby Sleep — Official Google Cast Custom Web Receiver (WebRTC View-Only) */
(function () {
  const NAMESPACE = 'urn:x-cast:com.makibaby.sleep';
  const videoEl = document.getElementById('cameraVideo');
  const overlayEl = document.getElementById('statusOverlay');
  const statusEl = document.getElementById('statusMessage');
  const badgeEl = document.getElementById('cornerBadge');
  const cornerTextEl = document.getElementById('cornerText');
  const cornerDotEl = document.getElementById('cornerDot');

  let ws = null;
  let pc = null;
  let reconnectTimer = null;
  let currentSession = null;
  let stopped = false;

  function setStatus(message, live) {
    statusEl.textContent = message;
    if (live) {
      overlayEl.classList.add('hidden');
      badgeEl.classList.remove('hidden');
      cornerTextEl.textContent = message;
      cornerDotEl.classList.remove('warn');
    } else {
      overlayEl.classList.remove('hidden');
      badgeEl.classList.add('hidden');
    }
  }

  function cleanupConnection() {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
    if (pc) {
      try {
        pc.close();
      } catch (_) {}
      pc = null;
    }
    if (ws) {
      try {
        ws.close();
      } catch (_) {}
      ws = null;
    }
    if (videoEl) {
      videoEl.srcObject = null;
    }
  }

  async function fetchIceServers(iceEndpoint, castToken) {
    try {
      const res = await fetch(iceEndpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ castToken }),
      });
      if (res.ok) {
        const data = await res.json();
        if (Array.isArray(data.iceServers) && data.iceServers.length > 0) {
          return data.iceServers;
        }
      }
    } catch (_) {}
    return [
      { urls: 'stun:stun.l.google.com:19302' },
      { urls: 'stun:stun1.l.google.com:19302' },
    ];
  }

  async function startCastPlayback(session) {
    cleanupConnection();
    stopped = false;
    currentSession = session;
    setStatus('Povezivanje sa kamerom u sobi...', false);

    const iceServers = await fetchIceServers(session.iceEndpoint, session.castToken);
    ws = new WebSocket(session.signalingWsUrl);

    ws.onopen = function () {
      ws.send(
        JSON.stringify({
          type: 'join',
          castToken: session.castToken,
          role: 'CAST_RECEIVER',
          deviceName: 'TV (Google Cast)',
        })
      );
    };

    ws.onmessage = async function (ev) {
      const msg = JSON.parse(ev.data);
      if (msg.type === 'joined') {
        if (msg.cameraOnline) {
          ws.send(JSON.stringify({ type: 'request-offer' }));
        } else {
          setStatus('Čekanje da kamera u sobi bude aktivna...', false);
        }
      } else if (msg.type === 'camera-online') {
        ws.send(JSON.stringify({ type: 'request-offer' }));
      } else if (msg.type === 'camera-offline') {
        setStatus('Kamera je privremeno nedostupna...', false);
      } else if (msg.type === 'device-revoked' || msg.type === 'device-blocked' || msg.type === 'room-closed') {
        stopped = true;
        cleanupConnection();
        setStatus('Prikaz na TV-u je zaustavljen.', false);
      } else if (msg.type === 'offer') {
        if (pc) {
          try {
            pc.close();
          } catch (_) {}
        }
        pc = new RTCPeerConnection({ iceServers });
        pc.addTransceiver('video', { direction: 'recvonly' });
        pc.addTransceiver('audio', { direction: 'recvonly' });

        pc.onicecandidate = function (e) {
          if (e.candidate && ws && ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'ice-candidate', candidate: e.candidate }));
          }
        };

        pc.ontrack = function (e) {
          if (e.streams && e.streams[0]) {
            videoEl.srcObject = e.streams[0];
          } else {
            const stream = videoEl.srcObject instanceof MediaStream ? videoEl.srcObject : new MediaStream();
            stream.addTrack(e.track);
            videoEl.srcObject = stream;
          }
          videoEl.play().catch(function () {});
          setStatus('Prenos uživo · ' + (session.cameraName || 'Bebina soba'), true);
        };

        pc.oniceconnectionstatechange = function () {
          if (pc && (pc.iceConnectionState === 'disconnected' || pc.iceConnectionState === 'failed')) {
            cornerDotEl.classList.add('warn');
            cornerTextEl.textContent = 'Ponovno povezivanje...';
            if (ws && ws.readyState === WebSocket.OPEN) {
              ws.send(JSON.stringify({ type: 'request-offer' }));
            }
          }
        };

        await pc.setRemoteDescription(new RTCSessionDescription(msg.sdp));
        const answer = await pc.createAnswer();
        await pc.setLocalDescription(answer);
        ws.send(JSON.stringify({ type: 'answer', sdp: pc.localDescription }));
      } else if (msg.type === 'ice-candidate' && pc && msg.candidate) {
        await pc.addIceCandidate(new RTCIceCandidate(msg.candidate)).catch(function () {});
      }
    };

    ws.onclose = function (ev) {
      if (ev && (ev.code === 4003 || ev.code === 4004)) {
        stopped = true;
        cleanupConnection();
        setStatus('Prikaz na TV-u je zaustavljen.', false);
        return;
      }
      if (!stopped && currentSession) {
        setStatus('Veza prekinuta. Ponovno povezivanje...', false);
        reconnectTimer = setTimeout(function () {
          startCastPlayback(currentSession);
        }, 3500);
      }
    };
  }

  if (window.cast && window.cast.framework) {
    const context = window.cast.framework.CastReceiverContext.getInstance();
    context.addCustomMessageListener(NAMESPACE, function (customEvent) {
      const data = customEvent.data || {};
      if (data.action === 'START' && data.castToken && data.signalingWsUrl) {
        startCastPlayback(data);
      } else if (data.action === 'STOP') {
        stopped = true;
        cleanupConnection();
        setStatus('Prenos na TV-u je zaustavljen.', false);
        context.stop();
      }
    });

    const options = new window.cast.framework.CastReceiverOptions();
    options.disableIdleTimeout = true;
    context.start(options);
  } else {
    setStatus('Otvorite ovu stranicu preko Google Cast uređaja.', false);
  }
})();
