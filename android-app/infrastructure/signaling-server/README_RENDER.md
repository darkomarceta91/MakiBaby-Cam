# MakiBaby Sleep — Render.com (Besplatni Signalni Server) + Metered Open Relay (TURN)

Ovo je najlakši način za besplatno pokretanje **bez ikakvog VPS-a ili SSH-a**.

---

## 1. Postavljanje Signalnog Servera na Render.com (Besplatno)

1. Napravite besplatan nalog na [render.com](https://render.com) i povežite svoj GitHub nalog.
2. Otpremite folder `android-app/infrastructure/signaling-server/` na GitHub (ili ceo projekat sa `render.yaml` u korenu).
3. Na Render Dashboard-u izaberite **New + → Web Service** (ili **Blueprint** ako koristite `render.yaml`):
   - **Language / Runtime**: `Docker`
   - **Root Directory**: `android-app/infrastructure/signaling-server` *(ostavite prazno ako je samo taj folder u GitHub repozitorijumu)*
   - **Dockerfile Path**: `Dockerfile`
   - **Instance Type**: `Free`
   - **Health Check Path**: `/health`
   - **Environment Variables**: nije potrebno dodavati nikakve tajne niti TURN lozinke! (`PORT` i HTTPS/WSS Render dodeljuje automatski).
4. Kliknite **Create Web Service**.
5. Kada se deploy završi, Render će vam dati URL oblika:
   `https://makibaby-sleep-signaling.onrender.com`
6. Proverite u pregledaču da `https://VAS-SERVIS.onrender.com/health` vraća `{"status":"ok",...}`.
7. Vaša **WebSocket Signaling URL** adresa za aplikaciju MakiBaby Sleep je:
   `wss://VAS-SERVIS.onrender.com/ws`

> **Važna napomena za Render Free**: Besplatni plan uspavljuje server nakon ~15 minuta bez saobraćaja. Prvo povezivanje nakon pauze traje oko 30–50 sekundi dok se server probudi (Android klijent i test veze su podešeni da sačekaju buđenje).

---

## 2. Besplatan TURN Server preko Metered Open Relay (za 4G/5G mreže)

1. Registrujte besplatan nalog na [metered.ca/tools/openrelay](https://www.metered.ca/tools/openrelay/) (besplatni tier uključuje do **50 GB mesečno** TURN saobraćaja).
2. U Metered Dashboard-u kopirajte svoje TURN podatke (nikada ih ne upisujte u izvorni kod!):
   - **TURN Server URL**: npr. `turn:global.relay.metered.ca:80` ili `turn:global.relay.metered.ca:443?transport=tcp`
   - **Username** i **Credential / Password**
3. Na oba Android telefona otvorite **MakiBaby Sleep → Podešavanja**, unesite:
   - **WebSocket Signaling URL**: `wss://VAS-SERVIS.onrender.com/ws`
   - **TURN Server URL**, **TURN Korisničko ime** i **TURN Lozinka** sa Metered naloga
4. Pritisnite **Sačuvaj podešavanja** → **Testiraj vezu (Signaling & TURN)**.
