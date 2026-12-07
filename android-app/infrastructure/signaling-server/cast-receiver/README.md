# MakiBaby Sleep — Google Cast Custom Web Receiver

Ovaj paket implementira zvanični **Google Cast Web Receiver (CAF v3)** za prikaz uživo WebRTC videa i zvuka iz bebine sobe na Chromecast / Google TV uređaju.

## Kako funkcioniše
1. Roditeljski telefon (`PARENT_MOBILE`) traži od backend servera kratkotrajni Cast token (`POST /api/cast/session`).
2. Trajni sigurnosni ključ sobe se **nikada** ne šalje Chromecast uređaju.
3. Prijemnik se povezuje na signalni server kao `CAST_RECEIVER` (dozvoljeno isključivo gledanje i slušanje, bez ikakvih komandi kamere).
4. Prijemnik preuzima privremene TURN kredencijale putem `POST /api/ice-credentials` i uspostavlja direktan šifrovani WebRTC tok sa kamerom.

## Obavezna spoljna registracija (Google Cast Console)
1. Otvorite [Google Cast SDK Developer Console](https://cast.google.com/publish) (Google naplaćuje jednokratnu registraciju od $5 USD).
2. Kliknite **Add New Application → Custom Receiver**.
3. Kao **Receiver Application URL** unesite HTTPS adresu gde je ovaj folder hostovan, npr.:
   `https://VAS-RENDER-SERVIS.onrender.com/cast-receiver/`
4. Kopirajte dobijeni **Application ID** (npr. `12AB34CD`) i dodajte ga na Render kao environment promenljivu `CAST_RECEIVER_APP_ID`.
5. Za testiranje pre objave, dodajte serijski broj svog Chromecast / Google TV uređaja u sekciju **Cast Receiver Devices**.
6. Aplikacija automatski preuzima `castAppId` preko `/api/config` i tek tada prikazuje Cast dugme roditelju — bez potrebe za ponovnim instaliranjem APK-a.
