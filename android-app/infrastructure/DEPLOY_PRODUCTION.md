# MakiBaby Sleep — Produkcijski vodič za implementaciju i APK izdanje

Ovaj vodič objašnjava jedina preostala eksterna podešavanja koja su potrebna da bi obični korisnici dobili potpuno **zero-config** iskustvo (bez ikakvog unosa servera ili TURN lozinki u aplikaciji).

---

## 1. Postavljanje Backend / Signaling / TURN brokera (Render.com)

Signaling server (`android-app/infrastructure/signaling-server/server.js`) već sadrži:
- `GET /health` — Render health check
- `GET /api/config` — udaljena konfiguracija za Android i TV klijente
- `POST /api/ice-credentials` — bezbedno server-side preuzimanje kratkotrajnih TURN kredencijala (Metered Open Relay ili Coturn HMAC)
- `POST /api/devices/register` i `POST /api/devices/revoke` — RBAC registracija uloga (`CAMERA`, `PARENT_MOBILE`, `PARENT_TV`) i trenutni opoziv pristupa
- `POST /api/cast/session` — izdavanje kratkotrajnog `castToken`-a za Google Cast prijemnik
- `/cast-receiver/` — Custom Web Receiver aplikacija za Chromecast / Google TV

### Koraci na Render.com:
1. Otvorite Render Dashboard → **New +** → **Blueprint** (ili Docker Web Service).
2. Povežite vaš GitHub repozitorijum (koristi `render.yaml` ili `android-app/infrastructure/signaling-server/Dockerfile`).
3. Dodajte sledeće **Environment Variables** na Render servisu (nikada u izvornom kodu!):
   - `METERED_APP_DOMAIN` = `<vas-metered-domen>.metered.live` (sa [metered.ca](https://www.metered.ca/tools/openrelay/))
   - `METERED_API_KEY` = `<vas-metered-secret-api-key>`
   - `PUBLIC_BACKEND_URL` = *(opciono — Render automatski prosleđuje `RENDER_EXTERNAL_URL` koji server koristi ako `PUBLIC_BACKEND_URL` nije zadat)*
   - `ADMIN_PIN` = *(opciono — ako ostane prazno, prvi administrator postavlja PIN direktno kroz aplikaciju i heš se čuva na serveru)*
   - `CAST_RECEIVER_APP_ID` = `<ID-iz-Google-Cast-Console>` *(opciono; dok je prazno, Cast dugme je automatski skriveno)*

---

## 2. Registracija Google Cast prijemnika (opciono, jednokratno $5)

Aplikacija već hostuje spreman Google Cast Web Receiver na:
`https://<vas-servis>.onrender.com/cast-receiver/`

Da biste uključili **Prikaži na TV-u (Google Cast)** sa telefona:
1. Registrujte nalog na [Google Cast SDK Developer Console](https://cast.google.com/publish/) ($5 jednokratna taksa).
2. Kliknite **Add New Application** → **Custom Receiver**.
3. Unesite naziv `MakiBaby Sleep Receiver` i Receiver URL:
   `https://<vas-servis>.onrender.com/cast-receiver/`
4. Sačuvajte **Application ID** (npr. `A1B2C3D4`).
5. Postavite taj ID u:
   - Render env var: `CAST_RECEIVER_APP_ID=A1B2C3D4`
   - Android build: `CAST_APP_ID=A1B2C3D4`

*(Ako `CAST_RECEIVER_APP_ID` / `CAST_APP_ID` nisu podešeni, aplikacija namerno skriva Cast dugme da korisnici nikada ne bi videli neispravnu opciju.)*

---

## 3. Generisanje Android Release Keystore-a

Pokrenite lokalno (jednom):

```bash
keytool -genkey -v -keystore makibaby-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias makibaby
```

Za GitHub Actions CI (`/.github/workflows/android-build.yml`), dodajte sledeće Repository Secrets:
- `DEFAULT_BACKEND_URL` = `https://<vas-servis>.onrender.com`
- `CAST_APP_ID` = `<vas-cast-app-id>` (opciono)
- `ANDROID_KEYSTORE_BASE64` = `base64 -w0 makibaby-release.jks`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS` = `makibaby`
- `ANDROID_KEY_PASSWORD`

---

## 4. Komande za generisanje finalnih Mobile i TV APK-ova

### Putem Android Studio / lokalnog Gradle-a (sa JDK 17 + Android SDK):
```bash
export DEFAULT_BACKEND_URL="https://<vas-servis>.onrender.com"
export CAST_APP_ID="<opciono-cast-app-id>"

# Ako gradite potpisani release:
export ANDROID_KEYSTORE_PATH="/putanja/do/makibaby-release.jks"
export ANDROID_KEYSTORE_PASSWORD="..."
export ANDROID_KEY_ALIAS="makibaby"
export ANDROID_KEY_PASSWORD="..."

gradle --project-dir android-app lintMobileDebug assembleMobileRelease assembleTvRelease
```

Generisani APK fajlovi:
- Telefon (Kamera + Roditeljski telefon): `android-app/app/build/outputs/apk/mobile/release/app-mobile-release.apk`
- Android TV / Google TV (samo gledanje): `android-app/app/build/outputs/apk/tv/release/app-tv-release.apk`
