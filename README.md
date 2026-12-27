# ફાઇલ ટ્રાન્સફર (File Transfer)

કોઈપણ ડિવાઇસ (Android, iPhone/iOS, MacBook, Windows, Linux) વચ્ચે 500–600 કિમી દૂરથી પણ 6-અંકના કોડ દ્વારા 10 GB, 12 GB કે તેથી મોટા વિડિયો, ફોટા અને ફાઇલો ઝડપથી ટ્રાન્સફર કરવા માટેની વેબ એપ.

## મુખ્ય વિશેષતાઓ

- **6-અંકના કોડથી સીધું કનેક્શન**: એક ડિવાઇસ પર કોડ બને, સામેવાળા કોડ નાખે એટલે તરત કનેક્ટ. QR કોડ અને WhatsApp શેર બટન પણ સામેલ.
- **10 GB – 50 GB+ સપોર્ટ (Zero-RAM Disk Streaming)**:
  - **Desktop Chrome/Edge**: File System Access API (`showDirectoryPicker` / direct disk write).
  - **Android Chrome / Firefox**: Service Worker `ReadableStream` HTTP streaming download (`Content-Length` + keepalive).
  - **iPhone / Mac Safari**: OPFS (`createSyncAccessHandle`) Web Worker disk buffering.
- **હાઈ-સ્પીડ ડ્યુઅલ ટ્રાન્સપોર્ટ એન્જિન**:
  - **Primary**: Direct WebRTC P2P (`RTCDataChannel` 64–128 KB chunk pipelining with 6 MB BDP buffer window).
  - **Automatic Fallback**: જો કોઈ નેટવર્ક/મોબાઇલ CG-NAT P2P બ્લોક કરે, તો 10 સેકન્ડમાં ઓટોમેટિક WebSocket Binary Streaming Relay ચાલુ થાય છે.
- **ગુજરાતી અને English UI + Light/Dark Mode**.

## લોકલ ચલાવવાની રીત (Run Locally)

```bash
npm install
npm start
```

પછી બ્રાઉઝરમાં `http://localhost:3000` ખોલો.

## 500–600 કિમી દૂર ઇન્ટરનેટ પર વાપરવા માટે (Deployment)

અલગ-અલગ શહેરો (દા.ત. અમદાવાદ ↔ મુંબઈ / રાજકોટ ↔ સુરત) વચ્ચે વાપરવા માટે આ Node.js એપને કોઈપણ HTTPS હોસ્ટિંગ પર ડિપ્લોય કરો:

- **Render / Railway / Fly.io / Cloud Run / VPS**:
  - Start Command: `npm start`
  - Port: `PORT` env var (ડિફોલ્ટ `3000`)
- **ઝડપી પરીક્ષણ માટે Cloudflare Tunnel**:
  ```bash
  npx cloudflared tunnel --url http://localhost:3000
  ```
  આનાથી તરત જ `https://....trycloudflare.com` લિંક મળશે જે Android, iOS, MacBook બધે જ HTTPS સાથે ચાલશે!

## વૈકલ્પિક TURN સર્વર (સૌથી ઝડપી મોબાઇલ CG-NAT P2P માટે)

જોકે એપમાં બિલ્ટ-ઇન Relay fallback છે, છતાં જો તમારે 4G/5G symmetric NAT પર પણ P2P TURN વાપરવું હોય તો `.env` માં ઉમેરો:

```env
TURN_URLS=turn:your-turn-host:3478
TURN_USERNAME=user
TURN_CREDENTIAL=pass
```

## ટેસ્ટ ચલાવવા (Run Tests)

```bash
npm test
```
