# TaalaGuard — Android App Locker (Hidden Icon)

Package ID: `com.taalaguard.applock`  
Default Lock Mode: `STRICT_BLOCK`  
Pre-locked Packages:
- `org.telegram.messenger`

**Note:** This version hides the app icon from the launcher as soon as it is installed. No icon will appear in the app drawer.

## How to open the hidden app after install

Since the icon is hidden, use one of these methods:

1. **From Accessibility Settings (recommended)**  
   - Go to: **Settings → Accessibility → Installed apps / Downloaded services**  
   - Find **TaalaGuard Blocker** and turn it on.  
   - After enabling, you can also open the settings UI from the Accessibility screen (some devices show an option).

2. **Using ADB** (if you have computer access):
   ```bash
   adb shell am start -n com.taalaguard.applock/.MainActivity
   ```

3. **From any file manager / activity launcher app** that can launch activities by package name.

## Option 1: Build APK without a PC (GitHub Actions)
1. Create a new repository on GitHub and upload all files from this ZIP.
2. Open the **Actions** tab in your GitHub repository.
3. Run **Build Android APK** (or push to `main`).
4. Download **app-debug.apk** from the workflow Artifacts and install it on your Android phone.

## Option 2: Build APK with Android Studio (PC)
1. Open this folder in **Android Studio**.
2. Wait for Gradle Sync to finish.
3. Click **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone and install it.

## Phone Setup
1. Install the APK (icon will not appear in the app drawer).
2. Go to **Settings → Accessibility** and enable **TaalaGuard Blocker**.
3. Grant **Display over other apps** permission when prompted (or from App info).
4. Open MainActivity using one of the methods above to set PIN / lock more apps if needed.
5. Default PIN is `2580`.
