#!/usr/bin/env bash
set -euo pipefail

echo "=================================================="
echo " MakiBaby Sleep - Automatska instalacija servera"
echo " (Oracle Cloud Always Free / Ubuntu Linux)"
echo "=================================================="
echo ""

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

if [ "$EUID" -ne 0 ]; then
  SUDO="sudo"
else
  SUDO=""
fi

# 1. Instalacija Docker-a i Docker Compose-a ako nedostaju
if ! command -v docker >/dev/null 2>&1; then
  echo "[1/5] Instaliram Docker..."
  curl -fsSL https://get.docker.com | $SUDO sh
  $SUDO systemctl enable --now docker
fi

if ! docker compose version >/dev/null 2>&1; then
  echo "[1/5] Instaliram Docker Compose plugin..."
  $SUDO apt-get update -y
  $SUDO apt-get install -y docker-compose-plugin
fi

# 2. Otvaranje portova na Ubuntu iptables/UFW (pored Oracle Cloud Security List)
echo "[2/5] Podesavam lokalni firewall na VM-u..."
if command -v iptables >/dev/null 2>&1; then
  for port in 80 443 3478 5349; do
    $SUDO iptables -I INPUT -p tcp --dport "$port" -j ACCEPT 2>/dev/null || true
  done
  $SUDO iptables -I INPUT -p udp --dport 443 -j ACCEPT 2>/dev/null || true
  $SUDO iptables -I INPUT -p udp --dport 3478 -j ACCEPT 2>/dev/null || true
  $SUDO iptables -I INPUT -p udp --dport 49152:65535 -j ACCEPT 2>/dev/null || true
  if command -v netfilter-persistent >/dev/null 2>&1; then
    $SUDO netfilter-persistent save 2>/dev/null || true
  fi
fi

# 3. Domen (besplatan DuckDNS ili sopstveni domen)
echo ""
echo "[3/5] Podesavanje domena za automatski HTTPS/WSS sertifikat:"
echo "Preporuka (100% besplatno): registrujte poddomen na https://www.duckdns.org"
read -rp "Unesite pun domen (npr. mojmonitor.duckdns.org): " DOMAIN
if [ -z "$DOMAIN" ]; then
  echo "Greska: Domen je obavezan za Let's Encrypt HTTPS/WSS."
  exit 1
fi

read -rp "Ako koristite DuckDNS, unesite DuckDNS token (ostavite prazno ako imate drugi domen): " DUCKDNS_TOKEN
if [ -n "$DUCKDNS_TOKEN" ]; then
  DUCKDNS_SUB="${DOMAIN%%.duckdns.org}"
  echo "Azuriram DuckDNS IP adresu za ${DUCKDNS_SUB}.duckdns.org..."
  DUCK_RES=$(curl -fsS "https://www.duckdns.org/update?domains=${DUCKDNS_SUB}&token=${DUCKDNS_TOKEN}&ip=")
  echo "DuckDNS odgovor: $DUCK_RES"
  # Automatsko osvezavanje na svakih 5 minuta
  (crontab -l 2>/dev/null | grep -v "duckdns.org" || true; echo "*/5 * * * * curl -fsS \"https://www.duckdns.org/update?domains=${DUCKDNS_SUB}&token=${DUCKDNS_TOKEN}&ip=\" >/dev/null 2>&1") | crontab -
fi

# 4. Generisanje jakog nasumicnog TURN kredencijala
echo "[4/5] Generisem sigurne kredencijale za TURN server..."
TURN_USER="makibaby"
TURN_PASSWORD=$(openssl rand -hex 16)

cat > .env <<EOF
DOMAIN=$DOMAIN
TURN_USER=$TURN_USER
TURN_PASSWORD=$TURN_PASSWORD
EOF

mkdir -p coturn
sed -e "s/__DOMAIN__/${DOMAIN}/g" \
    -e "s/__TURN_USER__/${TURN_USER}/g" \
    -e "s/__TURN_PASSWORD__/${TURN_PASSWORD}/g" \
    coturn/turnserver.conf.template > coturn/turnserver.conf

# 5. Pokretanje servisa
echo "[5/5] Pokrecem Caddy (HTTPS/WSS), Signaling server i Coturn TURN..."
$SUDO docker compose up -d --build

echo ""
echo "Cekam da Caddy dobije HTTPS sertifikat (10 sekundi)..."
sleep 10

if curl -fsS "https://${DOMAIN}/health" >/dev/null 2>&1; then
  echo "USPEH: HTTPS/WSS server je aktivan!"
else
  echo "NAPOMENA: HTTPS provera jos ceka propagaciju ili portove 80/443 u Oracle Cloud Security List-u."
fi

echo ""
echo "=================================================="
echo " UNESITE OVE PODATKE U MAKIBABY SLEEP PODEŠAVANJA:"
echo "=================================================="
echo " WebSocket Signaling URL : wss://${DOMAIN}/ws"
echo " TURN Server URL         : turn:${DOMAIN}:3478"
echo " TURN Korisničko ime     : ${TURN_USER}"
echo " TURN Lozinka            : ${TURN_PASSWORD}"
echo "=================================================="
