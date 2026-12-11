# FTC — FTC CAPTURE (Android APK)

Native Android Kotlin + Jetpack Compose application converted from `udpcapture_12fb6a61.py`.

## Features
- **HTTP, TCP & UDP Local Capture**: Runs a Foreground Service binding `:3030` (HTTP Proxy + CONNECT tunnel), `:7090` / `:7080` (TCP Relay), and `:5080` (UDP Relay).
- **Designated Overlay Trigger Zone**: Tapping the Overlay Trigger Zone in the main dashboard spawns a draggable Floating Overlay Button (`SYSTEM_ALERT_WINDOW`), with support for setting any custom image.
- **Live Floating Log Overlay**: Tapping the floating button opens the always-on-top **FTC CAPTURE** live packet log window with `ALL / HTTP / TCP / UDP` filters.
- **Persistent JSON File Logs**: Automatically writes and reads `Https.json`, `Tcp_PaCket.json`, `Udp_PaCkets.json`, `Udp_DeCoded_DaTa.json`, `UdpxKey.json`, and `session_keys.json` inside `Android/data/com.netpulse.monitor/files/logs/`.

## Build APK via GitHub Actions
1. Push this repository to GitHub (`main` or `master` branch).
2. Open the **Actions** tab in your GitHub repository.
3. Select **Build Android APK** and download the `FTC-apk` artifact (`FTC.apk`).
