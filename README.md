# FTC GAMER GLORY premium bot — Android APK + GitHub Builder

## Features Included
- Runs `app.py` (aiohttp web server on port `20000`) directly on Android via Chaquopy Python 3.11 inside a persistent Foreground Service.
- Full-screen WebView serving the custom dark-gold HTML UI (`login.html`, `dashboard.html`, `index.html`, `admin.html`).
- **Floating Overlay Log Bubble**: When you minimize the APK, a draggable floating bubble (`FTC GLORY`) stays on top of other apps. Tap the bubble to expand the live floating log viewer, copy logs, clear logs, or return to the dashboard.
- **GitHub Actions Auto-Build**: Push this folder to a GitHub repository and GitHub Actions will automatically compile `FTC-GAMER-GLORY-premium-bot.apk`.

## How to Build the APK on GitHub
1. Extract the downloaded ZIP file.
2. Create a new repository on GitHub (public or private).
3. Push all extracted files (including `.github/workflows/build-apk.yml`) to the `main` branch:
   ```bash
   git init
   git add .
   git commit -m "FTC GAMER GLORY premium bot"
   git branch -M main
   git remote add origin https://github.com/<YOUR_USERNAME>/<YOUR_REPO>.git
   git push -u origin main
   ```
4. Open the **Actions** tab in your GitHub repository.
5. Wait ~3–5 minutes for **Build FTC GAMER GLORY APK** to finish, then download `FTC-GAMER-GLORY-premium-bot-apk` from **Artifacts**.
