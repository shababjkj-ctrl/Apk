# TaalaGuard — Android App Locker (Hidden Icon)

Package ID: `com.taalaguard.applock`  
Default Lock Mode: `STRICT_BLOCK`  
Default PIN: `2580`  
Pre-locked Packages:
- `org.telegram.messenger`

**The app icon is completely hidden** from the app drawer after install.

---

## How to open the hidden app

### Method 1 — Secret Dialer Code (easiest)
1. Open the **Phone / Dialer** app
2. Type exactly: **\*#\*#2580#\*#\***
3. The TaalaGuard settings screen will open automatically

### Method 2 — Accessibility Settings
1. Go to **Settings → Accessibility → Installed / Downloaded services**
2. Find **TaalaGuard Blocker** and turn it **ON**
3. On some phones you can also open the app settings from there

### Method 3 — ADB (computer)
```bash
adb shell am start -n com.taalaguard.applock/.MainActivity
```

---

## First-time setup after install
1. Install the APK (no icon will appear)
2. Dial **\*#\*#2580#\*#\*** to open the app
3. Tap **Enable Accessibility** → turn on **TaalaGuard Blocker**
4. Tap **Allow Overlay** and grant the permission
5. (Optional) Change PIN or lock more apps

---

## Build instructions

### Option 1: GitHub Actions (no PC needed)
1. Create a new GitHub repo and upload all files from this ZIP
2. Go to **Actions** tab → run **Build Android APK**
3. Download **app-debug.apk** from the Artifacts

### Option 2: Android Studio
1. Open this folder in Android Studio
2. Build → Build Bundle(s) / APK(s) → Build APK(s)
3. Install `app/build/outputs/apk/debug/app-debug.apk`
