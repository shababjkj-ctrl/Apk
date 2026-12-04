# FTC GAMER GLORY premium bot — Android APK + GitHub Builder

## Features Included
- **Instant Telegram Gate -> Killer FTC Animated Entry + BGM**: Opening the APK immediately takes users to `https://t.me/FTCGamerCommunity`, then plays the exclusive `FTC` animated entry with `entry_bgm.mp3`, then opens the main bot.
- **Locked Official Artwork**: Your custom `FTC` image is locked across the APK launcher icon, floating overlay button, and entry screen.
- **100,000,000 Credits**: Every user and admin account starts with `100,000,000` credits.
- **Floating 3-Tab Gaming HUD Overlay**: Drag anywhere on screen and tap to inspect `LIVE LOGS`, `BOTS`, and `CONTROLS`.
- **Remote Kill Switch / Force Update (`remote_config.json`)**: Lock all installed APKs anytime directly from GitHub.

## How to Lock All APKs (Force Update Notice)
1. Open `remote_config.json` in your GitHub repository (press the **Edit / Pencil** icon).
2. Change `"force_update": false` to `"force_update": true` (or set `"app_enabled": false`).
3. Click **Commit changes**.
4. Immediately every installed APK shows an un-dismissible **"New Update Available!"** screen stopping the bot and asking users to join `https://t.me/FTCGamerCommunity` to get the update.
5. Note: GitHub repos should be **Public** for raw `remote_config.json` access without a token, or set repository variable `FTC_REMOTE_CONFIG_URL` to any custom public JSON URL (Gist / Pastebin / server).

## How to Build the APK on GitHub
1. Extract the downloaded ZIP file.
2. Create a **Public** repository on GitHub (so `remote_config.json` can be read by installed APKs).
3. Push all extracted files (including `.github/workflows/build-apk.yml` and `remote_config.json`) to `main`:
   ```bash
   git init
   git add .
   git commit -m "FTC GAMER GLORY premium bot"
   git branch -M main
   git remote add origin https://github.com/<YOUR_USERNAME>/<YOUR_REPO>.git
   git push -u origin main
   ```
4. Open **Actions -> Build FTC GAMER GLORY APK** and download `FTC-GAMER-GLORY-premium-bot-apk`.
