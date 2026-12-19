# SyncRoom for Android

This Android Studio project contains a Kotlin client and the Node.js signaling server in `server/`. The app provides accounts, video rooms for up to four participants, screen sharing, a shared whiteboard and file transfer.

## Start the server

Install Node.js 22.13 or newer. Open a terminal in this project and run

```powershell
cd server
npm install
npm start
```

Keep the terminal open. The server creates its SQLite database in `server/data/`.

## Open the Android app

1. In Android Studio choose **File → Open** and select the folder containing `settings.gradle.kts` and `app`.
2. Let Gradle sync. Install Android SDK Platform 36 if Android Studio asks for it.
3. Select an emulator and press **Run**. The default server address is `http://10.0.2.2:3000`, which reaches the computer from the Android emulator.
4. Create an account. Create a room and copy its code. Join from a second Android device or the browser interface at http://localhost:3000 with another account.
5. Allow camera and microphone permissions when joining. Use **Share screen** to open Android's screen capture permission dialog.

For a physical device, enter an HTTPS server address reachable by the device. Debug builds permit HTTP for local development. Release builds require HTTPS. The server README explains TLS and TURN configuration. A plain LAN address may be used for debug development if the device can reach the computer and the firewall permits the connection.

## Demo steps

Show registration and sign in, create a room, join with a second account, demonstrate video, screen sharing, drawing and file sharing. Use demo accounts and hide room codes in any public recording.

## Project structure

- `app/src/main/java/com/codealpha/syncroom/` contains the Android screens, WebRTC, networking and whiteboard.
- `server/` contains the Express and Socket.IO server, SQLite account storage and browser client.
- `gradle/wrapper/` contains the Gradle wrapper.

WebRTC encrypts media in transit. Use HTTPS for account requests, signaling, whiteboard events and files. The SQLite database is not encrypted at rest. Screen sharing replaces the camera video while active. The server relays files up to 2 MB without saving them.
