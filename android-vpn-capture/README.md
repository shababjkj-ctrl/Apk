# NetTrace VPN Capture (Android VpnService)

Low-latency Android `VpnService` packet capture and protocol decoder engineered for **zero network disturbance** during gameplay.

## Why It Doesn't Disrupt Game Network
1. **Per-App VPN Isolation (`addAllowedApplication`)**: Routes only `com.dts.freefireth` and `com.dts.freefiremax` through the TUN interface when installed.
2. **Loop-Free `VpnService.protect()`**: Every upstream `SocketChannel` (TCP) and `DatagramChannel` (UDP) is protected before `connect()`.
3. **Non-Blocking NIO `Selector` Hot Path**: Packets are forwarded to the remote server immediately before any capture work happens.
4. **Decoupled Decoding Queue**: `Channel(capacity = 4096, DROP_OLDEST)` processes CRC7, RUDP XOR layout detection, TEA-CBC, OICQ unpadding, AES-128-CBC, and recursive Protobuf trees on background `Dispatchers.Default` threads.
5. **Pure VPN on Non-Root (+ Shizuku) & Root System CA**: Uses pure `VpnService` capture with zero game-file edits (captures Match UDP, Online/Chat TCP, and plaintext HTTP directly). On unrooted phones running **Shizuku** (Wireless Debugging / ADB), NetTrace automatically grants `Usage Access` (Auto-Stop) and `Floating HUD Overlay` permissions, plus supports optional User CA with safe pinned-host bypass. Rooted devices can additionally mount `/system` & Conscrypt APEX System CA for full TLS MITM.

## Building the APK on GitHub
1. Push this repository to GitHub (`main` or `master` branch).
2. Open the **Actions** tab in your GitHub repository.
3. Run **Build Android VPN APK** (or let it trigger automatically on push).
4. Download the `nettrace-vpn-apk` artifact (or `latest` GitHub Release) and install `NetTrace-VPN.apk` on your Android device. Future builds can be updated directly via the in-app **UPD** button without losing Overlay/VPN permissions.
