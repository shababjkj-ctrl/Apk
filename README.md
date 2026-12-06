# FTC GAMER GLORY premium bot (Android APK + Firebase RTDB)

Android APK build of the **FTC GAMER GLORY premium bot** powered by **Chaquopy (Python 3.11 + `app.py` aiohttp port 20000)**, **Firebase Realtime Database (`FTC GLORY`)** remote update control, **Android WebView**, **Pre-launch Telegram Gate**, and a **Minimized Floating Overlay HUD**.

## Features Included
- **Firebase Realtime Database Remote Control (`https://ftc-glory-default-rtdb.firebaseio.com/appConfig.json`)**:
  - Read-only HTTPS client inside the APK (no admin secrets or service account credentials are ever bundled in the APK).
  - Refreshes automatically every **45 seconds** + on resume + manual refresh button, with safe offline caching (`SharedPreferences`).
  - When `"enabled": false`, all bot controls stop and the un-dismissible **UPDATE AVAILABLE** screen displays your Admin message, dynamic **Join Telegram Channel** (`channelUrl`), and **Download Update** (`updateUrl`) buttons.
- **Protobuf 7.35.1 + JXE-CRYPT Compatibility**:
  - Pinned `protobuf==7.35.1` (`py3-none-any`) matching `JXEFF_pb2`, `JXETeam_pb2`, `StartMatch_pb2`, `infoClan_pb2`, `thunderFF_pb2`, and `reqClan_pb2` (resolves `ImportError: cannot import name 'runtime_version' from 'google.protobuf'`).
- **Android 15 & Redmi A5 (ARM64) Ready**:
  - Compiled against Android SDK 35 (`arm64-v8a` & `armeabi-v7a`) with legacy JNI packaging for Chaquopy native libraries and `fitsSystemWindows` edge-to-edge safety.
- **Locked FTC Emblem**: `ic_launcher.png`, `ic_launcher_round.png`, and `ic_ftc_logo.png` use the official locked FTC artwork.
- **100,000,000 Credits**: Automatically enforced for existing, admin, and newly registered accounts.
- **Floating Draggable Overlay HUD**: Minimizable circular FTC overlay with `LIVE LOGS`, `BOTS`, and `CONTROLS` tabs.

## Firebase Realtime Database Setup (Required Once)
1. Open Firebase Console -> **FTC GLORY** -> **Realtime Database** -> **Rules**.
2. Paste the contents of `database.rules.json` from this repository and click **Publish**:
   - Allows APK clients read-only access to `/appConfig.json` (`.read: true`, `.write: false`).
   - Blocks all client writes (`PUT`/`PATCH`/`DELETE`). Only Firebase Console Admins or a trusted backend using a Firebase Service Account (`FIREBASE_SERVICE_ACCOUNT_JSON`) can modify `/appConfig`.
3. Under **Data**, import or set `/appConfig`:
```json
{
  "appConfig": {
    "enabled": true,
    "title": "UPDATE AVAILABLE",
    "message": "Join our Telegram channel for the latest update.",
    "channelUrl": "https://t.me/FTCGamerCommunity",
    "updateUrl": ""
  }
}
```

## Build via GitHub Actions
1. Push this project root (including `.github/workflows/build-apk.yml`) to your GitHub `main` branch.
2. Open the **Actions** tab and wait for **Build FTC GAMER GLORY APK**.
3. Download the artifact **`FTC-GAMER-GLORY-premium-bot-apk`**.
