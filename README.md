# FTC GAMER GLORY Premium Bot — Firebase In-App Update Control

Android APK using the existing Python bot, WebView dashboard, Telegram gate, floating overlay, and Firebase Realtime Database update lock. The admin panel now signs in directly with Firebase Authentication and writes `/appConfig` through the Firebase REST API. No Render/Flask backend is required for update control.

## One-time Firebase setup

1. In Firebase Console, open **Authentication → Sign-in method** and enable **Email/Password**.
2. Open **Authentication → Users → Add user** and create exactly one admin user. Do not add a sign-up screen to the APK.
3. Open **Project settings → General** and copy the **Web API Key**.
4. Edit the root `firebase.properties` file in this repository:
   - `apiKey=` paste the Web API Key.
   - `adminEmail=` enter the exact admin email created in step 2.
5. Open **Realtime Database → Rules**, paste `database.rules.json` after replacing `YOUR_ADMIN_EMAIL_HERE` with that exact email, then Publish. The rules allow public read of app config, but only that authenticated email can write it.
6. Ensure the database URL in `app/build.gradle.kts` (`FTC_FIREBASE_DB_URL` default) matches your Realtime Database URL if your project uses a different region/instance.

## Use the in-app admin panel

1. Build/install the APK from GitHub Actions.
2. Tap the FTC logo on the lock screen (or the existing admin-logo shortcut) to open the admin panel.
3. Sign in using the Firebase admin email and password.
4. Change Update ON/OFF, title, message, Telegram URL, or APK download URL and tap **Save & Push to Firebase RTDB**.
5. All installed APKs fetch the config automatically every 45 seconds. When `enabled` is false, ordinary installs show the update screen and stop the bot.

The first successful sign-in on your own phone marks that installation as the admin device locally, so the global update lock does not lock your own bot. Reinstalling/clearing app data resets that local bypass; sign in again before enabling the lock.

## Security notes

- The Firebase Web API Key is a public project identifier, not an admin credential. Never put a service-account JSON or database secret in the APK.
- The database rules restrict writes to the one configured admin email. Keep the email in `firebase.properties` identical to the email in the rules.
- Only create the admin user in Firebase Console; do not expose account creation in the app.
- Firebase Authentication ID tokens are held only in memory and are not saved to disk.

## GitHub Actions build

Push the repository (including `firebase.properties`) to `main` or `master`, then open **Actions → Build FTC GAMER GLORY APK**. Download the `FTC-GAMER-GLORY-premium-bot-apk` artifact.

## Existing app components

The existing Python bot engine, WebView dashboard, Telegram gate, overlay services, and device-security code are retained.


## In-app blocked-device manager

After signing in with the Firebase administrator account in the in-app Admin Panel, use **Blocked Devices** to refresh the list and unblock a device. This reads and deletes records under `/blocked_devices/{deviceId}` directly through the Firebase Realtime Database REST API using the signed-in Firebase ID token.

### Required GitHub configuration

Add these GitHub Actions settings:

- Repository **Secret** `FTC_FIREBASE_API_KEY`: Firebase project's Web API key.
- Repository **Variable** `FTC_FIREBASE_ADMIN_EMAIL`: the exact email address of the Firebase administrator account.
- Repository **Variable** `FTC_FIREBASE_DB_URL`: your Realtime Database URL, for example `https://YOUR-PROJECT-default-rtdb.firebaseio.com`.

Replace `YOUR_ADMIN_EMAIL_HERE` in `database.rules.json` with the same administrator email, then publish those rules in Firebase Realtime Database.

The app's admin account needs Firebase Authentication Email/Password enabled. Never put the admin password or a database secret in the APK or GitHub variables.

The admin screen can list and unblock devices already recorded in `/blocked_devices`. This change does not silently uninstall apps; Android does not allow ordinary apps to uninstall themselves without user/system authorization.
