# SyncRoom

CodeAlpha Task 4 is a browser based video and collaboration workspace. SyncRoom supports accounts, rooms for up to four people, camera and microphone controls, screen sharing, a shared whiteboard and file transfer.

## Run locally

Install Node.js 22.13 or newer. Open a terminal in this folder and run

```powershell
npm install
npm start
```

Open http://localhost:3000 in Chrome or another modern browser. Create an account, then create a room. Allow camera and microphone access if you want to use them. The SQLite database is created automatically in `data/`.

## Try a shared room

1. In the first browser, create a room and copy its code.
2. Open a private browser window or a separate browser profile. Create a second account there.
3. Join using the code. Keep both windows open to see the video tiles and shared whiteboard.
4. Use **Share screen** to choose a screen or window. Use **Stop sharing** to return to the camera.
5. Choose a file up to 2 MB. The other participant can download it from Shared files.

One computer may have only one available camera. You can turn off the camera and microphone in one window and still demonstrate the board and file sharing. For a full video demonstration, use two devices connected to an HTTPS deployment.

## How it works

- Express serves the interface and account endpoints.
- SQLite stores accounts and sessions. Passwords use a salted scrypt hash. Session tokens are stored as hashes and sent in HttpOnly cookies.
- Socket.IO handles room membership, WebRTC signaling, whiteboard events and file delivery.
- WebRTC carries audio and video between browsers. Screen sharing replaces the camera video track while active.
- Rooms, drawings and shared files are temporary. A room is removed when everyone leaves. Files are delivered to participants and are not saved by the server.

## Encryption and deployment

WebRTC encrypts media in transit. Use HTTPS for the website to encrypt signaling, account requests, whiteboard events and file transfers in transit. Browsers allow camera and screen access on localhost or a secure HTTPS origin. A plain HTTP LAN address usually cannot use these features.

For HTTPS directly, provide paths to a certificate and its private key before starting the server

```powershell
$env:TLS_CERT = 'C:\path\to\certificate.pem'
$env:TLS_KEY = 'C:\path\to\private-key.pem'
npm start
```

You can also terminate HTTPS at a reverse proxy. Set `TRUST_PROXY=1` and `COOKIE_SECURE=1` when running behind one trusted proxy. Configure the proxy to support WebSocket upgrades and forward the original host. Keep private keys outside the repository. SQLite data is not encrypted at rest by this app.

The default STUN server is `stun:stun.l.google.com:19302`. Set `STUN_URL` to use your own. For networks that need a relay, configure `TURN_URL`, `TURN_USERNAME` and `TURN_PASSWORD`. These credentials are provided to signed-in clients, so use a properly secured TURN service for deployment. Set `PORT` to change the listening port.

## Demo video outline

Show account creation and sign in, create a room, join it in a second browser, then demonstrate video controls, screen sharing, drawing and file transfer. Hide real email addresses and room codes before publishing.

## GitHub

Create a repository named `CodeAlpha_RealTimeCommunicationApp` and upload the source files, including `package-lock.json` and this README. The `.gitignore` excludes local accounts, installed packages and secrets.
