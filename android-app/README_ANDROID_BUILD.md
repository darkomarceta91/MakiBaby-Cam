# MakiBaby Sleep — Vodič za Android izgradnju (Mobile & TV) i testiranje

Projekat sadrži kompletan izvorni kod za Android telefone (`mobile` flavor) i Android TV / Google TV (`tv` flavor), konfigurisan tako da **development verzije rade odmah bez produkcijskog Render URL-a**, dok **produkcijske verzije automatski preuzimaju URL podešen tokom izgradnje ili na Render serveru**.

---

## 1. Development vs Production ponašanje URL-a

- **Development (`debug` build)**:
  - `BuildConfig.DEFAULT_BACKEND_URL` se automatski postavlja na `http://10.0.2.2:3000` (Android Emulator → lokalni backend na portu `3000`), ukoliko nije zadat `DEV_BACKEND_URL` / `PUBLIC_BACKEND_URL` / `DEFAULT_BACKEND_URL`.
  - Cleartext (`http://` i `ws://`) dozvoljen je **isključivo u `debug` varijanti** (`src/debug/AndroidManifest.xml`).
  - Za fizički Android telefon povezan USB kablom: pokrenite `adb reverse tcp:3000 tcp:3000`, otvorite **Podešavanja → Napredne opcije (Admin)** i jednim dodirom izaberite **Koristi lokalni USB server (127.0.0.1:3000)**.
- **Production (`release` build)**:
  - `usesCleartextTraffic="false"` (strogo TLS `https://` i `wss://`).
  - Automatski čita `PUBLIC_BACKEND_URL`, `DEFAULT_BACKEND_URL` ili `RENDER_EXTERNAL_URL` iz environment promenljivih, `local.properties` ili Gradle `-P` parametara.
  - Ako backend nije ugrađen pri lokalnom probnom buildu, aplikacija se uredno pokreće bez greške i prikazuje jasan status na srpskom jeziku dok se ne poveže sa serverom.

---

## 2. Bezbednost Admin PIN-a (bez fiksnih lozinki)

- Nigde u kodu ne postoji podrazumevani ili hardkodovani `ADMIN_PIN`.
- Kada prvi administrator otvori **Podešavanja → Napredne opcije (Admin)** (ili na webu klikne *Napredne opcije*), aplikacija traži jednokratno kreiranje Admin PIN-a (4–32 karaktera):
  - Ako je backend dostupan, PIN se šalje na `POST /api/admin/claim`, hešira pomoću `crypto.scrypt` sa nasumičnim saltom i trajno čuva u `.data/admin-pin.json` (osim ako je `ADMIN_PIN` zadat kroz env promenljivu).
  - Ako backend nije dostupan lokalno, PIN se lokalno hešira pomoću `PBKDF2WithHmacSHA256` (65.536 iteracija + nasumični salt) i čuva u `EncryptedSharedPreferences`.

---

## 3. Kompajliranje APK-ova lokalno (Android Studio / Gradle)

Zahtevi: **JDK 17**, **Android SDK (compileSdk 35, minSdk 29 / Android 10+)**, **Gradle 8.10.2** (podešeno u `gradle/wrapper/gradle-wrapper.properties`).

### U Android Studio-u:
1. Otvorite folder `android-app` (*File → Open*).
2. Sačekajte da Gradle Sync završi.
3. Izaberite željeni **Build Variant**: `mobileDebug`, `mobileRelease`, `tvDebug` ili `tvRelease`.
4. Pokrenite **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

### Putem terminala (bez obaveznog `PUBLIC_BACKEND_URL`):
```bash
# Development (Mobile + TV Debug APK, automatski koristi http://10.0.2.2:3000)
gradle --project-dir android-app assembleMobileDebug assembleTvDebug

# Production Release (opciono zadajte PUBLIC_BACKEND_URL kada imate Render URL)
export PUBLIC_BACKEND_URL="https://vas-servis.onrender.com"
gradle --project-dir android-app lintMobileDebug assembleMobileRelease assembleTvRelease
```

Generisani APK fajlovi:
- Mobile Debug: `android-app/app/build/outputs/apk/mobile/debug/app-mobile-debug.apk`
- TV Debug: `android-app/app/build/outputs/apk/tv/debug/app-tv-debug.apk`
- Mobile Release: `android-app/app/build/outputs/apk/mobile/release/app-mobile-release.apk`
- TV Release: `android-app/app/build/outputs/apk/tv/release/app-tv-release.apk`

---

## 4. Automatska izgradnja preko GitHub Actions

Workflow `/.github/workflows/android-build.yml` gradi sva 4 APK-a (`mobileDebug`, `mobileRelease`, `tvDebug`, `tvRelease`) i pokreće `lintMobileDebug` automatski na push ili ručno (*Run workflow*), čak i kada `PUBLIC_BACKEND_URL` i release keystore još nisu podešeni.

---

## 5. Instalacija i testiranje na dva fizička uređaja

1. Pokrenite lokalni server (`npm run dev`) ili povežite produkcijski Render backend.
2. Instalirajte `app-mobile-debug.apk` (ili `release`) na oba Android telefona (`adb install -r app-mobile-debug.apk`).
3. Na telefonu u bebinoj sobi izaberite **Kamera** (dobija se QR kod i sobni kod).
4. Na roditeljskom telefonu izaberite **Roditeljski monitor** → skenirajte QR kod kamere (ili unesite kod).
5. Za Android TV instalirajte `app-tv-debug.apk` na TV i uparite istim QR/sobnim kodom (TV automatski radi isključivo kao ekran za gledanje bez opcije kamere).
